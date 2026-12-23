package com.yingsheng.hayloufun.hr.pulse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1. Three-ring WHOOP/Pulse Readiness Gauge (Sleep %, Recovery %, Strain 0..21)
 *    Tap any ring to jump directly to Sleep (0), Recovery (1), or Strain (2).
 */
class PulseRingsView(context: Context) : View(context) {
    var onRingTapped: ((Int) -> Unit)? = null
    private var sleepPct: Int? = null
    private var recoveryPct: Int? = null
    private var strainPct: Int = 0
    private var strain21: Double = 0.0

    private val dp = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#1D212B")
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B0B8C7")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7D8596")
        textAlign = Paint.Align.CENTER
    }
    private val oval = RectF()

    fun setMetrics(sleep: Int?, recovery: Int?, strainTargetPct: Int, strainScore21: Double) {
        this.sleepPct = sleep
        this.recoveryPct = recovery
        this.strainPct = strainTargetPct.coerceIn(0, 160)
        this.strain21 = strainScore21
        contentDescription = "Sleep ${sleep?.let { "$it percent" } ?: "not available"}, " +
            "recovery ${recovery?.let { "$it percent" } ?: "not available"}, " +
            "strain ${String.format(java.util.Locale.US, "%.1f", strainScore21)}, $strainPct percent of target"
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP && width > 0) {
            val idx = ((event.x / width) * 3f).toInt().coerceIn(0, 2)
            onRingTapped?.invoke(idx)
            performClick()
            return true
        }
        return event.action == MotionEvent.ACTION_DOWN || super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (138 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val colW = w / 3f
        val stroke = 8f * dp
        val radius = min(colW * 0.35f, h * 0.31f)
        val cy = h * 0.43f

        trackPaint.strokeWidth = stroke
        arcPaint.strokeWidth = stroke
        valPaint.textSize = 18.5f * dp
        lblPaint.textSize = 10.5f * dp
        subPaint.textSize = 10f * dp

        val recColor = when {
            recoveryPct == null -> Color.parseColor("#525A6B")
            recoveryPct!! >= 67 -> Color.parseColor("#22C55E")
            recoveryPct!! >= 34 -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#EF4444")
        }

        drawRing(canvas, colW * 0.5f, cy, radius, (sleepPct ?: 0) / 100f,
            Color.parseColor("#60A5FA"), sleepPct?.let { "$it%" } ?: "--", "SLEEP", "Tap for stages")
        drawRing(canvas, colW * 1.5f, cy, radius, (recoveryPct ?: 0) / 100f,
            recColor, recoveryPct?.let { "$it%" } ?: "--", "RECOVERY",
            when {
                recoveryPct == null -> "Calibrating"
                recoveryPct!! >= 67 -> "Peak Ready"
                recoveryPct!! >= 34 -> "Moderate"
                else -> "Rest Needed"
            })
        drawRing(canvas, colW * 2.5f, cy, radius, min(1f, strainPct / 100f),
            Color.parseColor("#EF4444"), String.format("%.1f", strain21), "STRAIN", "$strainPct% target")
    }

    private fun drawRing(
        canvas: Canvas, cx: Float, cy: Float, r: Float, pct: Float,
        color: Int, valueText: String, label: String, sub: String
    ) {
        oval.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(oval, -90f, 360f, false, trackPaint)
        if (pct > 0.01f) {
            arcPaint.color = color
            canvas.drawArc(oval, -90f, 360f * pct.coerceIn(0f, 1f), false, arcPaint)
        }
        canvas.drawText(valueText, cx, cy + valPaint.textSize * 0.34f, valPaint)
        canvas.drawText(label, cx, cy + r + 19f * dp, lblPaint)
        canvas.drawText(sub, cx, cy + r + 33f * dp, subPaint)
    }
}

/**
 * 2. 24-Hour Intraday Heart Rate Area Chart with RHR dashed baseline & touch scrubbing.
 */
