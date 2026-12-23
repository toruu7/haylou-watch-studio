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
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * Apple Fitness-inspired Liquid Glass ride telemetry canvas:
 *   - Smooth quadratic-Bezier Heart Rate curve (Rose #FF4571, left axis, tabular numerals)
 *   - Translucent Barometric Elevation contour (Alpine Cyan #54C7FC, right axis)
 *   - Interactive 1:1 touch-scrubbing crosshair with floating dark-glass readout pill
 *     (BPM, elevation, speed, distance, elapsed time) & haptic ticks on peaks
 *   - Capsule-segmented Z1–Z5 Heart Rate Zone distribution strip underneath.
 */
public final class HrSparklineView extends View {

    // Apple Fitness dark-mode semantic HR Zone palette
    public static final int[] ZONE_COLORS = {
            Color.parseColor("#7A8499"), // Z1 Recovery
            Color.parseColor("#3B9EFF"), // Z2 Endurance
            Color.parseColor("#34D399"), // Z3 Tempo
            Color.parseColor("#FBBF24"), // Z4 Threshold
            Color.parseColor("#FF4571")  // Z5 Peak
    };

    private int[] points = new int[0];
    private float[] elevPoints = new float[0];
    private float[] speedPointsKmh = new float[0];
    private float[] distPointsKm = new float[0];
    private int[] elapsedPointsSec = new int[0];
    private float minElevM = Float.NaN;
    private float maxElevM = Float.NaN;
    private FitHrInjector.RideAnalytics analytics;

    // Interactive touch-scrubbing state
    private boolean scrubbing = false;
    private float scrubNorm = 0f; // 0.0 .. 1.0
    private int peakHrIndex = -1;
    private int peakElevIndex = -1;
    private int lastHapticPeakIdx = -1;
    private float lastPlotL = 0f;
    private float lastPlotW = 1f;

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
    private final Paint crosshairPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint readoutBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint readoutRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint readoutTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path linePath = new Path();
    private final Path fillPath = new Path();
    private final Path elevLinePath = new Path();
    private final Path elevFillPath = new Path();
    private final RectF zoneRect = new RectF();
    private final RectF readoutRect = new RectF();

    public HrSparklineView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;

        gridPaint.setColor(Color.parseColor("#24FFFFFF"));
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(0.75f * d);
        gridPaint.setPathEffect(new DashPathEffect(new float[]{3f * d, 4f * d}, 0f));

        linePaint.setColor(LiquidGlass.C_PINK);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2.3f * d);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        fillPaint.setStyle(Paint.Style.FILL);

        elevLinePaint.setColor(Color.parseColor("#B054C7FC"));
        elevLinePaint.setStyle(Paint.Style.STROKE);
        elevLinePaint.setStrokeWidth(1.45f * d);
        elevLinePaint.setStrokeCap(Paint.Cap.ROUND);
        elevLinePaint.setStrokeJoin(Paint.Join.ROUND);

        elevFillPaint.setStyle(Paint.Style.FILL);

        gapPaint.setColor(Color.parseColor("#24FBBF24"));
        gapPaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(LiquidGlass.C_TERTIARY);
        textPaint.setTextSize(10f * d);
        textPaint.setFontFeatureSettings("tnum");

        elevTextPaint.setColor(LiquidGlass.C_ALPINE);
        elevTextPaint.setTextSize(10f * d);
        elevTextPaint.setFontFeatureSettings("tnum");

        legendPaint.setTextSize(10f * d);
        legendPaint.setFontFeatureSettings("tnum");

        zonePaint.setStyle(Paint.Style.FILL);

        zoneLabelPaint.setTextSize(10f * d);
        zoneLabelPaint.setFontFeatureSettings("tnum");

        crosshairPaint.setColor(Color.parseColor("#99FFFFFF"));
        crosshairPaint.setStyle(Paint.Style.STROKE);
        crosshairPaint.setStrokeWidth(1.1f * d);

        dotHaloPaint.setStyle(Paint.Style.FILL);
        dotCorePaint.setStyle(Paint.Style.FILL);

        readoutBgPaint.setColor(Color.parseColor("#E8121622"));
        readoutBgPaint.setStyle(Paint.Style.FILL);

        readoutRimPaint.setColor(Color.parseColor("#4CFFFFFF"));
        readoutRimPaint.setStyle(Paint.Style.STROKE);
        readoutRimPaint.setStrokeWidth(0.9f * d);

        readoutTextPaint.setColor(LiquidGlass.C_TEXT);
        readoutTextPaint.setTextSize(10.5f * d);
        readoutTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        readoutTextPaint.setFontFeatureSettings("tnum");
        readoutTextPaint.setTextAlign(Paint.Align.CENTER);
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
        setTelemetry(bpmPoints, elevPointsM, null, null, null, minElev, maxElev, rideAnalytics);
    }

    public void setTelemetry(
            int[] bpmPoints,
            float[] elevPointsM,
            float[] speedKmh,
            float[] distKm,
            int[] elapsedSec,
            float minElev,
            float maxElev,
            FitHrInjector.RideAnalytics rideAnalytics) {
        this.points = bpmPoints != null ? bpmPoints : new int[0];
        this.elevPoints = elevPointsM != null ? elevPointsM : new float[0];
        this.speedPointsKmh = speedKmh != null ? speedKmh : new float[0];
        this.distPointsKm = distKm != null ? distKm : new float[0];
        this.elapsedPointsSec = elapsedSec != null ? elapsedSec : new int[0];
        this.minElevM = minElev;
        this.maxElevM = maxElev;
        this.analytics = rideAnalytics;
        this.scrubbing = false;
        this.peakHrIndex = findPeakHrIndex(this.points);
        this.peakElevIndex = findPeakElevIndex(this.elevPoints);
        setContentDescription(describe());
        invalidate();
    }

    private String describe() {
        long sum = 0;
        int n = 0, low = Integer.MAX_VALUE;
        for (int v : points) {
            if (!HrAligner.isValidBpm(v)) continue;
            sum += v;
            n++;
            low = Math.min(low, v);
        }
        StringBuilder sb = new StringBuilder("Activity chart. ");
        if (n > 0 && peakHrIndex >= 0) {
            sb.append("Heart rate average ").append(Math.round((double) sum / n)).append(", lowest ").append(low)
                    .append(", highest ").append(points[peakHrIndex]).append(" beats per minute.");
        } else {
            sb.append("No heart rate.");
        }
        if (!Float.isNaN(minElevM) && !Float.isNaN(maxElevM)) {
            sb.append(" Elevation ").append(Math.round(minElevM)).append(" to ")
                    .append(Math.round(maxElevM)).append(" metres.");
        }
        return sb.toString();
    }

    private static int findPeakHrIndex(int[] arr) {
        int best = -1, bestV = 0;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] > bestV) {
                bestV = arr[i];
                best = i;
            }
        }
        return best;
    }

    private static int findPeakElevIndex(float[] arr) {
        int best = -1;
        float bestV = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < arr.length; i++) {
            if (!Float.isNaN(arr[i]) && arr[i] > bestV) {
                bestV = arr[i];
                best = i;
            }
        }
        return best;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!hasValidHr() && !hasValidElevation()) return false;
        int act = ev.getActionMasked();
        switch (act) {
            case MotionEvent.ACTION_DOWN:
                scrubbing = true;
                lastHapticPeakIdx = -1;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                updateScrubFromX(ev.getX());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (scrubbing) {
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    updateScrubFromX(ev.getX());
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (scrubbing) {
                    scrubbing = false;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    invalidate();
                    return true;
                }
                break;
        }
        return super.onTouchEvent(ev);
    }

    private void updateScrubFromX(float x) {
        float norm = (x - lastPlotL) / Math.max(1f, lastPlotW);
        scrubNorm = Math.max(0f, Math.min(1f, norm));
        int hrIdx = points.length > 1 ? Math.round(scrubNorm * (points.length - 1)) : -1;
        int elIdx = elevPoints.length > 1 ? Math.round(scrubNorm * (elevPoints.length - 1)) : -1;
        if ((hrIdx >= 0 && hrIdx == peakHrIndex && lastHapticPeakIdx != hrIdx)
                || (elIdx >= 0 && elIdx == peakElevIndex && lastHapticPeakIdx != (1000 + elIdx))) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            lastHapticPeakIdx = (hrIdx == peakHrIndex) ? hrIdx : (1000 + elIdx);
        }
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
        lastPlotL = padL;
        lastPlotW = cw;

        // Top quiet inline legend (replaced by live floating glass readout pill while scrubbing!)
        float legY = 14f * d;
        if (!scrubbing) {
            if (hasHr) {
                legendPaint.setTextAlign(Paint.Align.LEFT);
                legendPaint.setColor(LiquidGlass.C_PINK);
                canvas.drawText("HR (bpm)", padL, legY, legendPaint);
            }
            if (hasElev) {
                legendPaint.setTextAlign(Paint.Align.RIGHT);
                legendPaint.setColor(LiquidGlass.C_ALPINE);
                canvas.drawText("Elevation (m)", w - padR, legY, legendPaint);
            }
            legendPaint.setTextAlign(Paint.Align.CENTER);
            legendPaint.setColor(Color.parseColor("#7A8499"));
            canvas.drawText("Drag to inspect", w * 0.5f, legY, legendPaint);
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

        // Layer 2.5: Interactive Scrubbing Crosshair + Target Halos + Floating Liquid Glass Readout Pill
        if (scrubbing) {
            float sx = padL + scrubNorm * cw;
            canvas.drawLine(sx, padT, sx, plotBottom, crosshairPaint);

            StringBuilder readout = new StringBuilder();
            if (hasHr && points.length >= 2) {
                int idx = Math.max(0, Math.min(points.length - 1, Math.round(scrubNorm * (points.length - 1))));
                int bpm = points[idx];
                if (bpm > 0) {
                    float norm = (bpm - hrLo) / (float) (hrHi - hrLo);
                    float sy = padT + ch * (1f - Math.max(0f, Math.min(1f, norm)));
                    dotHaloPaint.setColor(Color.parseColor("#55FF4571"));
                    canvas.drawCircle(sx, sy, 7.5f * d, dotHaloPaint);
                    dotCorePaint.setColor(LiquidGlass.C_PINK);
                    canvas.drawCircle(sx, sy, 3.8f * d, dotCorePaint);
                    dotCorePaint.setColor(Color.WHITE);
                    canvas.drawCircle(sx, sy, 1.8f * d, dotCorePaint);
                    readout.append(bpm).append(" bpm");
                }
            }
            if (hasElev && elevPoints.length >= 2) {
                int idx = Math.max(0, Math.min(elevPoints.length - 1, Math.round(scrubNorm * (elevPoints.length - 1))));
                float el = elevPoints[idx];
                if (!Float.isNaN(el)) {
                    float norm = (el - elLo) / (elHi - elLo);
                    float sy = padT + ch * (1f - Math.max(0f, Math.min(1f, norm)));
                    dotHaloPaint.setColor(Color.parseColor("#4454C7FC"));
                    canvas.drawCircle(sx, sy, 6.5f * d, dotHaloPaint);
                    dotCorePaint.setColor(LiquidGlass.C_ALPINE);
                    canvas.drawCircle(sx, sy, 3.2f * d, dotCorePaint);
                    if (readout.length() > 0) readout.append(" · ");
                    readout.append(Math.round(el)).append("m");
                }
            }
            if (speedPointsKmh.length >= 2) {
                int idx = Math.max(0, Math.min(speedPointsKmh.length - 1, Math.round(scrubNorm * (speedPointsKmh.length - 1))));
                float spd = speedPointsKmh[idx];
                if (!Float.isNaN(spd) && spd >= 0f) {
                    if (readout.length() > 0) readout.append(" · ");
                    readout.append(String.format(Locale.US, "%.1f km/h", spd));
                }
            }
            if (distPointsKm.length >= 2) {
                int idx = Math.max(0, Math.min(distPointsKm.length - 1, Math.round(scrubNorm * (distPointsKm.length - 1))));
                float dk = distPointsKm[idx];
                if (!Float.isNaN(dk) && dk >= 0f) {
                    if (readout.length() > 0) readout.append(" · ");
                    readout.append(String.format(Locale.US, "%.1f km", dk));
                }
            }
            if (elapsedPointsSec.length >= 2) {
                int idx = Math.max(0, Math.min(elapsedPointsSec.length - 1, Math.round(scrubNorm * (elapsedPointsSec.length - 1))));
                int sec = Math.max(0, elapsedPointsSec[idx]);
                if (readout.length() > 0) readout.append(" · ");
                int hh = sec / 3600;
                int mm = (sec % 3600) / 60;
                int ss = sec % 60;
                readout.append(hh > 0
                        ? String.format(Locale.US, "%d:%02d:%02d", hh, mm, ss)
                        : String.format(Locale.US, "%d:%02d", mm, ss));
            }
            if (readout.length() > 0) {
                String txt = readout.toString();
                float tw = readoutTextPaint.measureText(txt);
                float pillW = tw + 18f * d;
                float pillH = 20f * d;
                float cx = Math.max(8f * d + pillW * 0.5f, Math.min(w - 8f * d - pillW * 0.5f, sx));
                readoutRect.set(cx - pillW * 0.5f, 2f * d, cx + pillW * 0.5f, 2f * d + pillH);
                canvas.drawRoundRect(readoutRect, pillH * 0.5f, pillH * 0.5f, readoutBgPaint);
                canvas.drawRoundRect(readoutRect, pillH * 0.5f, pillH * 0.5f, readoutRimPaint);
                canvas.drawText(txt, cx, readoutRect.top + 13.8f * d, readoutTextPaint);
            }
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
