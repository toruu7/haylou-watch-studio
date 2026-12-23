package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Curated Apple Liquid Glass / Luma Obsidian dark design system primitives:
 *   - Intentional dark obsidian-slate palette with restrained sunset-coral & alpine-cyan accents
 *   - Translucent multi-stop glass surfaces with directional top-lit specular rims & inner sheen
 *   - 100% GPU hardware-accelerated Canvas drawables (zero software-layer battery overhead).
 */
public final class LiquidGlass {

    // Core Obsidian & Frosted Glass Palette
    public static final int C_BG_OLED = Color.parseColor("#040508");
    public static final int C_TEXT = Color.parseColor("#F8FAFC");
    public static final int C_SECONDARY = Color.parseColor("#B6C0D2");
    public static final int C_TERTIARY = Color.parseColor("#838EA3");
    public static final int C_DIVIDER = Color.parseColor("#18FFFFFF");

    // Luminous Accents (Restrained Sunset Coral + Alpine Sky + Emerald + Rose)
    public static final int C_CORAL_START = Color.parseColor("#FF7336");
    public static final int C_CORAL_END = Color.parseColor("#E84710");
    public static final int C_ACCENT = Color.parseColor("#FF5A1F");
    public static final int C_ALPINE = Color.parseColor("#54C7FC");
    public static final int C_BLUE = Color.parseColor("#3B9EFF");
    public static final int C_GREEN = Color.parseColor("#34D399");
    public static final int C_AMBER = Color.parseColor("#FBBF24");
    public static final int C_PINK = Color.parseColor("#FF4571");
    public static final int C_RED = Color.parseColor("#FF5252");

    // Glass Surface Tokens
    public static final int C_GLASS_TOP = Color.parseColor("#C21A1E2B");
    public static final int C_GLASS_BOT = Color.parseColor("#9C10131C");
    public static final int C_GLASS_DEEP_TOP = Color.parseColor("#B810131C");
    public static final int C_GLASS_DEEP_BOT = Color.parseColor("#A40A0C12");
    public static final int C_SHEET_TOP = Color.parseColor("#F21A1F2C");
    public static final int C_SHEET_BOT = Color.parseColor("#FA0E1119");

    private static final DecelerateInterpolator EASE_OUT = new DecelerateInterpolator(2.2f);

    private LiquidGlass() {}

    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public static float dpf(Context ctx, float v) {
        return v * ctx.getResources().getDisplayMetrics().density;
    }

    public static int hairlinePx(Context ctx) {
        return Math.max(1, Math.round(0.75f * ctx.getResources().getDisplayMetrics().density));
    }

    /** Standard frosted liquid glass card surface with top sheen and refractive directional rim. */
    public static Drawable card(Context ctx, float radiusDp) {
        return new GlassSurfaceDrawable(
                dpf(ctx, radiusDp),
                C_GLASS_TOP, C_GLASS_BOT,
                Color.parseColor("#44FFFFFF"), Color.parseColor("#12FFFFFF"), Color.parseColor("#22FFFFFF"),
                Color.parseColor("#1DFFFFFF"),
                dpf(ctx, 1.0f), true, false);
    }

    /** Deeper recessed glass well (chart canvas, segmented control track, text input). */
    public static Drawable well(Context ctx, float radiusDp) {
        return new GlassSurfaceDrawable(
                dpf(ctx, radiusDp),
                C_GLASS_DEEP_TOP, C_GLASS_DEEP_BOT,
                Color.parseColor("#24FFFFFF"), Color.parseColor("#0DFFFFFF"), Color.parseColor("#14FFFFFF"),
                Color.parseColor("#0CFFFFFF"),
                dpf(ctx, 0.85f), false, false);
    }

    /** Luminous monochrome ivory-white Liquid Glass primary pill (high contrast black text). */
    public static Drawable whitePill(Context ctx, float radiusDp) {
        return new GlassSurfaceDrawable(
                dpf(ctx, radiusDp),
                Color.parseColor("#FFFFFF"), Color.parseColor("#E3E9F4"),
                Color.parseColor("#99FFFFFF"), Color.parseColor("#33FFFFFF"), Color.parseColor("#22FFFFFF"),
                Color.parseColor("#40FFFFFF"),
                dpf(ctx, 0.9f), false, false);
    }

