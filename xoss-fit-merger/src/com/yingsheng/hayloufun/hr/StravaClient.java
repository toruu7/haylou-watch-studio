package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Lightweight zero-dependency Strava API v3 OAuth2 and multipart .fit upload client.
 * Uses custom redirect URI "xossfitmerger://oauth" to avoid Strava Android app link hijacking.
 */
public final class StravaClient {

    public static final String REDIRECT_URI = "xossfitmerger://localhost";
    private static final String PREFS = "strava_oauth_prefs";
    private static final String K_CLIENT_ID = "client_id";
    private static final String K_CLIENT_SECRET = "client_secret";
    private static final String K_ACCESS_TOKEN = "access_token";
    private static final String K_REFRESH_TOKEN = "refresh_token";
    private static final String K_EXPIRES_AT = "expires_at";
    private static final String K_ATHLETE_NAME = "athlete_name";

    public static final class UploadOutcome {
        public final long uploadId;
        public final long activityId;
        public final String status;
        public final String error;

        public UploadOutcome(long uploadId, long activityId, String status, String error) {
            this.uploadId = uploadId;
            this.activityId = activityId;
            this.status = status;
            this.error = error;
        }
    }

    private StravaClient() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void saveCredentials(Context ctx, String clientId, String clientSecret) {
        SharedPreferences.Editor ed = prefs(ctx).edit()
                .putString(K_CLIENT_ID, clientId != null ? clientId.trim() : "");
        SecretStore.put(ed, K_CLIENT_SECRET, clientSecret != null ? clientSecret.trim() : "").apply();
    }

    public static String getClientId(Context ctx) {
        return prefs(ctx).getString(K_CLIENT_ID, "");
    }

    public static String getClientSecret(Context ctx) {
        return SecretStore.read(prefs(ctx), K_CLIENT_SECRET);
    }

    public static String getAthleteName(Context ctx) {
        return prefs(ctx).getString(K_ATHLETE_NAME, "");
    }

    public static boolean isConnected(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return !SecretStore.read(p, K_REFRESH_TOKEN).isEmpty()
                && !p.getString(K_CLIENT_ID, "").isEmpty()
                && !SecretStore.read(p, K_CLIENT_SECRET).isEmpty();
    }

    public static void disconnect(Context ctx) {
        prefs(ctx).edit()
                .remove(K_ACCESS_TOKEN)
                .remove(K_REFRESH_TOKEN)
                .remove(K_EXPIRES_AT)
                .remove(K_ATHLETE_NAME)
                .apply();
    }

    public static Uri buildAuthorizeUri(String clientId) {
        return Uri.parse("https://www.strava.com/oauth/authorize").buildUpon()
                .appendQueryParameter("client_id", clientId.trim())
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("approval_prompt", "auto")
                .appendQueryParameter("scope", "activity:write,read")
                .build();
    }

    public static String exchangeCode(Context ctx, String code) throws Exception {
        String cid = getClientId(ctx);
        String csec = getClientSecret(ctx);
        if (cid.isEmpty() || csec.isEmpty()) {
            throw new IllegalStateException("Strava Client ID / Secret not configured.");
        }
        String form = "client_id=" + enc(cid)
                + "&client_secret=" + enc(csec)
                + "&code=" + enc(code)
                + "&grant_type=authorization_code";
        JSONObject obj = postForm("https://www.strava.com/oauth/token", form);
        saveTokenResponse(ctx, obj);
        return getAthleteName(ctx);
    }

    public static String ensureValidAccessToken(Context ctx) throws Exception {
        SharedPreferences p = prefs(ctx);
        String token = SecretStore.read(p, K_ACCESS_TOKEN);
        long expiresAt = p.getLong(K_EXPIRES_AT, 0L);
        long nowSec = System.currentTimeMillis() / 1000L;
        if (!token.isEmpty() && expiresAt > nowSec + 120L) {
            return token;
        }
        String refresh = SecretStore.read(p, K_REFRESH_TOKEN);
        String cid = getClientId(ctx);
        String csec = getClientSecret(ctx);
        if (refresh.isEmpty() || cid.isEmpty() || csec.isEmpty()) {
            throw new IllegalStateException("Strava is not connected. Tap Strava Setup first.");
        }
        String form = "client_id=" + enc(cid)
                + "&client_secret=" + enc(csec)
                + "&refresh_token=" + enc(refresh)
                + "&grant_type=refresh_token";
        JSONObject obj = postForm("https://www.strava.com/oauth/token", form);
        saveTokenResponse(ctx, obj);
        return SecretStore.read(prefs(ctx), K_ACCESS_TOKEN);
    }

