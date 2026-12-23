package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.HapticFeedbackConstants;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Interactive Liquid Glass dual-handle visual trim slider for slicing .fit start/end tails
 * (e.g., forgotten-to-stop car rides > 55 km/h or long warm-up/cool-down pauses).
 * Highlights > 55 km/h segments in coral-red and provides generous touch hit targets.
 */
public final class FitTrimSliderView extends View {

    public interface OnRangeChangedListener {
        void onRangeChanged(int startIdx, int endIdx);
    }

    private float[] speedKmh = new float[0];
    private float[] elevM = new float[0];
    private int totalRecords = 0;
    private int startIdx = 0;
    private int endIdx = 0;
    private int activeThumb = 0; // 0 = none, 1 = start, 2 = end
    private OnRangeChangedListener listener;

    private final Paint elevFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint speedStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint carSpikePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimMask = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selectionRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbGrip = new Paint(Paint.ANTI_ALIAS_FLAG);

    public FitTrimSliderView(Context ctx) {
        super(ctx);
        speedStroke.setStyle(Paint.Style.STROKE);
        speedStroke.setStrokeWidth(dp(2.0f));
        speedStroke.setStrokeCap(Paint.Cap.ROUND);
        speedStroke.setColor(LiquidGlass.C_ALPINE);

        carSpikePaint.setStyle(Paint.Style.STROKE);
        carSpikePaint.setStrokeWidth(dp(2.6f));
        carSpikePaint.setStrokeCap(Paint.Cap.ROUND);
        carSpikePaint.setColor(LiquidGlass.C_RED);

        dimMask.setColor(Color.parseColor("#B0040508"));

        selectionRim.setStyle(Paint.Style.STROKE);
        selectionRim.setStrokeWidth(dp(1.8f));
        selectionRim.setColor(LiquidGlass.C_CORAL_START);

        thumbFill.setColor(Color.WHITE);
        thumbGrip.setColor(Color.parseColor("#33080A0F"));
        thumbGrip.setStrokeWidth(dp(1.5f));
        thumbGrip.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setData(float[] speedSparkKmh, float[] elevSparkM, int totalRecordCount,
                        int initialStartIdx, int initialEndIdx) {
        this.speedKmh = speedSparkKmh != null ? speedSparkKmh : new float[0];
        this.elevM = elevSparkM != null ? elevSparkM : new float[0];
        this.totalRecords = Math.max(10, totalRecordCount);
        this.startIdx = Math.max(0, Math.min(initialStartIdx, totalRecords - 6));
        this.endIdx = Math.max(this.startIdx + 5, Math.min(initialEndIdx, totalRecords - 1));
        describe();
        invalidate();
    }

    public void setOnRangeChangedListener(OnRangeChangedListener l) {
        this.listener = l;
    }

    public int getStartIdx() { return startIdx; }
    public int getEndIdx() { return endIdx; }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, (int) dp(126f));
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth();
        float h = getHeight();
        float padX = dp(18f);
        float padY = dp(12f);
        float cw = w - padX * 2f;
        float ch = h - padY * 2f;
        if (cw <= 10f || ch <= 10f) return;

        // 1. Subtle elevation silhouette backdrop
        if (elevM.length >= 2) {
            float minE = Float.POSITIVE_INFINITY, maxE = Float.NEGATIVE_INFINITY;
            for (float v : elevM) {
                if (!Float.isNaN(v)) {
                    if (v < minE) minE = v;
                    if (v > maxE) maxE = v;
                }
            }
            if (maxE > minE) {
                float span = Math.max(5f, maxE - minE);
                Path ep = new Path();
                boolean started = false;
                float firstX = padX, lastX = padX;
                for (int i = 0; i < elevM.length; i++) {
                    if (Float.isNaN(elevM[i])) continue;
                    float x = padX + (cw * i / (elevM.length - 1));
                    float y = padY + ch - ((elevM[i] - minE) / span) * (ch * 0.65f);
                    if (!started) { ep.moveTo(x, y); firstX = x; started = true; }
                    else ep.lineTo(x, y);
                    lastX = x;
                }
                if (started) {
                    ep.lineTo(lastX, padY + ch);
                    ep.lineTo(firstX, padY + ch);
                    ep.close();
                    elevFill.setShader(new LinearGradient(0f, padY, 0f, padY + ch,
                            Color.parseColor("#3538BDF8"), Color.parseColor("#0438BDF8"), Shader.TileMode.CLAMP));
                    c.drawPath(ep, elevFill);
                }
            }
        }

