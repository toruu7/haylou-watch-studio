package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import java.util.Locale;

/**
 * Apple Fitness-inspired dark OLED ride telemetry canvas:
 *   - Smooth quadratic-Bezier Heart Rate curve (Apple Health #FF375F, left axis, tabular numerals)
 *   - Translucent Barometric Elevation contour (Apple Cyan #64D2FF, right axis)
 *   - Whisper-quiet dashed hairline gridlines (#2C2C2E)
 *   - Capsule-segmented Z1–Z5 Heart Rate Zone distribution strip underneath.
 */
public final class HrSparklineView extends View {

    // Apple Fitness dark-mode semantic HR Zone palette
    private static final int[] ZONE_COLORS = {
            Color.parseColor("#636366"), // Z1 Recovery (iOS System Gray 2)
            Color.parseColor("#0A84FF"), // Z2 Endurance (iOS System Blue)
            Color.parseColor("#30D158"), // Z3 Tempo (iOS System Green)
            Color.parseColor("#FF9F0A"), // Z4 Threshold (iOS System Orange)
            Color.parseColor("#FF375F")  // Z5 Peak (iOS System Pink/Red)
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
    private final Paint legendPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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

        gridPaint.setColor(Color.parseColor("#2C2C2E"));
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(0.75f * d);
        gridPaint.setPathEffect(new DashPathEffect(new float[]{3f * d, 4f * d}, 0f));

        linePaint.setColor(Color.parseColor("#FF375F"));
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2.2f * d);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        fillPaint.setStyle(Paint.Style.FILL);

        elevLinePaint.setColor(Color.parseColor("#9964D2FF"));
        elevLinePaint.setStyle(Paint.Style.STROKE);
        elevLinePaint.setStrokeWidth(1.35f * d);
        elevLinePaint.setStrokeCap(Paint.Cap.ROUND);
        elevLinePaint.setStrokeJoin(Paint.Join.ROUND);

        elevFillPaint.setStyle(Paint.Style.FILL);

        gapPaint.setColor(Color.parseColor("#24FF9F0A"));
        gapPaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(Color.parseColor("#8E8E93"));
        textPaint.setTextSize(10f * d);
        textPaint.setFontFeatureSettings("tnum");

        elevTextPaint.setColor(Color.parseColor("#64D2FF"));
        elevTextPaint.setTextSize(10f * d);
        elevTextPaint.setFontFeatureSettings("tnum");

        legendPaint.setTextSize(10f * d);
        legendPaint.setFontFeatureSettings("tnum");

        zonePaint.setStyle(Paint.Style.FILL);

        zoneLabelPaint.setTextSize(10f * d);
        zoneLabelPaint.setFontFeatureSettings("tnum");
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

        if (!hasHr && !hasElev) {
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(Color.parseColor("#8E8E93"));
            String msg = points.length >= 2
                    ? "0% HR overlap — adjust clock offset below"
                    : "Sync XOSS or pick a .fit file to preview telemetry";
            canvas.drawText(msg, w * 0.5f, h * 0.5f + 3.5f * d, textPaint);
            return;
        }

        float zoneStripH = hasZones ? 44f * d : 0f;
        float padL = hasHr ? 34f * d : 12f * d;
        float padR = hasElev ? 38f * d : 12f * d;
        float padT = 22f * d;
        float padB = (hasZones ? 10f : 12f) * d;
        float plotBottom = Math.max(padT + 24f * d, h - zoneStripH - padB);
        float cw = Math.max(1f, w - padL - padR);
        float ch = Math.max(1f, plotBottom - padT);

        // Top quiet inline legend (HR left, Elevation right)
        float legY = 14f * d;
        if (hasHr) {
            legendPaint.setTextAlign(Paint.Align.LEFT);
            legendPaint.setColor(Color.parseColor("#FF375F"));
            canvas.drawText("HR (bpm)", padL, legY, legendPaint);
        }
        if (hasElev) {
            legendPaint.setTextAlign(Paint.Align.RIGHT);
            legendPaint.setColor(Color.parseColor("#64D2FF"));
            canvas.drawText("Elevation (m)", w - padR, legY, legendPaint);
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
            elHi = (float) Math.ceil(hi + span * 0.14f);
            if (elHi - elLo < 10f) elHi = elLo + 10f;
        }

        // Hairline dashed gridlines + left/right tabular axis labels
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(Color.parseColor("#8E8E93"));
        elevTextPaint.setTextAlign(Paint.Align.RIGHT);
        for (int g = 0; g <= 2; g++) {
            float frac = g / 2f;
            float y = padT + ch * (1f - frac);
            canvas.drawLine(padL, y, w - padR, y, gridPaint);
            if (hasHr) {
                int labelBpm = Math.round(hrLo + (hrHi - hrLo) * frac);
                canvas.drawText(String.valueOf(labelBpm), 6f * d, y + 3.5f * d, textPaint);
            }
            if (hasElev) {
                int labelEl = Math.round(elLo + (elHi - elLo) * frac);
                canvas.drawText(labelEl + "m", w - 6f * d, y + 3.5f * d, elevTextPaint);
            }
        }

