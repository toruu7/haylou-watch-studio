package com.yingsheng.hayloufun.hr;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Persists paired XOSS G+ Gen2 metadata, downloaded-file deduplication keys,
 * pending XOSS .fit files awaiting Watch 4S HR, and handles automatic merge +
 * staging for the Free Strava Web Uploader (or Strava API if configured).
 */
public final class XossSyncStore {

    private static final String TAG = "XossFitMerger";
    private static final String PREFS = "xoss_ble_sync_v1";
    private static final String KEY_MAC = "xoss_mac";
    private static final String KEY_NAME = "xoss_name";
    private static final String KEY_AUTO_BLE = "auto_ble_sync";
    private static final String KEY_SYNCED_KEYS = "synced_workout_keys";
    private static final String KEY_MERGED_KEYS = "merged_fit_names";
    private static final String KEY_LAST_SYNC_MS = "last_sync_ms";
    private static final String KEY_LAST_STATUS = "last_sync_status";
    private static final String KEY_LAST_SCAN_TRIGGER_MS = "last_scan_trigger_ms";
    private static final String KEY_BASELINE_DONE = "baseline_done_v2";
    private static final String KEY_SYNC_SINCE_MS = "sync_since_ms";
    private static final String KEY_BATTERY_PCT = "xoss_battery_pct";
    private static final String KEY_BATTERY_MS = "xoss_battery_ms";
    private static final String KEY_LOW_BAT_NOTIF_MS = "xoss_low_bat_notif_ms";
    private static final String KEY_MODEL_NUM = "xoss_model_num";
    private static final String KEY_SERIAL_NUM = "xoss_serial_num";
    private static final String KEY_HW_REV = "xoss_hw_rev";
    private static final String KEY_FW_REV = "xoss_fw_rev";
    private static final String KEY_STORAGE_REM_KB = "xoss_storage_rem_kb";
    private static final String KEY_STORAGE_TOTAL_KB = "xoss_storage_total_kb";

    public static final String CHANNEL_READY = "xoss_ride_ready";
    public static final String CHANNEL_SYNC = "xoss_ble_sync";
    public static final int NOTIF_ID_SYNC = 4101;
    public static final int NOTIF_ID_LOW_BAT = 4102;
    public static final int NOTIF_ID_READY_BASE = 4200;

    private static final double AUTO_MERGE_MIN_COVERAGE = 70.0;

    private XossSyncStore() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void savePairedDevice(Context ctx, String mac, String name) {
        String prevMac = getPairedMac(ctx);
        SharedPreferences.Editor ed = prefs(ctx).edit()
                .putString(KEY_MAC, mac == null ? "" : mac.trim())
                .putString(KEY_NAME, name == null || name.trim().isEmpty() ? "XOSS G+ Gen2" : name.trim());
        // On a newly paired device, baseline old historical rides (> 12h ago) while still pulling today's recent ride!
        if (prevMac.isEmpty() || !prevMac.equalsIgnoreCase(mac == null ? "" : mac.trim())) {
            ed.putBoolean(KEY_BASELINE_DONE, false);
            ed.putLong(KEY_SYNC_SINCE_MS, System.currentTimeMillis() - 12L * 3600_000L);
            ed.remove(KEY_MODEL_NUM).remove(KEY_SERIAL_NUM).remove(KEY_HW_REV).remove(KEY_FW_REV)
                    .remove(KEY_STORAGE_REM_KB).remove(KEY_STORAGE_TOTAL_KB).remove(KEY_BATTERY_PCT);
        }
        ed.apply();
    }

    public static void clearPairedDevice(Context ctx) {
        prefs(ctx).edit()
                .remove(KEY_MAC)
                .remove(KEY_NAME)
                .remove(KEY_MODEL_NUM)
                .remove(KEY_SERIAL_NUM)
                .remove(KEY_HW_REV)
                .remove(KEY_FW_REV)
                .remove(KEY_STORAGE_REM_KB)
                .remove(KEY_STORAGE_TOTAL_KB)
                .remove(KEY_BATTERY_PCT)
                .putBoolean(KEY_BASELINE_DONE, false)
                .apply();
    }

