package com.yingsheng.hayloufun.hr.dials

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import com.yingsheng.hayloufun.hr.LiquidGlass
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interactive 120Hz Watch 4S (466x466) bezel canvas for VeloPulse Mobile Studio:
 *  - Renders live watchface bitmap inside a machined dark-titanium circular bezel with crown nub
 *  - Touch-drag directly moves the currently selected layer (with magnetic center-snap crosshairs!)
 *  - Sweeps a luminous alpine-cyan circular BLE flash progress ring around the bezel during direct transfer.
 */
class WatchfaceCanvasView(context: Context) : View(context) {

    private val dp = context.resources.displayMetrics.density
    private var previewBitmap: Bitmap? = null
    private var flashProgressPct: Int = -1 // -1 = idle, 0..100 = active BLE transfer
    private var snapGuideX = false
    private var snapGuideY = false
    private var dragging = false
    private var dragStartX = 0f
    private var dragStartY = 0f

    var dragEnabled = false
    var onDragDelta: ((dxWatchPx: Int, dyWatchPx: Int, done: Boolean) -> Unit)? = null
    var onCanvasTapped: (() -> Unit)? = null

    private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val crownPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3B4559") }
    private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA54C7FC")
        strokeWidth = 1.4f * dp
    }
    private val ringTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f * dp
        color = Color.parseColor("#24FFFFFF")
    }
    private val ringFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f * dp
        strokeCap = Paint.Cap.ROUND
        color = LiquidGlass.C_ALPINE
    }
    private val clipPath = Path()
    private val dialRect = RectF()
    private val ringRect = RectF()

    fun setPreviewBitmap(bmp: Bitmap?) {
        previewBitmap = bmp
        invalidate()
    }

    fun setFlashProgress(pct: Int) {
        if (flashProgressPct != pct) {
            flashProgressPct = pct
            contentDescription = if (pct in 0..100) "Watch face preview. Sending, $pct percent" else "Watch face preview"
            invalidate()
        }
    }

    fun setSnapGuides(snapX: Boolean, snapY: Boolean) {
        if (snapGuideX != snapX || snapGuideY != snapY) {
            snapGuideX = snapX
            snapGuideY = snapY
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sz = min(MeasureSpec.getSize(widthMeasureSpec), (272 * dp).roundToInt())
        setMeasuredDimension(sz, sz)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val outerR = min(w, h) * 0.45f
        val dialR = outerR - 8f * dp

        // Subtle Watch 4S metallic crown nub on right side
        canvas.drawRoundRect(
            RectF(cx + outerR - 2f * dp, cy - 15f * dp, cx + outerR + 6f * dp, cy + 15f * dp),
            3f * dp, 3f * dp, crownPaint
        )

        // Machined titanium bezel ring
        bezelPaint.strokeWidth = 6f * dp
        bezelPaint.shader = LinearGradient(
            cx - outerR, cy - outerR, cx + outerR, cy + outerR,
            Color.parseColor("#475569"), Color.parseColor("#0F172A"), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, outerR - 3f * dp, bezelPaint)

        // Circular Watch 4S AMOLED face
        dialRect.set(cx - dialR, cy - dialR, cx + dialR, cy + dialR)
        canvas.save()
        clipPath.reset()
        clipPath.addCircle(cx, cy, dialR, Path.Direction.CW)
        canvas.clipPath(clipPath)
        canvas.drawColor(Color.BLACK)
        val bmp = previewBitmap
        if (bmp != null && !bmp.isRecycled) {
            canvas.drawBitmap(bmp, null, dialRect, imgPaint)
        }
        if (snapGuideX) canvas.drawLine(cx, cy - dialR, cx, cy + dialR, guidePaint)
        if (snapGuideY) canvas.drawLine(cx - dialR, cy, cx + dialR, cy, guidePaint)
        canvas.restore()

        // Luminous circular BLE flash progress ring when flashing to Watch 4S
        if (flashProgressPct in 0..100) {
            val rr = outerR + 4f * dp
            ringRect.set(cx - rr, cy - rr, cx + rr, cy + rr)
            canvas.drawCircle(cx, cy, rr, ringTrackPaint)
            val sweep = 360f * (flashProgressPct / 100f)
            canvas.drawArc(ringRect, -90f, sweep, false, ringFillPaint)
        }
    }

    init {
        contentDescription = "Watch face preview"
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (onCanvasTapped != null) {
            info.isClickable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "show another example"))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val tapped = onCanvasTapped
        if (action == AccessibilityNodeInfo.ACTION_CLICK && tapped != null) {
            tapped()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val dialDiameter = (min(width, height) * 0.45f - 8f * dp) * 2f
        if (dialDiameter <= 1f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (dragEnabled) parent?.requestDisallowInterceptTouchEvent(true)
                dragStartX = event.x
                dragStartY = event.y
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragEnabled) return true
                val dx = event.x - dragStartX
                val dy = event.y - dragStartY
                if (abs(dx) > 4f || abs(dy) > 4f) dragging = true
                if (dragging) {
                    val scale = WatchfaceValidator.WATCH_W.toFloat() / dialDiameter
                    val wx = (dx * scale).roundToInt()
                    val wy = (dy * scale).roundToInt()
                    if (wx != 0 || wy != 0) {
                        dragStartX = event.x
                        dragStartY = event.y
                        onDragDelta?.invoke(wx, wy, false)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                setSnapGuides(false, false)
                if (dragging) {
                    onDragDelta?.invoke(0, 0, true)
                } else {
                    onCanvasTapped?.invoke()
                }
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
