package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;

/**
 * Lightweight local archive index for merged & synced .fit rides:
 *   - Keeps up to 40 recent merged .fit files in filesDir/ride_archive/ for instant 1-tap reload
 *   - Stores compact JSON metadata so Recent Rides & Weekly/Monthly totals render in <2ms
 *   - Tracks per-ride Strava & Intervals.icu upload badges.
 */
public final class RideArchiveStore {

    private static final String PREFS = "ride_archive_index_v1";
    private static final String K_ITEMS = "items_json";
    private static final int MAX_ENTRIES = 40;

    public static final class RideRecord {
        public final String fileName;
        public final String title;
        public final long rideStartMs;
        public final double distanceKm;
        public final double movingSec;
        public final int ascentM;
        public final int avgBpm;
        public final double trimp;
        public boolean stravaUploaded;
        public boolean intervalsUploaded;

        public RideRecord(String fileName, String title, long rideStartMs, double distanceKm,
                          double movingSec, int ascentM, int avgBpm, double trimp,
                          boolean stravaUploaded, boolean intervalsUploaded) {
            this.fileName = fileName;
            this.title = title == null ? "" : title;
            this.rideStartMs = rideStartMs;
            this.distanceKm = distanceKm;
            this.movingSec = movingSec;
            this.ascentM = ascentM;
            this.avgBpm = avgBpm;
            this.trimp = trimp;
            this.stravaUploaded = stravaUploaded;
            this.intervalsUploaded = intervalsUploaded;
        }
    }

    public static final class PeriodSummary {
        public final int rideCount;
        public final double totalKm;
        public final double totalMovingSec;
        public final int totalAscentM;
        public final double totalTrimp;
        public final float[] dailyKm7; // index 0 = 6 days ago .. index 6 = today

        public PeriodSummary(int rideCount, double totalKm, double totalMovingSec,
                             int totalAscentM, double totalTrimp, float[] dailyKm7) {
            this.rideCount = rideCount;
            this.totalKm = totalKm;
            this.totalMovingSec = totalMovingSec;
            this.totalAscentM = totalAscentM;
            this.totalTrimp = totalTrimp;
            this.dailyKm7 = dailyKm7;
        }
    }

    private RideArchiveStore() {}

    public static File getArchiveDir(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "ride_archive");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File getArchivedFile(Context ctx, String fileName) {
        if (fileName == null || fileName.isEmpty()) return null;
        File f = new File(getArchiveDir(ctx), XossSyncStore.sanitizeFileName(fileName));
        if (f.isFile()) return f;
        File ready = new File(XossSyncStore.getReadyDir(ctx), XossSyncStore.sanitizeFileName(fileName));
        return ready.isFile() ? ready : null;
    }

    public static synchronized void recordRide(
            Context ctx, String fileName, String title, byte[] fitBytes,
            FitHrInjector.FitSummary summary, int avgBpm, FitHrInjector.RideAnalytics analytics,
            boolean stravaUploaded, boolean intervalsUploaded) {
        if (fileName == null || fileName.isEmpty()) return;
        String safe = XossSyncStore.sanitizeFileName(fileName);
        if (fitBytes != null && fitBytes.length > 16) {
            try {
                File out = new File(getArchiveDir(ctx), safe);
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(fitBytes);
                }
            } catch (Throwable ignored) {}
        }

        long startMs = (summary != null && summary.firstTimestampUnixSec > 0L)
                ? summary.firstTimestampUnixSec * 1000L : System.currentTimeMillis();
        double distKm = summary != null ? (summary.sessionDistanceM / 1000.0) : 0.0;
        double movSec = summary != null ? summary.effectiveMovingSec() : 0.0;
        int ascent = summary != null ? summary.effectiveAscentM() : 0;
        double trimp = analytics != null ? analytics.trimp : 0.0;

        List<RideRecord> list = loadAll(ctx);
        boolean existingStrava = stravaUploaded;
        boolean existingIcu = intervalsUploaded;
        String resolvedTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "";

