package com.yingsheng.hayloufun.hr;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ScrollView;

/**
 * Apple-style rubber-band Pull-to-Refresh ScrollView for the Sync tab:
 *   - Pull down at top (scrollY == 0) to reveal a floating frosted progress arc
 *   - Crosses threshold with a crisp haptic click and triggers BLE XOSS sync
 *   - Springs smoothly back via FluidPhysics 120Hz Choreographer
 *   - Transparent background so AmbientBackdropView shines through glass cards.
 */
public final class PullRefreshScrollView extends ScrollView {

    public interface OnRefreshListener {
        void onRefreshTriggered();
    }

    private final float triggerPx;
    private final int touchSlop;
    private final Paint pillFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcProgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pillRect = new RectF();
    private final RectF arcRect = new RectF();

    private OnRefreshListener listener;
    private int topInsetPx = 0;
    private float downX = 0f;
    private float downY = 0f;
    private boolean pulling = false;
    private boolean thresholdCrossed = false;
    private float pullOffsetPx = 0f;
    private final FluidPhysics.SpringState spring = new FluidPhysics.SpringState(0f, 0f);
    private boolean springRunning = false;
    private long lastFrameNanos = 0L;

    public PullRefreshScrollView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        this.triggerPx = 64f * d;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        setBackgroundColor(Color.TRANSPARENT);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(View.OVER_SCROLL_NEVER);
        setWillNotDraw(false);

        pillFillPaint.setColor(Color.parseColor("#D81A2030"));
        pillFillPaint.setStyle(Paint.Style.FILL);
        pillRimPaint.setColor(Color.parseColor("#44FFFFFF"));
        pillRimPaint.setStyle(Paint.Style.STROKE);
        pillRimPaint.setStrokeWidth(0.9f * d);

        arcTrackPaint.setColor(Color.parseColor("#2AFFFFFF"));
        arcTrackPaint.setStyle(Paint.Style.STROKE);
        arcTrackPaint.setStrokeWidth(2.4f * d);
        arcTrackPaint.setStrokeCap(Paint.Cap.ROUND);

        arcProgPaint.setColor(LiquidGlass.C_ALPINE);
        arcProgPaint.setStyle(Paint.Style.STROKE);
        arcProgPaint.setStrokeWidth(2.4f * d);
        arcProgPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setOnRefreshListener(OnRefreshListener listener) {
        this.listener = listener;
    }

    public void setTopInsetPx(int px) {
        this.topInsetPx = px;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (listener == null) return super.onInterceptTouchEvent(ev);
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            downX = ev.getX();
            downY = ev.getY();
            pulling = false;
            thresholdCrossed = false;
        } else if (act == MotionEvent.ACTION_MOVE && getScrollY() == 0) {
            float dx = ev.getX() - downX;
            float dy = ev.getY() - downY;
            if (dy > touchSlop && dy > Math.abs(dx) * 1.4f) {
                stopSpring();
                pulling = true;
                downY = ev.getY();
                return true;
            }
        }
        return super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (listener == null) return super.onTouchEvent(ev);
        int act = ev.getActionMasked();
        switch (act) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                pulling = false;
                thresholdCrossed = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!pulling && getScrollY() == 0) {
                    float dx = ev.getX() - downX;
                    float dy = ev.getY() - downY;
                    if (dy > touchSlop && dy > Math.abs(dx) * 1.4f) {
                        stopSpring();
                        pulling = true;
                        downY = ev.getY();
                    }
                }
                if (pulling) {
                    float rawDy = Math.max(0f, ev.getY() - downY);
                    pullOffsetPx = FluidPhysics.rubberband(rawDy, triggerPx * 2.1f, 0.55f);
                    applyContentShift();
                    boolean nowOver = pullOffsetPx >= triggerPx;
                    if (nowOver && !thresholdCrossed) {
                        thresholdCrossed = true;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    } else if (!nowOver && thresholdCrossed) {
                        thresholdCrossed = false;
                    }
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (pulling) {
                    boolean fire = (act == MotionEvent.ACTION_UP) && thresholdCrossed;
                    pulling = false;
                    thresholdCrossed = false;
                    startSpringBack();
                    if (fire && listener != null) {
                        listener.onRefreshTriggered();
                    }
                    return true;
                }
                break;
        }
        return super.onTouchEvent(ev);
    }

    private void applyContentShift() {
        if (getChildCount() > 0) {
            getChildAt(0).setTranslationY(pullOffsetPx);
        }
        invalidate();
    }

    private void startSpringBack() {
        spring.value = pullOffsetPx;
        spring.velocity = 0f;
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
            float dt = lastFrameNanos == 0L ? (1f / 120f) : ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f);
            lastFrameNanos = frameTimeNanos;
            FluidPhysics.stepSpring(spring, 0f, 0.92f, 0.28f, dt);
            pullOffsetPx = Math.max(0f, spring.value);
            applyContentShift();
            if (FluidPhysics.isSettled(spring, 0f, 0.5f, 8f)) {
                pullOffsetPx = 0f;
                springRunning = false;
                applyContentShift();
            } else {
                Choreographer.getInstance().postFrameCallback(this);
            }
        }
    };

    @Override
    public void draw(Canvas canvas) {
        super.draw(canvas);
        if (pullOffsetPx <= 2f) return;

        float d = getResources().getDisplayMetrics().density;
        float progress = Math.min(1f, pullOffsetPx / triggerPx);
        float alpha = Math.min(1f, progress * 1.35f);
        float cx = getWidth() * 0.5f;
        float cy = topInsetPx + Math.min(pullOffsetPx * 0.55f, 38f * d);
        float r = 18f * d;

        pillRect.set(cx - r, cy - r, cx + r, cy + r);
        pillFillPaint.setAlpha((int) (220 * alpha));
        pillRimPaint.setAlpha((int) (80 * alpha));
        canvas.drawRoundRect(pillRect, r, r, pillFillPaint);
        canvas.drawRoundRect(pillRect, r, r, pillRimPaint);

        float ar = 8.5f * d;
        arcRect.set(cx - ar, cy - ar, cx + ar, cy + ar);
        arcTrackPaint.setAlpha((int) (60 * alpha));
        arcProgPaint.setColor(progress >= 0.99f ? LiquidGlass.C_GREEN : LiquidGlass.C_ALPINE);
        arcProgPaint.setAlpha((int) (255 * alpha));
        canvas.drawCircle(cx, cy, ar, arcTrackPaint);
        canvas.drawArc(arcRect, -90f, 360f * progress, false, arcProgPaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        stopSpring();
        super.onDetachedFromWindow();
    }
}
