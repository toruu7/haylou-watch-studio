package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

/**
 * Bespoke Apple-style 120Hz horizontal swipe pager with zero external dependencies:
 *   - Track phase: 1:1 finger tracking (zero lag) with Apple rubber-banding at page edges
 *   - Vertical scroll coexistence: clean horizontal axis lock so inner ScrollViews feel native
 *   - Release phase: Apple momentum projection + velocity-seeded spring (Choreographer 120Hz)
 *   - 100% interruptible mid-flight: grabbing mid-spring catches live position cleanly
 *   - Single source of truth: emits continuous pageProgress (0..N-1) every frame for linked tab bar.
 */
public final class FluidTabPager extends ViewGroup {

    public interface OnProgressListener {
        void onScrollProgress(float progress, int settledPage);
        void onPageSettled(int page);
    }

    private final int touchSlop;
    private final FluidPhysics.SpringState spring = new FluidPhysics.SpringState(0f, 0f);
    private boolean springRunning = false;
    private long lastFrameNanos = 0L;
    private float targetScrollPx = 0f;
    private float springDamping = 1.0f;
    private float springResponse = 0.30f;

    private int currentPage = 0;
    private boolean dragging = false;
    private boolean dragLockedVertical = false;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private float downX = 0f;
    private float downY = 0f;
    private float dragStartScrollPx = 0f;
    private int dragStartPage = 0;
    private VelocityTracker velocityTracker;
    private boolean reducedMotion = false;
    private OnProgressListener listener;

    public FluidTabPager(Context context) {
        super(context);
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClipChildren(true);
        setClipToPadding(false);
    }

    public void setReducedMotion(boolean reduced) {
        this.reducedMotion = reduced;
    }

    public void setOnProgressListener(OnProgressListener listener) {
        this.listener = listener;
    }

    public int getCurrentPage() {
        return currentPage;
    }

    /**
     * Switches to a page via tab bar tap (critically damped spring, zero overshoot — Apple HIG).
     */
    public void setCurrentPage(int page, boolean animate) {
        int count = getChildCount();
        if (count == 0) return;
        int clamped = Math.max(0, Math.min(count - 1, page));
        int w = getWidth();
        currentPage = clamped;
        if (w <= 0) {
            notifyListener(clamped, true);
            return;
        }
        float dest = clamped * (float) w;
        if (!animate || reducedMotion) {
            stopSpring();
            spring.value = dest;
            spring.velocity = 0f;
            applyPageTransforms();
            notifyListener(clamped, true);
            return;
        }
        // Critically damped (1.0) on button tap — smooth, crisp, zero bounce
        startSpringTo(dest, 1.0f, 0.28f);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        setMeasuredDimension(w, h);
        int cw = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
        int ch = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(cw, ch);
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l;
        int h = b - t;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            child.layout(0, 0, w, h);
        }
        if (!dragging && !springRunning) {
            spring.value = currentPage * (float) w;
            spring.velocity = 0f;
        }
        applyPageTransforms();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (getChildCount() <= 1) return false;
        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                activePointerId = ev.getPointerId(0);
                downX = ev.getX(0);
                downY = ev.getY(0);
                dragLockedVertical = false;
                dragging = false;
                if (velocityTracker != null) velocityTracker.recycle();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(ev);

                // Interruptibility: if user grabs mid-flight while spring is moving fast, catch it cleanly!
                if (springRunning && Math.abs(spring.velocity) > 80f) {
                    stopSpring();
                    dragging = true;
                    dragStartScrollPx = spring.value;
                    dragStartPage = currentPage;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                break;

            case MotionEvent.ACTION_MOVE:
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                if (dragLockedVertical) return false;
                int pIdx = ev.findPointerIndex(activePointerId);
                if (pIdx < 0) pIdx = 0;
                float mx = ev.getX(pIdx);
                float my = ev.getY(pIdx);
                float dx = mx - downX;
                float dy = my - downY;
                float adx = Math.abs(dx);
                float ady = Math.abs(dy);
                // Forgiving thumb-arc angle: horizontal wins at >= 1:1, vertical locks only when clearly vertical
                if (adx > touchSlop && adx >= ady) {
                    stopSpring();
                    dragging = true;
                    // Re-anchor downX at slop crossing so 1:1 tracking begins with zero first-frame jump
                    downX = mx;
                    dragStartScrollPx = spring.value;
                    dragStartPage = currentPage;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                } else if (ady > touchSlop && ady > adx * 1.35f) {
                    dragLockedVertical = true;
                    return false;
                }
                break;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                dragLockedVertical = false;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                releaseVelocityTracker();
                break;
        }
        return dragging;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (getChildCount() <= 1) return false;
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(ev);

        int action = ev.getActionMasked();
        int w = getWidth();
        float maxScroll = Math.max(0f, (getChildCount() - 1) * (float) w);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                stopSpring();
                activePointerId = ev.getPointerId(0);
                downX = ev.getX(0);
                dragStartScrollPx = spring.value;
                dragStartPage = currentPage;
                return true;