        for (int i = list.size() - 1; i >= 0; i--) {
            RideRecord r = list.get(i);
            if (safe.equals(r.fileName)) {
                existingStrava = existingStrava || r.stravaUploaded;
                existingIcu = existingIcu || r.intervalsUploaded;
                if (resolvedTitle.isEmpty()) resolvedTitle = r.title;
                list.remove(i);
            }
        }
        list.add(new RideRecord(safe, resolvedTitle, startMs, distKm, movSec, ascent, avgBpm, trimp,
                existingStrava, existingIcu));
        Collections.sort(list, (a, b) -> Long.compare(b.rideStartMs, a.rideStartMs));
        while (list.size() > MAX_ENTRIES) {
            RideRecord dropped = list.remove(list.size() - 1);
            File old = new File(getArchiveDir(ctx), dropped.fileName);
            if (old.isFile()) old.delete();
        }
        saveAll(ctx, list);
    }

    public static synchronized void markUploaded(Context ctx, String fileName, boolean strava, boolean intervals) {
        if (fileName == null || fileName.isEmpty()) return;
        String safe = XossSyncStore.sanitizeFileName(fileName);
        List<RideRecord> list = loadAll(ctx);
        boolean changed = false;
        for (RideRecord r : list) {
            if (safe.equals(r.fileName)) {
                if (strava && !r.stravaUploaded) { r.stravaUploaded = true; changed = true; }
                if (intervals && !r.intervalsUploaded) { r.intervalsUploaded = true; changed = true; }
            }
        }
        if (changed) saveAll(ctx, list);
    }

    public static synchronized List<RideRecord> loadAll(Context ctx) {
        List<RideRecord> out = new ArrayList<>();
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = p.getString(K_ITEMS, "");
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String fn = o.optString("fn", "");
                if (fn.isEmpty()) continue;
                out.add(new RideRecord(
                        fn,
                        o.optString("t", ""),
                        o.optLong("ts", 0L),
                        o.optDouble("km", 0.0),
                        o.optDouble("mov", 0.0),
                        o.optInt("asc", 0),
                        o.optInt("hr", 0),
                        o.optDouble("trimp", 0.0),
                        o.optBoolean("str", false),
                        o.optBoolean("icu", false)));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static PeriodSummary summarizeDays(Context ctx, int days) {
        List<RideRecord> list = loadAll(ctx);
        long now = System.currentTimeMillis();
        long cutoff = now - (long) days * 86_400_000L;

        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long todayStartMs = cal.getTimeInMillis();

        int count = 0;
        double km = 0.0;
        double mov = 0.0;
        int asc = 0;
        double trimp = 0.0;
        float[] daily7 = new float[7];

        for (RideRecord r : list) {
            if (r.rideStartMs >= cutoff) {
                count++;
                km += r.distanceKm;
                mov += r.movingSec;
                asc += r.ascentM;
                trimp += r.trimp;
            }
            long dayDiff = (todayStartMs - r.rideStartMs);
            int daysAgo;
            if (r.rideStartMs >= todayStartMs) {
                daysAgo = 0;
            } else {
                daysAgo = (int) (dayDiff / 86_400_000L) + 1;
            }
            if (daysAgo >= 0 && daysAgo < 7) {
                daily7[6 - daysAgo] += (float) r.distanceKm;
            }
        }
        return new PeriodSummary(count, km, mov, asc, trimp, daily7);
    }

    private static void saveAll(Context ctx, List<RideRecord> list) {
        try {
            JSONArray arr = new JSONArray();
            for (RideRecord r : list) {
                JSONObject o = new JSONObject();
                o.put("fn", r.fileName);
                o.put("t", r.title);
                o.put("ts", r.rideStartMs);
                o.put("km", r.distanceKm);
                o.put("mov", r.movingSec);
                o.put("asc", r.ascentM);
                o.put("hr", r.avgBpm);
                o.put("trimp", r.trimp);
                o.put("str", r.stravaUploaded);
                o.put("icu", r.intervalsUploaded);
                arr.put(o);
            }
            ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(K_ITEMS, arr.toString()).apply();
        } catch (Throwable ignored) {}
    }
}
