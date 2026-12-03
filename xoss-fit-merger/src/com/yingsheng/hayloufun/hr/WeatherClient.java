package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Fetches & locally caches free, zero-API-key Open-Meteo ride weather so reloading
 * an archived ride requires zero network requests or battery drain.
 */
public final class WeatherClient {

    private static final String TAG = "WeatherClient";
    private static final String PREFS = "ride_weather_cache_v1";

    private WeatherClient() {}

    public static WeatherProtocol.RideWeather fetchOrLoadCached(
            Context ctx, double lat, double lon, long rideMidUnixSec, double rideBearingDeg) {
        if (Double.isNaN(lat) || Double.isNaN(lon) || rideMidUnixSec <= 1_400_000_000L) {
            return null;
        }
        long hourBucket = (rideMidUnixSec + 1800L) / 3600L;
        String cacheKey = String.format(Locale.US, "w_%.2f_%.2f_%d",
                Math.round(lat * 20.0) / 20.0, Math.round(lon * 20.0) / 20.0, hourBucket);

        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String cachedJson = sp.getString(cacheKey, null);
        if (cachedJson != null && !cachedJson.isEmpty()) {
            WeatherProtocol.RideWeather parsed = WeatherProtocol.parseOpenMeteoResponse(
                    cachedJson, rideMidUnixSec, rideBearingDeg);
            if (parsed != null) return parsed;
        }

        try {
            long nowSec = System.currentTimeMillis() / 1000L;
            String urlStr = WeatherProtocol.buildOpenMeteoUrl(lat, lon, rideMidUnixSec, nowSec);
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8_000);
            conn.setReadTimeout(10_000);
            conn.setRequestProperty("User-Agent", "XOSS-FIT-Merger/3.4");
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                try (InputStream is = conn.getInputStream()) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = is.read(buf)) >= 0) {
                        if (n > 0) baos.write(buf, 0, n);
                    }
                }
                String body = baos.toString(StandardCharsets.UTF_8.name());
                WeatherProtocol.RideWeather parsed = WeatherProtocol.parseOpenMeteoResponse(
                        body, rideMidUnixSec, rideBearingDeg);
                if (parsed != null) {
                    // Keep cache compact (prune if > 60 entries)
                    if (sp.getAll().size() > 60) {
                        sp.edit().clear().putString(cacheKey, body).apply();
                    } else {
                        sp.edit().putString(cacheKey, body).apply();
                    }
                    return parsed;
                }
            }
            conn.disconnect();
        } catch (Throwable t) {
            Log.d(TAG, "Open-Meteo weather skipped: " + t.getMessage());
        }
        return null;
    }
}
