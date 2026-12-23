package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import java.util.Calendar;

/**
 * Compact 7-day cycling volume capsule bar chart for the Cloud -> Training glass card.
 * Draws glowing Alpine-to-Coral gradient bars for active days and crisp tabular weekday labels.
 */
public final class WeeklyBarsView extends View {

    private static final String[] DOW_LETTERS = {"S", "M", "T", "W", "T", "F", "S"};

    private float[] dailyKm = new float[7];
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lblPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF barRect = new RectF();

    public WeeklyBarsView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;

        trackPaint.setColor(Color.parseColor("#18FFFFFF"));
        trackPaint.setStyle(Paint.Style.FILL);

        barPaint.setStyle(Paint.Style.FILL);

        lblPaint.setTextSize(10.5f * d);
        lblPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        lblPaint.setTextAlign(Paint.Align.CENTER);

        valPaint.setTextSize(9.5f * d);
        valPaint.setColor(LiquidGlass.C_SECONDARY);
        valPaint.setFontFeatureSettings("tnum");
        valPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setDailyKm(float[] km7) {
        if (km7 != null && km7.length == 7) {
            this.dailyKm = km7.clone();
        } else {
            this.dailyKm = new float[7];
        }
        String[] names = new java.text.DateFormatSymbols(java.util.Locale.US).getWeekdays(); // 1=Sunday
        int today = Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1;
        StringBuilder sb = new StringBuilder("Last 7 days:");
        for (int i = 0; i < 7; i++) {
            sb.append(i == 0 ? " " : ", ").append(names[(today - (6 - i) + 7) % 7 + 1])
                    .append(String.format(java.util.Locale.US, " %.0f km", this.dailyKm[i]));
        }
        setContentDescription(sb);
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = LiquidGlass.dp(getContext(), 78);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float d = getResources().getDisplayMetrics().density;
        float maxKm = 10f;
        for (float v : dailyKm) {
            if (v > maxKm) maxKm = v;
        }

        float padX = 6f * d;
        float topY = 14f * d;
        float botY = h - 20f * d;
        float chartH = Math.max(10f * d, botY - topY);
        float colW = (w - padX * 2f) / 7f;
        float barW = Math.min(18f * d, colW * 0.44f);
        float rad = barW * 0.5f;

        Calendar cal = Calendar.getInstance();
        int todayDow = cal.get(Calendar.DAY_OF_WEEK) - 1; // 0=Sun..6=Sat

        barPaint.setShader(new LinearGradient(
                0f, topY, 0f, botY,
                LiquidGlass.C_CORAL_START, LiquidGlass.C_ALPINE, Shader.TileMode.CLAMP));

        for (int i = 0; i < 7; i++) {
            float cx = padX + colW * (i + 0.5f);
            float left = cx - barW * 0.5f;
            float right = cx + barW * 0.5f;

            // Background frosted track pill
            barRect.set(left, topY, right, botY);
            canvas.drawRoundRect(barRect, rad, rad, trackPaint);

            float km = dailyKm[i];
            if (km > 0.05f) {
                float frac = Math.max(0.14f, Math.min(1f, km / maxKm));
                float fillTop = botY - chartH * frac;
                barRect.set(left, fillTop, right, botY);
                canvas.drawRoundRect(barRect, rad, rad, barPaint);
                canvas.drawText(String.format(java.util.Locale.US, "%.0f", km), cx, fillTop - 3.5f * d, valPaint);
            }

            int dow = (todayDow - (6 - i) + 7) % 7;
            lblPaint.setColor(i == 6 ? LiquidGlass.C_TEXT : LiquidGlass.C_TERTIARY);
            canvas.drawText(DOW_LETTERS[dow], cx, h - 4f * d, lblPaint);
        }
    }
}
