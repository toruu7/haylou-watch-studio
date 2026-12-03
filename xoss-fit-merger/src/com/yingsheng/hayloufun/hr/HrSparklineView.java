package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import java.util.Locale;

/**
 * Dual-series dark-mode ride telemetry chart:
 *   - Top plot: Barometric Elevation terrain fill (right axis, meters) overlaid with
 *     aligned Heart Rate line (left axis, bpm) and amber HR-gap shading.
 *   - Bottom strip: Color-coded Z1–Z5 Heart Rate Zone distribution bar with percentages.
 */
public final class HrSparklineView extends View {

    private static final int[] ZONE_COLORS = {
            Color.parseColor("#64748B"), // Z1 Recovery (slate)
            Color.parseColor("#3B82F6"), // Z2 Endurance (blue)
            Color.parseColor("#22C55E"), // Z3 Tempo (green)
            Color.parseColor("#F59E0B"), // Z4 Threshold (amber)
            Color.parseColor("#EF4444")  // Z5 Max (red)
    };

    private int[] points = new int[0];
    private float[] elevPoints = new float[0];
    private float minElevM = Float.NaN;
    private float maxElevM = Float.NaN;
    private FitHrInjector.RideAnalytics analytics;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint elevLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint elevFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gapPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint elevTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zonePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zoneLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path linePath = new Path();
    private final Path fillPath = new Path();
    private final Path elevLinePath = new Path();
    private final Path elevFillPath = new Path();
    private final RectF zoneRect = new RectF();

    public HrSparklineView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        gridPaint.setColor(Color.parseColor("#252D3D"));
        gridPaint.setStrokeWidth(1f * d);

