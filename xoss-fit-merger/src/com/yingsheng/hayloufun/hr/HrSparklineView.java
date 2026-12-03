package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/**
 * Compact dark-mode Heart Rate sparkline preview rendered before Strava upload.
 */
public final class HrSparklineView extends View {

    private int[] points = new int[0];
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gapPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();

    public HrSparklineView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        gridPaint.setColor(Color.parseColor("#2A3140"));
        gridPaint.setStrokeWidth(1f * d);

        linePaint.setColor(Color.parseColor("#FF4D5A"));
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2.2f * d);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        fillPaint.setStyle(Paint.Style.FILL);

        gapPaint.setColor(Color.parseColor("#33FF9800"));
        gapPaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(Color.parseColor("#8A94A6"));
        textPaint.setTextSize(10f * d);
    }

    public void setPoints(int[] bpmPoints) {
        this.points = bpmPoints != null ? bpmPoints : new int[0];
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float d = getResources().getDisplayMetrics().density;
        float padL = 32f * d;
        float padR = 8f * d;
        float padT = 12f * d;
        float padB = 12f * d;
        float cw = Math.max(1f, w - padL - padR);
        float ch = Math.max(1f, h - padT - padB);

        if (points.length < 2) {
            textPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("No aligned HR samples yet", w * 0.5f, h * 0.5f + 4f * d, textPaint);
            return;
        }

        int min = Integer.MAX_VALUE;
        int max = 0;
        for (int p : points) {
            if (p > 0) {
                if (p < min) min = p;
                if (p > max) max = p;
            }
        }
        if (max <= 0) {
            textPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("0% overlap — adjust clock offset or pick another Watch 4S session", w * 0.5f, h * 0.5f + 4f * d, textPaint);
            return;
        }
        int lo = Math.max(40, ((min - 10) / 10) * 10);
        int hi = Math.min(220, ((max + 15) / 10) * 10);
        if (hi - lo < 20) hi = lo + 20;

        textPaint.setTextAlign(Paint.Align.LEFT);
        for (int g = 0; g <= 2; g++) {
            float frac = g / 2f;
            float y = padT + ch * (1f - frac);
            canvas.drawLine(padL, y, w - padR, y, gridPaint);
            int labelBpm = Math.round(lo + (hi - lo) * frac);
            canvas.drawText(String.valueOf(labelBpm), 4f * d, y + 3.5f * d, textPaint);
        }

        fillPaint.setShader(new LinearGradient(
                0f, padT, 0f, padT + ch,
                Color.parseColor("#55FF4D5A"), Color.parseColor("#00FF4D5A"),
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
                canvas.drawRect(Math.max(padL, x - stepX * 0.5f), padT, Math.min(w - padR, x + stepX * 0.5f), padT + ch, gapPaint);
                if (inSeg) {
                    fillPath.lineTo(lastX, padT + ch);
                    fillPath.lineTo(segStartX, padT + ch);
                    fillPath.close();
                    inSeg = false;
                }
                continue;
            }
            float norm = (bpm - lo) / (float) (hi - lo);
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
            fillPath.lineTo(lastX, padT + ch);
            fillPath.lineTo(segStartX, padT + ch);
            fillPath.close();
        }
        canvas.drawPath(fillPath, fillPaint);
        canvas.drawPath(linePath, linePaint);
    }
}
