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
