package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Persists optional Home Privacy Crop settings:
 *   - Trim contiguous start/end GPS records within a radius (200–500m) of a saved Home point
 *   - And/or trim start/end time buffers (0s / 30s / 60s)
 * Applied cleanly right before export/upload while leaving original XOSS .fit files untouched.
 */
public final class PrivacyCropStore {

    private static final String PREFS = "privacy_crop_v1";
    private static final String K_ENABLED = "enabled";
    private static final String K_HOME_LAT = "home_lat";
    private static final String K_HOME_LON = "home_lon";
    private static final String K_HAS_HOME = "has_home";
    private static final String K_RADIUS_M = "radius_m";
    private static final String K_TRIM_SEC = "trim_sec";

    private PrivacyCropStore() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx) {
        return prefs(ctx).getBoolean(K_ENABLED, false);
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(K_ENABLED, enabled).apply();
    }

    public static boolean hasHomeLocation(Context ctx) {
        return prefs(ctx).getBoolean(K_HAS_HOME, false);
    }

    public static double getHomeLat(Context ctx) {
        if (!hasHomeLocation(ctx)) return Double.NaN;
        return Double.longBitsToDouble(prefs(ctx).getLong(K_HOME_LAT, Double.doubleToLongBits(Double.NaN)));
    }

    public static double getHomeLon(Context ctx) {
        if (!hasHomeLocation(ctx)) return Double.NaN;
        return Double.longBitsToDouble(prefs(ctx).getLong(K_HOME_LON, Double.doubleToLongBits(Double.NaN)));
    }

    public static void saveHomeLocation(Context ctx, double lat, double lon) {
        if (Double.isNaN(lat) || Double.isNaN(lon)) return;
        prefs(ctx).edit()
                .putBoolean(K_HAS_HOME, true)
                .putLong(K_HOME_LAT, Double.doubleToLongBits(lat))
                .putLong(K_HOME_LON, Double.doubleToLongBits(lon))
                .apply();
    }

    public static void clearHomeLocation(Context ctx) {
        prefs(ctx).edit().putBoolean(K_HAS_HOME, false).remove(K_HOME_LAT).remove(K_HOME_LON).apply();
    }

    public static int getRadiusMeters(Context ctx) {
        return prefs(ctx).getInt(K_RADIUS_M, 300);
    }

    public static void setRadiusMeters(Context ctx, int meters) {
        int clamped = Math.max(0, Math.min(1000, meters));
        prefs(ctx).edit().putInt(K_RADIUS_M, clamped).apply();
    }

    public static int getTrimSeconds(Context ctx) {
        return prefs(ctx).getInt(K_TRIM_SEC, 0);
    }

    public static void setTrimSeconds(Context ctx, int sec) {
        int clamped = Math.max(0, Math.min(180, sec));
        prefs(ctx).edit().putInt(K_TRIM_SEC, clamped).apply();
    }

    public static String describe(Context ctx) {
        if (!isEnabled(ctx)) return "Off · Full GPS track exported";
        StringBuilder sb = new StringBuilder("Active");
        if (hasHomeLocation(ctx) && getRadiusMeters(ctx) > 0) {
            sb.append(" · ").append(getRadiusMeters(ctx)).append("m home radius");
        }
        int sec = getTrimSeconds(ctx);
        if (sec > 0) {
            sb.append(" · ").append(sec).append("s start/end trim");
        }
        if (!hasHomeLocation(ctx) && sec == 0) {
            sb.append(" · Set home point or trim seconds");
        }
        return sb.toString();
    }

    public static FitHrInjector.PrivacyCropResult applyIfEnabled(Context ctx, byte[] fitBytes) {
        if (fitBytes == null || !isEnabled(ctx)) {
            return new FitHrInjector.PrivacyCropResult(fitBytes, 0, 0, 0);
        }
        double lat = getHomeLat(ctx);
        double lon = getHomeLon(ctx);
        int rad = hasHomeLocation(ctx) ? getRadiusMeters(ctx) : 0;
        int trim = getTrimSeconds(ctx);
        if (rad <= 0 && trim <= 0) {
            return new FitHrInjector.PrivacyCropResult(fitBytes, 0, 0, 0);
        }
        return FitHrInjector.applyPrivacyCrop(fitBytes, lat, lon, rad, trim, trim);
    }

    public static String formatHomeCoords(Context ctx) {
        if (!hasHomeLocation(ctx)) return "Not set";
        return String.format(Locale.US, "%.4f, %.4f", getHomeLat(ctx), getHomeLon(ctx));
    }
}
