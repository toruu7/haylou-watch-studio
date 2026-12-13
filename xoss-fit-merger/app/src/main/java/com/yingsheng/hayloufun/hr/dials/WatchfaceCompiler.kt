package com.yingsheng.hayloufun.hr.dials

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-JVM Watch 4S (LS25 / 466x466 AMOLED) ARGB565-RLE binary compiler.
 * Matches scripts/watchface_bin_maker.py byte-for-byte.
 */
object WatchfaceBinaryEncoder {

    enum class ClockPosition(val label: String, val positions: Array<Pair<Int, Int>>) {
        TOP(
            "Top",
            arrayOf(130 to 46, 178 to 46, 240 to 46, 288 to 46)
        ),
        CENTER(
            "Center",
            arrayOf(130 to 198, 178 to 198, 240 to 198, 288 to 198)
        ),
        BOTTOM(
            "Bottom",
            arrayOf(130 to 342, 178 to 342, 240 to 342, 288 to 342)
        ),
        NONE(
            "No Clock",
            arrayOf(130 to 46, 178 to 46, 240 to 46, 288 to 46)
        )
    }

    /**
     * Encode an ARGB8888 IntArray (width * height) into a Watch 4S ARGB565-RLE image blob:
     *   - height * uint32_le((rowLen << 21) | (rowOff & 0x1FFFFF))
     *   - concatenated per-row RLE payloads (3 bytes per pixel: [A, rgb565_hi, rgb565_lo])
     */
    fun encodeRleImage(argbPixels: IntArray, width: Int, height: Int): ByteArray {
        require(argbPixels.size == width * height) {
            "Expected ${width * height} pixels, got ${argbPixels.size}"
        }
        val rowBlobs = ArrayList<ByteArray>(height)
        val rowBuf = ByteArrayOutputStream(width * 3)
        val rowPixels = ByteArray(width * 3)

        for (y in 0 until height) {
            val rowStart = y * width
            for (x in 0 until width) {
                val px = argbPixels[rowStart + x]
                val a = (px ushr 24) and 0xFF
                val idx = x * 3
                if (a == 0) {
                    rowPixels[idx] = 0
                    rowPixels[idx + 1] = 0
                    rowPixels[idx + 2] = 0
                } else {
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    val rgb565 = ((r and 0xF8) shl 8) or ((g and 0xFC) shl 3) or (b ushr 3)
                    rowPixels[idx] = a.toByte()
                    rowPixels[idx + 1] = ((rgb565 ushr 8) and 0xFF).toByte()
                    rowPixels[idx + 2] = (rgb565 and 0xFF).toByte()
                }
            }

            rowBuf.reset()
            var x = 0
            while (x < width) {
                val base = x * 3
                val p0 = rowPixels[base]
                val p1 = rowPixels[base + 1]
                val p2 = rowPixels[base + 2]
                var runLen = 1
                while (x + runLen < width && runLen < 127) {
                    val nb = (x + runLen) * 3
                    if (rowPixels[nb] == p0 && rowPixels[nb + 1] == p1 && rowPixels[nb + 2] == p2) {
                        runLen++
                    } else {
                        break
                    }
                }
                if (runLen >= 2) {
                    rowBuf.write(0x80 or runLen)
                    rowBuf.write(p0.toInt() and 0xFF)
                    rowBuf.write(p1.toInt() and 0xFF)
                    rowBuf.write(p2.toInt() and 0xFF)
                    x += runLen
                } else {
                    val litStart = x
                    var litLen = 0
                    while (x < width && litLen < 127) {
                        if (x + 1 < width) {
                            val b0 = x * 3
                            val b1 = (x + 1) * 3
                            if (rowPixels[b0] == rowPixels[b1] &&
                                rowPixels[b0 + 1] == rowPixels[b1 + 1] &&
                                rowPixels[b0 + 2] == rowPixels[b1 + 2]
                            ) {
                                break
                            }
                        }
                        x++
                        litLen++
                    }
                    rowBuf.write(litLen)
                    rowBuf.write(rowPixels, litStart * 3, litLen * 3)
                }
            }
            val encodedRow = rowBuf.toByteArray()
            check(encodedRow.size <= 0x7FF) { "Row $y RLE exceeds 11-bit length (${encodedRow.size})" }
            rowBlobs.add(encodedRow)
        }

        val headerBytes = height * 4
        var totalPayload = 0
        for (rb in rowBlobs) totalPayload += rb.size

        val out = ByteArray(headerBytes + totalPayload)
        var curOff = headerBytes
        for (y in 0 until height) {
            val rb = rowBlobs[y]
            check(curOff <= 0x1FFFFF) { "Row $y offset exceeds 21-bit Watch 4S limit ($curOff)" }
            val entry = (rb.size shl 21) or (curOff and 0x1FFFFF)
            putU32(out, y * 4, entry)
            System.arraycopy(rb, 0, out, curOff, rb.size)
            curOff += rb.size
        }
        return out
    }

