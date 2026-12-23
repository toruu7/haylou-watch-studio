package com.yingsheng.hayloufun.hr;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Custom Apple-style Frosted Liquid Glass Modal Bottom Sheet:
 *   - Replaces stock Android AlertDialogs and Spinners for cohesive end-to-end UI
 *   - 120Hz Choreographer spring presentation & dismissal (FluidPhysics)
 *   - 1:1 finger swipe-to-dismiss with Apple rubber-banding on upward pull
 *   - Native GPU RenderEffect backdrop blur on Android 12+ (API 31+) while presented.
 */
public final class GlassBottomSheet {

    private static final String OVERLAY_TAG = "velopulse_sheet";

    private final Activity activity;
    private final FrameLayout hostRoot;
    private final View blurTarget;
    private final boolean reducedMotion;

    private final FrameLayout overlay;
    private final View scrim;
    private final LinearLayout sheetContainer;
    private final LinearLayout contentHolder;
    private Runnable onDismissListener;

    private final FluidPhysics.SpringState spring = new FluidPhysics.SpringState(0f, 0f);
    private boolean springRunning = false;
    private float targetY = 0f;
    private boolean dismissing = false;
    private boolean dismissed = false;
    private long lastFrameNanos = 0L;

    private float dragDownY = 0f;
    private float dragStartY = 0f;
    private boolean draggingSheet = false;
    private VelocityTracker velocityTracker;
    private final int touchSlop;

