package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;

/**
 * Hardware-accelerated atmospheric ambient mesh backdrop behind Liquid Glass surfaces.
 *
 * Uses native Android 12+ (API 31+) GPU RenderEffect blur over restrained radial color orbs
 * that glide smoothly in parallax across all 5 VeloPulse tabs:
 *   - Tab 0 (Sync):  Deep Alpine Cobalt + Soft Cyan mist
 *   - Tab 1 (Ride):  Warm Sunset Coral + Telemetry Rose-Sky blend
 *   - Tab 2 (Cloud): Dusk Amber-Orange + Deep Emerald-Teal aura
 *   - Tab 3 (Pulse): Vital Biometric Emerald + Sky-Cyan + Recovery Violet glow
 *   - Tab 4 (Dials): Horology Sapphire + Watch Bezel Amethyst + Champagne Gold hint
 *
 * Zero animation timers: only redraws while scrollProgress changes (0% idle CPU/battery).
 */
public final class AmbientBackdropView extends View {

    private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float scrollProgress = 0f; // continuous 0.0 .. MAX_TAB

    // Per-tab curated ambient palette for the 3 unified VeloPulse tabs:
    //   0 = Pulse  (Emerald + Sky-Cyan + Recovery Indigo)
    //   1 = Ride   (Sunset Coral + Alpine Cobalt + Rose)
    //   2 = Studio (Horology Sapphire + Bezel Amethyst + Champagne Gold)
    private static final int[] PRIMARY_ORB = {
            Color.parseColor("#3E15803D"), // Pulse
            Color.parseColor("#47A8341A"), // Ride
            Color.parseColor("#42283A96")  // Studio
    };
    private static final int[] SECONDARY_ORB = {
            Color.parseColor("#360E5E86"), // Pulse
            Color.parseColor("#3821508C"), // Ride
            Color.parseColor("#365B2182")  // Studio
    };
    private static final int[] TERTIARY_ORB = {
            Color.parseColor("#283B1F6E"), // Pulse
            Color.parseColor("#2C8A1F42"), // Ride
            Color.parseColor("#2A8A5A1A")  // Studio
    };
    private static final int MAX_TAB = PRIMARY_ORB.length - 1;

    public AmbientBackdropView(Context context) {
        super(context);
        // Apply native GPU Gaussian blur on Android 12+ so radial orbs melt into true optical glass mist
        if (Build.VERSION.SDK_INT >= 31) {
            float blurPx = LiquidGlass.dpf(context, 42f);
            setRenderEffect(RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP));
        }
    }

    public void setScrollProgress(float progress) {
        float clamped = Math.max(-0.25f, Math.min(MAX_TAB + 0.25f, progress));
        if (Math.abs(clamped - scrollProgress) > 0.001f) {
            scrollProgress = clamped;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        canvas.drawColor(LiquidGlass.C_BG_OLED);

        // Interpolate palette smoothly across all 5 tabs (0 -> 1 -> 2 -> 3 -> 4)
        float p = Math.max(0f, Math.min((float) MAX_TAB, scrollProgress));
        int idx0 = Math.min(MAX_TAB - 1, (int) Math.floor(p));
        int idx1 = Math.min(MAX_TAB, idx0 + 1);
        float frac = p - idx0;

        int c1 = blend(PRIMARY_ORB[idx0], PRIMARY_ORB[idx1], frac);
        int c2 = blend(SECONDARY_ORB[idx0], SECONDARY_ORB[idx1], frac);
        int c3 = blend(TERTIARY_ORB[idx0], TERTIARY_ORB[idx1], frac);

        // Subtle parallax shift linked directly to horizontal swipe progress (-1 .. +1 across all tabs)
        float halfSpan = MAX_TAB * 0.5f;
        float shiftNorm = (scrollProgress - halfSpan) / halfSpan;

        // Top-right primary luminous orb (backlights header & top cards)
        float x1 = w * (0.82f - shiftNorm * 0.22f);
        float y1 = h * 0.14f;
        float r1 = w * 0.78f;
        drawOrb(canvas, x1, y1, r1, c1);

        // Mid-left secondary cool/warm balance orb (gives depth behind middle glass cards)
        float x2 = w * (0.14f - shiftNorm * 0.16f);
        float y2 = h * 0.50f;
        float r2 = w * 0.72f;
        drawOrb(canvas, x2, y2, r2, c2);

        // Lower-center refractive orb (illuminates floating Liquid Glass bottom tab bar!)
        float x3 = w * (0.56f + shiftNorm * 0.18f);
        float y3 = h * 0.88f;
        float r3 = w * 0.68f;
        drawOrb(canvas, x3, y3, r3, c3);
    }

    private void drawOrb(Canvas canvas, float cx, float cy, float radius, int color) {
        if (radius <= 1f) return;
        int mid = Color.argb((int) (Color.alpha(color) * 0.42f), Color.red(color), Color.green(color), Color.blue(color));
        orbPaint.setShader(new RadialGradient(
                cx, cy, radius,
                new int[]{color, mid, Color.TRANSPARENT},
                new float[]{0f, 0.48f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, radius, orbPaint);
    }

    private static int blend(int c0, int c1, float t) {
        float f = Math.max(0f, Math.min(1f, t));
        int a = (int) (Color.alpha(c0) + (Color.alpha(c1) - Color.alpha(c0)) * f);
        int r = (int) (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * f);
        int g = (int) (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * f);
        int b = (int) (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * f);
        return Color.argb(a, r, g, b);
    }
}