        linePaint.setColor(Color.parseColor("#FF4D5A"));
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2.1f * d);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        fillPaint.setStyle(Paint.Style.FILL);

        elevLinePaint.setColor(Color.parseColor("#8838BDF8"));
        elevLinePaint.setStyle(Paint.Style.STROKE);
        elevLinePaint.setStrokeWidth(1.3f * d);
        elevLinePaint.setStrokeCap(Paint.Cap.ROUND);
        elevLinePaint.setStrokeJoin(Paint.Join.ROUND);

        elevFillPaint.setStyle(Paint.Style.FILL);

        gapPaint.setColor(Color.parseColor("#2BFF9800"));
        gapPaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(Color.parseColor("#94A3B8"));
        textPaint.setTextSize(9.5f * d);

        elevTextPaint.setColor(Color.parseColor("#7DD3FC"));
        elevTextPaint.setTextSize(9.5f * d);

        zonePaint.setStyle(Paint.Style.FILL);

        zoneLabelPaint.setColor(Color.parseColor("#CBD5E1"));
        zoneLabelPaint.setTextSize(9.5f * d);
    }

    public void setPoints(int[] bpmPoints) {
        setRideData(bpmPoints, null, Float.NaN, Float.NaN, null);
    }

    public void setRideData(
            int[] bpmPoints,
            float[] elevPointsM,
            float minElev,
            float maxElev,
            FitHrInjector.RideAnalytics rideAnalytics) {
        this.points = bpmPoints != null ? bpmPoints : new int[0];
        this.elevPoints = elevPointsM != null ? elevPointsM : new float[0];
        this.minElevM = minElev;
        this.maxElevM = maxElev;
        this.analytics = rideAnalytics;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float d = getResources().getDisplayMetrics().density;
        boolean hasZones = analytics != null && analytics.totalHrSec > 0;
        boolean hasElev = hasValidElevation();
        boolean hasHr = hasValidHr();

        float zoneStripH = hasZones ? 38f * d : 0f;
        float padL = 32f * d;
        float padR = hasElev ? 34f * d : 10f * d;
        float padT = 12f * d;
        float padB = (hasZones ? 10f : 12f) * d;
        float plotBottom = Math.max(padT + 20f * d, h - zoneStripH - padB);
        float cw = Math.max(1f, w - padL - padR);
        float ch = Math.max(1f, plotBottom - padT);

        if (!hasHr && !hasElev) {
            textPaint.setTextAlign(Paint.Align.CENTER);
            String msg = points.length >= 2
                    ? "0% overlap — adjust clock offset or pick another Watch 4S session"
                    : "Load a XOSS .fit ride to preview Elevation, Heart Rate & Zones";
            canvas.drawText(msg, w * 0.5f, h * 0.5f + 4f * d, textPaint);
            return;
        }

        // Compute HR bounds
        int hrLo = 60, hrHi = 180;
        if (hasHr) {
            int min = Integer.MAX_VALUE, max = 0;
            for (int p : points) {
                if (p > 0) {
                    if (p < min) min = p;
                    if (p > max) max = p;
                }
            }
            hrLo = Math.max(40, ((min - 10) / 10) * 10);
            hrHi = Math.min(220, ((max + 15) / 10) * 10);
            if (hrHi - hrLo < 20) hrHi = hrLo + 20;
        }

        // Compute Elevation bounds
        float elLo = 0f, elHi = 100f;
        if (hasElev) {
            float lo = Float.isNaN(minElevM) ? Float.POSITIVE_INFINITY : minElevM;
            float hi = Float.isNaN(maxElevM) ? Float.NEGATIVE_INFINITY : maxElevM;
            if (Float.isInfinite(lo) || Float.isInfinite(hi)) {
                for (float e : elevPoints) {
                    if (!Float.isNaN(e)) {
                        if (e < lo) lo = e;
                        if (e > hi) hi = e;
                    }
                }
            }
            float span = Math.max(10f, hi - lo);
            elLo = (float) Math.floor(lo - span * 0.08f);
            elHi = (float) Math.ceil(hi + span * 0.12f);
            if (elHi - elLo < 10f) elHi = elLo + 10f;
        }

        // Grid lines + left (HR bpm) + right (Elevation m) axis labels
        textPaint.setTextAlign(Paint.Align.LEFT);
        elevTextPaint.setTextAlign(Paint.Align.RIGHT);
        for (int g = 0; g <= 2; g++) {
            float frac = g / 2f;
            float y = padT + ch * (1f - frac);
            canvas.drawLine(padL, y, w - padR, y, gridPaint);
            if (hasHr) {
                int labelBpm = Math.round(hrLo + (hrHi - hrLo) * frac);
                canvas.drawText(String.valueOf(labelBpm), 4f * d, y + 3.5f * d, textPaint);
            }
            if (hasElev) {
                int labelEl = Math.round(elLo + (elHi - elLo) * frac);
                canvas.drawText(labelEl + "m", w - 3f * d, y + 3.5f * d, elevTextPaint);
            }
        }

        // Layer 1: Elevation terrain profile (behind HR)
        if (hasElev && elevPoints.length >= 2) {
            elevFillPaint.setShader(new LinearGradient(
                    0f, padT, 0f, plotBottom,
                    Color.parseColor("#4438BDF8"), Color.parseColor("#0A38BDF8"),
                    Shader.TileMode.CLAMP));
            float stepX = cw / (elevPoints.length - 1);
            elevLinePath.reset();
            elevFillPath.reset();
            boolean inSeg = false;
            float segStartX = padL;
            float lastX = padL;
            for (int i = 0; i < elevPoints.length; i++) {
                float e = elevPoints[i];
                float x = padL + i * stepX;
                if (Float.isNaN(e)) {
                    if (inSeg) {
                        elevFillPath.lineTo(lastX, plotBottom);
                        elevFillPath.lineTo(segStartX, plotBottom);
                        elevFillPath.close();
                        inSeg = false;
                    }
                    continue;
                }
                float norm = (e - elLo) / (elHi - elLo);
                float y = padT + ch * (1f - Math.max(0f, Math.min(1f, norm)));
                if (!inSeg) {
                    elevLinePath.moveTo(x, y);
                    elevFillPath.moveTo(x, y);
                    segStartX = x;
                    inSeg = true;
                } else {
                    elevLinePath.lineTo(x, y);
                    elevFillPath.lineTo(x, y);
                }
                lastX = x;
            }
            if (inSeg) {
                elevFillPath.lineTo(lastX, plotBottom);
                elevFillPath.lineTo(segStartX, plotBottom);
                elevFillPath.close();
            }
            canvas.drawPath(elevFillPath, elevFillPaint);
            canvas.drawPath(elevLinePath, elevLinePaint);
        }

        // Layer 2: Heart Rate line & gradient fill
        if (hasHr && points.length >= 2) {
            fillPaint.setShader(new LinearGradient(
                    0f, padT, 0f, plotBottom,
                    Color.parseColor("#44FF4D5A"), Color.parseColor("#00FF4D5A"),
                    Shader.TileMode.CLAMP));

            float stepX = cw / (points.length - 1);
            linePath.reset();
            fillPath.reset();
            boolean inSeg = false;
            float segStartX = padL;
            float lastX = padL;

            for (int i = 0; i < points.length; i++) {
                float x = padL + i * stepX;
                int bpm = points[i];
                if (bpm <= 0) {
                    canvas.drawRect(Math.max(padL, x - stepX * 0.5f), padT,
                            Math.min(w - padR, x + stepX * 0.5f), plotBottom, gapPaint);
                    if (inSeg) {
                        fillPath.lineTo(lastX, plotBottom);
                        fillPath.lineTo(segStartX, plotBottom);
                        fillPath.close();
                        inSeg = false;
                    }
                    continue;
                }
                float norm = (bpm - hrLo) / (float) (hrHi - hrLo);
                float y = padT + ch * (1f - Math.max(0f, Math.min(1f, norm)));
                if (!inSeg) {
                    linePath.moveTo(x, y);
                    fillPath.moveTo(x, y);
                    segStartX = x;
                    inSeg = true;
                } else {
                    linePath.lineTo(x, y);
                    fillPath.lineTo(x, y);
                }
                lastX = x;
            }
            if (inSeg) {
                fillPath.lineTo(lastX, plotBottom);
                fillPath.lineTo(segStartX, plotBottom);
                fillPath.close();
            }
            canvas.drawPath(fillPath, fillPaint);
            canvas.drawPath(linePath, linePaint);
        }

        // Layer 3: Compact Z1–Z5 HR Zones distribution strip
        if (hasZones) {
            float barTop = plotBottom + 10f * d;
            float barH = 10f * d;
            float barL = 10f * d;
            float barR = w - 10f * d;
            float barW = Math.max(1f, barR - barL);
            float curX = barL;

            // Track background
            zonePaint.setColor(Color.parseColor("#1E293B"));
            zoneRect.set(barL, barTop, barR, barTop + barH);
            canvas.drawRoundRect(zoneRect, 4f * d, 4f * d, zonePaint);

            for (int z = 0; z < 5; z++) {
                float frac = analytics.zonePct[z] / 100f;
                if (frac <= 0.001f) continue;
                float segW = barW * frac;
                zonePaint.setColor(ZONE_COLORS[z]);
                float r = (z == 0 || z == 4) ? 3f * d : 0f;
                zoneRect.set(curX, barTop, Math.min(barR, curX + segW), barTop + barH);
                canvas.drawRoundRect(zoneRect, r, r, zonePaint);
                curX += segW;
            }

            // Equal-spaced Z1..Z5 legend under the stacked bar
            float colW = barW / 5f;
            float lblY = barTop + barH + 12f * d;
            zoneLabelPaint.setTextAlign(Paint.Align.CENTER);
            for (int z = 0; z < 5; z++) {
                float cx = barL + colW * (z + 0.5f);
                zonePaint.setColor(ZONE_COLORS[z]);
                int pct = Math.round(analytics.zonePct[z]);
                String lbl = String.format(Locale.US, "Z%d %d%%", z + 1, pct);
                zoneLabelPaint.setColor(pct > 0 ? ZONE_COLORS[z] : Color.parseColor("#64748B"));
                canvas.drawText(lbl, cx, lblY, zoneLabelPaint);
            }
        }
    }

    private boolean hasValidHr() {
        for (int p : points) {
            if (p > 0) return true;
        }
        return false;
    }

    private boolean hasValidElevation() {
        int valid = 0;
        for (float e : elevPoints) {
            if (!Float.isNaN(e)) {
                valid++;
                if (valid >= 2) return true;
            }
        }
        return false;
    }
}