    private static void saveTokenResponse(Context ctx, JSONObject obj) throws Exception {
        String access = obj.getString("access_token");
        String refresh = obj.getString("refresh_token");
        long expiresAt = obj.getLong("expires_at");
        SharedPreferences.Editor ed = prefs(ctx).edit().putLong(K_EXPIRES_AT, expiresAt);
        SecretStore.put(ed, K_ACCESS_TOKEN, access);
        SecretStore.put(ed, K_REFRESH_TOKEN, refresh);
        JSONObject athlete = obj.optJSONObject("athlete");
        if (athlete != null) {
            String first = athlete.optString("firstname", "");
            String last = athlete.optString("lastname", "");
            String full = (first + " " + last).trim();
            if (!full.isEmpty()) {
                ed.putString(K_ATHLETE_NAME, full);
            }
        }
        ed.apply();
    }

    /**
     * Uploads a binary .fit file to POST /api/v3/uploads and polls up to ~20s for processing completion.
     */
    public static UploadOutcome uploadFit(Context ctx, byte[] fitBytes, String filename, String rideName) throws Exception {
        String token = ensureValidAccessToken(ctx);
        String boundary = "----XossFitMerger" + System.currentTimeMillis();
        ByteArrayOutputStream body = new ByteArrayOutputStream(fitBytes.length + 1024);

        writeFormField(body, boundary, "data_type", "fit");
        if (rideName != null && !rideName.trim().isEmpty()) {
            writeFormField(body, boundary, "name", rideName.trim());
        }
        body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n").getBytes(StandardCharsets.UTF_8));
        body.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        body.write(fitBytes);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpURLConnection conn = (HttpURLConnection) new URL("https://www.strava.com/api/v3/uploads").openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

        byte[] payload = body.toByteArray();
        conn.setFixedLengthStreamingMode(payload.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
        }

        int code = conn.getResponseCode();
        String resp = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code < 200 || code >= 300) {
            throw new IOException("Strava upload HTTP " + code + ": " + resp);
        }
        JSONObject obj = new JSONObject(resp);
        long uploadId = obj.optLong("id", 0L);
        long activityId = obj.optLong("activity_id", 0L);
        String status = obj.optString("status", "");
        String err = obj.isNull("error") ? "" : obj.optString("error", "");

        // Poll upload status briefly so user gets direct Strava activity link
        for (int attempt = 0; attempt < 8 && uploadId > 0L && activityId <= 0L && err.isEmpty(); attempt++) {
            Thread.sleep(2000L);
            JSONObject poll = getJson("https://www.strava.com/api/v3/uploads/" + uploadId, token);
            activityId = poll.optLong("activity_id", 0L);
            status = poll.optString("status", status);
            err = poll.isNull("error") ? "" : poll.optString("error", "");
        }
        return new UploadOutcome(uploadId, activityId, status, err);
    }

    private static void writeFormField(ByteArrayOutputStream out, String boundary, String name, String value) throws IOException {
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(value.getBytes(StandardCharsets.UTF_8));
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private static JSONObject postForm(String urlStr, String formBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        byte[] bytes = formBody.getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        int code = conn.getResponseCode();
        String resp = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code < 200 || code >= 300) {
            throw new IOException("Strava OAuth HTTP " + code + ": " + resp);
        }
        return new JSONObject(resp);
    }

    private static JSONObject getJson(String urlStr, String bearerToken) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        int code = conn.getResponseCode();
        String resp = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code < 200 || code >= 300) {
            throw new IOException("Strava API HTTP " + code + ": " + resp);
        }
        return new JSONObject(resp);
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

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }
}