            case MotionEvent.ACTION_POINTER_UP: {
                int upIdx = ev.getActionIndex();
                if (ev.getPointerId(upIdx) == activePointerId) {
                    int newIdx = (upIdx == 0) ? 1 : 0;
                    if (newIdx < ev.getPointerCount()) {
                        activePointerId = ev.getPointerId(newIdx);
                        downX = ev.getX(newIdx);
                        dragStartScrollPx = spring.value;
                    }
                }
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                int pIdx = ev.findPointerIndex(activePointerId);
                if (pIdx < 0) {
                    pIdx = 0;
                    activePointerId = ev.getPointerId(0);
                    downX = ev.getX(0);
                    dragStartScrollPx = spring.value;
                }
                float x = ev.getX(pIdx);
                if (!dragging) {
                    if (Math.abs(x - downX) <= touchSlop) {
                        return true;
                    }
                    dragging = true;
                    downX = x;
                    dragStartScrollPx = spring.value;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                }

                // 1:1 finger tracking inside bounds; Apple rubber-band resistance beyond ends
                float rawScroll = dragStartScrollPx + (downX - x);
                if (rawScroll < 0f) {
                    spring.value = FluidPhysics.rubberband(rawScroll, Math.max(1f, w * 0.45f), 0.55f);
                } else if (rawScroll > maxScroll) {
                    float over = rawScroll - maxScroll;
                    spring.value = maxScroll + FluidPhysics.rubberband(over, Math.max(1f, w * 0.45f), 0.55f);
                } else {
                    spring.value = rawScroll;
                }
                spring.velocity = 0f;
                applyPageTransforms();
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                float scrollVelPxPerSec = 0f;
                if (velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000, 12000f);
                    // Finger moving left (negative x vel) increases scrollPx (positive scroll vel)
                    scrollVelPxPerSec = -velocityTracker.getXVelocity(activePointerId);
                    releaseVelocityTracker();
                }
                activePointerId = MotionEvent.INVALID_POINTER_ID;

                int targetPage = FluidPhysics.resolveTargetPage(
                        spring.value, scrollVelPxPerSec, w, getChildCount(), dragStartPage);
                currentPage = targetPage;
                float destPx = targetPage * (float) w;

                if (reducedMotion) {
                    spring.value = destPx;
                    spring.velocity = 0f;
                    applyPageTransforms();
                    notifyListener(currentPage, true);
                } else {
                    // Seed spring with exact release velocity; slight organic settle (0.88) on momentum drag
                    spring.velocity = scrollVelPxPerSec;
                    boolean bouncingEdge = spring.value < 0f || spring.value > maxScroll;
                    startSpringTo(destPx, bouncingEdge ? 0.92f : 0.88f, 0.30f);
                }
                return true;
        }
        return super.onTouchEvent(ev);
    }

    private void releaseVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    private void startSpringTo(float destPx, float dampingRatio, float responseSec) {
        targetScrollPx = destPx;
        springDamping = dampingRatio;
        springResponse = responseSec;
        if (!springRunning) {
            springRunning = true;
            lastFrameNanos = 0L;
            Choreographer.getInstance().postFrameCallback(frameCallback);
        }
    }

    private void stopSpring() {
        if (springRunning) {
            springRunning = false;
            Choreographer.getInstance().removeFrameCallback(frameCallback);
        }
    }

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!springRunning) return;
            float dtSec = (lastFrameNanos == 0L)
                    ? (1f / 120f)
                    : ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f);
            lastFrameNanos = frameTimeNanos;

            FluidPhysics.stepSpring(spring, targetScrollPx, springDamping, springResponse, dtSec);
            applyPageTransforms();

            if (FluidPhysics.isSettled(spring, targetScrollPx, 0.5f, 8f)) {
                spring.value = targetScrollPx;
                spring.velocity = 0f;
                springRunning = false;
                applyPageTransforms();
                notifyListener(currentPage, true);
            } else {
                Choreographer.getInstance().postFrameCallback(this);
            }
        }
    };

    private void applyPageTransforms() {
        int w = getWidth();
        int count = getChildCount();
        if (w <= 0 || count == 0) return;

        float progress = spring.value / (float) w;
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            float pageOffsetPx = i * w - spring.value;
            float dist = Math.abs(i - progress);

            // Only draw visible/adjacent pages (zero overdraw & GPU savings!)
            if (dist > 1.35f) {
                if (child.getVisibility() != View.INVISIBLE) child.setVisibility(View.INVISIBLE);
            } else {
                if (child.getVisibility() != View.VISIBLE) child.setVisibility(View.VISIBLE);
                child.setTranslationX(pageOffsetPx);
                // Subtle depth cue during swipe (never loud or gimmicky): 1.0 -> 0.965 scale, 1.0 -> 0.55 alpha
                float t = Math.min(1f, dist);
                float alpha = 1f - 0.42f * t;
                float scale = reducedMotion ? 1f : (1f - 0.025f * t);
                child.setAlpha(alpha);
                child.setScaleX(scale);
                child.setScaleY(scale);
            }
        }
        notifyListener(currentPage, false);
    }

    private void notifyListener(int settledPage, boolean settled) {
        if (listener == null) return;
        int w = getWidth();
        float progress = w > 0 ? (spring.value / (float) w) : settledPage;
        listener.onScrollProgress(progress, settledPage);
        if (settled) {
            listener.onPageSettled(settledPage);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopSpring();
        releaseVelocityTracker();
        super.onDetachedFromWindow();
    }
}
