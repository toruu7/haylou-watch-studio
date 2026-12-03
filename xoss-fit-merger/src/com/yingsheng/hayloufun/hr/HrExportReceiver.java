package com.yingsheng.hayloufun.hr;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Receives explicit HR export broadcasts emitted by patched Haylou Fun v4.0.8
 * (action "com.yingsheng.hayloufun.hr.sport") whenever a Watch 4S cycling workout syncs
 * or Haylou Fun Home refreshes.
 */
public final class HrExportReceiver extends BroadcastReceiver {

    public static final String ACTION_HR_EXPORT = "com.yingsheng.hayloufun.hr.sport";
    public static final String ACTION_SESSIONS_UPDATED = "com.yingsheng.hayloufun.hr.SESSIONS_UPDATED";
    private static final String TAG = "XossFitMerger";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_HR_EXPORT.equals(intent.getAction())) {
            return;
        }
        long startTime = intent.getLongExtra("startTime", 0L);
        long endTime = intent.getLongExtra("endTime", 0L);
        int duration = intent.getIntExtra("duration", 0);
        int sportType = intent.getIntExtra("type", 18);
        int hrInterval = intent.getIntExtra("hearrateInterval", 0);
        String hrStr = intent.getStringExtra("heartrate");

        int[] hr = HrAligner.parseIntListString(hrStr);
        if (startTime <= 0L || hr.length == 0) {
            Log.w(TAG, "Ignoring empty HR broadcast (start=" + startTime + ", len=" + hr.length + ")");
            return;
        }

        HrAligner.HrSession session = new HrAligner.HrSession(
                startTime, endTime, duration, sportType, hrInterval, hr, System.currentTimeMillis());
        boolean changed = HrSessionStore.save(context, session);
        if (changed) {
            Log.i(TAG, "Saved Watch 4S HR session: type=" + sportType + ", samples=" + hr.length + ", start=" + startTime);
            Intent uiNotify = new Intent(ACTION_SESSIONS_UPDATED);
            uiNotify.setPackage(context.getPackageName());
            context.sendBroadcast(uiNotify);
        }
    }
}
