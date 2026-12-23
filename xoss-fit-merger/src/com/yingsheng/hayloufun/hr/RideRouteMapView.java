package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * Offline minimalist GPS route trace view (zero Google Maps SDK / zero internet / zero battery):
 *   - Projects XOSS FIT GPS coordinates with cos(lat) longitude aspect correction
 *   - Colors each track segment by Heart Rate Zone (Z1–Z5) or Speed gradient
 *   - Draws subtle dark outer glow halo + luminous Start (emerald) & Finish (coral) pins.
 */
public final class RideRouteMapView extends View {

    public static final int MODE_HR = 0;
    public static final int MODE_SPEED = 1;

    private float[] latDeg = new float[0];
    private float[] lonDeg = new float[0];
    private float[] speedKmh = new float[0];
    private int[] hrBpm = new int[0];
    private int maxHr = FitHrInjector.DEFAULT_MAX_HR;
    private int colorMode = MODE_HR;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint segPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pinOuterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pinInnerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF badgeRect = new RectF();

    public RideRouteMapView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;

        gridPaint.setColor(Color.parseColor("#12FFFFFF"));
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(0.75f * d);

        glowPaint.setColor(Color.parseColor("#30000000"));
        glowPaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStrokeWidth(7.5f * d);
        glowPaint.setStrokeCap(Paint.Cap.ROUND);
        glowPaint.setStrokeJoin(Paint.Join.ROUND);

        segPaint.setStyle(Paint.Style.STROKE);
        segPaint.setStrokeWidth(3.2f * d);
        segPaint.setStrokeCap(Paint.Cap.ROUND);
        segPaint.setStrokeJoin(Paint.Join.ROUND);

        pinOuterPaint.setColor(Color.WHITE);
        pinOuterPaint.setStyle(Paint.Style.FILL);
        pinInnerPaint.setStyle(Paint.Style.FILL);

        labelPaint.setColor(LiquidGlass.C_TERTIARY);
        labelPaint.setTextSize(10.5f * d);
        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        labelPaint.setFontFeatureSettings("tnum");