class PulseIntradayHrChartView(context: Context) : View(context) {
    private var hourly: List<Int?> = List(24) { null }
    private var rhr: Int? = null
    private var scrubHour: Int = -1
    private val dp = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A1F2B")
        strokeWidth = 1f * dp
    }
    private val rhrPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#60A5FA")
        strokeWidth = 1.1f * dp
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(5f * dp, 4f * dp), 0f)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F87171")
        strokeWidth = 2.2f * dp
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B93A5")
        textSize = 10f * dp
    }
    private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * dp
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    fun setData(hourlyAvg: List<Int?>, rhrBpm: Int?) {
        hourly = hourlyAvg
        rhr = rhrBpm
        val seen = hourlyAvg.filterNotNull()
        contentDescription = if (seen.isEmpty()) "Heart rate by hour: no readings for this day" else
            "Heart rate by hour: ${seen.min()} to ${seen.max()} beats per minute" +
                (rhrBpm?.let { ", resting $it" } ?: "")
        scrubHour = -1
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val padL = 28f * dp
                val plotW = max(1f, width - padL - 10f * dp)
                val h = (((event.x - padL) / plotW) * 23f).roundToInt().coerceIn(0, 23)
                if (h != scrubHour) { scrubHour = h; invalidate() }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (156 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val padL = 30f * dp
        val padR = 10f * dp
        val padT = 18f * dp
        val padB = 22f * dp
        val plotW = w - padL - padR
        val plotH = h - padT - padB

        val valid = hourly.filterNotNull()
        if (valid.isEmpty()) {
            lblPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("No intraday HR samples for this day", w * 0.5f, h * 0.52f, lblPaint)
            return
        }

        val minV = max(40f, (valid.minOrNull()!! - 8).toFloat())
        val maxV = max(minV + 30f, (valid.maxOrNull()!! + 10).toFloat())
        val span = maxV - minV

        // Horizontal grid + Y labels
        lblPaint.textAlign = Paint.Align.RIGHT
        for (f in floatArrayOf(0f, 0.5f, 1f)) {
            val y = padT + plotH * f
            canvas.drawLine(padL, y, w - padR, y, gridPaint)
            val v = (maxV - f * span).roundToInt()
            canvas.drawText("$v", padL - 5f * dp, y + 3.5f * dp, lblPaint)
        }

        // RHR dashed reference line
        rhr?.let { r ->
            val ry = padT + plotH * (1f - ((r - minV) / span).coerceIn(0f, 1f))
            canvas.drawLine(padL, ry, w - padR, ry, rhrPaint)
        }

        val pts = ArrayList<Pair<Float, Float>>()
        for (hr in 0 until 24) {
            val v = hourly.getOrNull(hr) ?: continue
            val x = padL + (hr / 23f) * plotW
            val y = padT + plotH * (1f - ((v - minV) / span).coerceIn(0f, 1f))
            pts.add(x to y)
        }

        if (pts.size >= 2) {
            val line = Path()
            val area = Path()
            line.moveTo(pts[0].first, pts[0].second)
            area.moveTo(pts[0].first, padT + plotH)
            area.lineTo(pts[0].first, pts[0].second)
            for (i in 1 until pts.size) {
                val prev = pts[i - 1]
                val cur = pts[i]
                val mx = (prev.first + cur.first) * 0.5f
                line.cubicTo(mx, prev.second, mx, cur.second, cur.first, cur.second)
                area.cubicTo(mx, prev.second, mx, cur.second, cur.first, cur.second)
            }
            area.lineTo(pts.last().first, padT + plotH)
            area.close()

            fillPaint.shader = LinearGradient(
                0f, padT, 0f, padT + plotH,
                Color.parseColor("#44EF4444"), Color.parseColor("#00EF4444"),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(area, fillPaint)
            canvas.drawPath(line, linePaint)
        }

        // X-axis labels
        lblPaint.textAlign = Paint.Align.CENTER
        val ticks = intArrayOf(0, 6, 12, 18, 23)
        val labels = arrayOf("12a", "6a", "12p", "6p", "11p")
        for (i in ticks.indices) {
            val x = padL + (ticks[i] / 23f) * plotW
            canvas.drawText(labels[i], x, h - 5f * dp, lblPaint)
        }

        // Scrub indicator
        if (scrubHour in 0..23) {
            val sv = hourly.getOrNull(scrubHour)
            val sx = padL + (scrubHour / 23f) * plotW
            canvas.drawLine(sx, padT, sx, padT + plotH, gridPaint)
            val hrLbl = when {
                scrubHour == 0 -> "12 AM"
                scrubHour < 12 -> "$scrubHour AM"
                scrubHour == 12 -> "12 PM"
                else -> "${scrubHour - 12} PM"
            }
            val txt = if (sv != null) "$hrLbl · $sv bpm" else "$hrLbl · --"
            tipPaint.textAlign = if (sx > w * 0.65f) Paint.Align.RIGHT else Paint.Align.LEFT
            canvas.drawText(txt, if (sx > w * 0.65f) sx - 6f * dp else sx + 6f * dp, 13f * dp, tipPaint)
            if (sv != null) {
                val sy = padT + plotH * (1f - ((sv - minV) / span).coerceIn(0f, 1f))
                dotPaint.color = Color.WHITE
                canvas.drawCircle(sx, sy, 4f * dp, dotPaint)
            }
        }
    }
}

/**
 * 3. Strain Target Horizontal Bar with shaded optimal zone (e.g. 85–115%).
 */
class PulseStrainTargetBarView(context: Context) : View(context) {
    private var pct: Int = 0
    private var lowPct: Int = 85
    private var highPct: Int = 115
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setTarget(currentPct: Int, low: Int, high: Int) {
        pct = currentPct.coerceIn(0, 150)
        lowPct = low
        highPct = high
        contentDescription = "Strain $pct percent. Target $low to $high percent"
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (26 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val cy = height * 0.5f
        val barH = 10f * dp
        val maxScale = 140f

        // Background track
        paint.color = Color.parseColor("#1D212B")
        rect.set(0f, cy - barH * 0.5f, w, cy + barH * 0.5f)
        canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, paint)

        // Shaded optimal target band
        val zL = (lowPct / maxScale).coerceIn(0f, 1f) * w
        val zR = (highPct / maxScale).coerceIn(0f, 1f) * w
        paint.color = Color.parseColor("#3322C55E")
        rect.set(zL, cy - barH * 0.75f, zR, cy + barH * 0.75f)
        canvas.drawRoundRect(rect, 4f * dp, 4f * dp, paint)

        // Current fill
        val curX = (pct / maxScale).coerceIn(0.02f, 1f) * w
        paint.color = when {
            pct in lowPct..highPct -> Color.parseColor("#22C55E")
            pct > highPct -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#EF4444")
        }
        rect.set(0f, cy - barH * 0.5f, curX, cy + barH * 0.5f)
        canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, paint)

        // Marker dot
        paint.color = Color.WHITE
        canvas.drawCircle(curX.coerceIn(5f * dp, w - 5f * dp), cy, 5f * dp, paint)
    }
}

