package com.yingsheng.hayloufun.hr;

/**
 * Pure-Java Apple WWDC "Designing Fluid Interfaces" physics primitives:
 *   - Rubber-band boundary resistance
 *   - Exponential scroll/flick momentum projection
 *   - Velocity-seeded spring stepper parameterized by (dampingRatio, responseSec)
 *
 * Zero android.* dependencies for standalone JVM verification.
 */
public final class FluidPhysics {

    private FluidPhysics() {}

    /**
     * Apple's rubber-band formula for soft edge resistance (WWDC 2018):
     *   (overshoot * dimension * c) / (dimension + c * |overshoot|)
     */
    public static float rubberband(float overshoot, float dimension, float constant) {
        if (dimension <= 1f || overshoot == 0f) return 0f;
        float abs = Math.abs(overshoot);
        float mag = (abs * dimension * constant) / (dimension + constant * abs);
        return overshoot >= 0f ? mag : -mag;
    }

    /**
     * Apple's exponential momentum projection from release velocity (px/s):
     *   (v / 1000) * d / (1 - d)
     */
    public static float project(float velocityPxPerSec, float decelerationRate) {
        if (decelerationRate <= 0f || decelerationRate >= 0.9999f) return 0f;
        return (velocityPxPerSec / 1000f) * decelerationRate / (1f - decelerationRate);
    }

    /**
     * Picks the destination tab page index using both projected momentum and drag distance.
     */
    public static int resolveTargetPage(
            float currentScrollPx,
            float velocityPxPerSec,
            int pageWidthPx,
            int pageCount,
            int startPage) {
        if (pageWidthPx <= 0 || pageCount <= 1) return 0;
        // Project resting position using crisp pager deceleration (0.990)
        // Note: positive scrollPx moves right (increasing page index); leftward finger drag has negative velocity,
        // so scrollVelocity = -fingerVelocity is passed in as velocityPxPerSec.
        float projectedPx = currentScrollPx + project(velocityPxPerSec, 0.990f);
        int rawTarget = Math.round(projectedPx / (float) pageWidthPx);

        // Clamp jump to at most ±1 page per single swipe so flicks feel predictable & controlled
        int minPage = Math.max(0, startPage - 1);
        int maxPage = Math.min(pageCount - 1, startPage + 1);
        if (rawTarget < minPage) rawTarget = minPage;
        if (rawTarget > maxPage) rawTarget = maxPage;
        return rawTarget;
    }

    public static final class SpringState {
        public float value;
        public float velocity;

        public SpringState(float value, float velocity) {
            this.value = value;
            this.velocity = velocity;
        }
    }

    /**
     * Advances a mass=1 spring parameterized by Apple's (dampingRatio, responseSec)
     * using sub-stepped semi-implicit Euler integration for rock-solid stability at 60–120Hz.
     *
     *   omega = 2 * pi / responseSec
     *   stiffness k = omega^2
     *   damping   c = 2 * dampingRatio * omega
     */
    public static void stepSpring(
            SpringState state,
            float target,
            float dampingRatio,
            float responseSec,
            float dtSec) {
        float clampedDt = Math.max(0.001f, Math.min(0.050f, dtSec));
        float resp = Math.max(0.05f, responseSec);
        float omega = (float) (2.0 * Math.PI / resp);
        float k = omega * omega;
        float c = 2.0f * Math.max(0.2f, dampingRatio) * omega;

        // 4 sub-steps guarantees unconditional stability even on 60Hz drops
        int sub = 4;
        float h = clampedDt / sub;
        float x = state.value;
        float v = state.velocity;
        for (int i = 0; i < sub; i++) {
            float accel = -k * (x - target) - c * v;
            v += accel * h;
            x += v * h;
        }
        state.value = x;
        state.velocity = v;
    }

    public static boolean isSettled(SpringState state, float target, float posEps, float velEps) {
        return Math.abs(state.value - target) <= posEps && Math.abs(state.velocity) <= velEps;
    }
}
