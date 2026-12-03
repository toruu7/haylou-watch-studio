package com.yingsheng.hayloufun.hr;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Android Quick Settings Tile ("Sync XOSS") for 1-tap post-ride BLE sync straight from
 * the Galaxy S24 notification shade without opening the app.
 */
public final class XossSyncTileService extends TileService {

    public static void requestTileRefresh(Context ctx) {
        if (Build.VERSION.SDK_INT < 24 || ctx == null) return;
        try {
            requestListeningState(ctx.getApplicationContext(),
                    new ComponentName(ctx.getApplicationContext(), XossSyncTileService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTileVisual();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (!XossSyncStore.isPaired(this) || !XossBleSyncService.hasBlePermissions(this)) {
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (Build.VERSION.SDK_INT >= 34) {
                PendingIntent pi = PendingIntent.getActivity(
                        this, 8801, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(open);
            }
            return;
        }
        XossBleSyncService.requestSync(this, false);
        updateTileVisual();
    }

    private void updateTileVisual() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel("Sync XOSS");
        boolean running = XossBleSyncService.isRunning();
        boolean paired = XossSyncStore.isPaired(this);

        if (running) {
            tile.setState(Tile.STATE_ACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle("Syncing…");
            }
        } else if (!paired) {
            tile.setState(Tile.STATE_UNAVAILABLE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle("Pair unit");
            }
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                int bat = XossSyncStore.getDeviceBatteryPct(this);
                if (bat >= 0) {
                    tile.setSubtitle(XossSyncStore.getPairedName(this) + " · " + bat + "%");
                } else {
                    tile.setSubtitle(XossSyncStore.getPairedName(this));
                }
            }
        }
        tile.updateTile();
    }
}