    public static boolean isBaselineDone(Context ctx) {
        return prefs(ctx).getBoolean(KEY_BASELINE_DONE, false);
    }

    public static void setBaselineDone(Context ctx, boolean done) {
        prefs(ctx).edit().putBoolean(KEY_BASELINE_DONE, done).apply();
    }

    public static long getSyncSinceMs(Context ctx) {
        return prefs(ctx).getLong(KEY_SYNC_SINCE_MS, 0L);
    }

    public static void resetBaselineToNow(Context ctx) {
        clearPendingFits(ctx);
        prefs(ctx).edit()
                .putBoolean(KEY_BASELINE_DONE, false)
                .putLong(KEY_SYNC_SINCE_MS, System.currentTimeMillis() - 5L * 60_000L)
                .apply();
    }

    public static void markSyncedKeys(Context ctx, List<XossProtocol.WorkoutEntry> entries) {
        Set<String> set = getSyncedKeys(ctx);
        for (XossProtocol.WorkoutEntry e : entries) {
            set.add(e.syncKey());
        }
        prefs(ctx).edit().putStringSet(KEY_SYNCED_KEYS, set).apply();
    }

    public static int clearPendingFits(Context ctx) {
        int removed = 0;
        File[] files = getPendingDir(ctx).listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.delete()) removed++;
            }
        }
        return removed;
    }

    public static void markUploadedReadyFile(Context ctx, String fileName) {
        if (fileName == null || fileName.isEmpty()) return;
        File f = new File(getReadyDir(ctx), sanitizeFileName(fileName));
        if (f.isFile()) {
            f.delete();
        }
    }

    public static String getPairedMac(Context ctx) {
        return prefs(ctx).getString(KEY_MAC, "");
    }

    public static String getPairedName(Context ctx) {
        return prefs(ctx).getString(KEY_NAME, "XOSS G+ Gen2");
    }

    public static boolean isPaired(Context ctx) {
        return !getPairedMac(ctx).isEmpty();
    }

    public static boolean isAutoBleEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_BLE, true);
    }

    public static void setAutoBleEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_BLE, enabled).apply();
    }

    public static long getLastSyncMs(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_SYNC_MS, 0L);
    }

    public static String getLastStatus(Context ctx) {
        return prefs(ctx).getString(KEY_LAST_STATUS, "Not synced yet");
    }

    public static void setLastStatus(Context ctx, String status, boolean updateTime) {
        SharedPreferences.Editor ed = prefs(ctx).edit().putString(KEY_LAST_STATUS, status);
        if (updateTime) {
            ed.putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis());
        }
        ed.apply();
    }

    public static long getLastScanTriggerMs(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_SCAN_TRIGGER_MS, 0L);
    }

    public static void setLastScanTriggerMs(Context ctx, long ms) {
        prefs(ctx).edit().putLong(KEY_LAST_SCAN_TRIGGER_MS, ms).apply();
    }

    public static void saveDeviceBattery(Context ctx, int pct) {
        if (pct < 0 || pct > 100) return;
        prefs(ctx).edit()
                .putInt(KEY_BATTERY_PCT, pct)
                .putLong(KEY_BATTERY_MS, System.currentTimeMillis())
                .apply();
    }

    public static int getDeviceBatteryPct(Context ctx) {
        return prefs(ctx).getInt(KEY_BATTERY_PCT, -1);
    }

    public static long getDeviceBatteryMs(Context ctx) {
        return prefs(ctx).getLong(KEY_BATTERY_MS, 0L);
    }

    public static void saveDeviceHardwareInfo(Context ctx, String model, String serial, String hwRev, String fwRev) {
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (model != null && !model.isEmpty()) ed.putString(KEY_MODEL_NUM, model);
        if (serial != null && !serial.isEmpty()) ed.putString(KEY_SERIAL_NUM, serial);
        if (hwRev != null && !hwRev.isEmpty()) ed.putString(KEY_HW_REV, hwRev);
        if (fwRev != null && !fwRev.isEmpty()) ed.putString(KEY_FW_REV, fwRev);
        ed.apply();
    }

    public static String getDeviceModel(Context ctx) { return prefs(ctx).getString(KEY_MODEL_NUM, ""); }
    public static String getDeviceSerial(Context ctx) { return prefs(ctx).getString(KEY_SERIAL_NUM, ""); }
    public static String getDeviceHwRev(Context ctx) { return prefs(ctx).getString(KEY_HW_REV, ""); }
    public static String getDeviceFwRev(Context ctx) { return prefs(ctx).getString(KEY_FW_REV, ""); }

    public static void saveDeviceStorage(Context ctx, XossProtocol.StorageInfo storage) {
        if (storage == null || storage.totalKb <= 0L) return;
        prefs(ctx).edit()
                .putLong(KEY_STORAGE_REM_KB, storage.remainingKb)
                .putLong(KEY_STORAGE_TOTAL_KB, storage.totalKb)
                .apply();
    }

    public static XossProtocol.StorageInfo getDeviceStorage(Context ctx) {
        long tot = prefs(ctx).getLong(KEY_STORAGE_TOTAL_KB, 0L);
        if (tot <= 0L) return null;
        long rem = prefs(ctx).getLong(KEY_STORAGE_REM_KB, 0L);
        return new XossProtocol.StorageInfo(rem, tot);
    }

    public static void postLowBatteryNotification(Context ctx, int pct) {
        long last = prefs(ctx).getLong(KEY_LOW_BAT_NOTIF_MS, 0L);
        if (System.currentTimeMillis() - last < 12L * 3600_000L) return;
        prefs(ctx).edit().putLong(KEY_LOW_BAT_NOTIF_MS, System.currentTimeMillis()).apply();
        ensureNotificationChannels(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL_READY)
                : new Notification.Builder(ctx);
        b.setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(getPairedName(ctx) + " Battery Low (" + pct + "%)")
                .setContentText("Charge your bike computer before your next ride.")
                .setAutoCancel(true);
        try {
            nm.notify(NOTIF_ID_LOW_BAT, b.build());
        } catch (SecurityException ignored) {}
    }

    public static Set<String> getSyncedKeys(Context ctx) {
        return new HashSet<>(prefs(ctx).getStringSet(KEY_SYNCED_KEYS, new HashSet<>()));
    }

    public static void markSyncedKey(Context ctx, String key) {
        Set<String> set = getSyncedKeys(ctx);
        set.add(key);
        prefs(ctx).edit().putStringSet(KEY_SYNCED_KEYS, set).apply();
    }

    public static Set<String> getMergedNames(Context ctx) {
        return new HashSet<>(prefs(ctx).getStringSet(KEY_MERGED_KEYS, new HashSet<>()));
    }

    public static void markMergedName(Context ctx, String rawName) {
        Set<String> set = getMergedNames(ctx);
        set.add(rawName);
        prefs(ctx).edit().putStringSet(KEY_MERGED_KEYS, set).apply();
    }

    public static File getPendingDir(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "xoss_pending");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File getReadyDir(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "ready_to_upload");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /**
     * Saves a freshly downloaded raw XOSS .fit file to the pending queue so it can be
     * merged as soon as a matching Watch 4S HR session is present.
     */
    public static File savePendingFit(Context ctx, String fileName, byte[] fitBytes) throws Exception {
        String safe = sanitizeFileName(fileName);
        File f = new File(getPendingDir(ctx), safe);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(fitBytes);
        }
        return f;
    }

    /**
     * Stages a merged .fit file in filesDir/ready_to_upload/ for zero-picker WebView upload,
     * and also saves a permanent copy to Downloads/XOSS_Merged/.
     */
    public static File stageMergedFit(Context ctx, String outName, byte[] mergedBytes) throws Exception {
        String safe = sanitizeFileName(outName);
        File ready = new File(getReadyDir(ctx), safe);
        try (FileOutputStream fos = new FileOutputStream(ready)) {
            fos.write(mergedBytes);
        }
        // Keep ready_to_upload compact (last 15 files)
        pruneOldFiles(getReadyDir(ctx), 15);
        // Also persist a user-accessible copy in Downloads/XOSS_Merged/
        saveToDownloads(ctx, safe, mergedBytes);
        return ready;
    }

    public static void saveToDownloads(Context ctx, String fileName, byte[] bytes) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = ctx.getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/XOSS_Merged");
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream os = cr.openOutputStream(uri)) {
                        if (os != null) os.write(bytes);
                    }
                }
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), "XOSS_Merged");
                if (!dir.exists()) dir.mkdirs();
                try (FileOutputStream fos = new FileOutputStream(new File(dir, fileName))) {
                    fos.write(bytes);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Downloads save warning for " + fileName + ": " + e.getMessage());
        }
    }

    public static List<File> listPendingFits(Context ctx) {
        List<File> out = new ArrayList<>();
        File[] files = getPendingDir(ctx).listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase(Locale.US).endsWith(".fit")) {
                    out.add(f);
                }
            }
        }
        return out;
    }

    public static File getLatestReadyFit(Context ctx) {
        File[] files = getReadyDir(ctx).listFiles();
        if (files == null || files.length == 0) return null;
        File best = null;
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(Locale.US).endsWith(".fit")) {
                if (best == null || f.lastModified() > best.lastModified()) {
                    best = f;
                }
            }
        }
        return best;
    }

    public static final class AutoMergeOutcome {
        public final int mergedCount;
        public final File latestMergedFile;
        public final String summary;

        public AutoMergeOutcome(int mergedCount, File latestMergedFile, String summary) {
            this.mergedCount = mergedCount;
            this.latestMergedFile = latestMergedFile;
            this.summary = summary;
        }
    }

    /**
     * Scans any pending XOSS .fit files downloaded over BLE against Watch 4S HR sessions
     * (or passes them straight through if they already contain >= 70% native HR recorded
     * by an ANT+ HR sensor). Saves to Downloads/XOSS_Merged/, auto-uploads in the
     * background to Intervals.icu (if configured), stages for Free Strava Web Upload, and
     * notifies the user (or auto-uploads via Strava API if a paid API token is configured).
     */
    public static synchronized AutoMergeOutcome tryAutoMergePending(Context ctx) {
        List<File> pending = listPendingFits(ctx);
        if (pending.isEmpty()) {
            return new AutoMergeOutcome(0, null, "");
        }
        List<HrAligner.HrSession> sessions = HrSessionStore.loadAll(ctx);

        Set<String> alreadyMerged = getMergedNames(ctx);
        int merged = 0;
        File latestReady = null;
        String latestSummary = "";

        for (File rawFile : pending) {
            if (alreadyMerged.contains(rawFile.getName())) {
                // Already merged previously; clean pending copy
                rawFile.delete();
                continue;
            }
            try {
                byte[] fitBytes = readBytes(rawFile);
                FitHrInjector.FitSummary summary = FitHrInjector.inspect(fitBytes);
                if (summary.recordCount == 0 || summary.firstTimestampUnixSec <= 0L) {
                    continue;
                }

                String base = rawFile.getName();
                if (base.toLowerCase(Locale.US).endsWith(".fit")) {
                    base = base.substring(0, base.length() - 4);
                }

                byte[] finalFitBytes;
                String outName;
                int finalAvgBpm = summary.nativeAvgBpm;
                FitHrInjector.RideAnalytics finalAnalytics = summary.nativeAnalytics;
                double nativeHrPct = (summary.existingHrCount * 100.0) / summary.recordCount;
                if (nativeHrPct >= AUTO_MERGE_MIN_COVERAGE && summary.existingHrCount > 0) {
                    // Ride already carries native HR (e.g. from an ANT+ chest strap or armband)
                    finalFitBytes = fitBytes;
                    outName = base + "_hr.fit";
                    latestSummary = String.format(Locale.US,
                            "%.2f km · Native HR %.0f%%",
                            summary.sessionDistanceM / 1000.0, nativeHrPct);
                } else {
                    if (sessions.isEmpty()) continue;
                    HrAligner.HrSession session = HrAligner.pickBestSession(
                            sessions, summary.firstTimestampUnixSec, summary.lastTimestampUnixSec);
                    if (session == null) continue;

                    FitHrInjector.MergeResult mr = FitHrInjector.injectHeartRate(
                            fitBytes, session, 0L, IntervalsClient.getMaxHr(ctx), IntervalsClient.getRestingHr(ctx));
                    if (mr.mergedFit == null || mr.coveragePct() < AUTO_MERGE_MIN_COVERAGE || mr.matchedRecords == 0) {
                        continue;
                    }
                    finalFitBytes = mr.mergedFit;
                    finalAvgBpm = mr.avgBpm;
                    finalAnalytics = mr.analytics;
                    outName = base + "_with_hr.fit";
                    latestSummary = String.format(Locale.US,
                            "%.2f km · Avg %d bpm · Max %d bpm · %.0f%% HR",
                            summary.sessionDistanceM / 1000.0, mr.avgBpm, mr.maxBpm, mr.coveragePct());
                }

                // Apply optional Home Privacy Crop right before staging & cloud uploads
                FitHrInjector.PrivacyCropResult crop = PrivacyCropStore.applyIfEnabled(ctx, finalFitBytes);
                if (crop.wasModified() && crop.croppedFit != null) {
                    finalFitBytes = crop.croppedFit;
                }

                File readyFile = stageMergedFit(ctx, outName, finalFitBytes);
                java.util.Calendar cal = java.util.Calendar.getInstance();
                if (summary.firstTimestampUnixSec > 0L) cal.setTimeInMillis(summary.firstTimestampUnixSec * 1000L);
                String autoTitle = FitHrInjector.suggestRideTitle(summary, finalAnalytics, cal.get(java.util.Calendar.HOUR_OF_DAY));

                markMergedName(ctx, rawFile.getName());
                rawFile.delete();
                merged++;
                latestReady = readyFile;

                boolean icuUploaded = false;
                boolean stravaUploaded = false;

                // Zero-tap free cloud analytics & permanent backup via Intervals.icu (if configured)
                if (IntervalsClient.isConfigured(ctx) && IntervalsClient.isAutoUploadEnabled(ctx)) {
                    try {
                        IntervalsClient.UploadResult icu = IntervalsClient.uploadFit(ctx, finalFitBytes, outName, autoTitle);
                        if (icu.ok) {
                            icuUploaded = true;
                            latestSummary = latestSummary + " · Intervals.icu ✓";
                            Log.i(TAG, "Auto-uploaded to Intervals.icu: " + outName + " (" + icu.message + ")");
                        }
                    } catch (Exception icuErr) {
                        Log.w(TAG, "Intervals.icu auto-upload failed: " + icuErr.getMessage());
                    }
                }

                // If user has optional paid Strava OAuth API connected, upload automatically in background;
                // otherwise post a 1-tap notification to open the built-in Free Strava Web Uploader!
                if (StravaClient.isConnected(ctx)) {
                    try {
                        StravaClient.UploadOutcome up = StravaClient.uploadFit(ctx, finalFitBytes, outName, autoTitle);
                        if (up.error == null || up.error.isEmpty()) {
                            stravaUploaded = true;
                            String url = up.activityId > 0L
                                    ? "https://www.strava.com/activities/" + up.activityId
                                    : "https://www.strava.com/dashboard";
                            postReadyNotification(ctx, readyFile,
                                    "Uploaded to Strava",
                                    outName + " · " + latestSummary,
                                    url);
                        } else {
                            postReadyNotification(ctx, readyFile,
                                    "Ride ready for Strava (Tap to upload)",
                                    latestSummary + " · Tap Choose Files -> Save",
                                    null);
                        }
                    } catch (Exception apiErr) {
                        Log.w(TAG, "Optional Strava API upload failed, falling back to Free Web Uploader: " + apiErr.getMessage());
                        postReadyNotification(ctx, readyFile,
                                "Ride ready for Strava (Tap to upload)",
                                latestSummary + " · Tap Choose Files -> Save",
                                null);
                    }
                } else {
                    postReadyNotification(ctx, readyFile,
                            "Ride ready for Strava (Tap to auto-upload)",
                            latestSummary + " · Auto-attaches & publishes",
                            null);
                }

                // Index in Recent Rides local archive for 1-tap reload & weekly/monthly totals
                RideArchiveStore.recordRide(ctx, outName, autoTitle, finalFitBytes,
                        summary, finalAvgBpm, finalAnalytics, stravaUploaded, icuUploaded);
                Log.i(TAG, "Auto-processed BLE XOSS ride: " + outName + " (" + latestSummary + ")");
            } catch (Exception e) {
                Log.w(TAG, "Auto-merge failed for " + rawFile.getName() + ": " + e.getMessage());
            }
        }
        return new AutoMergeOutcome(merged, latestReady, latestSummary);
    }

    public static void ensureNotificationChannels(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel syncCh = new NotificationChannel(
                CHANNEL_SYNC, "XOSS BLE Sync", NotificationManager.IMPORTANCE_LOW);
        syncCh.setDescription("Brief status while pulling new .fit rides from XOSS G+ Gen2");
        nm.createNotificationChannel(syncCh);

        NotificationChannel readyCh = new NotificationChannel(
                CHANNEL_READY, "Merged Rides Ready for Strava", NotificationManager.IMPORTANCE_HIGH);
        readyCh.setDescription("Alerts when a XOSS ride + Watch 4S HR is merged and ready to upload");
        nm.createNotificationChannel(readyCh);
    }

    public static void postReadyNotification(
            Context ctx, File readyFile, String title, String text, String stravaActivityUrl) {
        ensureNotificationChannels(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        Intent tapIntent;
        if (stravaActivityUrl != null && !stravaActivityUrl.isEmpty()) {
            tapIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(stravaActivityUrl));
        } else {
            tapIntent = new Intent(ctx, StravaWebUploadActivity.class);
            tapIntent.putExtra(StravaWebUploadActivity.EXTRA_FIT_FILE_NAME, readyFile.getName());
            tapIntent.putExtra(StravaWebUploadActivity.EXTRA_FIT_SUMMARY, text);
        }
        tapIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        int notifId = NOTIF_ID_READY_BASE + (Math.abs(readyFile.getName().hashCode()) % 500);
        PendingIntent pi = PendingIntent.getActivity(ctx, notifId, tapIntent, flags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL_READY)
                : new Notification.Builder(ctx);
        b.setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(pi);
        try {
            nm.notify(notifId, b.build());
        } catch (SecurityException se) {
            Log.w(TAG, "POST_NOTIFICATIONS not granted yet: " + se.getMessage());
        }
    }

    public static byte[] readBytes(File f) throws Exception {
        byte[] buf = new byte[(int) f.length()];
        try (FileInputStream fis = new FileInputStream(f)) {
            int off = 0;
            while (off < buf.length) {
                int r = fis.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
        }
        return buf;
    }

    public static String sanitizeFileName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "xoss_ride_" + System.currentTimeMillis() + ".fit";
        }
        String base = name.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.replaceAll("[^A-Za-z0-9._-]", "_");
        if (base.isEmpty() || base.startsWith(".")) {
            base = "xoss_ride_" + System.currentTimeMillis() + ".fit";
        }
        return base;
    }

    private static void pruneOldFiles(File dir, int maxKeep) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= maxKeep) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = maxKeep; i < files.length; i++) {
            files[i].delete();
        }
    }
}