/**
 * 4. Stacked Horizontal Sleep Stages Bar (Deep / REM / Light / Awake).
 */
class PulseSleepStagesView(context: Context) : View(context) {
    private var deepMin = 0
    private var remMin = 0
    private var lightMin = 0
    private var awakeMin = 0
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A7B0C0")
        textSize = 11f * dp
    }
    private val rect = RectF()

    fun setStages(totalMin: Int?, deep: Int?, rem: Int?, awake: Int?) {
        val tot = totalMin ?: 0
        deepMin = deep ?: 0
        remMin = rem ?: 0
        awakeMin = awake ?: 0
        lightMin = max(0, tot - deepMin - remMin)
        contentDescription = if (tot <= 0) "No sleep stages for this night" else
            "Sleep stages in minutes: deep $deepMin, REM $remMin, light $lightMin, awake $awakeMin"
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (62 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val total = deepMin + remMin + lightMin + awakeMin
        val barH = 14f * dp
        val barY = 8f * dp

        if (total <= 0) {
            paint.color = Color.parseColor("#1D212B")
            rect.set(0f, barY, w, barY + barH)
            canvas.drawRoundRect(rect, 7f * dp, 7f * dp, paint)
            lblPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("No sleep stage breakdown recorded for this night", w * 0.5f, 44f * dp, lblPaint)
            return
        }

        val segs = listOf(
            Triple("Deep", deepMin, Color.parseColor("#6366F1")),
            Triple("REM", remMin, Color.parseColor("#38BDF8")),
            Triple("Light", lightMin, Color.parseColor("#60A5FA")),
            Triple("Awake", awakeMin, Color.parseColor("#F59E0B"))
        )
        var x = 0f
        for ((_, mins, col) in segs) {
            if (mins <= 0) continue
            val sw = (mins.toFloat() / total) * w
            paint.color = col
            rect.set(x, barY, x + max(3f * dp, sw - 2f * dp), barY + barH)
            canvas.drawRoundRect(rect, 4f * dp, 4f * dp, paint)
            x += sw
        }

        val colW = w / 4f
        lblPaint.textAlign = Paint.Align.LEFT
        segs.forEachIndexed { idx, (name, mins, col) ->
            val lx = idx * colW
            paint.color = col
            canvas.drawCircle(lx + 4f * dp, 41f * dp, 3.5f * dp, paint)
            val pct = ((mins * 100f) / total).roundToInt()
            canvas.drawText("$name ${mins}m", lx + 11f * dp, 44.5f * dp, lblPaint)
            canvas.drawText("$pct%", lx + 11f * dp, 57f * dp, lblPaint)
        }
    }
}

