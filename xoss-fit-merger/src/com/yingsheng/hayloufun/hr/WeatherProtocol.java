package com.yingsheng.hayloufun.hr;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Pure-Java protocol & math layer for free, zero-API-key Open-Meteo ride weather
 * and true headwind/tailwind/crosswind vector computation.
 * Zero android.* dependencies so every URL, parser, and wind-angle case is JVM-tested.
 */
public final class WeatherProtocol {

    private WeatherProtocol() {}

    public static final class RideWeather {
        public final double tempC;
        public final int humidityPct;
        public final double windSpeedKmh;
        public final double windFromDeg;
        public final int weatherCode;
        public final String conditionLabel;
        public final String windRelationLabel; // e.g. "12 km/h Headwind", "9 km/h Tailwind", "14 km/h Crosswind"
        public final double headwindComponentKmh; // positive = headwind, negative = tailwind

        public RideWeather(double tempC, int humidityPct, double windSpeedKmh, double windFromDeg,
                           int weatherCode, String conditionLabel,
                           String windRelationLabel, double headwindComponentKmh) {
            this.tempC = tempC;
            this.humidityPct = humidityPct;
            this.windSpeedKmh = windSpeedKmh;
            this.windFromDeg = windFromDeg;
            this.weatherCode = weatherCode;
            this.conditionLabel = conditionLabel;
            this.windRelationLabel = windRelationLabel;
            this.headwindComponentKmh = headwindComponentKmh;
        }

        public String compactBadge() {
            return String.format(Locale.US, "%.0f°C · %s · %s", tempC, conditionLabel, windRelationLabel);
        }
    }

