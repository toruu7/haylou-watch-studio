package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/**
 * Zero-dependency client for free automatic cloud analytics & .fit archiving via Intervals.icu.
 * Free personal accounts include full REST API access (API key from intervals.icu -> Settings -> Developer Settings):
 *   - Unlimited automatic background .fit uploads (zero taps!)
 *   - CTL/ATL/TSB Fitness & Fatigue charts, HR Zones, Aerobic Decoupling, & permanent cloud backup.
 */
public final class IntervalsClient {

    private static final String PREFS = "intervals_icu_v1";
    private static final String K_API_KEY = "api_key";
    private static final String K_AUTO_UPLOAD = "auto_upload";
    private static final String K_ATHLETE_NAME = "athlete_name";
    private static final String K_ATHLETE_ID = "athlete_id";
    private static final String K_MAX_HR = "max_hr";
    private static final String K_RESTING_HR = "resting_hr";
    private static final String K_UPLOADED_EXT_IDS = "uploaded_external_ids";
    private static final String K_CACHED_CTL = "cached_ctl";
    private static final String K_CACHED_ATL = "cached_atl";
    private static final String K_CACHED_RAMP = "cached_ramp";
    private static final String K_CACHED_WELLNESS_MS = "cached_wellness_ms";
    private static final long WELLNESS_CACHE_TTL_MS = 30L * 60_000L;

    public static final int DEFAULT_MAX_HR = 190;
    public static final int DEFAULT_RESTING_HR = 60;

    public static final class UploadResult {
        public final boolean ok;
        public final boolean duplicate;
        public final String activityId;
        public final String message;

        public UploadResult(boolean ok, boolean duplicate, String activityId, String message) {
            this.ok = ok;
            this.duplicate = duplicate;
            this.activityId = activityId == null ? "" : activityId;
            this.message = message == null ? "" : message;
        }

        public String activityUrl() {
            if (activityId != null && !activityId.isEmpty()) {
                return "https://intervals.icu/activities/" + activityId;
            }
            return "https://intervals.icu";
        }
    }

    private IntervalsClient() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void saveApiKey(Context ctx, String apiKey) {
        SecretStore.put(prefs(ctx).edit(), K_API_KEY, apiKey == null ? "" : apiKey.trim()).apply();
    }

    public static String getApiKey(Context ctx) {
        return SecretStore.read(prefs(ctx), K_API_KEY);
    }

    public static boolean isConfigured(Context ctx) {
        return !getApiKey(ctx).isEmpty();
    }

    public static boolean isAutoUploadEnabled(Context ctx) {
        return prefs(ctx).getBoolean(K_AUTO_UPLOAD, true);
    }