/**
 * 5. 14-Day Metric Bar/Dot Chart with Shaded 30-Night Personal Usual Range Band
 *    (powers HRV Status, Resting HR, and Sleep Duration vs Need!).
 */
class PulseBandChartView(context: Context) : View(context) {
    private var dates: List<String> = emptyList()
    private var values: List<Double?> = emptyList()
    private var bandLow: Double? = null
    private var bandHigh: Double? = null
    private var unit: String = ""
    private var accentColor: Int = Color.parseColor("#60A5FA")
    private var scrubIdx: Int = -1

    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B93A5")
        textSize = 10f * dp
    }
    private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * dp
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val rect = RectF()

    fun setSeries(
        datesIso: List<String>,
        vals: List<Double?>,
        usualLow: Double?,
        usualHigh: Double?,
        unitLabel: String,
        color: Int
    ) {
        dates = datesIso.takeLast(14)
        values = vals.takeLast(14)
        bandLow = usualLow
        bandHigh = usualHigh
        unit = unitLabel
        accentColor = color
        val seen = values.filterNotNull()
        contentDescription = if (seen.isEmpty()) "No $unitLabel data yet" else
            "Last ${dates.size} days, $unitLabel: latest ${seen.last().roundToInt()}, " +
                "${seen.min().roundToInt()} to ${seen.max().roundToInt()}" +
                (if (usualLow != null && usualHigh != null) ", usual range ${usualLow.roundToInt()} to ${usualHigh.roundToInt()}" else "")
        scrubIdx = -1
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (dates.isEmpty()) return false
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val padL = 32f * dp
                val plotW = max(1f, width - padL - 10f * dp)
                val i = (((event.x - padL) / plotW) * (dates.size - 1)).roundToInt().coerceIn(0, dates.size - 1)
                if (i != scrubIdx) { scrubIdx = i; invalidate() }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (150 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val padL = 34f * dp
        val padR = 10f * dp
        val padT = 18f * dp
        val padB = 22f * dp
        val plotW = w - padL - padR
        val plotH = h - padT - padB

        val valid = values.filterNotNull()
        if (valid.isEmpty()) {
            lblPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("No $unit data recorded yet", w * 0.5f, h * 0.52f, lblPaint)
            return
        }

        val allNums = valid + listOfNotNull(bandLow, bandHigh)
        val minV = (allNums.minOrNull()!! * 0.88).toFloat()
        val maxV = max(minV + 10f, (allNums.maxOrNull()!! * 1.12).toFloat())
        val span = maxV - minV

        // Shaded 30-night usual range band
        if (bandLow != null && bandHigh != null) {
            val yTop = padT + plotH * (1f - ((bandHigh!!.toFloat() - minV) / span).coerceIn(0f, 1f))
            val yBot = padT + plotH * (1f - ((bandLow!!.toFloat() - minV) / span).coerceIn(0f, 1f))
            bandPaint.color = Color.argb(38, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            canvas.drawRect(padL, min(yTop, yBot), w - padR, max(yTop, yBot), bandPaint)
        }

        // Y-axis ticks
        lblPaint.textAlign = Paint.Align.RIGHT
        paint.color = Color.parseColor("#1A1F2B")
        paint.strokeWidth = 1f * dp
        for (f in floatArrayOf(0f, 0.5f, 1f)) {
            val y = padT + plotH * f
            canvas.drawLine(padL, y, w - padR, y, paint)
            canvas.drawText("${(maxV - f * span).roundToInt()}", padL - 5f * dp, y + 3.5f * dp, lblPaint)
        }

        val n = values.size
        val slotW = plotW / max(1, n)
        val barW = min(14f * dp, slotW * 0.52f)
        linePaint.color = accentColor

        for (i in 0 until n) {
            val v = values[i]
            val cx = padL + (i + 0.5f) * slotW
            if (v != null) {
                val y = padT + plotH * (1f - ((v.toFloat() - minV) / span).coerceIn(0f, 1f))
                val outOfBand = (bandLow != null && v < bandLow!!) || (bandHigh != null && v > bandHigh!!)
                paint.color = if (i == scrubIdx) Color.WHITE else if (outOfBand) Color.parseColor("#F59E0B") else accentColor
                rect.set(cx - barW * 0.5f, y, cx + barW * 0.5f, padT + plotH)
                canvas.drawRoundRect(rect, 3.5f * dp, 3.5f * dp, paint)
            }
            if (i == 0 || i == n - 1 || i == n / 2) {
                lblPaint.textAlign = Paint.Align.CENTER
                val lbl = dates.getOrNull(i)?.let { if (it.length >= 10) it.substring(5) else it } ?: ""
                canvas.drawText(lbl, cx, h - 5f * dp, lblPaint)
            }
        }

        if (scrubIdx in 0 until n) {
            val sv = values[scrubIdx]
            val d = dates.getOrNull(scrubIdx) ?: ""
            val cx = padL + (scrubIdx + 0.5f) * slotW
            val txt = if (sv != null) "$d · ${sv.roundToInt()} $unit" else "$d · --"
            tipPaint.textAlign = if (cx > w * 0.6f) Paint.Align.RIGHT else Paint.Align.LEFT
            canvas.drawText(txt, if (cx > w * 0.6f) cx - 4f * dp else cx + 4f * dp, 13f * dp, tipPaint)
        }
    }
}

/**
 * 6. Dual-Line 14-Day Recovery % vs. Strain Chart with smooth curves & touch scrub.
 */
class PulseTrendChartView(context: Context) : View(context) {
    private var scores: List<PulseDailyScore> = emptyList()
    private var scrubIdx: Int = -1
    private val dp = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A1F2B")
        strokeWidth = 1f * dp
    }
    private val recLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * dp
        color = Color.parseColor("#22C55E")
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val strainLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * dp
        color = Color.parseColor("#EF4444")
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8C95A6")
        textSize = 10f * dp
    }
    private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * dp
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    fun setScores(recent: List<PulseDailyScore>) {
        scores = recent.takeLast(14)
        contentDescription = scores.lastOrNull()?.let { s ->
            "Recovery and strain, last ${scores.size} days. Latest: recovery " +
                "${s.recoveryScore?.let { "$it percent" } ?: "not available"}, strain ${String.format(java.util.Locale.US, "%.1f", s.strainScore21)}"
        } ?: "Recovery and strain: no data yet"
        scrubIdx = -1
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (scores.size < 2) return false
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val padL = 28f * dp
                val plotW = max(1f, width - padL - 12f * dp)
                val i = (((event.x - padL) / plotW) * (scores.size - 1)).roundToInt().coerceIn(0, scores.size - 1)
                if (i != scrubIdx) { scrubIdx = i; invalidate() }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (158 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val padL = 28f * dp
        val padR = 12f * dp
        val padT = 18f * dp
        val padB = 22f * dp
        val plotW = w - padL - padR
        val plotH = h - padT - padB

        lblPaint.textAlign = Paint.Align.RIGHT
        for (f in floatArrayOf(0f, 0.5f, 1f)) {
            val y = padT + plotH * f
            canvas.drawLine(padL, y, w - padR, y, gridPaint)
            canvas.drawText("${((1f - f) * 100).roundToInt()}%", padL - 4f * dp, y + 3.5f * dp, lblPaint)
        }

        if (scores.size < 2) {
            lblPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("Sync Health Connect for 14-day Recovery vs. Strain trends", w * 0.5f, h * 0.52f, lblPaint)
            return
        }

        val recPath = Path()
        val strainPath = Path()
        var recStarted = false
        val stepX = plotW / max(1, scores.size - 1)

        lblPaint.textAlign = Paint.Align.CENTER
        scores.forEachIndexed { idx, s ->
            val x = padL + idx * stepX
            val sy = padT + plotH * (1f - (s.strainScore21 / 21.0).toFloat().coerceIn(0f, 1f))
            if (idx == 0) strainPath.moveTo(x, sy) else strainPath.lineTo(x, sy)

            s.recoveryScore?.let { rec ->
                val ry = padT + plotH * (1f - (rec / 100f).coerceIn(0f, 1f))
                if (!recStarted) { recPath.moveTo(x, ry); recStarted = true }
                else recPath.lineTo(x, ry)
            }
            if (idx == 0 || idx == scores.size - 1 || idx == scores.size / 2) {
                val shortDate = if (s.dateIso.length >= 10) s.dateIso.substring(5) else s.dateIso
                canvas.drawText(shortDate, x, h - 5f * dp, lblPaint)
            }
        }

        canvas.drawPath(strainPath, strainLinePaint)
        if (recStarted) canvas.drawPath(recPath, recLinePaint)

        val focusIdx = if (scrubIdx in scores.indices) scrubIdx else scores.size - 1
        val s = scores[focusIdx]
        val fx = padL + focusIdx * stepX
        if (scrubIdx in scores.indices) canvas.drawLine(fx, padT, fx, padT + plotH, gridPaint)
        dotPaint.color = Color.parseColor("#EF4444")
        canvas.drawCircle(fx, padT + plotH * (1f - (s.strainScore21 / 21.0).toFloat().coerceIn(0f, 1f)), 4f * dp, dotPaint)
        s.recoveryScore?.let { rec ->
            dotPaint.color = Color.parseColor("#22C55E")
            canvas.drawCircle(fx, padT + plotH * (1f - (rec / 100f).coerceIn(0f, 1f)), 4f * dp, dotPaint)
        }
        val tip = "${s.dateIso.takeLast(5)} · Rec ${s.recoveryScore ?: "--"}% · Str ${s.strainScore21}"
        tipPaint.textAlign = if (fx > w * 0.55f) Paint.Align.RIGHT else Paint.Align.LEFT
        canvas.drawText(tip, if (fx > w * 0.55f) fx - 6f * dp else fx + 6f * dp, 13f * dp, tipPaint)
    }
}