    public GlassBottomSheet(Activity activity, FrameLayout hostRoot, View blurTarget,
                            String title, String subtitle, boolean reducedMotion) {
        this.activity = activity;
        this.hostRoot = hostRoot;
        this.blurTarget = blurTarget;
        this.reducedMotion = reducedMotion;
        this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();

        overlay = new FrameLayout(activity);
        overlay.setClickable(true);
        overlay.setFocusable(true);
        overlay.setTag(OVERLAY_TAG);
        A11y.plainContainer(overlay);
        if (Build.VERSION.SDK_INT >= 28) overlay.setAccessibilityPaneTitle(title);

        scrim = new View(activity);
        scrim.setBackgroundColor(Color.parseColor("#A0020307"));
        scrim.setAlpha(0f);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); // "Done" closes the sheet
        scrim.setOnClickListener(v -> dismiss());
        overlay.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        sheetContainer = new LinearLayout(activity) {
            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                return handleSheetIntercept(ev) || super.onInterceptTouchEvent(ev);
            }

            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                return handleSheetTouch(ev) || super.onTouchEvent(ev);
            }
        };
        sheetContainer.setOrientation(LinearLayout.VERTICAL);
        sheetContainer.setBackground(LiquidGlass.bottomSheetSurface(activity, 28f));
        sheetContainer.setClickable(true);
        A11y.plainContainer(sheetContainer);

        int maxH = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.84f);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        sheetContainer.setLayoutParams(slp);

        // Top drag handle pill
        LinearLayout handleWrap = new LinearLayout(activity);
        handleWrap.setGravity(Gravity.CENTER);
        handleWrap.setPadding(0, LiquidGlass.dp(activity, 10), 0, LiquidGlass.dp(activity, 8));
        View handle = new View(activity);
        handle.setBackground(LiquidGlass.frostedPill(activity, 3f));
        handle.setLayoutParams(new LinearLayout.LayoutParams(
                LiquidGlass.dp(activity, 38), LiquidGlass.dp(activity, 4.5f)));
        handleWrap.addView(handle);
        sheetContainer.addView(handleWrap);

        // Header (Title + optional subtitle + close pill)
        LinearLayout hdr = new LinearLayout(activity);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(LiquidGlass.dp(activity, 20), LiquidGlass.dp(activity, 4),
                LiquidGlass.dp(activity, 16), LiquidGlass.dp(activity, 14));

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(activity);
        tvTitle.setText(title);
        tvTitle.setTextColor(LiquidGlass.C_TEXT);
        tvTitle.setTextSize(20f);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvTitle.setLetterSpacing(-0.02f);
        A11y.heading(tvTitle);
        titleCol.addView(tvTitle);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView tvSub = new TextView(activity);
            tvSub.setText(subtitle);
            tvSub.setTextColor(LiquidGlass.C_TERTIARY);
            tvSub.setTextSize(12.5f);
            tvSub.setPadding(0, LiquidGlass.dp(activity, 3), 0, 0);
            titleCol.addView(tvSub);
        }
        hdr.addView(titleCol);

        TextView btnClose = new TextView(activity);
        btnClose.setText("Done");
        btnClose.setTextColor(LiquidGlass.C_TEXT);
        btnClose.setTextSize(13.5f);
        btnClose.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btnClose.setBackground(LiquidGlass.frostedPill(activity, 16f));
        btnClose.setPadding(LiquidGlass.dp(activity, 14), LiquidGlass.dp(activity, 7),
                LiquidGlass.dp(activity, 14), LiquidGlass.dp(activity, 7));
        LiquidGlass.attachPressPhysics(btnClose, false, reducedMotion);
        btnClose.setOnClickListener(v -> dismiss());
        hdr.addView(btnClose);
        sheetContainer.addView(hdr);

        View sep = new View(activity);
        sep.setBackgroundColor(LiquidGlass.C_DIVIDER);
        sep.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, LiquidGlass.hairlinePx(activity)));
        sheetContainer.addView(sep);

        ScrollView scroll = new ScrollView(activity) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int maxScrollH = Math.max(LiquidGlass.dp(activity, 180), maxH - LiquidGlass.dp(activity, 90));
                int cappedSpec = MeasureSpec.makeMeasureSpec(maxScrollH, MeasureSpec.AT_MOST);
                super.onMeasure(widthMeasureSpec, cappedSpec);
            }
        };
        scroll.setVerticalScrollBarEnabled(false);

        contentHolder = new LinearLayout(activity);
        contentHolder.setOrientation(LinearLayout.VERTICAL);
        contentHolder.setPadding(
                LiquidGlass.dp(activity, 18), LiquidGlass.dp(activity, 14),
                LiquidGlass.dp(activity, 18), LiquidGlass.dp(activity, 34));
        scroll.addView(contentHolder);
        sheetContainer.addView(scroll);

        overlay.addView(sheetContainer);
    }

    public LinearLayout getContentContainer() {
        return contentHolder;
    }

    public void setOnDismissListener(Runnable listener) {
        this.onDismissListener = listener;
    }

    public boolean isShowing() {
        return !dismissed && overlay.getParent() != null;
    }

    public void show() {
        if (overlay.getParent() != null) return;
        dismissed = false;
        dismissing = false;
        hostRoot.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        syncBackgroundForScreenReaders();

        // Subtle live backdrop blur on underlying content (API 31+ GPU RenderEffect)
        if (Build.VERSION.SDK_INT >= 31 && blurTarget != null && !reducedMotion) {
            float r = LiquidGlass.dpf(activity, 10f);
            blurTarget.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
        }

        sheetContainer.post(() -> {
            float startY = Math.max(LiquidGlass.dpf(activity, 320f), sheetContainer.getHeight());
            if (reducedMotion) {
                sheetContainer.setTranslationY(0f);
                scrim.setAlpha(1f);
            } else {
                spring.value = startY;
                spring.velocity = 0f;
                applyVisual();
                startSpring(0f, false);
            }
        });
    }

    /** Keep screen readers inside the sheet while any sheet is open. */
    private void syncBackgroundForScreenReaders() {
        if (blurTarget == null) return;
        blurTarget.setImportantForAccessibility(hostRoot.findViewWithTag(OVERLAY_TAG) != null
                ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    public void dismiss() {
        if (dismissed || dismissing) return;
        dismissing = true;
        if (reducedMotion || sheetContainer.getHeight() <= 0) {
            finishDismiss();
            return;
        }
        float offY = Math.max(LiquidGlass.dpf(activity, 320f), sheetContainer.getHeight() + LiquidGlass.dpf(activity, 32f));
        startSpring(offY, true);
    }

    private void finishDismiss() {
        if (dismissed) return;
        dismissed = true;
        stopSpring();
        releaseVelocityTracker();
        if (Build.VERSION.SDK_INT >= 31 && blurTarget != null) {
            blurTarget.setRenderEffect(null);
        }
        if (overlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
        syncBackgroundForScreenReaders();
        if (onDismissListener != null) {
            onDismissListener.run();
        }
    }

    private boolean handleSheetIntercept(MotionEvent ev) {
        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                dragDownY = ev.getRawY();
                dragStartY = spring.value;
                draggingSheet = false;
                if (velocityTracker != null) velocityTracker.recycle();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(ev);
                return false;
            case MotionEvent.ACTION_MOVE:
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                float dy = ev.getRawY() - dragDownY;
                // Only intercept downward pull if scrolled to top or dragging from header zone
                boolean inHeader = ev.getY() < LiquidGlass.dpf(activity, 76f);
                if ((inHeader && Math.abs(dy) > touchSlop) || (dy > touchSlop * 1.4f && !canChildScrollUp())) {
                    stopSpring();
                    draggingSheet = true;
                    dragDownY = ev.getRawY();
                    dragStartY = spring.value;
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                draggingSheet = false;
                releaseVelocityTracker();
                return false;
        }
        return false;
    }

    private boolean handleSheetTouch(MotionEvent ev) {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(ev);
        int action = ev.getActionMasked();
        float h = Math.max(LiquidGlass.dpf(activity, 260f), sheetContainer.getHeight());

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                stopSpring();
                dragDownY = ev.getRawY();
                dragStartY = spring.value;
                return true;
            case MotionEvent.ACTION_MOVE:
                draggingSheet = true;
                float rawY = dragStartY + (ev.getRawY() - dragDownY);
                if (rawY < 0f) {
                    // Authentic Apple rubber-band resistance on upward over-pull
                    spring.value = FluidPhysics.rubberband(rawY, LiquidGlass.dpf(activity, 120f), 0.45f);
                } else {
                    spring.value = rawY;
                }
                spring.velocity = 0f;
                applyVisual();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                draggingSheet = false;
                float velY = 0f;
                if (velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000, 10000f);
                    velY = velocityTracker.getYVelocity();
                    releaseVelocityTracker();
                }
                float projected = spring.value + FluidPhysics.project(velY, 0.990f);
                if (projected > h * 0.34f || velY > 1400f) {
                    sheetContainer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    spring.velocity = Math.max(0f, velY);
                    dismissing = true;
                    startSpring(h + LiquidGlass.dpf(activity, 32f), true);
                } else {
                    spring.velocity = velY;
                    startSpring(0f, false);
                }
                return true;
        }
        return false;
    }

    private boolean canChildScrollUp() {
        for (int i = 0; i < sheetContainer.getChildCount(); i++) {
            View c = sheetContainer.getChildAt(i);
            if (c instanceof ScrollView) {
                return c.canScrollVertically(-1);
            }
        }
        return false;
    }

    private void startSpring(float destY, boolean isDismiss) {
        targetY = destY;
        dismissing = isDismiss;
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

            FluidPhysics.stepSpring(spring, targetY, dismissing ? 1.0f : 0.90f, dismissing ? 0.24f : 0.30f, dt);
            applyVisual();

            if (FluidPhysics.isSettled(spring, targetY, 1.0f, 15f)
                    || (dismissing && spring.value >= targetY - 6f)) {
                spring.value = targetY;
                spring.velocity = 0f;
                springRunning = false;
                applyVisual();
                if (dismissing) {
                    finishDismiss();
                }
            } else {
                Choreographer.getInstance().postFrameCallback(this);
            }
        }
    };

    private void applyVisual() {
        sheetContainer.setTranslationY(spring.value);
        float h = Math.max(LiquidGlass.dpf(activity, 260f), sheetContainer.getHeight());
        float progress = 1f - Math.max(0f, Math.min(1f, spring.value / h));
        scrim.setAlpha(progress);
    }

    private void releaseVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }
}
