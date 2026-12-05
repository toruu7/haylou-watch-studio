package com.yingsheng.hayloufun.hr;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.widget.RemoteViews;

import java.util.Calendar;
import java.util.Locale;

/**
 * Battery-friendly 4x2 Liquid Glass Home Screen Widget (updatePeriodMillis=0):
 *   - Updates strictly on ride merge, BLE sync completion, or manual tap (zero background polling!)
 *   - Displays 7-day cycling distance, moving hours, elevation gain, XOSS battery %,
 *     an on-demand Alpine-to-Coral 7-day capsule bar bitmap, and a 1-tap Sync pill.
 */
public final class XossHomeWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_WIDGET_SYNC = "com.yingsheng.hayloufun.hr.ACTION_WIDGET_SYNC";

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, id);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_WIDGET_SYNC.equals(intent.getAction())) {
            if (XossSyncStore.isPaired(context) && XossBleSyncService.hasBlePermissions(context)) {
                XossBleSyncService.requestSync(context, false);
            } else {
                Intent open = new Intent(context, MainActivity.class);
                open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                context.startActivity(open);
            }
            requestRefreshAll(context);
        }
    }

    /**
     * Event-driven refresh helper called after ride sync/merge. Exits immediately if no widgets exist.
     */
    public static void requestRefreshAll(Context ctx) {
        try {
            Context app = ctx.getApplicationContext();
            AppWidgetManager mgr = AppWidgetManager.getInstance(app);
            if (mgr == null) return;
            ComponentName cn = new ComponentName(app, XossHomeWidgetProvider.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            if (ids == null || ids.length == 0) return;
            for (int id : ids) {
                updateSingleWidget(app, mgr, id);
            }
        } catch (Throwable ignored) {}
    }

    private static void updateSingleWidget(Context ctx, AppWidgetManager mgr, int widgetId) {
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), R.layout.widget_xoss_glass);

        RideArchiveStore.PeriodSummary sum = RideArchiveStore.summarizeDays(ctx, 7);
        rv.setTextViewText(R.id.tv_widget_km, String.format(Locale.US, "%.1f km", sum.totalKm));
        rv.setTextViewText(R.id.tv_widget_hrs, String.format(Locale.US, "%.1f h", sum.totalMovingSec / 3600.0));
        rv.setTextViewText(R.id.tv_widget_ascent, "+" + sum.totalAscentM + " m");

        String devName = XossSyncStore.isPaired(ctx) ? XossSyncStore.getPairedName(ctx) : "VeloPulse";
        String pulseSummary = "";
        try {
            pulseSummary = new com.yingsheng.hayloufun.hr.pulse.PulseStore(ctx).getLatestWidgetSummary();
        } catch (Throwable ignored) {}
        rv.setTextViewText(R.id.tv_widget_title,
                (pulseSummary != null && !pulseSummary.isEmpty()) ? (devName + " · " + pulseSummary) : devName);

        int bat = XossSyncStore.getDeviceBatteryPct(ctx);
        if (XossSyncStore.isPaired(ctx) && bat >= 0) {
            rv.setViewVisibility(R.id.tv_widget_battery, View.VISIBLE);
            rv.setTextViewText(R.id.tv_widget_battery, bat + "%");
            int batCol = bat <= 20 ? LiquidGlass.C_RED : (bat <= 45 ? LiquidGlass.C_AMBER : LiquidGlass.C_GREEN);
            rv.setTextColor(R.id.tv_widget_battery, batCol);
        } else {
            rv.setViewVisibility(R.id.tv_widget_battery, View.GONE);
        }

        rv.setTextViewText(R.id.btn_widget_sync, XossBleSyncService.isRunning() ? "Syncing…" : "Sync");

        Bitmap barsBmp = renderWeeklyBarsBitmap(sum.dailyKm7);
        rv.setImageViewBitmap(R.id.iv_widget_bars, barsBmp);

        // Tap anywhere on widget body -> open MainActivity
        Intent openIntent = new Intent(ctx, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                ctx, 5101, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        rv.setOnClickPendingIntent(R.id.widget_root, openPi);

        // Tap Sync pill -> trigger immediate XOSS BLE sync
        Intent syncIntent = new Intent(ctx, XossHomeWidgetProvider.class);
        syncIntent.setAction(ACTION_WIDGET_SYNC);
        PendingIntent syncPi = PendingIntent.getBroadcast(
                ctx, 5102, syncIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        rv.setOnClickPendingIntent(R.id.btn_widget_sync, syncPi);

        mgr.updateAppWidget(widgetId, rv);
    }

    private static Bitmap renderWeeklyBarsBitmap(float[] dailyKm7) {
        final int W = 560;
        final int H = 96;
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        float maxKm = 10f;
        if (dailyKm7 != null) {
            for (float v : dailyKm7) {
                if (v > maxKm) maxKm = v;
            }
        }

        String[] dayLetters = new String[7];
        String[] dowNames = {"", "S", "M", "T", "W", "T", "F", "S"};
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, -6);
        for (int i = 0; i < 7; i++) {
            dayLetters[i] = dowNames[cal.get(Calendar.DAY_OF_WEEK)];
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }

        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setColor(Color.parseColor("#18FFFFFF"));
        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint lbl = new Paint(Paint.ANTI_ALIAS_FLAG);
        lbl.setTextAlign(Paint.Align.CENTER);
        lbl.setTextSize(20f);

        float colW = W / 7f;
        float barW = Math.min(34f, colW * 0.44f);
        float topY = 6f;
        float botY = H - 28f;
        float barH = botY - topY;
        RectF r = new RectF();

        for (int i = 0; i < 7; i++) {
            float cx = colW * (i + 0.5f);
            float v = (dailyKm7 != null && i < dailyKm7.length) ? dailyKm7[i] : 0f;

            r.set(cx - barW * 0.5f, topY, cx + barW * 0.5f, botY);
            c.drawRoundRect(r, barW * 0.5f, barW * 0.5f, track);

            if (v > 0.05f) {
                float h = Math.max(barW * 0.65f, barH * Math.min(1f, v / maxKm));
                r.set(cx - barW * 0.5f, botY - h, cx + barW * 0.5f, botY);
                bar.setShader(new LinearGradient(0f, r.top, 0f, r.bottom,
                        i == 6 ? LiquidGlass.C_CORAL_START : LiquidGlass.C_ALPINE,
                        i == 6 ? LiquidGlass.C_CORAL_END : Color.parseColor("#6366F1"),
                        Shader.TileMode.CLAMP));
                c.drawRoundRect(r, barW * 0.5f, barW * 0.5f, bar);
            }

            lbl.setColor(i == 6 ? Color.WHITE : Color.parseColor("#8892A6"));
            c.drawText(dayLetters[i], cx, H - 5f, lbl);
        }
        return bmp;
    }
}