    /**
     * Build a complete Watch 4S .bin file (0x98-byte header + 4-byte 0xFF-padded blobs)
     * and verify it with WatchfaceValidator before returning.
     */
    fun buildWatchfaceBin(
        bg466: IntArray,
        prev280: IntArray,
        digits46x71: List<IntArray>,
        clockPos: ClockPosition
    ): ByteArray {
        require(digits46x71.size == 10) { "Need exactly 10 digit bitmaps (0..9)" }

        val bgBlob = encodeRleImage(bg466, WatchfaceValidator.WATCH_W, WatchfaceValidator.WATCH_H)
        val digitBlobs = digits46x71.map {
            encodeRleImage(it, WatchfaceValidator.DIGIT_W, WatchfaceValidator.DIGIT_H)
        }
        val prevBlob = encodeRleImage(prev280, WatchfaceValidator.PREV_W, WatchfaceValidator.PREV_H)

        val blobs = ByteArrayOutputStream(bgBlob.size + prevBlob.size + 65536)
        fun appendPadded(blob: ByteArray): Int {
            val offset = WatchfaceValidator.HEADER_SIMPLE_SIZE + blobs.size()
            blobs.write(blob)
            val pad = (4 - (blob.size % 4)) % 4
            for (i in 0 until pad) blobs.write(0xFF)
            return offset
        }

        val bgOff = appendPadded(bgBlob)
        check(bgOff == WatchfaceValidator.HEADER_SIMPLE_SIZE)
        val digitOffsets = IntArray(10) { i -> appendPadded(digitBlobs[i]) }
        val prevOff = appendPadded(prevBlob)

        val header = ByteArray(WatchfaceValidator.HEADER_SIMPLE_SIZE)
        // 0x00..0x0F: <HHIHHHH (2, 0xFFFF, prevOff, 280, 280, 0x0010, 0x0065)
        putU16(header, 0x00, 2)
        putU16(header, 0x02, 0xFFFF)
        putU32(header, 0x04, prevOff)
        putU16(header, 0x08, WatchfaceValidator.PREV_W)
        putU16(header, 0x0A, WatchfaceValidator.PREV_H)
        putU16(header, 0x0C, 0x0010)
        putU16(header, 0x0E, 0x0065)

        // 0x10..0x64: [0x01, 0x01, 0x00] + 10 * <IHH(digitOff, 46, 71) + 2 zero bytes
        header[0x10] = 0x01
        header[0x11] = 0x01
        header[0x12] = 0x00
        for (i in 0 until 10) {
            val base = 0x13 + i * 8
            putU32(header, base, digitOffsets[i])
            putU16(header, base + 4, WatchfaceValidator.DIGIT_W)
            putU16(header, base + 6, WatchfaceValidator.DIGIT_H)
        }

        // 0x65..0x97: [0x01, 0x00, 0x00, 0x00, 0x00, 0x00] + <IHH(0x98, 466, 466)
        //             + [0x01, 0x02, 0x00, 0x00, 0x00, 0x00] + 4 * <HH(cx, cy)
        header[0x65] = 0x01
        putU32(header, 0x6B, bgOff)
        putU16(header, 0x6F, WatchfaceValidator.WATCH_W)
        putU16(header, 0x71, WatchfaceValidator.WATCH_H)
        header[0x73] = 0x01
        header[0x74] = 0x02
        val pos = clockPos.positions
        for (i in 0 until 4) {
            putU16(header, 0x79 + i * 4, pos[i].first)
            putU16(header, 0x7B + i * 4, pos[i].second)
        }

        val blobBytes = blobs.toByteArray()
        val result = ByteArray(header.size + blobBytes.size)
        System.arraycopy(header, 0, result, 0, header.size)
        System.arraycopy(blobBytes, 0, result, header.size, blobBytes.size)

        val checkRes = WatchfaceValidator.validate(result)
        check(checkRes.valid) { "Compiled watchface failed safety validator: ${checkRes.reason}" }
        return result
    }