        badgeBgPaint.setColor(Color.parseColor("#C8131722"));
        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeRimPaint.setColor(Color.parseColor("#32FFFFFF"));
        badgeRimPaint.setStyle(Paint.Style.STROKE);
        badgeRimPaint.setStrokeWidth(0.8f * d);
    }

    public void setRouteData(float[] lat, float[] lon, float[] spdKmh, int[] hr, int maxHrUsed) {
        this.latDeg = lat != null ? lat : new float[0];
        this.lonDeg = lon != null ? lon : new float[0];
        this.speedKmh = spdKmh != null ? spdKmh : new float[0];
        this.hrBpm = hr != null ? hr : new int[0];
        this.maxHr = Math.max(130, maxHrUsed);
        setContentDescription(hasRoute() ? "Map of the route, coloured by speed or heart rate" : "No route to show");
        invalidate();
    }

    public void setColorMode(int mode) {
        if (this.colorMode != mode) {
            this.colorMode = mode;
            invalidate();
        }
    }

    public int getColorMode() {
        return colorMode;
    }

    public boolean hasRoute() {
        return latDeg.length >= 2 && lonDeg.length == latDeg.length;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float d = getResources().getDisplayMetrics().density;

        // Subtle topographic coordinate grid lines
        float step = 36f * d;
        for (float x = step; x < w; x += step) {
            canvas.drawLine(x, 0f, x, h, gridPaint);
        }
        for (float y = step; y < h; y += step) {
            canvas.drawLine(0f, y, w, y, gridPaint);
        }

        if (!hasRoute()) {
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setColor(LiquidGlass.C_TERTIARY);
            canvas.drawText("No GPS route points in loaded .fit file", w * 0.5f, h * 0.5f + 4f * d, labelPaint);
            return;
        }

        int n = latDeg.length;
        float minLat = Float.POSITIVE_INFINITY, maxLat = Float.NEGATIVE_INFINITY;
        float minLon = Float.POSITIVE_INFINITY, maxLon = Float.NEGATIVE_INFINITY;
        float maxSpd = 20f;
        boolean hasHrData = false;

        for (int i = 0; i < n; i++) {
            if (latDeg[i] < minLat) minLat = latDeg[i];
            if (latDeg[i] > maxLat) maxLat = latDeg[i];
            if (lonDeg[i] < minLon) minLon = lonDeg[i];
            if (lonDeg[i] > maxLon) maxLon = lonDeg[i];
            if (i < speedKmh.length && speedKmh[i] > maxSpd) maxSpd = speedKmh[i];
            if (i < hrBpm.length && hrBpm[i] > 0) hasHrData = true;
        }

        float midLat = (minLat + maxLat) * 0.5f;
        float lonScale = (float) Math.max(0.2, Math.cos(Math.toRadians(midLat)));
        float spanX = Math.max(1e-5f, (maxLon - minLon) * lonScale);
        float spanY = Math.max(1e-5f, maxLat - minLat);

        float padX = 24f * d;
        float padTop = 30f * d;
        float padBot = 24f * d;
        float availW = Math.max(1f, w - padX * 2f);
        float availH = Math.max(1f, h - padTop - padBot);
        float scale = Math.min(availW / spanX, availH / spanY);
        float drawW = spanX * scale;
        float drawH = spanY * scale;
        float offX = padX + (availW - drawW) * 0.5f;
        float offY = padTop + (availH - drawH) * 0.5f;

        float[] px = new float[n];
        float[] py = new float[n];
        for (int i = 0; i < n; i++) {
            px[i] = offX + ((lonDeg[i] - minLon) * lonScale) * scale;
            py[i] = offY + (maxLat - latDeg[i]) * scale;
        }

        // Pass 1: Soft dark backing glow for crisp contrast
        for (int i = 1; i < n; i++) {
            canvas.drawLine(px[i - 1], py[i - 1], px[i], py[i], glowPaint);
        }

        // Pass 2: Color-coded vector route segments (HR Zone or Speed gradient)
        boolean useHr = (colorMode == MODE_HR && hasHrData);
        for (int i = 1; i < n; i++) {
            int col = useHr
                    ? hrZoneColor(i < hrBpm.length ? hrBpm[i] : 0, maxHr)
                    : speedColor(i < speedKmh.length ? speedKmh[i] : 0f, maxSpd);
            segPaint.setColor(col);
            canvas.drawLine(px[i - 1], py[i - 1], px[i], py[i], segPaint);
        }

        // Start (emerald) & Finish (sunset coral) pins
        drawPin(canvas, px[0], py[0], LiquidGlass.C_GREEN, d);
        drawPin(canvas, px[n - 1], py[n - 1], LiquidGlass.C_ACCENT, d);

        // Minimalist top-left legend pill
        String badgeText = useHr ? "GPS Route · HR Zones" : "GPS Route · Speed";
        labelPaint.setTextAlign(Paint.Align.LEFT);
        labelPaint.setColor(LiquidGlass.C_SECONDARY);
        float tw = labelPaint.measureText(badgeText);
        badgeRect.set(10f * d, 8f * d, 10f * d + tw + 16f * d, 26f * d);
        canvas.drawRoundRect(badgeRect, 9f * d, 9f * d, badgeBgPaint);
        canvas.drawRoundRect(badgeRect, 9f * d, 9f * d, badgeRimPaint);
        canvas.drawText(badgeText, 18f * d, 20.5f * d, labelPaint);
    }

    private void drawPin(Canvas canvas, float x, float y, int color, float d) {
        canvas.drawCircle(x, y, 5.5f * d, pinOuterPaint);
        pinInnerPaint.setColor(color);
        canvas.drawCircle(x, y, 3.6f * d, pinInnerPaint);
    }

    public static int hrZoneColor(int bpm, int maxHr) {
        if (bpm <= 0) return Color.parseColor("#6E7A91");
        double pct = (bpm * 100.0) / Math.max(130, maxHr);
        if (pct < 60.0) return HrSparklineView.ZONE_COLORS[0];
        if (pct < 70.0) return HrSparklineView.ZONE_COLORS[1];
        if (pct < 80.0) return HrSparklineView.ZONE_COLORS[2];
        if (pct < 90.0) return HrSparklineView.ZONE_COLORS[3];
        return HrSparklineView.ZONE_COLORS[4];
    }

    public static int speedColor(float kmh, float maxSpd) {
        float t = Math.max(0f, Math.min(1f, kmh / Math.max(22f, maxSpd)));
        if (t < 0.35f) return blend(LiquidGlass.C_ALPINE, LiquidGlass.C_GREEN, t / 0.35f);
        if (t < 0.72f) return blend(LiquidGlass.C_GREEN, LiquidGlass.C_AMBER, (t - 0.35f) / 0.37f);
        return blend(LiquidGlass.C_AMBER, LiquidGlass.C_CORAL_START, (t - 0.72f) / 0.28f);
    }

    private static int blend(int c0, int c1, float t) {
        float f = Math.max(0f, Math.min(1f, t));
        int r = (int) (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * f);
        int g = (int) (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * f);
        int b = (int) (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * f);
        return Color.rgb(r, g, b);
    }
}