    /** Frosted translucent secondary pill / chip. */
    public static Drawable frostedPill(Context ctx, float radiusDp) {
        return new GlassSurfaceDrawable(
                dpf(ctx, radiusDp),
                Color.parseColor("#30FFFFFF"), Color.parseColor("#18FFFFFF"),
                Color.parseColor("#48FFFFFF"), Color.parseColor("#18FFFFFF"), Color.parseColor("#26FFFFFF"),
                Color.parseColor("#1AFFFFFF"),
                dpf(ctx, 0.9f), false, false);
    }

    /** Active selected chip/segment inside a glass well. */
    public static Drawable activeChip(Context ctx, float radiusDp) {
        return new GlassSurfaceDrawable(
                dpf(ctx, radiusDp),
                Color.parseColor("#42FFFFFF"), Color.parseColor("#24FFFFFF"),
                Color.parseColor("#5CFFFFFF"), Color.parseColor("#1EFFFFFF"), Color.parseColor("#2EFFFFFF"),
                Color.parseColor("#22FFFFFF"),
                dpf(ctx, 0.9f), false, false);
    }

    /** Luminous Sunset Coral gradient CTA (reserved for Strava Upload & Ready Banner). */
    public static Drawable coralGradient(Context ctx, float radiusDp) {
        return new GlassSurfaceDrawable(
                dpf(ctx, radiusDp),
                C_CORAL_START, C_CORAL_END,
                Color.parseColor("#75FFFFFF"), Color.parseColor("#22FFFFFF"), Color.parseColor("#2EFFFFFF"),
                Color.parseColor("#2EFFFFFF"),
                dpf(ctx, 1.0f), true, false);
    }

    /** Luminous Alpine-Emerald gradient CTA (e.g. Open on Strava / Share Card). */
    public static Drawable tintedGlass(Context ctx, int topColor, int botColor, int rimTop, float radiusDp) {
        return new GlassSurfaceDrawable(
                dpf(ctx, radiusDp),
                topColor, botColor,
                rimTop, Color.parseColor("#14FFFFFF"), Color.parseColor("#22FFFFFF"),
                Color.parseColor("#1CFFFFFF"),
                dpf(ctx, 0.95f), true, false);
    }

    /** Top-rounded frosted glass modal sheet surface. */
    public static Drawable bottomSheetSurface(Context ctx, float topRadiusDp) {
        return new GlassSurfaceDrawable(
                dpf(ctx, topRadiusDp),
                C_SHEET_TOP, C_SHEET_BOT,
                Color.parseColor("#54FFFFFF"), Color.parseColor("#1AFFFFFF"), Color.parseColor("#08FFFFFF"),
                Color.parseColor("#20FFFFFF"),
                dpf(ctx, 1.1f), true, true);
    }

    /** Floating frosted status capsule above tab bar. */
    public static Drawable statusCapsule(Context ctx) {
        return new GlassSurfaceDrawable(
                dpf(ctx, 22f),
                Color.parseColor("#E61C2230"), Color.parseColor("#DC131722"),
                Color.parseColor("#4CFFFFFF"), Color.parseColor("#1AFFFFFF"), Color.parseColor("#26FFFFFF"),
                Color.parseColor("#1CFFFFFF"),
                dpf(ctx, 0.95f), true, false);
    }

    /** Instant pointer-down Apple press physics with subtle haptic tick. */
    public static void attachPressPhysics(final View view, final boolean heavy, final boolean reducedMotion) {
        view.setClickable(true);
        view.setFocusable(true);
        A11y.button(view);
        view.setOnTouchListener((v, ev) -> {
            if (!v.isEnabled()) return false;
            int action = ev.getActionMasked();
            float downScale = heavy ? 0.975f : 0.95f;
            if (action == MotionEvent.ACTION_DOWN) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (reducedMotion) {
                    v.animate().alpha(0.76f).setDuration(70).start();
                } else {
                    v.animate().scaleX(downScale).scaleY(downScale).alpha(0.88f)
                            .setDuration(70).setInterpolator(EASE_OUT).start();
                }
            } else if (action == MotionEvent.ACTION_MOVE) {
                float x = ev.getX(), y = ev.getY();
                int slop = dp(v.getContext(), 10);
                if (x < -slop || y < -slop || x > v.getWidth() + slop || y > v.getHeight() + slop) {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(140).setInterpolator(EASE_OUT).start();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(155).setInterpolator(EASE_OUT).start();
            }
            return false;
        });
    }

