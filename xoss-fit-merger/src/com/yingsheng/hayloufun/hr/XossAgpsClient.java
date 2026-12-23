package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Manages AGPS / Offline Ephemeris (offline.gnss) caching and downloads for XOSS G+ Gen2:
 *   - Supports u-blox AssistNow Offline (free Thingstream developer token)
 *   - Supports optional XOSS API token (backend.xoss.co/api/v2/mga/record/latest/?name=ubox|starcourse)
 *   - Supports importing any local offline.gnss / mgaoffline.ubx file directly
 *   - Caches the latest downloaded ephemeris binary locally for instant BLE push.
 */
public final class XossAgpsClient {

    private static final String TAG = "XossAgpsClient";
    private static final String PREFS = "xoss_agps_prefs_v1";
    private static final String K_UBLOX_TOKEN = "ublox_token";
    private static final String K_XOSS_TOKEN = "xoss_token";
    private static final String K_PROVIDER = "agps_provider"; // "ubox" or "starcourse"
    private static final String K_LAST_PUSH_MS = "last_push_ms";
    private static final String K_DEVICE_EXPIRE_SEC = "device_expire_sec";
    private static final String K_CACHE_TIME_MS = "cache_time_ms";

    private XossAgpsClient() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String getUbloxToken(Context ctx) {
        return SecretStore.read(prefs(ctx), K_UBLOX_TOKEN).trim();
    }

    public static void setUbloxToken(Context ctx, String token) {
        SecretStore.put(prefs(ctx).edit(), K_UBLOX_TOKEN, token == null ? "" : token.trim()).apply();
    }

    public static String getXossToken(Context ctx) {
        return SecretStore.read(prefs(ctx), K_XOSS_TOKEN).trim();
    }

    public static void setXossToken(Context ctx, String token) {
        SecretStore.put(prefs(ctx).edit(), K_XOSS_TOKEN, token == null ? "" : token.trim()).apply();
    }

    public static String getProvider(Context ctx) {
        return prefs(ctx).getString(K_PROVIDER, "ubox");
    }

    public static void setProvider(Context ctx, String provider) {
        prefs(ctx).edit().putString(K_PROVIDER, "starcourse".equals(provider) ? "starcourse" : "ubox").apply();
    }

    public static void saveDeviceExpireSec(Context ctx, long expireSec) {
        if (expireSec > 0L) {
            prefs(ctx).edit().putLong(K_DEVICE_EXPIRE_SEC, expireSec).apply();
        }
    }

    public static long getDeviceExpireSec(Context ctx) {
        return prefs(ctx).getLong(K_DEVICE_EXPIRE_SEC, 0L);
    }

    public static void markPushedNow(Context ctx) {
        prefs(ctx).edit().putLong(K_LAST_PUSH_MS, System.currentTimeMillis()).apply();
    }

    public static long getLastPushMs(Context ctx) {
        return prefs(ctx).getLong(K_LAST_PUSH_MS, 0L);
    }

    public static File getCachedGnssFile(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "agps_cache");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, XossProtocol.FILE_OFFLINE_GNSS);
    }

    public static boolean hasFreshCache(Context ctx) {
        File f = getCachedGnssFile(ctx);
        if (!f.isFile() || f.length() < 128) return false;
        long ageMs = System.currentTimeMillis() - prefs(ctx).getLong(K_CACHE_TIME_MS, 0L);
        return ageMs >= 0L && ageMs < 5L * 86_400_000L;
    }

    public static byte[] loadCachedGnss(Context ctx) {
        File f = getCachedGnssFile(ctx);
        if (!f.isFile() || f.length() < 64) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            return readAll(fis);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void saveCachedGnss(Context ctx, byte[] data) throws Exception {
        if (data == null || data.length < 64) {
            throw new IllegalArgumentException("AGPS file too small (" + (data == null ? 0 : data.length) + " B)");
        }
        File f = getCachedGnssFile(ctx);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
        prefs(ctx).edit().putLong(K_CACHE_TIME_MS, System.currentTimeMillis()).apply();
    }

    /**
     * Downloads fresh offline ephemeris bytes using either the configured u-blox Thingstream
     * AssistNow Offline token or an optional XOSS API token. Returns the downloaded bytes
     * and caches them locally.
     */
    public static byte[] downloadFreshAgps(Context ctx) throws Exception {
        String ubloxTok = getUbloxToken(ctx);
        if (!ubloxTok.isEmpty()) {
            String url = "https://offline-live1.services.u-blox.com/GetOfflineData.ashx?token="
                    + java.net.URLEncoder.encode(ubloxTok, "UTF-8")
                    + "&gnss=gps,glo,gal,bds&period=2&resolution=1";
            byte[] data = httpGetBytes(url, null);
            if (data.length < 256) {
                throw new IllegalStateException("u-blox AssistNow returned invalid payload (" + data.length + " B). Check token.");
            }
            saveCachedGnss(ctx, data);
            return data;
        }

        String xossTok = getXossToken(ctx);
        if (!xossTok.isEmpty()) {
            String prov = getProvider(ctx);
            String metaUrl = "https://backend.xoss.co/api/v2/mga/record/latest/?name=" + prov;
            byte[] metaRaw = httpGetBytes(metaUrl, "TOKEN " + xossTok);
            String metaJson = new String(metaRaw, StandardCharsets.UTF_8);
            JSONObject root = new JSONObject(metaJson);
            JSONArray dataArr = root.optJSONArray("data");
            if (dataArr == null || dataArr.length() == 0) {
                throw new IllegalStateException("XOSS AGPS endpoint returned no ephemeris record.");
            }
            JSONObject first = dataArr.getJSONObject(0);
            String fileUrl = first.optString("file_url", "");
            long expire = first.optLong("expire", 0L);
            if (fileUrl.isEmpty()) {
                throw new IllegalStateException("XOSS AGPS record missing file_url.");
            }
            byte[] bin = httpGetBytes(fileUrl, null);
            saveCachedGnss(ctx, bin);
            if (expire > 0L) saveDeviceExpireSec(ctx, expire);
            return bin;
        }

        byte[] cached = loadCachedGnss(ctx);
        if (cached != null) {
            return cached;
        }
        throw new IllegalStateException(
                "No AGPS source configured yet — paste a free u-blox AssistNow token or import an offline.gnss / .ubx file.");
    }

    private static byte[] httpGetBytes(String urlStr, String authHeader) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(12_000);
        conn.setReadTimeout(20_000);
        conn.setRequestProperty("User-Agent", "XOSS-FIT-Merger/3.4");
        if (authHeader != null && !authHeader.isEmpty()) {
            conn.setRequestProperty("Authorization", authHeader);
        }
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            conn.disconnect();
            throw new IllegalStateException("HTTP " + code + " from AGPS server");
        }
        try (InputStream is = conn.getInputStream()) {
            byte[] out = readAll(is);
            Log.i(TAG, "Downloaded AGPS payload: " + out.length + " B");
            return out;
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) >= 0) {
            if (n > 0) baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }
}