    public static void setAutoUploadEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(K_AUTO_UPLOAD, enabled).apply();
    }

    public static String getAthleteName(Context ctx) {
        return prefs(ctx).getString(K_ATHLETE_NAME, "");
    }

    public static int getMaxHr(Context ctx) {
        return prefs(ctx).getInt(K_MAX_HR, DEFAULT_MAX_HR);
    }

    public static int getRestingHr(Context ctx) {
        return prefs(ctx).getInt(K_RESTING_HR, DEFAULT_RESTING_HR);
    }

    public static void saveHrSettings(Context ctx, int maxHr, int restingHr) {
        int safeMax = Math.max(130, Math.min(225, maxHr));
        int safeRest = Math.max(35, Math.min(safeMax - 30, restingHr));
        prefs(ctx).edit()
                .putInt(K_MAX_HR, safeMax)
                .putInt(K_RESTING_HR, safeRest)
                .apply();
    }

    public static void disconnect(Context ctx) {
        prefs(ctx).edit()
                .remove(K_API_KEY)
                .remove(K_ATHLETE_NAME)
                .remove(K_ATHLETE_ID)
                .remove(K_CACHED_WELLNESS_MS)
                .apply();
    }

    public static IntervalsProtocol.WellnessMetrics getCachedWellness(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p.getLong(K_CACHED_WELLNESS_MS, 0L) <= 0L) {
            return new IntervalsProtocol.WellnessMetrics(0, 0, 0, false);
        }
        return new IntervalsProtocol.WellnessMetrics(
                p.getFloat(K_CACHED_CTL, 0f),
                p.getFloat(K_CACHED_ATL, 0f),
                p.getFloat(K_CACHED_RAMP, 0f),
                true);
    }

    /**
     * Fetches today's Fitness (CTL), Fatigue (ATL), and Form (TSB) from Intervals.icu,
     * caching for 30 minutes to save network & battery.
     */
    public static IntervalsProtocol.WellnessMetrics fetchWellnessIfStale(Context ctx, boolean force) {
        if (!isConfigured(ctx)) return new IntervalsProtocol.WellnessMetrics(0, 0, 0, false);
        long age = System.currentTimeMillis() - prefs(ctx).getLong(K_CACHED_WELLNESS_MS, 0L);
        if (!force && age >= 0L && age < WELLNESS_CACHE_TTL_MS) {
            return getCachedWellness(ctx);
        }
        try {
            String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                    .format(new java.util.Date());
            HttpURLConnection conn = (HttpURLConnection)
                    new URL(IntervalsProtocol.buildWellnessUrl(today)).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(12_000);
            conn.setRequestProperty("Authorization", IntervalsProtocol.buildBasicAuthHeader(getApiKey(ctx)));
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                String body = readAll(conn.getInputStream());
                IntervalsProtocol.WellnessMetrics wm = IntervalsProtocol.parseWellnessJson(body);
                if (wm.valid) {
                    prefs(ctx).edit()
                            .putFloat(K_CACHED_CTL, (float) wm.ctl)
                            .putFloat(K_CACHED_ATL, (float) wm.atl)
                            .putFloat(K_CACHED_RAMP, (float) wm.rampRate)
                            .putLong(K_CACHED_WELLNESS_MS, System.currentTimeMillis())
                            .apply();
                    return wm;
                }
            }
        } catch (Throwable ignored) {}
        return getCachedWellness(ctx);
    }

    public static boolean wasUploaded(Context ctx, String externalId) {
        if (externalId == null || externalId.isEmpty()) return false;
        return prefs(ctx).getStringSet(K_UPLOADED_EXT_IDS, new HashSet<>()).contains(externalId);
    }

    private static void markUploaded(Context ctx, String externalId) {
        if (externalId == null || externalId.isEmpty()) return;
        Set<String> set = new HashSet<>(prefs(ctx).getStringSet(K_UPLOADED_EXT_IDS, new HashSet<>()));
        set.add(externalId);
        prefs(ctx).edit().putStringSet(K_UPLOADED_EXT_IDS, set).apply();
    }

    /**
     * Validates an Intervals.icu API key via GET /api/v1/athlete/0, caches athlete name,
     * and optionally adopts athlete's configured Max HR & Resting HR for local HR Zones & TRIMP.
     */
    public static IntervalsProtocol.AthleteProfile verifyAndSaveKey(Context ctx, String apiKey) throws Exception {
        String key = apiKey == null ? "" : apiKey.trim();
        String auth = IntervalsProtocol.buildBasicAuthHeader(key);

        HttpURLConnection conn = (HttpURLConnection) new URL(IntervalsProtocol.BASE_URL).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(12_000);
        conn.setReadTimeout(15_000);
        conn.setRequestProperty("Authorization", auth);
        conn.setRequestProperty("Accept", "application/json");

        int code = conn.getResponseCode();
        String body = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code < 200 || code >= 300) {
            throw new IOException("Intervals.icu auth failed (HTTP " + code + "): " + truncate(body, 140));
        }

        IntervalsProtocol.AthleteProfile profile = IntervalsProtocol.parseAthleteProfile(body);
        SharedPreferences.Editor ed = SecretStore.put(prefs(ctx).edit(), K_API_KEY, key)
                .putString(K_ATHLETE_ID, profile.id)
                .putString(K_ATHLETE_NAME, profile.name);
        if (profile.maxHr > 0) ed.putInt(K_MAX_HR, profile.maxHr);
        if (profile.restingHr > 0) ed.putInt(K_RESTING_HR, profile.restingHr);
        ed.apply();
        return profile;
    }

    /**
     * Uploads a binary .fit file to Intervals.icu via POST /api/v1/athlete/0/activities.
     * Uses external_id deduplication so repeated uploads are idempotent.
     */
    public static UploadResult uploadFit(
            Context ctx, byte[] fitBytes, String fileName, String rideName) throws Exception {
        String key = getApiKey(ctx);
        if (key.isEmpty()) {
            return new UploadResult(false, false, "", "Intervals.icu API key not configured");
        }
        String externalId = IntervalsProtocol.buildExternalId(fileName);
        String urlStr = IntervalsProtocol.buildUploadUrl(externalId, rideName);
        String boundary = "----IntervalsFit" + System.currentTimeMillis();
        byte[] payload = IntervalsProtocol.buildFitMultipartBody(boundary, fileName, fitBytes);

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", IntervalsProtocol.buildBasicAuthHeader(key));
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        conn.setRequestProperty("Accept", "application/json");
        conn.setFixedLengthStreamingMode(payload.length);

        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
        }

        int code = conn.getResponseCode();
        String resp = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code >= 200 && code < 300) {
            String actId = IntervalsProtocol.parseActivityId(resp);
            markUploaded(ctx, externalId);
            return new UploadResult(true, false, actId,
                    actId.isEmpty() ? "Uploaded to Intervals.icu" : "Uploaded to Intervals.icu (" + actId + ")");
        }
        // Intervals.icu returns 422 / duplicate message if identical activity already exists
        String lower = resp.toLowerCase(java.util.Locale.US);
        if (code == 409 || lower.contains("duplicate") || lower.contains("already exists")) {
            markUploaded(ctx, externalId);
            return new UploadResult(true, true, "", "Already archived on Intervals.icu");
        }
        throw new IOException("Intervals.icu HTTP " + code + ": " + truncate(resp, 160));
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        try (InputStream in = is) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }
}