    /**
     * Builds the appropriate free zero-key Open-Meteo URL:
     *   - Rides > 48h old -> Open-Meteo Historical Archive API
     *   - Recent / today rides -> Open-Meteo Forecast API with past_days=3
     */
    public static String buildOpenMeteoUrl(double lat, double lon, long rideMidUnixSec, long nowUnixSec) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        String dateStr = fmt.format(new Date(rideMidUnixSec * 1000L));
        boolean useArchive = (nowUnixSec - rideMidUnixSec) > (48L * 3600L);
        if (useArchive) {
            return String.format(Locale.US,
                    "https://archive-api.open-meteo.com/v1/archive?latitude=%.4f&longitude=%.4f"
                            + "&start_date=%s&end_date=%s"
                            + "&hourly=temperature_2m,relative_humidity_2m,wind_speed_10m,wind_direction_10m,weather_code"
                            + "&timezone=UTC",
                    lat, lon, dateStr, dateStr);
        }
        return String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&past_days=3&forecast_days=1"
                        + "&hourly=temperature_2m,relative_humidity_2m,wind_speed_10m,wind_direction_10m,weather_code"
                        + "&timezone=UTC",
                lat, lon);
    }

    /**
     * Computes initial compass bearing (0..360 deg, 0=North, 90=East) from (lat1,lon1) to (lat2,lon2).
     */
    public static double computeBearingDeg(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dl = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        double deg = Math.toDegrees(Math.atan2(y, x));
        return (deg + 360.0) % 360.0;
    }

    /**
     * Parses Open-Meteo hourly JSON and extracts weather at the UTC hour closest to rideMidUnixSec,
     * projecting wind onto rideBearingDeg (pass Double.NaN if route has no directional bearing).
     */
    public static RideWeather parseOpenMeteoResponse(String json, long rideMidUnixSec, double rideBearingDeg) {
        if (json == null || json.isEmpty()) return null;
        int hourlyIdx = json.indexOf("\"hourly\"");
        if (hourlyIdx < 0) return null;
        String sub = json.substring(hourlyIdx);

        String[] times = extractStringArray(sub, "time");
        double[] temps = extractDoubleArray(sub, "temperature_2m");
        double[] hums = extractDoubleArray(sub, "relative_humidity_2m");
        double[] winds = extractDoubleArray(sub, "wind_speed_10m");
        double[] dirs = extractDoubleArray(sub, "wind_direction_10m");
        double[] codes = extractDoubleArray(sub, "weather_code");

        if (times.length == 0 || temps.length == 0) return null;

        SimpleDateFormat isoHour = new SimpleDateFormat("yyyy-MM-dd'T'HH:00", Locale.US);
        isoHour.setTimeZone(TimeZone.getTimeZone("UTC"));
        long roundedSec = ((rideMidUnixSec + 1800L) / 3600L) * 3600L;
        String targetPrefix = isoHour.format(new Date(roundedSec * 1000L));

        int matchIdx = -1;
        for (int i = 0; i < times.length; i++) {
            if (times[i].startsWith(targetPrefix)) {
                matchIdx = i;
                break;
            }
        }
        if (matchIdx < 0) {
            // Fallback to UTC hour-of-day index if single-day archive
            int utcHour = (int) ((roundedSec / 3600L) % 24L);
            matchIdx = Math.min(times.length - 1, Math.max(0, utcHour));
        }

        double tempC = matchIdx < temps.length ? temps[matchIdx] : Double.NaN;
        if (Double.isNaN(tempC)) return null;
        int hum = (matchIdx < hums.length && !Double.isNaN(hums[matchIdx]))
                ? (int) Math.round(hums[matchIdx]) : 0;
        double windKmh = (matchIdx < winds.length && !Double.isNaN(winds[matchIdx]))
                ? winds[matchIdx] : 0.0;
        double windFrom = (matchIdx < dirs.length && !Double.isNaN(dirs[matchIdx]))
                ? dirs[matchIdx] : 0.0;
        int wmo = (matchIdx < codes.length && !Double.isNaN(codes[matchIdx]))
                ? (int) Math.round(codes[matchIdx]) : 0;

        String cond = describeWmoCode(wmo);
        double headComp = 0.0;
        String windRel;
        if (windKmh < 3.5) {
            windRel = "Calm Wind";
        } else if (Double.isNaN(rideBearingDeg)) {
            windRel = String.format(Locale.US, "%.0f km/h %s Wind", windKmh, compassDir(windFrom));
        } else {
            // Meteorological wind_direction_10m is where wind comes FROM.
            // If ride heads directly toward windFromDeg (diff = 0°), cos(0)=+1 -> pure Headwind.
            double diff = normalizeAngleDiff(rideBearingDeg - windFrom);
            headComp = windKmh * Math.cos(Math.toRadians(diff));
            double absDiff = Math.abs(diff);
            if (absDiff <= 50.0) {
                windRel = String.format(Locale.US, "%.0f km/h Headwind", windKmh);
            } else if (absDiff >= 130.0) {
                windRel = String.format(Locale.US, "%.0f km/h Tailwind", windKmh);
            } else {
                windRel = String.format(Locale.US, "%.0f km/h Crosswind", windKmh);
            }
        }
        return new RideWeather(tempC, hum, windKmh, windFrom, wmo, cond, windRel, headComp);
    }

    public static double normalizeAngleDiff(double deg) {
        double d = ((deg + 180.0) % 360.0);
        if (d < 0) d += 360.0;
        return d - 180.0;
    }

    public static String compassDir(double deg) {
        String[] dirs = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        int idx = (int) Math.round(((deg % 360.0) + 360.0) % 360.0 / 45.0) % 8;
        return dirs[idx];
    }

    public static String describeWmoCode(int code) {
        if (code == 0) return "Clear";
        if (code == 1 || code == 2) return "Partly Cloudy";
        if (code == 3) return "Overcast";
        if (code == 45 || code == 48) return "Fog";
        if (code >= 51 && code <= 57) return "Drizzle";
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return "Rain";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "Snow";
        if (code >= 95) return "Storm";
        return "Fair";
    }

    private static String[] extractStringArray(String json, String key) {
        String raw = extractArraySlice(json, key);
        if (raw == null || raw.isEmpty()) return new String[0];
        String[] parts = raw.split(",");
        String[] out = new String[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i].trim();
            if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
                s = s.substring(1, s.length() - 1);
            }
            out[i] = s;
        }
        return out;
    }

    private static double[] extractDoubleArray(String json, String key) {
        String raw = extractArraySlice(json, key);
        if (raw == null || raw.isEmpty()) return new double[0];
        String[] parts = raw.split(",");
        double[] out = new double[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i].trim();
            if (s.isEmpty() || "null".equals(s)) {
                out[i] = Double.NaN;
            } else {
                try {
                    out[i] = Double.parseDouble(s);
                } catch (NumberFormatException e) {
                    out[i] = Double.NaN;
                }
            }
        }
        return out;
    }

    private static String extractArraySlice(String json, String key) {
        String pat = "\"" + key + "\"";
        int idx = json.indexOf(pat);
        if (idx < 0) return null;
        int open = json.indexOf('[', idx + pat.length());
        if (open < 0) return null;
        int close = json.indexOf(']', open + 1);
        if (close < 0) return null;
        return json.substring(open + 1, close).trim();
    }
}