    /**
     * Build a 4-digit-table (dtH1, dtH0, dtM1, dtM0) circular-quadrant "Fluid Number"
     * Watch 4S .bin file (0x190-byte header + 4-byte 0xFF-padded RLE blobs) and validate it.
     */
    fun buildFluidNumberBin(
        bg466: IntArray,
        prev280: IntArray,
        quadDigitTables: List<List<IntArray?>>,
        quadSize: Int = 233
    ): ByteArray {
        require(quadDigitTables.size == 4) { "Need exactly 4 quadrant digit tables (H1, H0, M1, M0)" }
        for (t in quadDigitTables) {
            require(t.size == 10) { "Each quadrant digit table must have 10 entries (0..9)" }
        }

        val headerSize = 0x190 // 16 + (4 * 83 + 2) + (14 + 34 + 2) = 400 = 0x190 (4-byte aligned)
        val bgBlob = encodeRleImage(bg466, WatchfaceValidator.WATCH_W, WatchfaceValidator.WATCH_H)
        val emptyBlob = encodeRleImage(IntArray(quadSize * quadSize), quadSize, quadSize)
        val prevBlob = encodeRleImage(prev280, WatchfaceValidator.PREV_W, WatchfaceValidator.PREV_H)

        val blobs = ByteArrayOutputStream(bgBlob.size + prevBlob.size + 360_000)
        fun appendPadded(blob: ByteArray): Int {
            val offset = headerSize + blobs.size()
            blobs.write(blob)
            val pad = (4 - (blob.size % 4)) % 4
            for (i in 0 until pad) blobs.write(0xFF)
            return offset
        }

        val bgOff = appendPadded(bgBlob)
        check(bgOff == headerSize)
        val dtOffsets = Array(4) { q ->
            IntArray(10) { d ->
                val px = quadDigitTables[q][d]
                val blob = if (px != null) encodeRleImage(px, quadSize, quadSize) else emptyBlob
                appendPadded(blob)
            }
        }
        val prevOff = appendPadded(prevBlob)

        val header = ByteArray(headerSize)
        // 0x00..0x0F: flags=2, magic=0xFFFF, prevOff, 280, 280, dtOff=0x0010, loOff=0x015E
        putU16(header, 0x00, 2)
        putU16(header, 0x02, 0xFFFF)
        putU32(header, 0x04, prevOff)
        putU16(header, 0x08, WatchfaceValidator.PREV_W)
        putU16(header, 0x0A, WatchfaceValidator.PREV_H)
        putU16(header, 0x0C, 0x0010)
        putU16(header, 0x0E, 0x015E)

        // 0x10..0x15D: 4 digit tables (01 01 <id> + 10 * <IHH) + 00 00 terminator
        var tp = 0x10
        for (q in 0 until 4) {
            header[tp] = 0x01
            header[tp + 1] = 0x01
            header[tp + 2] = q.toByte()
            tp += 3
            for (d in 0 until 10) {
                putU32(header, tp + d * 8, dtOffsets[q][d])
                putU16(header, tp + d * 8 + 4, quadSize)
                putU16(header, tp + d * 8 + 6, quadSize)
            }
            tp += 80
        }
        // 0x15C..0x15D already 0x00 0x00

        // 0x15E..0x16B: 01 00 static BG (x=0, y=0, off=bgOff, w=466, h=466)
        var lp = 0x15E
        header[lp] = 0x01
        header[lp + 1] = 0x00
        putU32(header, lp + 6, bgOff)
        putU16(header, lp + 10, WatchfaceValidator.WATCH_W)
        putU16(header, lp + 12, WatchfaceValidator.WATCH_H)
        lp += 14

        // 0x16C..0x18D: 01 02 digital clock (dt0, dt1, dt2, dt3) + 4 quadrant coords
        header[lp] = 0x01
        header[lp + 1] = 0x02
        header[lp + 2] = 0
        header[lp + 3] = 1
        header[lp + 4] = 2
        header[lp + 5] = 3
        val qCoords = arrayOf(0 to 0, quadSize to 0, 0 to quadSize, quadSize to quadSize)
        for (i in 0 until 4) {
            putU16(header, lp + 6 + i * 4, qCoords[i].first)
            putU16(header, lp + 8 + i * 4, qCoords[i].second)
        }
        // 0x18E..0x18F layout terminator already 0x00 0x00

        val blobBytes = blobs.toByteArray()
        val result = ByteArray(header.size + blobBytes.size)
        System.arraycopy(header, 0, result, 0, header.size)
        System.arraycopy(blobBytes, 0, result, header.size, blobBytes.size)

        val checkRes = WatchfaceValidator.validate(result)
        check(checkRes.valid) { "Compiled Fluid Number watchface failed safety validator: ${checkRes.reason}" }
        return result
    }