/**
 * 7. 5-Zone Heart Rate Distribution Horizontal Bars (Z1..Z5).
 */
class PulseHrZonesView(context: Context) : View(context) {
    private var pcts: List<Int> = listOf(0, 0, 0, 0, 0)
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C2C9D6")
        textSize = 11f * dp
    }
    private val rect = RectF()

    fun setZones(zonePcts: List<Int>) {
        pcts = if (zonePcts.size == 5) zonePcts else listOf(0, 0, 0, 0, 0)
        contentDescription = "Time in heart rate zones: " +
            pcts.withIndex().joinToString(", ") { (i, p) -> "zone ${i + 1} $p percent" }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (132 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val labels = arrayOf("Z1 Warmup", "Z2 Endurance", "Z3 Tempo", "Z4 Threshold", "Z5 Peak")
        val colors = intArrayOf(
            Color.parseColor("#64748B"),
            Color.parseColor("#38BDF8"),
            Color.parseColor("#22C55E"),
            Color.parseColor("#F59E0B"),
            Color.parseColor("#EF4444")
        )
        val rowH = 24f * dp
        val labelW = 92f * dp
        val pctW = 36f * dp
        val barMaxW = max(10f, w - labelW - pctW)
        val barH = 9f * dp

        for (i in 0 until 5) {
            val cy = 14f * dp + i * rowH
            txtPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(labels[i], 0f, cy + 4f * dp, txtPaint)

            paint.color = Color.parseColor("#1A1F2B")
            rect.set(labelW, cy - barH * 0.5f, labelW + barMaxW, cy + barH * 0.5f)
            canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, paint)

            val p = pcts[i].coerceIn(0, 100)
            if (p > 0) {
                paint.color = colors[i]
                val bw = max(barH, (p / 100f) * barMaxW)
                rect.set(labelW, cy - barH * 0.5f, labelW + bw, cy + barH * 0.5f)
                canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, paint)
            }
            txtPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("$p%", w, cy + 4f * dp, txtPaint)
        }
    }
}