        // Layer 1: Smooth Barometric Elevation terrain fill (behind HR)
        if (hasElev && elevPoints.length >= 2) {
            elevFillPaint.setShader(new LinearGradient(
                    0f, padT, 0f, plotBottom,
                    Color.parseColor("#3864D2FF"), Color.parseColor("#0464D2FF"),
                    Shader.TileMode.CLAMP));
            float stepX = cw / (elevPoints.length - 1);
            elevLinePath.reset();
            elevFillPath.reset();
            boolean inSeg = false;
            float segStartX = padL;
            float prevX = padL, prevY = plotBottom;

            for (int i = 0; i < elevPoints.length; i++) {
                float e = elevPoints[i];
                float x = padL + i * stepX;
                if (Float.isNaN(e)) {
                    if (inSeg) {
                        elevLinePath.lineTo(prevX, prevY);
                        elevFillPath.lineTo(prevX, prevY);
                        elevFillPath.lineTo(prevX, plotBottom);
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
                    float midX = (prevX + x) * 0.5f;
                    float midY = (prevY + y) * 0.5f;
                    elevLinePath.quadTo(prevX, prevY, midX, midY);
                    elevFillPath.quadTo(prevX, prevY, midX, midY);
                }
                prevX = x;
                prevY = y;
            }
            if (inSeg) {
                elevLinePath.lineTo(prevX, prevY);
                elevFillPath.lineTo(prevX, prevY);
                elevFillPath.lineTo(prevX, plotBottom);
                elevFillPath.lineTo(segStartX, plotBottom);
                elevFillPath.close();
            }
            canvas.drawPath(elevFillPath, elevFillPaint);
            canvas.drawPath(elevLinePath, elevLinePaint);
        }

        // Layer 2: Smooth Heart Rate curve & soft translucent gradient
        if (hasHr && points.length >= 2) {
            fillPaint.setShader(new LinearGradient(
                    0f, padT, 0f, plotBottom,
                    Color.parseColor("#38FF375F"), Color.parseColor("#00FF375F"),
                    Shader.TileMode.CLAMP));

            float stepX = cw / (points.length - 1);
            linePath.reset();
            fillPath.reset();
            boolean inSeg = false;
            float segStartX = padL;
            float prevX = padL, prevY = plotBottom;

            for (int i = 0; i < points.length; i++) {
                float x = padL + i * stepX;
                int bpm = points[i];
                if (bpm <= 0) {
                    canvas.drawRect(Math.max(padL, x - stepX * 0.5f), padT,
                            Math.min(w - padR, x + stepX * 0.5f), plotBottom, gapPaint);
                    if (inSeg) {
                        linePath.lineTo(prevX, prevY);
                        fillPath.lineTo(prevX, prevY);
                        fillPath.lineTo(prevX, plotBottom);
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
                    float midX = (prevX + x) * 0.5f;
                    float midY = (prevY + y) * 0.5f;
                    linePath.quadTo(prevX, prevY, midX, midY);
                    fillPath.quadTo(prevX, prevY, midX, midY);
                }
                prevX = x;
                prevY = y;
            }
            if (inSeg) {
                linePath.lineTo(prevX, prevY);
                fillPath.lineTo(prevX, prevY);
                fillPath.lineTo(prevX, plotBottom);
                fillPath.lineTo(segStartX, plotBottom);
                fillPath.close();
            }
            canvas.drawPath(fillPath, fillPaint);
            canvas.drawPath(linePath, linePaint);
        }

        // Layer 3: Apple Fitness Capsule-Segmented Z1–Z5 HR Zone Strip
        if (hasZones) {
            float barTop = plotBottom + 12f * d;
            float barH = 8f * d;
            float barL = 12f * d;
            float barR = w - 12f * d;
            float barW = Math.max(1f, barR - barL);
            float segGap = 2.5f * d;

            // Count active zones so gaps fit cleanly
            int activeZones = 0;
            for (int z = 0; z < 5; z++) {
                if (analytics.zonePct[z] >= 0.5f) activeZones++;
            }
            float usableW = Math.max(1f, barW - Math.max(0, activeZones - 1) * segGap);

            // Empty track fallback
            if (activeZones == 0) {
                zonePaint.setColor(Color.parseColor("#2C2C2E"));
                zoneRect.set(barL, barTop, barR, barTop + barH);
                canvas.drawRoundRect(zoneRect, barH * 0.5f, barH * 0.5f, zonePaint);
            } else {
                float curX = barL;
                for (int z = 0; z < 5; z++) {
                    float frac = analytics.zonePct[z] / 100f;
                    if (analytics.zonePct[z] < 0.5f) continue;
                    float segW = Math.max(4f * d, usableW * frac);
                    float right = Math.min(barR, curX + segW);
                    zonePaint.setColor(ZONE_COLORS[z]);
                    zoneRect.set(curX, barTop, right, barTop + barH);
                    canvas.drawRoundRect(zoneRect, barH * 0.5f, barH * 0.5f, zonePaint);
                    curX = right + segGap;
                }
            }

            // Tabular zone percentage legend
            float colW = barW / 5f;
            float lblY = barTop + barH + 15f * d;
            zoneLabelPaint.setTextAlign(Paint.Align.CENTER);
            for (int z = 0; z < 5; z++) {
                float cx = barL + colW * (z + 0.5f);
                int pct = Math.round(analytics.zonePct[z]);
                zoneLabelPaint.setColor(pct > 0 ? ZONE_COLORS[z] : Color.parseColor("#636366"));
                canvas.drawText(String.format(Locale.US, "Z%d %d%%", z + 1, pct), cx, lblY, zoneLabelPaint);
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
