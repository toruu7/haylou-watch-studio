package com.yingsheng.hayloufun.hr;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/**
 * Receives explicit HR export broadcasts emitted by patched Haylou Fun v4.0.8
 * (action "com.yingsheng.hayloufun.hr.sport") whenever a Watch 4S cycling workout syncs
 * or Haylou Fun Home refreshes.
 *
 * Also checks whether a freshly pulled XOSS G+ Gen2 .fit file is waiting in the pending
 * BLE queue (or triggers a quick BLE sync if XOSS G+ Gen2 is paired and powered on nearby).
 */
public final class HrExportReceiver extends BroadcastReceiver {

    public static final String ACTION_HR_EXPORT = "com.yingsheng.hayloufun.hr.sport";
    public static final String ACTION_SESSIONS_UPDATED = "com.yingsheng.hayloufun.hr.SESSIONS_UPDATED";
    private static final String HAYLOU_FUN_PACKAGE = "com.yingsheng.hayloufun";
    private static final String TAG = "XossFitMerger";
    private static final long BLE_TRIGGER_COOLDOWN_MS = 60_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_HR_EXPORT.equals(intent.getAction())) {
            return;
        }
        // Android 14+ can name the sender, but only if the sender agrees to it: refuse a known wrong one.
        if (Build.VERSION.SDK_INT >= 34) {
            String sender = getSentFromPackage();
            if (sender != null && !HAYLOU_FUN_PACKAGE.equals(sender)) {
                Log.w(TAG, "Ignoring HR broadcast from " + sender);
                return;
            }
        }
        long startTime = intent.getLongExtra("startTime", 0L);
        long endTime = intent.getLongExtra("endTime", 0L);
        int duration = intent.getIntExtra("duration", 0);
        int sportType = intent.getIntExtra("type", 18);
        int hrInterval = intent.getIntExtra("hearrateInterval", 0);
        String hrStr = intent.getStringExtra("heartrate");

        HrAligner.HrSession session;
        try {
            session = HrExportGuard.accept(
                    startTime, endTime, duration, sportType, hrInterval, hrStr, System.currentTimeMillis());
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "Ignoring HR broadcast: " + e.getMessage());
            return;
        }
        boolean changed = HrSessionStore.save(context, session);
        if (!changed) {
            return;
        }

        Log.i(TAG, "Saved Watch 4S HR session: type=" + sportType + ", samples=" + session.heartrate.length + ", start=" + startTime);
        Intent uiNotify = new Intent(ACTION_SESSIONS_UPDATED);
        uiNotify.setPackage(context.getPackageName());
        context.sendBroadcast(uiNotify);

        // Run auto-merge check off the main thread; only wake XOSS BLE radio for recent Spinning
        // (type == 18) rides finished within 2h, avoiding wasted BLE connections on watch-only rides.
        final Context appCtx = context.getApplicationContext();
        final long refMs = endTime > 0L ? endTime : startTime;
        final boolean isRecentSpinning = (sportType == 18) && ((System.currentTimeMillis() - refMs) < 2L * 3600_000L);
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                XossSyncStore.AutoMergeOutcome outcome = XossSyncStore.tryAutoMergePending(appCtx);
                if (outcome.mergedCount == 0 && isRecentSpinning
                        && XossSyncStore.isPaired(appCtx) && XossSyncStore.isAutoBleEnabled(appCtx)) {
                    long now = System.currentTimeMillis();
                    if ((now - XossSyncStore.getLastScanTriggerMs(appCtx)) >= BLE_TRIGGER_COOLDOWN_MS) {
                        XossSyncStore.setLastScanTriggerMs(appCtx, now);
                        XossBleSyncService.requestSync(appCtx, false);
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Post-HR auto-merge check warning: " + t.getMessage());
            } finally {
                pr.finish();
            }
        }, "xoss-hr-merge").start();
    }
}
