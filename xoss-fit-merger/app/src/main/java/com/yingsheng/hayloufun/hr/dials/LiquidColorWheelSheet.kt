package com.yingsheng.hayloufun.hr.dials

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.yingsheng.hayloufun.hr.LiquidGlass
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Apple-grade 2D HSV Color Wheel + Value Slider + AMOLED Quick Swatches + #RRGGBB Hex input,
 * rendered inside VeloPulse's frosted GlassBottomSheet.
 */
object LiquidColorWheelSheet {

    private val QUICK_SWATCHES = intArrayOf(
        Color.parseColor("#FFFFFF"),
        Color.parseColor("#000000"),
        Color.parseColor("#C8F032"), // Fluid Acid Lime
        Color.parseColor("#54C7FC"), // Alpine Cyan
        Color.parseColor("#FF5A1F"), // Sunset Coral
        Color.parseColor("#34D399"), // Emerald
        Color.parseColor("#FBBF24"), // Warm Gold
        Color.parseColor("#FF4571"), // Neon Rose
        Color.parseColor("#A78BFA"), // Violet
        Color.parseColor("#F5F0E1"), // Warm Cream
        Color.parseColor("#39FF14"), // Omnitrix Green
        Color.parseColor("#0F172A")  // Deep Obsidian
    )

    /** What a screen reader calls each swatch, in QUICK_SWATCHES order. */
    private val SWATCH_NAMES = listOf(
        "White", "Black", "Acid lime", "Alpine cyan", "Sunset coral", "Emerald",
        "Warm gold", "Neon rose", "Violet", "Warm cream", "Bright green", "Deep obsidian"
    )

    fun show(
        context: Context,
        title: String,
        initialColor: Int,
        onOpenSheet: (title: String, subtitle: String?, populate: (LinearLayout, Runnable) -> Unit) -> Unit,
        onColorPicked: (Int) -> Unit
    ) {
        val dp = context.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).roundToInt()

        onOpenSheet(title, "Drag wheel, tune brightness, or enter #RRGGBB") { box, dismiss ->
            val hsv = FloatArray(3)
            Color.colorToHSV(initialColor, hsv)
            var currentColor = initialColor or (0xFF shl 24)
            var updatingUi = false

            val previewChip = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(d(46), d(46)).apply { marginEnd = d(12) }
            }
            val etHex = EditText(context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                setTextColor(LiquidGlass.C_TEXT)
                textSize = 15f
                typeface = Typeface.MONOSPACE
                isSingleLine = true
                hint = "Color code, like #FF5A1F"
                background = LiquidGlass.well(context, 14f)
                setPadding(d(14), d(10), d(14), d(10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = d(8) }
            }
            val wheel = HsvColorWheelView(context)
            val valSeek = SeekBar(context).apply { max = 100; contentDescription = "Brightness" }
            val tvVal = TextView(context).apply {
                setTextColor(LiquidGlass.C_SECONDARY)
                textSize = 12f
                fontFeatureSettings = "tnum"
            }

            fun syncVisuals(fromWheel: Boolean = false) {
                updatingUi = true
                previewChip.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(currentColor)
                    setStroke(d(2), Color.parseColor("#66FFFFFF"))
                }
                etHex.setText(String.format("#%06X", currentColor and 0xFFFFFF))
                if (!fromWheel) {
                    Color.colorToHSV(currentColor, hsv)
                    wheel.setHueSat(hsv[0], hsv[1])
                }
                valSeek.progress = (hsv[2] * 100f).roundToInt().coerceIn(0, 100)
                tvVal.text = "Brightness ${valSeek.progress}%"
                updatingUi = false
            }

            wheel.onHueSatChanged = { h, s ->
                hsv[0] = h
                hsv[1] = s
                if (hsv[2] < 0.08f) hsv[2] = 1f
                currentColor = Color.HSVToColor(hsv)
                syncVisuals(fromWheel = true)
            }

            valSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingUi) return
                    hsv[2] = progress / 100f
                    currentColor = Color.HSVToColor(hsv)
                    syncVisuals(fromWheel = true)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })

            // 1. 2D HSV Color Wheel centered
            val wheelWrap = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                setPadding(0, d(6), 0, d(10))
            }
            wheelWrap.addView(wheel, LinearLayout.LayoutParams(d(220), d(220)))
            box.addView(wheelWrap)

            // 2. Brightness slider
            val valRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, d(2), 0, d(10))
            }
            valRow.addView(tvVal.apply { layoutParams = LinearLayout.LayoutParams(d(104), ViewGroup.LayoutParams.WRAP_CONTENT) })
            valRow.addView(valSeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            box.addView(valRow)

            // 3. Preview + Hex Row
            val hexRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, d(4), 0, d(12))
            }
            val btnApplyHex = TextView(context).apply {
                text = "Set Hex"
                setTextColor(LiquidGlass.C_TEXT)
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                background = LiquidGlass.frostedPill(context, 14f)
                setPadding(d(12), d(10), d(12), d(10))
                setOnClickListener {
                    val raw = etHex.text?.toString()?.trim()?.removePrefix("#") ?: ""
                    if (raw.length == 6) {
                        runCatching {
                            currentColor = Color.parseColor("#$raw")
                            syncVisuals()
                        }
                    }
                }
            }
            LiquidGlass.attachPressPhysics(btnApplyHex, false, false)
            hexRow.addView(previewChip)
            hexRow.addView(etHex)
            hexRow.addView(btnApplyHex)
            box.addView(hexRow)

            // 4. Quick AMOLED Swatches (2 rows of 6)
            for (rowChunk in QUICK_SWATCHES.toList().chunked(6)) {
                val swRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(0, d(4), 0, d(4))
                }
                for (col in rowChunk) {
                    val sw = View(context).apply {
                        contentDescription = SWATCH_NAMES.getOrNull(QUICK_SWATCHES.indexOf(col)) ?: "Color"
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(col)
                            setStroke(d(1), Color.parseColor("#55FFFFFF"))
                        }
                        layoutParams = LinearLayout.LayoutParams(d(36), d(36)).apply {
                            marginStart = d(5); marginEnd = d(5)
                        }
                        setOnClickListener {
                            currentColor = col
                            syncVisuals()
                        }
                    }
                    LiquidGlass.attachPressPhysics(sw, false, false)
                    swRow.addView(sw)
                }
                box.addView(swRow)
            }

            // 5. Apply CTA
            val btnDone = TextView(context).apply {
                text = "Apply Color"
                setTextColor(Color.parseColor("#080A0F"))
                textSize = 14.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                background = LiquidGlass.whitePill(context, 16f)
                setPadding(d(18), d(13), d(18), d(13))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = d(14)
                }
                setOnClickListener {
                    onColorPicked(currentColor)
                    dismiss.run()
                }
            }
            LiquidGlass.attachPressPhysics(btnDone, true, false)
            box.addView(btnDone)

            syncVisuals()
        }
    }

    private class HsvColorWheelView(context: Context) : View(context) {
        var onHueSatChanged: ((Float, Float) -> Unit)? = null
        private var hue = 0f
        private var sat = 0f
        private var wheelRadius = 1f
        private var cx = 0f
        private var cy = 0f

        private val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#44FFFFFF")
            strokeWidth = 2f * context.resources.displayMetrics.density
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val thumbRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.BLACK
            strokeWidth = 2.5f * context.resources.displayMetrics.density
        }

        fun setHueSat(h: Float, s: Float) {
            hue = h.coerceIn(0f, 360f)
            sat = s.coerceIn(0f, 1f)
            contentDescription = "Color wheel. You can type a color code or choose a swatch below instead."
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            cx = w / 2f
            cy = h / 2f
            wheelRadius = min(w, h) * 0.45f
            val sweep = SweepGradient(
                cx, cy,
                intArrayOf(
                    Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN,
                    Color.BLUE, Color.MAGENTA, Color.RED
                ),
                null
            )
            val rad = RadialGradient(cx, cy, wheelRadius, Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            wheelPaint.shader = ComposeShader(sweep, rad, PorterDuff.Mode.SRC_OVER)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawCircle(cx, cy, wheelRadius, wheelPaint)
            canvas.drawCircle(cx, cy, wheelRadius, rimPaint)
            val radAngle = Math.toRadians(hue.toDouble())
            val tx = cx + (cos(radAngle) * sat * wheelRadius).toFloat()
            val ty = cy + (sin(radAngle) * sat * wheelRadius).toFloat()
            val rThumb = 10f * resources.displayMetrics.density
            thumbPaint.color = Color.HSVToColor(floatArrayOf(hue, sat, 1f))
            canvas.drawCircle(tx, ty, rThumb, thumbPaint)
            canvas.drawCircle(tx, ty, rThumb, thumbRimPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - cx
                    val dy = event.y - cy
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    sat = (dist / wheelRadius).coerceIn(0f, 1f)
                    var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                    if (deg < 0f) deg += 360f
                    hue = deg
                    onHueSatChanged?.invoke(hue, sat)
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
