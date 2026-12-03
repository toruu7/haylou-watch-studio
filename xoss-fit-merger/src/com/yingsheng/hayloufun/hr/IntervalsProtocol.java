package com.yingsheng.hayloufun.hr;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java HTTP/wire helpers for the free Intervals.icu personal API:
 *   GET  https://intervals.icu/api/v1/athlete/0
 *   POST https://intervals.icu/api/v1/athlete/0/activities?external_id=...&name=...
 *   Authorization: Basic base64("API_KEY:<personal_api_key>")
 *
 * Zero android.* or org.json.* dependencies so all formatting & response parsing
 * is covered by the standalone JVM test suite.
 */
public final class IntervalsProtocol {

    public static final String BASE_URL = "https://intervals.icu/api/v1/athlete/0";
    public static final String ACTIVITIES_URL = BASE_URL + "/activities";

    private static final Pattern JSON_STR_ID = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern JSON_STR_NAME = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern JSON_NUM_MAX_HR = Pattern.compile("\"max_hr\"\\s*:\\s*(\\d+)");
    private static final Pattern JSON_NUM_RESTING_HR = Pattern.compile("\"icu_resting_hr\"\\s*:\\s*(\\d+)");
    private static final Pattern JSON_NUM_RESTING_HR_ALT = Pattern.compile("\"resting_hr\"\\s*:\\s*(\\d+)");
    private static final Pattern JSON_FLOAT_CTL = Pattern.compile("\"ctl\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)");
    private static final Pattern JSON_FLOAT_ATL = Pattern.compile("\"atl\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)");
    private static final Pattern JSON_FLOAT_RAMP = Pattern.compile("\"rampRate\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)");

    public static final class WellnessMetrics {
        public final double ctl;       // Fitness
        public final double atl;       // Fatigue
        public final double tsb;       // Form (ctl - atl)
        public final double rampRate;
        public final boolean valid;

        public WellnessMetrics(double ctl, double atl, double rampRate, boolean valid) {
            this.ctl = ctl;
            this.atl = atl;
            this.tsb = ctl - atl;
            this.rampRate = rampRate;
            this.valid = valid;
        }
    }

    public static final class AthleteProfile {
        public final String id;
        public final String name;
        public final int maxHr;      // 0 if absent
        public final int restingHr;  // 0 if absent

