package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;

/**
 * Luma iOS / Apple Liquid Glass floating bottom capsule tab bar:
 *   - Frosted translucent charcoal capsule with crisp 1px top-lit glass rim & soft depth shadow
 *   - Sliding translucent pill indicator driven 1:1 by continuous swipe progress (0..2)
 *   - Hand-crafted mathematical Canvas vector icons (zero Unicode emoji/slop)
 *   - Continuous color & subtle micro-scale interpolation synchronized to finger position
 *   - Instant pointer-down haptic & press feedback with >= 54dp hit targets.
 */
public final class AppleFloatingTabBar extends View {

    public interface OnTabSelectedListener {
        void onTabSelected(int index);
    }

    static final String[] LABELS = {"Pulse", "Ride", "Studio"};
    private static final int TAB_COUNT = 3;
    private static final int BADGE_TAB = 1;
    private final View[] hotspots = new View[TAB_COUNT];

    private static final int C_BAR_FILL_TOP = Color.parseColor("#F2171C28");
    private static final int C_BAR_FILL_BOT = Color.parseColor("#EC0D1018");
    private static final int C_BAR_RIM = Color.parseColor("#44FFFFFF");
    private static final int C_PILL_FILL_TOP = Color.parseColor("#38FFFFFF");
    private static final int C_PILL_FILL_BOT = Color.parseColor("#18FFFFFF");
    private static final int C_PILL_RIM = Color.parseColor("#44FFFFFF");
    private static final int C_ACTIVE = Color.parseColor("#FFFFFF");
    private static final int C_INACTIVE = Color.parseColor("#8D98AE");
    private static final int C_BADGE = Color.parseColor("#FF5A1F");

    private final Paint barOuterShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barSheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF outerRect = new RectF();
    private final RectF barRect = new RectF();
    private final RectF pillRect = new RectF();
    private final RectF arcRect = new RectF();
    private final Path barClipPath = new Path();
    private final Path vectorPath = new Path();

    private float scrollProgress = 0f; // continuous 0.0 .. 2.0
    private int pressedIndex = -1;
    private boolean showSyncBadge = false;
    private OnTabSelectedListener listener;

    public AppleFloatingTabBar(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;

        barOuterShadowPaint.setColor(Color.parseColor("#A8000000"));
        barOuterShadowPaint.setStyle(Paint.Style.STROKE);
        barOuterShadowPaint.setStrokeWidth(1.6f * d);

        barFillPaint.setColor(C_BAR_FILL_TOP);
        barFillPaint.setStyle(Paint.Style.FILL);
        barSheenPaint.setStyle(Paint.Style.FILL);
        // Keep 100% hardware-accelerated for silky 120Hz swipe tracking & lowest GPU battery usage

        barRimPaint.setColor(C_BAR_RIM);
        barRimPaint.setStyle(Paint.Style.STROKE);
        barRimPaint.setStrokeWidth(1.0f * d);

        pillFillPaint.setColor(C_PILL_FILL_TOP);
        pillFillPaint.setStyle(Paint.Style.FILL);

        pillRimPaint.setColor(C_PILL_RIM);
        pillRimPaint.setStyle(Paint.Style.STROKE);
        pillRimPaint.setStrokeWidth(0.9f * d);

        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);

        labelPaint.setTextSize(10.5f * d);
        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        labelPaint.setTextAlign(Paint.Align.CENTER);

