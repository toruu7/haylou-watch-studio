package com.yingsheng.hayloufun.hr;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelUuid;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Short-lived connectedDevice ForegroundService that pulls new .fit files from a paired
 * XOSS G+ Gen2 over BLE, triggers automatic HR merging with Watch 4S sessions, and
 * posts a 1-tap notification to open the built-in Free Strava Web Uploader.
 */
public final class XossBleSyncService extends Service {

    private static final String TAG = "XossBleSyncService";
    public static final String ACTION_SYNC_NOW = "com.yingsheng.hayloufun.hr.ACTION_SYNC_XOSS";
    public static final String ACTION_SYNC_STATE = "com.yingsheng.hayloufun.hr.XOSS_SYNC_STATE";
    public static final String EXTRA_DOWNLOAD_ALL = "download_all";
    public static final String EXTRA_STATUS = "status";
    public static final String EXTRA_MERGED_FILE = "merged_file";
    public static final String EXTRA_SYNCED_FIT_PATH = "synced_fit_path";
    public static final String EXTRA_PROGRESS_PCT = "progress_pct";

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final int PASSIVE_SCAN_REQ_CODE = 7721;
    private static final long SYNC_WATCHDOG_MS = 90_000L;
    private static final long MOTION_BACKOFF_EXTRA_MS = 15L * 60_000L; // +15 min extra cooldown when actively riding

    public static boolean isRunning() {
        return RUNNING.get();
    }

    public static boolean hasBlePermissions(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31) {
            return ctx.checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED
                    && ctx.checkSelfPermission("android.permission.BLUETOOTH_SCAN") == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    /**
     * Starts an immediate BLE sync in the connectedDevice foreground service.
     * Safe to call from UI, BroadcastReceiver, or passive BLE scan wakeups.
     */
    public static boolean requestSync(Context ctx, boolean downloadAll) {
        Context app = ctx.getApplicationContext();
        if (!XossSyncStore.isPaired(app)) {
            return false;
        }
        if (!hasBlePermissions(app)) {
            XossSyncStore.setLastStatus(app, "Grant Bluetooth (Nearby Devices) permission first.", false);
            return false;
        }
        if (RUNNING.get()) {
            return true;
        }
        Intent i = new Intent(app, XossBleSyncService.class);
        i.setAction(ACTION_SYNC_NOW);
        i.putExtra(EXTRA_DOWNLOAD_ALL, downloadAll);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
            return true;
        } catch (Throwable t) {
            // On Android 14+ if background FGS start is blocked before battery whitelist/activity,
            // fall back cleanly without crashing.
            Log.w(TAG, "Foreground service start blocked (" + t.getClass().getSimpleName() + "): " + t.getMessage());
            return false;
        }
    }