    /**
     * Multi-layer GPU-accelerated Liquid Glass drawable:
     *   1. Outer soft dark halo (prevents glare bleed over bright scrolling elements)
     *   2. Vertical translucent body gradient
     *   3. Optional soft top-edge specular sheen (curved glass highlight)
     *   4. Diagonal/vertical refractive rim stroke
     */
    private static final class GlassSurfaceDrawable extends Drawable {
        private final float radius;
        private final int fillTop;
        private final int fillBot;
        private final int rimTop;
        private final int rimMid;
        private final int rimBot;
        private final int sheenTop;
        private final float strokeWidth;
        private final boolean drawSheen;
        private final boolean topCornersOnly;

        private final Paint outerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF sheenRect = new RectF();

        GlassSurfaceDrawable(
                float radius, int fillTop, int fillBot,
                int rimTop, int rimMid, int rimBot,
                int sheenTop, float strokeWidth,
                boolean drawSheen, boolean topCornersOnly) {
            this.radius = radius;
            this.fillTop = fillTop;
            this.fillBot = fillBot;
            this.rimTop = rimTop;
            this.rimMid = rimMid;
            this.rimBot = rimBot;
            this.sheenTop = sheenTop;
            this.strokeWidth = strokeWidth;
            this.drawSheen = drawSheen;
            this.topCornersOnly = topCornersOnly;

            outerPaint.setStyle(Paint.Style.STROKE);
            outerPaint.setColor(Color.parseColor("#55000000"));
            outerPaint.setStrokeWidth(strokeWidth * 1.3f);

            fillPaint.setStyle(Paint.Style.FILL);
            sheenPaint.setStyle(Paint.Style.FILL);

            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(strokeWidth);
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            float w = bounds.width();
            float h = bounds.height();
            if (w <= 0 || h <= 0) return;
            float inset = strokeWidth * 0.6f;
            float botExtra = topCornersOnly ? radius : 0f;
            rect.set(bounds.left + inset, bounds.top + inset,
                    bounds.right - inset, bounds.bottom - inset + botExtra);

            fillPaint.setShader(new LinearGradient(
                    rect.left, rect.top, rect.left, bounds.bottom,
                    fillTop, fillBot, Shader.TileMode.CLAMP));

            rimPaint.setShader(new LinearGradient(
                    rect.left, rect.top, rect.right * 0.35f, bounds.bottom,
                    new int[]{rimTop, rimMid, rimBot},
                    new float[]{0f, 0.45f, 1f},
                    Shader.TileMode.CLAMP));

            if (drawSheen) {
                float sheenH = Math.min(h * 0.42f, radius * 1.45f);
                sheenRect.set(rect.left + strokeWidth, rect.top + strokeWidth,
                        rect.right - strokeWidth, rect.top + sheenH);
                sheenPaint.setShader(new LinearGradient(
                        0f, sheenRect.top, 0f, sheenRect.bottom,
                        sheenTop, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            if (topCornersOnly) {
                canvas.save();
                canvas.clipRect(b);
            }
            canvas.drawRoundRect(rect, radius, radius, outerPaint);
            canvas.drawRoundRect(rect, radius, radius, fillPaint);
            if (drawSheen && sheenRect.height() > 2f) {
                canvas.save();
                // Clip sheen cleanly inside rounded border
                android.graphics.Path clip = new android.graphics.Path();
                clip.addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW);
                canvas.clipPath(clip);
                canvas.drawRect(sheenRect, sheenPaint);
                canvas.restore();
            }
            canvas.drawRoundRect(rect, radius, radius, rimPaint);
            if (topCornersOnly) {
                canvas.restore();
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            rimPaint.setAlpha(alpha);
            sheenPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