        public AthleteProfile(String id, String name, int maxHr, int restingHr) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.maxHr = maxHr;
            this.restingHr = restingHr;
        }
    }

    private IntervalsProtocol() {}

    /**
     * Builds the HTTP Basic Authorization header required by Intervals.icu personal API keys:
     *   Basic Base64("API_KEY:" + apiKey)
     */
    public static String buildBasicAuthHeader(String apiKey) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new IllegalArgumentException("Intervals.icu API key is empty.");
        }
        String raw = "API_KEY:" + apiKey.trim();
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Builds the POST URL for uploading a .fit file to Intervals.icu, appending optional
     * external_id (for idempotent duplicate prevention) and ride title.
     */
    public static String buildUploadUrl(String externalId, String rideName) {
        StringBuilder sb = new StringBuilder(ACTIVITIES_URL);
        boolean hasQuery = false;
        if (externalId != null && !externalId.trim().isEmpty()) {
            sb.append("?external_id=").append(urlEncode(externalId.trim()));
            hasQuery = true;
        }
        if (rideName != null && !rideName.trim().isEmpty()) {
            sb.append(hasQuery ? "&" : "?").append("name=").append(urlEncode(rideName.trim()));
        }
        return sb.toString();
    }

    /**
     * Builds a deterministic deduplication external_id from a ride filename so re-uploading
     * the same ride never creates duplicate activities on Intervals.icu.
     */
    public static String buildExternalId(String fileName) {
        String clean = (fileName == null ? "" : fileName.trim())
                .replaceAll("[^A-Za-z0-9._-]", "_");
        if (clean.endsWith("_with_hr.fit")) {
            clean = clean.substring(0, clean.length() - "_with_hr.fit".length());
        } else if (clean.endsWith(".fit") || clean.endsWith(".FIT")) {
            clean = clean.substring(0, clean.length() - 4);
        }
        if (clean.isEmpty()) {
            clean = "ride_" + System.currentTimeMillis();
        }
        return "xoss_fit_" + clean;
    }

    /**
     * Builds a standards-compliant multipart/form-data body carrying the binary .fit file
     * under field name "file".
     */
    public static byte[] buildFitMultipartBody(String boundary, String fileName, byte[] fitBytes) throws IOException {
        if (boundary == null || boundary.isEmpty()) {
            throw new IllegalArgumentException("boundary required");
        }
        if (fitBytes == null || fitBytes.length == 0) {
            throw new IllegalArgumentException("fitBytes empty");
        }
        String safeName = (fileName == null || fileName.trim().isEmpty())
                ? "ride.fit"
                : fileName.trim().replace("\"", "").replace("\r", "").replace("\n", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream(fitBytes.length + 512);
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + safeName + "\"\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        out.write(fitBytes);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    /**
     * Lightweight extractor for Intervals.icu GET /api/v1/athlete/0 JSON response.
     */
    public static AthleteProfile parseAthleteProfile(String json) {
        if (json == null || json.isEmpty()) {
            return new AthleteProfile("", "", 0, 0);
        }
        String id = firstGroup(JSON_STR_ID, json);
        String name = firstGroup(JSON_STR_NAME, json);
        int maxHr = firstInt(JSON_NUM_MAX_HR, json);
        int restHr = firstInt(JSON_NUM_RESTING_HR, json);
        if (restHr <= 0) {
            restHr = firstInt(JSON_NUM_RESTING_HR_ALT, json);
        }
        // Sanity clamp physiology values
        if (maxHr < 120 || maxHr > 230) maxHr = 0;
        if (restHr < 30 || restHr > 110) restHr = 0;
        return new AthleteProfile(id, name, maxHr, restHr);
    }

    /**
     * Extracts the created/existing Intervals.icu activity ID ("i12345678") from upload JSON.
     */
    public static String parseActivityId(String json) {
        if (json == null || json.isEmpty()) return "";
        return firstGroup(JSON_STR_ID, json);
    }

    /**
     * Builds the GET URL for Intervals.icu daily wellness (CTL/ATL/TSB Fitness/Fatigue/Form):
     *   https://intervals.icu/api/v1/athlete/0/wellness/yyyy-MM-dd
     */
    public static String buildWellnessUrl(String isoDate) {
        String clean = (isoDate == null || isoDate.trim().isEmpty()) ? "today" : isoDate.trim();
        return BASE_URL + "/wellness/" + clean;
    }

    /**
     * Parses CTL (Fitness), ATL (Fatigue), and TSB (Form = CTL - ATL) from Intervals.icu wellness JSON.
     */
    public static WellnessMetrics parseWellnessJson(String json) {
        if (json == null || json.isEmpty()) {
            return new WellnessMetrics(0.0, 0.0, 0.0, false);
        }
        double ctl = firstDouble(JSON_FLOAT_CTL, json, Double.NaN);
        double atl = firstDouble(JSON_FLOAT_ATL, json, Double.NaN);
        double ramp = firstDouble(JSON_FLOAT_RAMP, json, 0.0);
        if (Double.isNaN(ctl) && Double.isNaN(atl)) {
            return new WellnessMetrics(0.0, 0.0, 0.0, false);
        }
        return new WellnessMetrics(
                Double.isNaN(ctl) ? 0.0 : ctl,
                Double.isNaN(atl) ? 0.0 : atl,
                ramp, true);
    }

    private static double firstDouble(Pattern p, String s, double fallback) {
        Matcher m = p.matcher(s);
        if (!m.find()) return fallback;
        try {
            return Double.parseDouble(m.group(1));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String firstGroup(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : "";
    }

    private static int firstInt(Pattern p, String s) {
        Matcher m = p.matcher(s);
        if (!m.find()) return 0;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String urlEncode(String v) {
        try {
            return URLEncoder.encode(v, "UTF-8");
        } catch (Exception e) {
            return v;
        }
    }
}