    /**
     * Registers (or unregisters) Android's hardware-offloaded passive BLE scan PendingIntent
     * so XOSS FIT Merger wakes automatically with near-zero battery drain whenever the paired
     * XOSS G+ Gen2 is powered on nearby.
     */
    public static void updatePassiveScanRegistration(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (!hasBlePermissions(app)) return;
        BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) return;
        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) return;

        PendingIntent pi = buildPassiveScanPendingIntent(app);
        try {
            scanner.stopScan(pi);
        } catch (Throwable ignored) {}

        if (!XossSyncStore.isPaired(app) || !XossSyncStore.isAutoBleEnabled(app)) {
            Log.i(TAG, "Passive XOSS BLE auto-scan disabled.");
            return;
        }

        try {
            List<ScanFilter> filters = new ArrayList<>();
            String mac = XossSyncStore.getPairedMac(app);
            if (!mac.isEmpty()) {
                filters.add(new ScanFilter.Builder().setDeviceAddress(mac.toUpperCase(java.util.Locale.US)).build());
            } else {
                filters.add(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(XossProtocol.SERVICE_XOSS)).build());
            }

            // Battery-optimized opportunistic scan: 0% extra active BLE radio duty cycle!
            // Piggybacks on OS/Haylou Fun scans and pairs with HrExportReceiver post-ride triggers.
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_OPPORTUNISTIC)
                    .setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH)
                    .setMatchMode(ScanSettings.MATCH_MODE_STICKY)
                    .setNumOfMatches(ScanSettings.MATCH_NUM_ONE_ADVERTISEMENT)
                    .build();
            int rc = scanner.startScan(filters, settings, pi);
            Log.i(TAG, "Registered ultra-low-power opportunistic XOSS BLE scan for " + mac + " (rc=" + rc + ")");
        } catch (Throwable t) {
            Log.w(TAG, "Could not register passive BLE scan: " + t.getMessage());
        }
    }

    private static PendingIntent buildPassiveScanPendingIntent(Context ctx) {
        Intent i = new Intent(ctx, XossBleScanReceiver.class);
        i.setAction(XossBleScanReceiver.ACTION_BLE_FOUND);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) {
            flags |= PendingIntent.FLAG_MUTABLE; // Required by BluetoothLeScanner.startScan PendingIntent!
        }
        return PendingIntent.getBroadcast(ctx, PASSIVE_SCAN_REQ_CODE, i, flags);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        XossSyncStore.ensureNotificationChannels(this);
        Notification notif = buildSyncNotification("Syncing with " + XossSyncStore.getPairedName(this) + "...");
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(XossSyncStore.NOTIF_ID_SYNC, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(XossSyncStore.NOTIF_ID_SYNC, notif);
            }
        } catch (Throwable t) {
            Log.w(TAG, "startForeground failed: " + t.getMessage());
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        if (!RUNNING.compareAndSet(false, true)) {
            return START_NOT_STICKY;
        }

        final boolean downloadAll = intent != null && intent.getBooleanExtra(EXTRA_DOWNLOAD_ALL, false);
        final android.os.Handler watchdog = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable watchdogKill = () -> {
            if (RUNNING.compareAndSet(true, false)) {
                Log.w(TAG, "BLE sync watchdog expired after 90s — stopping service to protect battery.");
                XossSyncStore.setLastStatus(XossBleSyncService.this, "Sync timed out — stopped to save battery.", false);
                stopForeground(true);
                stopSelf(startId);
            }
        };
        watchdog.postDelayed(watchdogKill, SYNC_WATCHDOG_MS);

        new Thread(() -> {
            XossSyncTileService.requestTileRefresh(this);
            XossHomeWidgetProvider.requestRefreshAll(this);
            try {
                runSyncWork(downloadAll);
            } finally {
                watchdog.removeCallbacks(watchdogKill);
                RUNNING.set(false);
                XossSyncTileService.requestTileRefresh(this);
                XossHomeWidgetProvider.requestRefreshAll(this);
                stopForeground(true);
                stopSelf(startId);
            }
        }, "xoss-ble-sync").start();

        return START_NOT_STICKY;
    }

    private void runSyncWork(boolean downloadAll) {
        String mac = XossSyncStore.getPairedMac(this);
        XossBleClient client = new XossBleClient(this, new XossBleClient.ProgressListener() {
            @Override
            public void onProgress(String msg) {
                XossSyncStore.setLastStatus(XossBleSyncService.this, msg, false);
                updateSyncNotification(msg, -1);
                broadcastState(msg, null, null, -1);
            }

            @Override
            public void onTransferProgress(String fileName, int percent, int bytesDone, int totalBytes) {
                String msg = String.format(java.util.Locale.US, "Downloading %s · %d%% (%d/%d KB)",
                        fileName, percent, Math.max(1, bytesDone / 1024), Math.max(1, totalBytes / 1024));
                updateSyncNotification(msg, percent);
                broadcastState(msg, null, null, percent);
            }
        });

        XossBleClient.SyncResult res = client.syncNewRides(mac, downloadAll);
        XossSyncStore.AutoMergeOutcome merge = XossSyncStore.tryAutoMergePending(this);

        String finalMsg = res.message;
        if (merge.mergedCount > 0) {
            finalMsg = res.message + " Merged " + merge.mergedCount + " ride(s) with Watch 4S HR!";
        } else if (res.downloadedCount > 0) {
            finalMsg = res.message + " Waiting for Watch 4S HR sync in Haylou Fun (or open app to review).";
        }
        XossSyncStore.setLastStatus(this, finalMsg, res.connected);
        long now = System.currentTimeMillis();
        // If XOSS is actively recording (STATE_MOTION), back off extra 15 min so we don't wake either radio mid-ride!
        XossSyncStore.setLastScanTriggerMs(this, res.deviceBusy ? (now + MOTION_BACKOFF_EXTRA_MS) : now);

        String mergedName = merge.latestMergedFile == null ? null : merge.latestMergedFile.getName();
        String latestFitPath = null;
        if (merge.latestMergedFile != null && merge.latestMergedFile.isFile()) {
            // tryAutoMergePending() deletes the raw xoss_pending/ file once merged, so always point UI at the merged file!
            latestFitPath = merge.latestMergedFile.getAbsolutePath();
        } else if (!res.downloadedFiles.isEmpty() && res.downloadedFiles.get(0).isFile()) {
            latestFitPath = res.downloadedFiles.get(0).getAbsolutePath();
        }
        broadcastState(finalMsg, mergedName, latestFitPath, -1);
    }

    private Notification buildSyncNotification(String text) {
        return buildSyncNotification(text, -1);
    }

    private Notification buildSyncNotification(String text, int progressPct) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, XossSyncStore.CHANNEL_SYNC)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("XOSS FIT Merger")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pi);
        if (progressPct >= 0 && progressPct <= 100) {
            b.setProgress(100, progressPct, false);
        }
        return b.build();
    }

    private void updateSyncNotification(String text, int progressPct) {
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(XossSyncStore.NOTIF_ID_SYNC, buildSyncNotification(text, progressPct));
            }
        } catch (Throwable ignored) {}
    }

    private void broadcastState(String status, String mergedFile, String syncedFitPath, int progressPct) {
        Intent i = new Intent(ACTION_SYNC_STATE);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_STATUS, status);
        i.putExtra(EXTRA_PROGRESS_PCT, progressPct);
        if (mergedFile != null) i.putExtra(EXTRA_MERGED_FILE, mergedFile);
        if (syncedFitPath != null) i.putExtra(EXTRA_SYNCED_FIT_PATH, syncedFitPath);
        sendBroadcast(i);
    }
}