        badgePaint.setColor(C_BADGE);
        badgePaint.setStyle(Paint.Style.FILL);
    }

    public void setOnTabSelectedListener(OnTabSelectedListener listener) {
        this.listener = listener;
    }

    /** The bar is one drawing, so give screen readers one spot per tab, in a row laid over it. */
    LinearLayout createScreenReaderRow() {
        LinearLayout row = new LinearLayout(getContext());
        int padX = Math.round(16f * getResources().getDisplayMetrics().density);
        row.setPadding(padX, 0, padX, 0);
        for (int i = 0; i < TAB_COUNT; i++) {
            final int idx = i;
            hotspots[i] = new View(getContext());
            A11y.hotspot(hotspots[i], LABELS[i], () -> {
                if (listener != null) listener.onTabSelected(idx);
            });
            row.addView(hotspots[i], new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        }
        syncHotspots();
        return row;
    }

    private void syncHotspots() {
        int current = Math.round(scrollProgress);
        for (int i = 0; i < TAB_COUNT; i++) {
            if (hotspots[i] == null) continue;
            if (hotspots[i].isSelected() != (i == current)) hotspots[i].setSelected(i == current);
            String label = LABELS[i] + " tab" + (i == BADGE_TAB && showSyncBadge ? ", ride waiting" : "");
            if (!label.contentEquals(hotspots[i].getContentDescription())) hotspots[i].setContentDescription(label);
        }
    }

    public void setScrollProgress(float progress) {
        float clamped = Math.max(-0.22f, Math.min(TAB_COUNT - 1 + 0.22f, progress));
        if (Math.abs(clamped - this.scrollProgress) > 0.0005f) {
            this.scrollProgress = clamped;
            syncHotspots();
            invalidate();
        }
    }

    public void setShowSyncBadge(boolean show) {
        if (this.showSyncBadge != show) {
            this.showSyncBadge = show;
            syncHotspots();
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float d = getResources().getDisplayMetrics().density;
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = Math.round(66f * d);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float d = getResources().getDisplayMetrics().density;
        float barTop = 4f * d;
        float barH = 58f * d;
        // Multi-layer Liquid Glass shaders (computed once per resize, zero per-frame allocations)
        barFillPaint.setShader(new LinearGradient(
                0f, barTop, 0f, barTop + barH,
                C_BAR_FILL_TOP, C_BAR_FILL_BOT, Shader.TileMode.CLAMP));
        barSheenPaint.setShader(new LinearGradient(
                0f, barTop, 0f, barTop + barH * 0.48f,
                Color.parseColor("#24FFFFFF"), Color.TRANSPARENT, Shader.TileMode.CLAMP));
        barRimPaint.setShader(new LinearGradient(
                0f, barTop, 0f, barTop + barH,
                new int[]{Color.parseColor("#58FFFFFF"), Color.parseColor("#1CFFFFFF"), Color.parseColor("#2AFFFFFF")},
                new float[]{0f, 0.50f, 1f},
                Shader.TileMode.CLAMP));
        pillFillPaint.setShader(new LinearGradient(
                0f, barTop + 5f * d, 0f, barTop + barH - 5f * d,
                C_PILL_FILL_TOP, C_PILL_FILL_BOT, Shader.TileMode.CLAMP));
        pillRimPaint.setShader(new LinearGradient(
                0f, barTop + 5f * d, 0f, barTop + barH - 5f * d,
                new int[]{Color.parseColor("#54FFFFFF"), Color.parseColor("#14FFFFFF"), Color.parseColor("#28FFFFFF")},
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP));
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        float w = getWidth();
        if (w <= 0) return false;
        float d = getResources().getDisplayMetrics().density;
        float padX = 16f * d;
        float innerW = Math.max(1f, w - padX * 2f);
        float relX = ev.getX() - padX;
        int idx = Math.max(0, Math.min(TAB_COUNT - 1, (int) (relX / (innerW / TAB_COUNT))));

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressedIndex = idx;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (ev.getY() < -14f * d || ev.getY() > getHeight() + 14f * d) {
                    if (pressedIndex != -1) {
                        pressedIndex = -1;
                        invalidate();
                    }
                } else if (pressedIndex != idx) {
                    pressedIndex = idx;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
                int commit = pressedIndex;
                pressedIndex = -1;
                invalidate();
                if (commit >= 0 && commit < TAB_COUNT && listener != null) {
                    listener.onTabSelected(commit);
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                pressedIndex = -1;
                invalidate();
                return true;
        }
        return super.onTouchEvent(ev);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float d = getResources().getDisplayMetrics().density;
        float insetX = 16f * d;
        float barH = 58f * d;
        float barTop = 4f * d;
        float barRadius = barH * 0.5f;

        barRect.set(insetX, barTop, w - insetX, barTop + barH);
        outerRect.set(barRect.left - 0.8f * d, barRect.top - 0.8f * d, barRect.right + 0.8f * d, barRect.bottom + 0.8f * d);

        // 1. Subtle dark separation halo + Floating Liquid Glass Capsule + Top Specular Sheen + Refractive Rim
        canvas.drawRoundRect(outerRect, barRadius + 0.8f * d, barRadius + 0.8f * d, barOuterShadowPaint);
        canvas.drawRoundRect(barRect, barRadius, barRadius, barFillPaint);
        canvas.save();
        barClipPath.reset();
        barClipPath.addRoundRect(barRect, barRadius, barRadius, Path.Direction.CW);
        canvas.clipPath(barClipPath);
        canvas.drawRect(barRect.left, barRect.top, barRect.right, barRect.top + barH * 0.48f, barSheenPaint);
        canvas.restore();
        canvas.drawRoundRect(barRect, barRadius, barRadius, barRimPaint);

        // 2. Liquid Sliding Active Pill Indicator (1:1 synced to scrollProgress!)
        float innerPad = 5f * d;
        float trackL = barRect.left + innerPad;
        float trackR = barRect.right - innerPad;
        float slotW = (trackR - trackL) / TAB_COUNT;

        // Subtle organic stretch when sliding between tabs (liquid glass feel!)
        float frac = Math.abs(scrollProgress - Math.round(scrollProgress));
        float stretch = (float) Math.sin(frac * Math.PI) * 5f * d;
        float pillCenter = trackL + (scrollProgress + 0.5f) * slotW;
        float halfPillW = (slotW * 0.5f) + stretch;
        float pillL = Math.max(trackL, pillCenter - halfPillW);
        float pillR = Math.min(trackR, pillCenter + halfPillW);
        float pillT = barRect.top + innerPad;
        float pillB = barRect.bottom - innerPad;
        float pillRadius = (pillB - pillT) * 0.5f;

        pillRect.set(pillL, pillT, pillR, pillB);
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillFillPaint);
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillRimPaint);

        // 3. Custom Vector Icons + Labels with Continuous Color & Scale Interpolation
        for (int i = 0; i < TAB_COUNT; i++) {
            float cx = trackL + (i + 0.5f) * slotW;
            float dist = Math.min(1f, Math.abs(scrollProgress - i));
            float activeAmt = 1f - dist; // 1.0 when active, 0.0 when inactive
            int color = blendColor(C_INACTIVE, C_ACTIVE, activeAmt);

            float pressScale = (pressedIndex == i) ? 0.90f : 1.0f;
            float iconScale = (0.96f + 0.06f * activeAmt) * pressScale;

            canvas.save();
            float iconCy = barTop + 20f * d;
            canvas.translate(cx, iconCy);
            canvas.scale(iconScale, iconScale);
            iconPaint.setColor(color);
            iconPaint.setStrokeWidth((1.75f + 0.25f * activeAmt) * d);
            drawTabIcon(canvas, i, d);
            canvas.restore();

            // Subtle notification dot on Ride tab when a merged ride is ready to upload
            if (i == 1 && showSyncBadge) {
                canvas.drawCircle(cx + 12f * d, barTop + 12.5f * d, 3.2f * d, badgePaint);
            }

            labelPaint.setColor(color);
            canvas.drawText(LABELS[i], cx, barTop + 44.5f * d, labelPaint);
        }
    }

    /**
     * Minimalist Apple SF-Symbols-inspired vector glyphs drawn purely via Canvas primitives:
     *   0 = Pulse  (anatomical heart outline)
     *   1 = Ride   (Apple Fitness telemetry pulse waveform)
     *   2 = Studio (round watchface bezel with 10:10 hands & designer sparkle)
     */
    private void drawTabIcon(Canvas canvas, int tabIndex, float d) {
        vectorPath.reset();
        if (tabIndex == 0) {
            // Pulse: minimalist anatomical heart silhouette
            vectorPath.moveTo(0f, 7.2f * d);
            vectorPath.cubicTo(-8.8f * d, 1.8f * d, -9.2f * d, -5.6f * d, -4.4f * d, -6.6f * d);
            vectorPath.cubicTo(-1.8f * d, -7.2f * d, -0.4f * d, -4.6f * d, 0f, -3.2f * d);
            vectorPath.cubicTo(0.4f * d, -4.6f * d, 1.8f * d, -7.2f * d, 4.4f * d, -6.6f * d);
            vectorPath.cubicTo(9.2f * d, -5.6f * d, 8.8f * d, 1.8f * d, 0f, 7.2f * d);
            canvas.drawPath(vectorPath, iconPaint);
        } else if (tabIndex == 1) {
            // Ride: clean Apple Fitness telemetry pulse waveform
            vectorPath.moveTo(-9.5f * d, 1.0f * d);
            vectorPath.lineTo(-5.2f * d, 1.0f * d);
            vectorPath.lineTo(-2.6f * d, -6.5f * d);
            vectorPath.lineTo(1.4f * d, 6.5f * d);
            vectorPath.lineTo(4.5f * d, -2.2f * d);
            vectorPath.lineTo(6.4f * d, 1.0f * d);
            vectorPath.lineTo(9.5f * d, 1.0f * d);
            canvas.drawPath(vectorPath, iconPaint);
        } else {
            // Studio: minimalist Watch 4S dial bezel + 10:10 hands + designer sparkle
            float r = 7.1f * d;
            canvas.drawCircle(0f, 0f, r, iconPaint);
            vectorPath.moveTo(-3.3f * d, -2.5f * d);
            vectorPath.lineTo(0f, 0.3f * d);
            vectorPath.lineTo(3.7f * d, -3.1f * d);
            canvas.drawPath(vectorPath, iconPaint);
            canvas.drawPoint(7.4f * d, -6.8f * d, iconPaint);
        }
    }

    private static int blendColor(int c0, int c1, float t) {
        float f = Math.max(0f, Math.min(1f, t));
        int a = (int) (Color.alpha(c0) + (Color.alpha(c1) - Color.alpha(c0)) * f);
        int r = (int) (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * f);
        int g = (int) (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * f);
        int b = (int) (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * f);
        return Color.argb(a, r, g, b);
    }
}