        // 2. Speed curve (normal cycling speed in Alpine blue, > 55 km/h car spikes in Coral Red)
        if (speedKmh.length >= 2) {
            float maxS = 45f;
            for (float v : speedKmh) {
                if (!Float.isNaN(v) && v > maxS) maxS = Math.min(110f, v);
            }
            float prevX = Float.NaN, prevY = Float.NaN, prevS = 0f;
            for (int i = 0; i < speedKmh.length; i++) {
                float s = speedKmh[i];
                if (Float.isNaN(s)) { prevX = Float.NaN; continue; }
                float x = padX + (cw * i / (speedKmh.length - 1));
                float y = padY + ch - Math.min(1f, Math.max(0f, s / maxS)) * (ch * 0.85f);
                if (!Float.isNaN(prevX)) {
                    boolean car = (s >= 55f || prevS >= 55f);
                    c.drawLine(prevX, prevY, x, y, car ? carSpikePaint : speedStroke);
                }
                prevX = x; prevY = y; prevS = s;
            }
        }

        // 3. Dim trimmed left & right regions
        float xStart = padX + cw * (startIdx / (float) Math.max(1, totalRecords - 1));
        float xEnd = padX + cw * (endIdx / (float) Math.max(1, totalRecords - 1));
        if (xStart > padX) {
            c.drawRoundRect(new RectF(padX, padY, xStart, padY + ch), dp(8f), dp(8f), dimMask);
        }
        if (xEnd < padX + cw) {
            c.drawRoundRect(new RectF(xEnd, padY, padX + cw, padY + ch), dp(8f), dp(8f), dimMask);
        }

        // 4. Active kept selection frame
        RectF selRect = new RectF(xStart, padY, xEnd, padY + ch);
        c.drawRoundRect(selRect, dp(10f), dp(10f), selectionRim);

        // 5. Tactile Frosted Pill Handles (Start & End)
        drawHandle(c, xStart, padY, ch, activeThumb == 1);
        drawHandle(c, xEnd, padY, ch, activeThumb == 2);
    }

    private void drawHandle(Canvas c, float cx, float top, float ch, boolean active) {
        float hw = dp(active ? 10.5f : 8.5f);
        float hh = dp(active ? 34f : 28f);
        float cy = top + ch * 0.5f;
        RectF r = new RectF(cx - hw, cy - hh * 0.5f, cx + hw, cy + hh * 0.5f);
        thumbFill.setColor(active ? LiquidGlass.C_CORAL_START : Color.WHITE);
        c.drawRoundRect(r, hw, hw, thumbFill);
        thumbGrip.setColor(active ? Color.WHITE : Color.parseColor("#55080A0F"));
        c.drawLine(cx, cy - dp(6f), cx, cy + dp(6f), thumbGrip);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        float w = getWidth();
        float padX = dp(18f);
        float cw = w - padX * 2f;
        if (cw <= 10f || totalRecords < 10) return false;

        float xStart = padX + cw * (startIdx / (float) (totalRecords - 1));
        float xEnd = padX + cw * (endIdx / (float) (totalRecords - 1));
        float x = ev.getX();

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                float dStart = Math.abs(x - xStart);
                float dEnd = Math.abs(x - xEnd);
                activeThumb = (dStart <= dEnd) ? 1 : 2;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                updateFromX(x, padX, cw);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (activeThumb != 0) {
                    updateFromX(x, padX, cw);
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                activeThumb = 0;
                invalidate();
                return true;
        }
        return super.onTouchEvent(ev);
    }

    private void updateFromX(float x, float padX, float cw) {
        float frac = Math.max(0f, Math.min(1f, (x - padX) / cw));
        int idx = Math.round(frac * (totalRecords - 1));
        int minGap = Math.max(5, totalRecords / 25);
        moveThumb(activeThumb, idx, minGap);
    }

    private void moveThumb(int thumb, int idx, int minGap) {
        int prevS = startIdx, prevE = endIdx;
        if (thumb == 1) {
            startIdx = Math.max(0, Math.min(idx, endIdx - minGap));
        } else if (thumb == 2) {
            endIdx = Math.min(totalRecords - 1, Math.max(idx, startIdx + minGap));
        }
        if (startIdx != prevS || endIdx != prevE) {
            describe();
            invalidate();
            if (listener != null) listener.onRangeChanged(startIdx, endIdx);
        }
    }

    // Screen readers can't drag the two handles, so they get "start later / earlier" style actions instead.

    private void describe() {
        int last = Math.max(1, totalRecords - 1);
        setContentDescription("Trim. Keeping from " + Math.round(100f * startIdx / last) + " to "
                + Math.round(100f * endIdx / last) + " percent of the activity");
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.a11y_start_later, "Start later"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.a11y_start_earlier, "Start earlier"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.a11y_end_earlier, "End earlier"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.a11y_end_later, "End later"));
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle args) {
        int step = Math.max(1, totalRecords / 50);
        int minGap = Math.max(5, totalRecords / 25);
        if (action == R.id.a11y_start_later) moveThumb(1, startIdx + step, minGap);
        else if (action == R.id.a11y_start_earlier) moveThumb(1, startIdx - step, minGap);
        else if (action == R.id.a11y_end_earlier) moveThumb(2, endIdx - step, minGap);
        else if (action == R.id.a11y_end_later) moveThumb(2, endIdx + step, minGap);
        else return super.performAccessibilityAction(action, args);
        return true;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