/**
 * 8. 24-Hour Intraday Energy Bank Curve.
 */
class PulseEnergyCurveView(context: Context) : View(context) {
    private var curve: List<Int> = emptyList()
    private val dp = resources.displayMetrics.density
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#34D399")
        strokeWidth = 2.2f * dp
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A1F2B")
        strokeWidth = 1f * dp
    }
    private val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B93A5")
        textSize = 10f * dp
        textAlign = Paint.Align.CENTER
    }

    fun setCurve(hourlyEnergy: List<Int>) {
        curve = hourlyEnergy
        contentDescription = if (curve.isEmpty()) "Energy by hour: no data" else
            "Energy by hour: ${curve.min()} to ${curve.max()} out of 100, now ${curve.last()}"
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (112 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val padL = 8f * dp
        val padR = 8f * dp
        val padT = 10f * dp
        val padB = 20f * dp
        val plotW = w - padL - padR
        val plotH = h - padT - padB

        canvas.drawLine(padL, padT + plotH * 0.5f, w - padR, padT + plotH * 0.5f, gridPaint)
        canvas.drawLine(padL, padT + plotH, w - padR, padT + plotH, gridPaint)
        if (curve.size < 2) return

        val line = Path()
        val area = Path()
        val stepX = plotW / (curve.size - 1)
        curve.forEachIndexed { i, v ->
            val x = padL + i * stepX
            val y = padT + plotH * (1f - (v / 100f).coerceIn(0f, 1f))
            if (i == 0) {
                line.moveTo(x, y)
                area.moveTo(x, padT + plotH)
                area.lineTo(x, y)
            } else {
                line.lineTo(x, y)
                area.lineTo(x, y)
            }
        }
        area.lineTo(padL + plotW, padT + plotH)
        area.close()
        fillPaint.shader = LinearGradient(
            0f, padT, 0f, padT + plotH,
            Color.parseColor("#3B34D399"), Color.parseColor("#0034D399"),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(area, fillPaint)
        canvas.drawPath(line, linePaint)

        val ticks = intArrayOf(0, 6, 12, 18, 23)
        val labels = arrayOf("12a", "6a", "12p", "6p", "11p")
        for (i in ticks.indices) {
            canvas.drawText(labels[i], padL + (ticks[i] / 23f) * plotW, h - 4f * dp, lblPaint)
        }
    }
}

/**
 * 9. Diverging Horizontal Bar Chart for Journal Recovery Correlations (+% Green / -% Coral).
 */
class PulseCorrelationBarsView(context: Context) : View(context) {
    private var items: List<JournalCorrelation> = emptyList()
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D0D7E3")
        textSize = 11.5f * dp
    }
    private val rect = RectF()

    fun setCorrelations(corrs: List<JournalCorrelation>) {
        items = corrs.take(6)
        contentDescription = if (items.isEmpty()) "Log any habit for 3 or more days to see its effect on recovery" else
            "Effect on next-day recovery: " + items.joinToString(", ") {
                "${it.label} ${if (it.deltaPct >= 0) "plus" else "minus"} ${kotlin.math.abs(it.deltaPct)} percent"
            }
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (items.isEmpty()) (38 * dp).toInt() else ((items.size * 30 + 12) * dp).toInt()
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        if (items.isEmpty()) {
            txtPaint.textAlign = Paint.Align.LEFT
            txtPaint.color = Color.parseColor("#8B93A5")
            canvas.drawText("Log any habit for 3+ days to unlock next-day Recovery % impact.", 0f, 22f * dp, txtPaint)
            return
        }

        val labelW = 104f * dp
        val valW = 54f * dp
        val barAreaW = max(20f, w - labelW - valW)
        val midX = labelW + barAreaW * 0.5f
        val maxAbs = max(15, items.maxOf { abs(it.deltaPct) })

        // Center zero line
        paint.color = Color.parseColor("#2B3140")
        paint.strokeWidth = 1f * dp
        canvas.drawLine(midX, 4f * dp, midX, height - 4f * dp, paint)

        items.forEachIndexed { idx, c ->
            val cy = 18f * dp + idx * 30f * dp
            txtPaint.color = Color.parseColor("#D0D7E3")
            txtPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(c.label, 0f, cy + 4f * dp, txtPaint)

            val halfMax = barAreaW * 0.46f
            val bw = max(4f * dp, (abs(c.deltaPct).toFloat() / maxAbs) * halfMax)
            paint.color = if (c.deltaPct >= 0) Color.parseColor("#22C55E") else Color.parseColor("#EF4444")
            if (c.deltaPct >= 0) {
                rect.set(midX + 1f * dp, cy - 5f * dp, midX + bw, cy + 5f * dp)
            } else {
                rect.set(midX - bw, cy - 5f * dp, midX - 1f * dp, cy + 5f * dp)
            }
            canvas.drawRoundRect(rect, 3f * dp, 3f * dp, paint)

            txtPaint.color = paint.color
            txtPaint.textAlign = Paint.Align.RIGHT
            val sign = if (c.deltaPct >= 0) "+" else ""
            canvas.drawText("$sign${c.deltaPct}% (${c.loggedDays}d)", w, cy + 4f * dp, txtPaint)
        }
    }
}
