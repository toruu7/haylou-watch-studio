package com.yingsheng.hayloufun.hr;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.util.Log;

import java.util.List;

/**
 * Receives zero-duty-cycle opportunistic BLE scan wakeups when the paired XOSS G+ Gen2
 * powers on nearby, and re-arms opportunistic scanning after phone reboot.
 * Respects Android Power Saver mode and applies a 15-minute cooldown to maximize battery life.
 */
public final class XossBleScanReceiver extends BroadcastReceiver {

    private static final String TAG = "XossBleScanReceiver";
    public static final String ACTION_BLE_FOUND = "com.yingsheng.hayloufun.hr.ACTION_XOSS_BLE_FOUND";
    private static final long COOLDOWN_MS = 15L * 60_000L; // 15-minute cooldown between passive BLE wakeups

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            if (XossSyncStore.isPaired(context) && XossSyncStore.isAutoBleEnabled(context)) {
                XossBleSyncService.updatePassiveScanRegistration(context);
            }
            return;
        }
        if (!ACTION_BLE_FOUND.equals(action)) return;
        if (!XossSyncStore.isPaired(context) || !XossSyncStore.isAutoBleEnabled(context)) return;

        // Skip background BLE wakeups while Android Battery Saver is active
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm != null && pm.isPowerSaveMode()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (XossBleSyncService.isRunning() || (now - XossSyncStore.getLastScanTriggerMs(context)) < COOLDOWN_MS) {
            return;
        }

        String pairedMac = XossSyncStore.getPairedMac(context);
        boolean matched = false;
        @SuppressWarnings("deprecation")
        List<ScanResult> results = intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT);
        if (results != null) {
            for (ScanResult sr : results) {
                BluetoothDevice dev = sr == null ? null : sr.getDevice();
                if (dev != null && pairedMac.equalsIgnoreCase(dev.getAddress())) {
                    matched = true;
                    break;
                }
            }
        }
        if (!matched) return;

        Log.i(TAG, "Paired XOSS G+ Gen2 detected nearby (" + pairedMac + ") — triggering BLE sync.");
        XossSyncStore.setLastScanTriggerMs(context, now);
        XossBleSyncService.requestSync(context, false);
    }
}