    private fun putU16(dst: ByteArray, off: Int, v: Int) {
        dst[off] = (v and 0xFF).toByte()
        dst[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun putU32(dst: ByteArray, off: Int, v: Int) {
        dst[off] = (v and 0xFF).toByte()
        dst[off + 1] = ((v ushr 8) and 0xFF).toByte()
        dst[off + 2] = ((v ushr 16) and 0xFF).toByte()
        dst[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }
}

/**
 * Android Bitmap -> Watch 4S 466x466 circular photo watchface builder.
 * Supports Pure Image (No Clock) or crisp Digital Clock (Top / Center / Bottom) with custom
 * accent color & AMOLED brightness dimming. Automatically quantizes noisy photos slightly if
 * needed so the compiled .bin ALWAYS fits safely under the 960 KB Watch 4S flash ceiling.
 */
object PhotoWatchfaceBuilder {

    data class BuildOptions(
        val clockPosition: WatchfaceBinaryEncoder.ClockPosition = WatchfaceBinaryEncoder.ClockPosition.TOP,
        val clockColor: Int = Color.WHITE,
        val brightnessPct: Int = 92
    )

    data class BuildOutput(
        val binBytes: ByteArray,
        val previewBitmap: Bitmap,
        val validation: WatchfaceValidator.ValidationResult
    )

    fun renderCircularPreview(source: Bitmap, options: BuildOptions): Bitmap {
        val bg466 = renderCircularBackground(source, options.brightnessPct, quantShift = 0)
        val preview = Bitmap.createBitmap(WatchfaceValidator.WATCH_W, WatchfaceValidator.WATCH_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(preview)
        c.drawBitmap(bg466, 0f, 0f, null)
        if (options.clockPosition != WatchfaceBinaryEncoder.ClockPosition.NONE) {
            drawPreviewClock(c, options.clockPosition, options.clockColor)
        }
        bg466.recycle()
        return preview
    }

    fun compileFromBitmap(source: Bitmap, options: BuildOptions): BuildOutput {
        val digits = buildDigits(options.clockPosition, options.clockColor)

        // Progressive quantization fallback if a heavily textured photo exceeds 920 KB
        val quantSteps = intArrayOf(0, 1, 2, 3)
        var lastError: Throwable? = null
        for (q in quantSteps) {
            val bgBmp = renderCircularBackground(source, options.brightnessPct, quantShift = q)
            val prevBmp = Bitmap.createScaledBitmap(bgBmp, WatchfaceValidator.PREV_W, WatchfaceValidator.PREV_H, true)
            if (options.clockPosition != WatchfaceBinaryEncoder.ClockPosition.NONE) {
                val pc = Canvas(prevBmp)
                pc.scale(
                    WatchfaceValidator.PREV_W.toFloat() / WatchfaceValidator.WATCH_W,
                    WatchfaceValidator.PREV_H.toFloat() / WatchfaceValidator.WATCH_H
                )
                drawPreviewClock(pc, options.clockPosition, options.clockColor)
            }

            val bgPixels = IntArray(WatchfaceValidator.WATCH_W * WatchfaceValidator.WATCH_H)
            bgBmp.getPixels(bgPixels, 0, WatchfaceValidator.WATCH_W, 0, 0, WatchfaceValidator.WATCH_W, WatchfaceValidator.WATCH_H)
            bgBmp.recycle()

            val prevPixels = IntArray(WatchfaceValidator.PREV_W * WatchfaceValidator.PREV_H)
            prevBmp.getPixels(prevPixels, 0, WatchfaceValidator.PREV_W, 0, 0, WatchfaceValidator.PREV_W, WatchfaceValidator.PREV_H)

            try {
                val bin = WatchfaceBinaryEncoder.buildWatchfaceBin(
                    bg466 = bgPixels,
                    prev280 = prevPixels,
                    digits46x71 = digits,
                    clockPos = options.clockPosition
                )
                val valRes = WatchfaceValidator.validate(bin)
                if (valRes.valid && bin.size <= 940_000) {
                    return BuildOutput(bin, prevBmp, valRes)
                }
                prevBmp.recycle()
            } catch (t: Throwable) {
                prevBmp.recycle()
                lastError = t
            }
        }
        throw IllegalStateException("Photo could not fit under Watch 4S 960 KB limit: ${lastError?.message}")
    }

    private fun renderCircularBackground(source: Bitmap, brightnessPct: Int, quantShift: Int): Bitmap {
        val w = WatchfaceValidator.WATCH_W
        val h = WatchfaceValidator.WATCH_H
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.BLACK)

        val clip = Path().apply {
            addCircle(w / 2f, h / 2f, w / 2f, Path.Direction.CW)
        }
        c.save()
        c.clipPath(clip)

        val scale = max(w.toFloat() / max(1, source.width), h.toFloat() / max(1, source.height))
        val dx = (w - source.width * scale) * 0.5f
        val dy = (h - source.height * scale) * 0.5f
        val m = Matrix().apply {
            postScale(scale, scale)
            postTranslate(dx, dy)
        }
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(source, m, bmpPaint)

        val clampedPct = brightnessPct.coerceIn(40, 100)
        if (clampedPct < 100) {
            val dimAlpha = ((100 - clampedPct) * 2.55f).roundToInt().coerceIn(0, 180)
            c.drawColor(Color.argb(dimAlpha, 0, 0, 0))
        }
        c.restore()

        if (quantShift > 0) {
            val pixels = IntArray(w * h)
            out.getPixels(pixels, 0, w, 0, 0, w, h)
            val maskR = (0xF8 shl quantShift) and 0xFF
            val maskG = (0xFC shl quantShift) and 0xFF
            val maskB = (0xF8 shl quantShift) and 0xFF
            for (i in pixels.indices) {
                val px = pixels[i]
                val a = px ushr 24
                val r = ((px ushr 16) and 0xFF) and maskR
                val g = ((px ushr 8) and 0xFF) and maskG
                val b = (px and 0xFF) and maskB
                pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            out.setPixels(pixels, 0, w, 0, 0, w, h)
        }
        return out
    }

    private fun buildDigits(clockPos: WatchfaceBinaryEncoder.ClockPosition, color: Int): List<IntArray> {
        val dw = WatchfaceValidator.DIGIT_W
        val dh = WatchfaceValidator.DIGIT_H
        if (clockPos == WatchfaceBinaryEncoder.ClockPosition.NONE) {
            // Fully transparent 46x71 digits for Pure Image mode
            return List(10) { IntArray(dw * dh) }
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = 62f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(4f, 0f, 2f, Color.argb(180, 0, 0, 0))
        }
        val fm = paint.fontMetrics
        val baselineY = dh / 2f - (fm.ascent + fm.descent) / 2f
        return List(10) { d ->
            val bmp = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawText(d.toString(), dw / 2f, baselineY, paint)
            val px = IntArray(dw * dh)
            bmp.getPixels(px, 0, dw, 0, 0, dw, dh)
            bmp.recycle()
            px
        }
    }

    private fun drawPreviewClock(c: Canvas, clockPos: WatchfaceBinaryEncoder.ClockPosition, color: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = 62f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(5f, 0f, 2f, Color.argb(190, 0, 0, 0))
        }
        val fm = paint.fontMetrics
        val sample = arrayOf("1", "0", "0", "8")
        val pos = clockPos.positions
        for (i in 0 until 4) {
            val cx = pos[i].first + WatchfaceValidator.DIGIT_W / 2f
            val cy = pos[i].second + WatchfaceValidator.DIGIT_H / 2f - (fm.ascent + fm.descent) / 2f
            c.drawText(sample[i], cx, cy, paint)
        }
        // Subtle colon between HH and MM
        val colonX = (pos[1].first + WatchfaceValidator.DIGIT_W + pos[2].first) / 2f
        val colonY = pos[0].second + WatchfaceValidator.DIGIT_H / 2f
        paint.setShadowLayer(3f, 0f, 1f, Color.argb(160, 0, 0, 0))
        c.drawCircle(colonX, colonY - 12f, 4f, paint)
        c.drawCircle(colonX, colonY + 12f, 4f, paint)
    }
}

/**
 * On-phone Galaxy Watch 6 "Fluid Number" custom-color compiler for Haylou Watch 4S.
 * Uses the pre-warped 29-slot grayscale mask atlas (`assets/dials/fluid_masks.png`, 6x5 grid of 233x233):
 *   - Slots 0..2:   Q0 (H1 top-left)   digits 0..2
 *   - Slots 3..12:  Q1 (H0 top-right)  digits 0..9
 *   - Slots 13..18: Q2 (M1 bot-left)   digits 0..5
 *   - Slots 19..28: Q3 (M0 bot-right)  digits 0..9
 * Supports ANY arbitrary custom ARGB colors for background, hours, minutes, or all 4 corners!
 */
object FluidNumberWatchfaceBuilder {

    const val QUAD_SIZE = 233
    private const val ATLAS_COLS = 6
    private val QUAD_OFFSETS = intArrayOf(0, 3, 13, 19)
    private val QUAD_COUNTS = intArrayOf(3, 10, 6, 10)

    data class BuildOptions(
        val bgColor: Int = Color.BLACK,
        val h1Color: Int = Color.parseColor("#C8F032"),
        val h0Color: Int = Color.parseColor("#C8F032"),
        val m1Color: Int = Color.parseColor("#C8F032"),
        val m0Color: Int = Color.parseColor("#C8F032"),
        val previewDigits: IntArray = intArrayOf(1, 0, 0, 8)
    )

    data class BuildOutput(
        val binBytes: ByteArray,
        val previewBitmap: Bitmap,
        val validation: WatchfaceValidator.ValidationResult
    )

    private fun extractMaskAlpha(atlas: Bitmap, slotIdx: Int, rleClean: Boolean): ByteArray {
        val row = slotIdx / ATLAS_COLS
        val col = slotIdx % ATLAS_COLS
        val px = IntArray(QUAD_SIZE * QUAD_SIZE)
        atlas.getPixels(px, 0, QUAD_SIZE, col * QUAD_SIZE, row * QUAD_SIZE, QUAD_SIZE, QUAD_SIZE)
        val out = ByteArray(px.size)
        for (i in px.indices) {
            // Grayscale PNG decodes as ARGB with R=G=B=luma (alpha=255)
            var a = (px[i] ushr 16) and 0xFF
            if (rleClean) {
                a = if (a < 14) 0 else if (a > 242) 255 else a
            }
            out[i] = a.toByte()
        }
        return out
    }

    private fun tintMask(alpha: ByteArray, colorRgb: Int): IntArray {
        val rgb = colorRgb and 0x00FFFFFF
        val out = IntArray(alpha.size)
        for (i in alpha.indices) {
            val a = alpha[i].toInt() and 0xFF
            out[i] = if (a == 0) 0 else ((a shl 24) or rgb)
        }
        return out
    }

    private fun buildCircularBgPixels(bgColor: Int): IntArray {
        val w = WatchfaceValidator.WATCH_W
        val h = WatchfaceValidator.WATCH_H
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (0xFF shl 24) or (bgColor and 0x00FFFFFF) }
        c.drawCircle(w / 2f, h / 2f, w / 2f, p)
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        return px
    }

    fun renderCircularPreview(atlas: Bitmap, options: BuildOptions): Bitmap {
        val w = WatchfaceValidator.WATCH_W
        val h = WatchfaceValidator.WATCH_H
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val clip = Path().apply { addCircle(w / 2f, h / 2f, w / 2f, Path.Direction.CW) }
        c.clipPath(clip)
        c.drawColor((0xFF shl 24) or (options.bgColor and 0x00FFFFFF))

        val colors = intArrayOf(options.h1Color, options.h0Color, options.m1Color, options.m0Color)
        val coords = arrayOf(0f to 0f, QUAD_SIZE.toFloat() to 0f, 0f to QUAD_SIZE.toFloat(), QUAD_SIZE.toFloat() to QUAD_SIZE.toFloat())
        val digits = options.previewDigits
        for (q in 0 until 4) {
            val d = digits[q].coerceIn(0, QUAD_COUNTS[q] - 1)
            val alpha = extractMaskAlpha(atlas, QUAD_OFFSETS[q] + d, rleClean = false)
            val tinted = tintMask(alpha, colors[q])
            val qBmp = Bitmap.createBitmap(tinted, QUAD_SIZE, QUAD_SIZE, Bitmap.Config.ARGB_8888)
            c.drawBitmap(qBmp, coords[q].first, coords[q].second, null)
            qBmp.recycle()
        }
        return out
    }

    fun compileFromAtlas(atlas: Bitmap, options: BuildOptions): BuildOutput {
        val bgPixels = buildCircularBgPixels(options.bgColor)
        val colors = intArrayOf(options.h1Color, options.h0Color, options.m1Color, options.m0Color)

        val tables = List(4) { q ->
            val cnt = QUAD_COUNTS[q]
            val baseSlot = QUAD_OFFSETS[q]
            val col = colors[q]
            List<IntArray?>(10) { d ->
                if (d < cnt) {
                    val alpha = extractMaskAlpha(atlas, baseSlot + d, rleClean = true)
                    tintMask(alpha, col)
                } else {
                    null
                }
            }
        }

        val fullPrev = renderCircularPreview(atlas, options)
        val prevBmp = Bitmap.createScaledBitmap(fullPrev, WatchfaceValidator.PREV_W, WatchfaceValidator.PREV_H, true)
        fullPrev.recycle()
        val prevPixels = IntArray(WatchfaceValidator.PREV_W * WatchfaceValidator.PREV_H)
        prevBmp.getPixels(prevPixels, 0, WatchfaceValidator.PREV_W, 0, 0, WatchfaceValidator.PREV_W, WatchfaceValidator.PREV_H)

        val bin = WatchfaceBinaryEncoder.buildFluidNumberBin(
            bg466 = bgPixels,
            prev280 = prevPixels,
            quadDigitTables = tables,
            quadSize = QUAD_SIZE
        )
        val valRes = WatchfaceValidator.validate(bin)
        check(valRes.valid && bin.size <= WatchfaceValidator.MAX_WATCH_BIN_BYTES) {
            "Fluid Number compile validation failed: ${valRes.reason}"
        }
        return BuildOutput(bin, prevBmp, valRes)
    }
}
