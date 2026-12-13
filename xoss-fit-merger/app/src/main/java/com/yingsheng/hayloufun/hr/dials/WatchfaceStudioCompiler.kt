package com.yingsheng.hayloufun.hr.dials

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-JVM multi-opcode Haylou Watch 4S (LS26, 466x466) binary packer.
 * Bit-identical to scripts/watchface_compiler.py `_pack_watchface_binary`, supporting ALL
 * verified hardware opcodes (01 00 through 01 2e), multi-digit-tables, mandatory 8-byte
 * `00 02 00 00 00 02 01 00` animation prefix + dummy DT#0 safety invariant, and WatchfaceValidator.
 */
object WatchfaceStudioPacker {

    val ANIM_RESOURCE_PREFIX = byteArrayOf(0x00, 0x02, 0x00, 0x00, 0x00, 0x02, 0x01, 0x00)

    data class DigitGlyph(val blob: ByteArray, val w: Int, val h: Int)

    sealed class LayoutItem {
        data class Static(val x: Int, val y: Int, val w: Int, val h: Int, val blob: ByteArray) : LayoutItem()
        data class Anim(val x: Int, val y: Int, val w: Int, val h: Int, val interval: Int, val blobs: List<ByteArray>) : LayoutItem()
        data class Clock(
            val dtH1: Int, val dtH0: Int, val dtM1: Int, val dtM0: Int,
            val coords: List<Pair<Int, Int>>,
            val colonX: Int = 0, val colonY: Int = 0, val colonW: Int = 0, val colonH: Int = 0,
            val colonBlob: ByteArray? = null
        ) : LayoutItem()
        data class TwoDigit(val op: Int, val dt: Int, val x1: Int, val y1: Int, val x2: Int, val y2: Int) : LayoutItem()
        data class Weekday(val x: Int, val y: Int, val w: Int, val h: Int, val blobs: List<ByteArray>) : LayoutItem()
        data class NativeBatteryBar(
            val x: Int, val y: Int, val w: Int, val h: Int,
            val padX: Int, val padY: Int, val fillW: Int, val fillH: Int, val styleByte: Int,
            val blob: ByteArray
        ) : LayoutItem()
        data class Progress(val sub: Int, val x: Int, val y: Int, val w: Int, val h: Int, val blobs: List<ByteArray>) : LayoutItem()
        data class DashGlyph(val w: Int, val h: Int, val blob: ByteArray) : LayoutItem()
        data class HeartRate(val dt: Int, val align: Int, val x: Int, val y: Int) : LayoutItem()
        data class Steps(val dt: Int, val align: Int, val x: Int, val y: Int) : LayoutItem()
        data class Calories(val dt: Int, val align: Int, val x: Int, val y: Int) : LayoutItem()
        data class Distance(val dt: Int, val align: Int, val x: Int, val y: Int, val dotW: Int, val dotH: Int, val dotBlob: ByteArray) : LayoutItem()
        data class BatteryPct(val dt: Int, val align: Int, val x: Int, val y: Int) : LayoutItem()
        data class Hand(val hid: Int, val x: Int, val y: Int, val w: Int, val h: Int, val blob: ByteArray) : LayoutItem()
        data class MonthName(val x: Int, val y: Int, val w: Int, val h: Int, val blobs: List<ByteArray>) : LayoutItem()
        data class Year(val dt: Int, val coords: List<Pair<Int, Int>>) : LayoutItem()
        data class AmPm(val x: Int, val y: Int, val w: Int, val h: Int, val amBlob: ByteArray, val pmBlob: ByteArray) : LayoutItem()
        data class Bluetooth(val x: Int, val y: Int, val w: Int, val h: Int, val offBlob: ByteArray, val onBlob: ByteArray) : LayoutItem()
        data class TapSwitch(val x: Int, val y: Int, val w: Int, val h: Int, val blobs: List<ByteArray>) : LayoutItem()
        data class WeatherIcon(val x: Int, val y: Int, val w: Int, val h: Int, val blobs: List<ByteArray>) : LayoutItem()
        data class Temperature(
            val dt: Int, val align: Int, val x: Int, val y: Int,
            val minusW: Int, val minusH: Int, val minusBlob: ByteArray,
            val degCW: Int, val degCH: Int, val degCBlob: ByteArray,
            val degFW: Int, val degFH: Int, val degFBlob: ByteArray
        ) : LayoutItem()
        data class DistUnit(val x: Int, val y: Int, val w: Int, val h: Int, val kmBlob: ByteArray, val miBlob: ByteArray) : LayoutItem()
    }

    fun pack(
        hasAnimHeader: Boolean,
        digitTablesInput: List<List<DigitGlyph>>,
        layoutItems: List<LayoutItem>,
        prevBlob: ByteArray
    ): ByteArray {
        val digitTables = digitTablesInput.toMutableList()

        // Official LS26 invariant (211/211 verified): whenever 8-byte anim prefix is emitted,
        // at least one digit table (DT#0) must be present before 00 00 terminator.
        if (hasAnimHeader && digitTables.isEmpty()) {
            val tiny = WatchfaceBinaryEncoder.encodeRleImage(IntArray(16), 4, 4)
            digitTables.add(List(10) { DigitGlyph(tiny, 4, 4) })
        }

        val hasTables = hasAnimHeader || digitTables.isNotEmpty()
        val dtOff = if (hasTables) 0x0010 else 0x0000
        var tableLen = 0
        if (hasAnimHeader) tableLen += ANIM_RESOURCE_PREFIX.size
        tableLen += digitTables.size * 83
        if (hasTables) tableLen += 2
        val layoutOff = if (hasTables) 0x0010 + tableLen else 0x0010

        var layoutSize = 0
        for (item in layoutItems) {
            layoutSize += when (item) {
                is LayoutItem.Static -> 14
                is LayoutItem.Anim -> 15 + item.blobs.size * 4
                is LayoutItem.Clock -> 34
                is LayoutItem.TwoDigit -> 12
                is LayoutItem.Weekday -> 7 + item.blobs.size * 8
                is LayoutItem.NativeBatteryBar -> 19
                is LayoutItem.Progress -> 8 + item.blobs.size * 8
                is LayoutItem.DashGlyph -> 10
                is LayoutItem.HeartRate, is LayoutItem.Steps -> 26
                is LayoutItem.Calories -> 17
                is LayoutItem.Distance -> 42
                is LayoutItem.BatteryPct -> 8
                is LayoutItem.Hand -> 19
                is LayoutItem.MonthName -> 198
                is LayoutItem.Year -> 23
                is LayoutItem.AmPm -> 27
                is LayoutItem.Bluetooth -> 23
                is LayoutItem.TapSwitch -> 8 + item.blobs.size * 8
                is LayoutItem.WeatherIcon -> 7 + item.blobs.size * 8
                is LayoutItem.Temperature -> 32
                is LayoutItem.DistUnit -> 22
            }
        }
        layoutSize += 2

        val headerTotal = layoutOff + layoutSize
        var imgStart = (headerTotal + 3) and 3.inv()
        if (!hasAnimHeader && digitTables.size == 1 && layoutItems.size == 2 && layoutItems[1] is LayoutItem.Clock) {
            imgStart = max(0x98, imgStart)
        }

        val blobsOut = ByteArrayOutputStream(262_144)
        fun appendBlob(blob: ByteArray): Int {
            val off = imgStart + blobsOut.size()
            blobsOut.write(blob)
            val pad = (4 - (blob.size % 4)) % 4
            for (i in 0 until pad) blobsOut.write(0xFF)
            return off
        }

        val itemOffs = ArrayList<Any?>(layoutItems.size)
        for (item in layoutItems) {
            itemOffs.add(
                when (item) {
                    is LayoutItem.Static -> appendBlob(item.blob)
                    is LayoutItem.DashGlyph -> appendBlob(item.blob)
                    is LayoutItem.Hand -> appendBlob(item.blob)
                    is LayoutItem.NativeBatteryBar -> appendBlob(item.blob)
                    is LayoutItem.Anim -> item.blobs.map { appendBlob(it) }
                    is LayoutItem.Weekday -> item.blobs.map { appendBlob(it) }
                    is LayoutItem.Progress -> item.blobs.map { appendBlob(it) }
                    is LayoutItem.MonthName -> item.blobs.map { appendBlob(it) }
                    is LayoutItem.TapSwitch -> item.blobs.map { appendBlob(it) }
                    is LayoutItem.WeatherIcon -> item.blobs.map { appendBlob(it) }
                    is LayoutItem.Clock -> item.colonBlob?.let { appendBlob(it) } ?: 0
                    is LayoutItem.Distance -> appendBlob(item.dotBlob)
                    is LayoutItem.AmPm -> listOf(appendBlob(item.amBlob), appendBlob(item.pmBlob))
                    is LayoutItem.Bluetooth -> listOf(appendBlob(item.offBlob), appendBlob(item.onBlob))
                    is LayoutItem.DistUnit -> listOf(appendBlob(item.kmBlob), appendBlob(item.miBlob))
                    is LayoutItem.Temperature -> listOf(appendBlob(item.minusBlob), appendBlob(item.degCBlob), appendBlob(item.degFBlob))
                    else -> null
                }
            )
        }

        val dtOffs = digitTables.map { tbl -> tbl.map { appendBlob(it.blob) } }
        val prevOff = appendBlob(prevBlob)

        val header = ByteArray(imgStart)
        if (hasTables) {
            var tp = 0x10
            if (hasAnimHeader) {
                System.arraycopy(ANIM_RESOURCE_PREFIX, 0, header, tp, ANIM_RESOURCE_PREFIX.size)
                tp += ANIM_RESOURCE_PREFIX.size
            }
            digitTables.forEachIndexed { tid, tbl ->
                header[tp] = 0x01
                header[tp + 1] = 0x01
                header[tp + 2] = tid.toByte()
                tp += 3
                val offs = dtOffs[tid]
                for (i in 0 until 10) {
                    putU32(header, tp + i * 8, offs[i])
                    putU16(header, tp + i * 8 + 4, tbl[i].w)
                    putU16(header, tp + i * 8 + 6, tbl[i].h)
                }
                tp += 80
            }
            // 00 00 terminator already zero
        }

        var p = layoutOff
        val opcodesUsed = ArrayList<Int>()
        layoutItems.forEachIndexed { idx, item ->
            val ov = itemOffs[idx]
            when (item) {
                is LayoutItem.Static -> {
                    header[p] = 0x01; header[p + 1] = 0x00
                    putU16(header, p + 2, item.x); putU16(header, p + 4, item.y)
                    putU32(header, p + 6, ov as Int)
                    putU16(header, p + 10, item.w); putU16(header, p + 12, item.h)
                    p += 14; opcodesUsed.add(0x00)
                }
                is LayoutItem.Anim -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x2E; header[p + 2] = 0x00
                    header[p + 3] = list.size.toByte(); header[p + 4] = 0x00; header[p + 5] = 0x01
                    header[p + 6] = item.interval.toByte()
                    putU16(header, p + 7, item.x); putU16(header, p + 9, item.y)
                    putU16(header, p + 11, item.w); putU16(header, p + 13, item.h)
                    p += 15
                    for (fo in list) { putU32(header, p, fo); p += 4 }
                    opcodesUsed.add(0x2E)
                }
                is LayoutItem.Clock -> {
                    header[p] = 0x01; header[p + 1] = 0x02
                    header[p + 2] = item.dtH1.toByte(); header[p + 3] = item.dtH0.toByte()
                    header[p + 4] = item.dtM1.toByte(); header[p + 5] = item.dtM0.toByte()
                    for (i in 0 until 4) {
                        putU16(header, p + 6 + i * 4, item.coords[i].first)
                        putU16(header, p + 8 + i * 4, item.coords[i].second)
                    }
                    val colOff = ov as Int
                    if (colOff != 0) {
                        putU16(header, p + 22, item.colonX); putU16(header, p + 24, item.colonY)
                        putU32(header, p + 26, colOff)
                        putU16(header, p + 30, item.colonW); putU16(header, p + 32, item.colonH)
                    }
                    p += 34; opcodesUsed.add(0x02)
                }
                is LayoutItem.TwoDigit -> {
                    header[p] = 0x01; header[p + 1] = item.op.toByte()
                    header[p + 2] = item.dt.toByte(); header[p + 3] = item.dt.toByte()
                    putU16(header, p + 4, item.x1); putU16(header, p + 6, item.y1)
                    putU16(header, p + 8, item.x2); putU16(header, p + 10, item.y2)
                    p += 12; opcodesUsed.add(item.op)
                }
                is LayoutItem.Weekday -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x04; header[p + 2] = 0x01
                    putU16(header, p + 3, item.x); putU16(header, p + 5, item.y)
                    p += 7
                    for (fo in list) {
                        putU32(header, p, fo); putU16(header, p + 4, item.w); putU16(header, p + 6, item.h)
                        p += 8
                    }
                    opcodesUsed.add(0x04)
                }
                is LayoutItem.NativeBatteryBar -> {
                    header[p] = 0x01; header[p + 1] = 0x05
                    putU16(header, p + 2, item.x); putU16(header, p + 4, item.y)
                    putU32(header, p + 6, ov as Int)
                    putU16(header, p + 10, item.w); putU16(header, p + 12, item.h)
                    header[p + 14] = item.padX.toByte(); header[p + 15] = item.padY.toByte()
                    header[p + 16] = item.fillW.toByte(); header[p + 17] = item.fillH.toByte()
                    header[p + 18] = item.styleByte.toByte()
                    p += 19; opcodesUsed.add(0x05)
                }
                is LayoutItem.Progress -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x12
                    header[p + 2] = item.sub.toByte(); header[p + 3] = list.size.toByte()
                    putU16(header, p + 4, item.x); putU16(header, p + 6, item.y)
                    p += 8
                    for (fo in list) {
                        putU32(header, p, fo); putU16(header, p + 4, item.w); putU16(header, p + 6, item.h)
                        p += 8
                    }
                    opcodesUsed.add(0x12)
                }
                is LayoutItem.DashGlyph -> {
                    header[p] = 0x01; header[p + 1] = 0x23
                    putU32(header, p + 2, ov as Int)
                    putU16(header, p + 6, item.w); putU16(header, p + 8, item.h)
                    p += 10; opcodesUsed.add(0x23)
                }
                is LayoutItem.HeartRate -> {
                    header[p] = 0x01; header[p + 1] = 0x06
                    header[p + 2] = item.dt.toByte(); header[p + 3] = item.align.toByte()
                    putU16(header, p + 4, item.x); putU16(header, p + 6, item.y)
                    p += 26; opcodesUsed.add(0x06)
                }
                is LayoutItem.Steps -> {
                    header[p] = 0x01; header[p + 1] = 0x07
                    header[p + 2] = item.dt.toByte(); header[p + 3] = item.align.toByte()
                    putU16(header, p + 4, item.x); putU16(header, p + 6, item.y)
                    p += 26; opcodesUsed.add(0x07)
                }
                is LayoutItem.Calories -> {
                    header[p] = 0x01; header[p + 1] = 0x09
                    header[p + 2] = item.dt.toByte(); header[p + 3] = item.align.toByte()
                    putU16(header, p + 4, item.x); putU16(header, p + 6, item.y)
                    p += 17; opcodesUsed.add(0x09)
                }
                is LayoutItem.Distance -> {
                    header[p] = 0x01; header[p + 1] = 0x08
                    header[p + 2] = item.dt.toByte(); header[p + 3] = item.align.toByte()
                    putU16(header, p + 4, item.x); putU16(header, p + 6, item.y)
                    putU32(header, p + 32, ov as Int)
                    putU16(header, p + 36, item.dotW); putU16(header, p + 38, item.dotH)
                    p += 42; opcodesUsed.add(0x08)
                }
                is LayoutItem.BatteryPct -> {
                    header[p] = 0x01; header[p + 1] = 0x15
                    header[p + 2] = item.dt.toByte(); header[p + 3] = item.align.toByte()
                    putU16(header, p + 4, item.x); putU16(header, p + 6, item.y)
                    p += 8; opcodesUsed.add(0x15)
                }
                is LayoutItem.Hand -> {
                    header[p] = 0x01; header[p + 1] = 0x0A; header[p + 2] = item.hid.toByte()
                    putU16(header, p + 3, item.x); putU16(header, p + 5, item.y)
                    putU32(header, p + 7, ov as Int)
                    putU16(header, p + 11, item.w); putU16(header, p + 13, item.h)
                    putU16(header, p + 15, 233); putU16(header, p + 17, 233)
                    p += 19; opcodesUsed.add(0x0A)
                }
                is LayoutItem.MonthName -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x0E
                    putU16(header, p + 2, item.x); putU16(header, p + 4, item.y)
                    for (i in 0 until min(12, list.size)) {
                        putU32(header, p + 6 + i * 8, list[i])
                        putU16(header, p + 10 + i * 8, item.w); putU16(header, p + 12 + i * 8, item.h)
                    }
                    p += 198; opcodesUsed.add(0x0E)
                }
                is LayoutItem.Year -> {
                    header[p] = 0x01; header[p + 1] = 0x10; header[p + 2] = 0x04
                    header[p + 3] = item.dt.toByte(); header[p + 4] = item.dt.toByte()
                    header[p + 5] = item.dt.toByte(); header[p + 6] = item.dt.toByte()
                    for (i in 0 until min(4, item.coords.size)) {
                        putU16(header, p + 7 + i * 4, item.coords[i].first)
                        putU16(header, p + 9 + i * 4, item.coords[i].second)
                    }
                    p += 23; opcodesUsed.add(0x10)
                }
                is LayoutItem.AmPm -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x11; header[p + 2] = 0x01
                    putU16(header, p + 3, item.x); putU16(header, p + 5, item.y)
                    putU16(header, p + 7, item.x); putU16(header, p + 9, item.y)
                    putU32(header, p + 11, list[0]); putU16(header, p + 15, item.w); putU16(header, p + 17, item.h)
                    putU32(header, p + 19, list[1]); putU16(header, p + 23, item.w); putU16(header, p + 25, item.h)
                    p += 27; opcodesUsed.add(0x11)
                }
                is LayoutItem.Bluetooth -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x14; header[p + 2] = 0x00
                    putU16(header, p + 3, item.x); putU16(header, p + 5, item.y)
                    putU32(header, p + 7, list[0]); putU16(header, p + 11, item.w); putU16(header, p + 13, item.h)
                    putU32(header, p + 15, list[1]); putU16(header, p + 19, item.w); putU16(header, p + 21, item.h)
                    p += 23; opcodesUsed.add(0x14)
                }
                is LayoutItem.TapSwitch -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x1A; header[p + 2] = 0x00; header[p + 3] = list.size.toByte()
                    putU16(header, p + 4, item.x); putU16(header, p + 6, item.y)
                    p += 8
                    for (fo in list) {
                        putU32(header, p, fo); putU16(header, p + 4, item.w); putU16(header, p + 6, item.h)
                        p += 8
                    }
                    opcodesUsed.add(0x1A)
                }
                is LayoutItem.WeatherIcon -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x1B; header[p + 2] = list.size.toByte()
                    putU16(header, p + 3, item.x); putU16(header, p + 5, item.y)
                    p += 7
                    for (fo in list) {
                        putU32(header, p, fo); putU16(header, p + 4, item.w); putU16(header, p + 6, item.h)
                        p += 8
                    }
                    opcodesUsed.add(0x1B)
                }
                is LayoutItem.Temperature -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x1C
                    header[p + 2] = item.dt.toByte(); header[p + 3] = item.align.toByte()
                    putU16(header, p + 4, item.x); putU16(header, p + 6, item.y)
                    putU32(header, p + 8, list[0]); putU16(header, p + 12, item.minusW); putU16(header, p + 14, item.minusH)
                    putU32(header, p + 16, list[1]); putU16(header, p + 20, item.degCW); putU16(header, p + 22, item.degCH)
                    putU32(header, p + 24, list[2]); putU16(header, p + 28, item.degFW); putU16(header, p + 30, item.degFH)
                    p += 32; opcodesUsed.add(0x1C)
                }
                is LayoutItem.DistUnit -> {
                    @Suppress("UNCHECKED_CAST")
                    val list = ov as List<Int>
                    header[p] = 0x01; header[p + 1] = 0x1F
                    putU16(header, p + 2, item.x); putU16(header, p + 4, item.y)
                    putU32(header, p + 6, list[0]); putU16(header, p + 10, item.w); putU16(header, p + 12, item.h)
                    putU32(header, p + 14, list[1]); putU16(header, p + 18, item.w); putU16(header, p + 20, item.h)
                    p += 22; opcodesUsed.add(0x1F)
                }
            }
        }

        val fmtFlags = max(0x0002, opcodesUsed.maxOrNull() ?: 0x0002)
        putU16(header, 0x00, fmtFlags)
        putU16(header, 0x02, 0xFFFF)
        putU32(header, 0x04, prevOff)
        putU16(header, 0x08, WatchfaceValidator.PREV_W)
        putU16(header, 0x0A, WatchfaceValidator.PREV_H)
        putU16(header, 0x0C, dtOff)
        putU16(header, 0x0E, layoutOff)

        val blobs = blobsOut.toByteArray()
        val result = ByteArray(header.size + blobs.size)
        System.arraycopy(header, 0, result, 0, header.size)
        System.arraycopy(blobs, 0, result, header.size, blobs.size)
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
 * Pure-JVM Watch 4S ARGB565-RLE decoder and `.bin` layer extractor.
 * Allows ANY bundled or imported Watch 4S `.bin` template to unpack its lossless 466x466
 * background artwork, custom horology hands (01 0A), tap-switch scenes (01 1A), and
 * animated sprite frames (01 2E) directly into the live on-phone Studio Editor with zero APK bloat!
 */
object WatchfaceBinaryDecoder {

    data class DecodedSprite(val x: Int, val y: Int, val w: Int, val h: Int, val pixels: IntArray)

    data class ExtractedBinLayers(
        val background: DecodedSprite? = null,
        val hands: Map<Int, DecodedSprite> = emptyMap(), // 0=hour, 1=min, 2=sec
        val centerCap: DecodedSprite? = null,
        val tapSwitchFrames: List<DecodedSprite> = emptyList(),
        val animFrames: List<DecodedSprite> = emptyList(),
        val animInterval: Int = 12,
        val hasClock: Boolean = false,
        val clockX: Int = 233,
        val clockY: Int = 178,
        val hasDate: Boolean = false,
        val hasWeekday: Boolean = false,
        val hasWeather: Boolean = false,
        val hasBluetooth: Boolean = false,
        val hasGauge: Boolean = false,
        val hasTelemetry: Boolean = false
    )

    /** Decode a Watch 4S ARGB565-RLE image blob into an ARGB8888 IntArray (w * h). */
    fun decodeRleImage(data: ByteArray, blobStart: Int, width: Int, height: Int): IntArray? {
        if (width <= 0 || height <= 0 || blobStart < 0 || blobStart + height * 4 > data.size) return null
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val entry = u32(data, blobStart + y * 4)
            val rowOff = entry and 0x1FFFFF
            val rowLen = entry ushr 21
            val absStart = blobStart + rowOff
            val absEnd = absStart + rowLen
            if (rowOff < height * 4 || rowLen <= 0 || absEnd > data.size) return null

            var pos = absStart
            var x = 0
            val rowBase = y * width
            while (pos < absEnd && x < width) {
                val hdr = data[pos++].toInt() and 0xFF
                if ((hdr and 0x80) != 0) {
                    val run = hdr and 0x7F
                    if (run == 0 || pos + 3 > absEnd) return null
                    val argb = unpackArgb565(data[pos], data[pos + 1], data[pos + 2])
                    pos += 3
                    val endX = min(width, x + run)
                    while (x < endX) { out[rowBase + x] = argb; x++ }
                } else {
                    val lit = hdr
                    if (lit == 0 || pos + lit * 3 > absEnd) return null
                    for (k in 0 until lit) {
                        if (x < width) {
                            out[rowBase + x] = unpackArgb565(data[pos], data[pos + 1], data[pos + 2])
                            x++
                        }
                        pos += 3
                    }
                }
            }
        }
        return out
    }

    /** Walk the layout stream of a Watch 4S `.bin` and extract its editable sprites & metadata. */
    fun extractLayers(data: ByteArray): ExtractedBinLayers? {
        if (data.size < 0x40 || u16(data, 2) != 0xFFFF) return null
        val layoutOff = u16(data, 14)
        if (layoutOff < 0x10 || layoutOff >= data.size - 2) return null

        var bg: DecodedSprite? = null
        var cap: DecodedSprite? = null
        val hands = LinkedHashMap<Int, DecodedSprite>()
        val tapFrames = ArrayList<DecodedSprite>()
        val animFrames = ArrayList<DecodedSprite>()
        var animIv = 12
        var hasClock = false
        var clkX = 233
        var clkY = 178
        var hasDate = false
        var hasWeekday = false
        var hasWeather = false
        var hasBt = false
        var hasGauge = false
        var hasTelem = false

        var p = layoutOff
        while (p + 2 <= data.size) {
            val b0 = data[p].toInt() and 0xFF
            val op = data[p + 1].toInt() and 0xFF
            if (b0 == 0x00 && op == 0x00) break
            if (b0 != 0x01) break

            when (op) {
                0x00 -> { // Static sprite (14B)
                    if (p + 14 > data.size) break
                    val x = u16(data, p + 2); val y = u16(data, p + 4)
                    val off = u32(data, p + 6); val w = u16(data, p + 10); val h = u16(data, p + 12)
                    if (bg == null && w >= 400 && h >= 400) {
                        decodeRleImage(data, off, w, h)?.let { bg = DecodedSprite(x, y, w, h, it) }
                    } else if (hands.isNotEmpty() && w in 8..60 && h in 8..60 && abs((x + w / 2) - 233) <= 16 && abs((y + h / 2) - 233) <= 16) {
                        decodeRleImage(data, off, w, h)?.let { cap = DecodedSprite(x, y, w, h, it) }
                    }
                    p += 14
                }
                0x02 -> { // Digital clock (34B)
                    if (p + 34 > data.size) break
                    hasClock = true
                    val x0 = u16(data, p + 6); val y0 = u16(data, p + 8)
                    val x3 = u16(data, p + 18); val y3 = u16(data, p + 20)
                    clkX = ((x0 + x3) / 2 + 20).coerceIn(40, 426)
                    clkY = ((y0 + y3) / 2 + 30).coerceIn(40, 426)
                    p += 34
                }
                0x04 -> { // Weekday (7 + 7*8)
                    hasWeekday = true
                    p += 7 + 7 * 8
                }
                0x05 -> { hasGauge = true; p += 19 }
                0x06, 0x07 -> { hasTelem = true; p += 26 }
                0x08 -> { hasTelem = true; p += 42 }
                0x09 -> { hasTelem = true; p += 17 }
                0x0A -> { // Analog hand (19B)
                    if (p + 19 > data.size) break
                    val hid = data[p + 2].toInt() and 0xFF
                    val x = u16(data, p + 3); val y = u16(data, p + 5)
                    val off = u32(data, p + 7); val w = u16(data, p + 11); val h = u16(data, p + 13)
                    decodeRleImage(data, off, w, h)?.let { hands[hid] = DecodedSprite(x, y, w, h, it) }
                    p += 19
                }
                0x0D, 0x0F, 0x18 -> {
                    if (op != 0x18) hasDate = true
                    p += 12
                }
                0x0E -> { hasDate = true; p += 198 }
                0x10 -> { hasDate = true; p += 23 }
                0x11 -> { p += 27 }
                0x12 -> { // Progress gauge (8 + cnt*8)
                    if (p + 8 > data.size) break
                    val cnt = data[p + 3].toInt() and 0xFF
                    hasGauge = true
                    p += 8 + cnt * 8
                }
                0x14 -> { hasBt = true; p += 23 }
                0x15 -> { hasTelem = true; p += 8 }
                0x1A -> { // Tap-switch multi-scene (8 + cnt*8)
                    if (p + 8 > data.size) break
                    val cnt = data[p + 3].toInt() and 0xFF
                    val x = u16(data, p + 4); val y = u16(data, p + 6)
                    var sp = p + 8
                    for (i in 0 until cnt) {
                        if (sp + 8 > data.size) break
                        val off = u32(data, sp); val w = u16(data, sp + 4); val h = u16(data, sp + 6)
                        decodeRleImage(data, off, w, h)?.let { tapFrames.add(DecodedSprite(x, y, w, h, it)) }
                        sp += 8
                    }
                    p = sp
                }
                0x1B -> { // Weather icon (7 + cnt*8)
                    if (p + 7 > data.size) break
                    val cnt = data[p + 2].toInt() and 0xFF
                    hasWeather = true
                    p += 7 + cnt * 8
                }
                0x1C -> { hasWeather = true; p += 32 }
                0x1F -> { p += 22 }
                0x23 -> { p += 10 }
                0x2E -> { // Animated sprite (15 + cnt*4)
                    if (p + 15 > data.size) break
                    val cnt = data[p + 3].toInt() and 0xFF
                    animIv = (data[p + 6].toInt() and 0xFF).coerceIn(4, 60)
                    val x = u16(data, p + 7); val y = u16(data, p + 9)
                    val w = u16(data, p + 11); val h = u16(data, p + 13)
                    var sp = p + 15
                    for (i in 0 until cnt) {
                        if (sp + 4 > data.size) break
                        val off = u32(data, sp)
                        decodeRleImage(data, off, w, h)?.let { animFrames.add(DecodedSprite(x, y, w, h, it)) }
                        sp += 4
                    }
                    p = sp
                }
                else -> break
            }
        }

        return ExtractedBinLayers(
            background = bg,
            hands = hands,
            centerCap = cap,
            tapSwitchFrames = tapFrames,
            animFrames = animFrames,
            animInterval = animIv,
            hasClock = hasClock,
            clockX = clkX,
            clockY = clkY,
            hasDate = hasDate,
            hasWeekday = hasWeekday,
            hasWeather = hasWeather,
            hasBluetooth = hasBt,
            hasGauge = hasGauge,
            hasTelemetry = hasTelem
        )
    }

    private fun unpackArgb565(aByte: Byte, hiByte: Byte, loByte: Byte): Int {
        val a = aByte.toInt() and 0xFF
        if (a == 0) return 0
        val v = ((hiByte.toInt() and 0xFF) shl 8) or (loByte.toInt() and 0xFF)
        val r = ((v ushr 11) and 0x1F) * 255 / 31
        val g = ((v ushr 5) and 0x3F) * 255 / 63
        val b = (v and 0x1F) * 255 / 31
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
}

/**
 * Pure-JVM Haylou RS5 (LS19, 410x502) binary watchface exporter (compress_mode = 2).
 * Matches scripts/rs5_compiler.py so users can export RS5 `.bin` dials directly from phone!
 */
object Rs5BinaryEncoder {
    const val RS5_W = 410
    const val RS5_H = 502

    fun encodeRleRgb565(argbPixels: IntArray, width: Int, height: Int, transparentBlack: Boolean): ByteArray {
        val rowBlobs = ArrayList<ByteArray>(height)
        val row565 = IntArray(width)
        val rb = ByteArrayOutputStream(width * 3)

        for (y in 0 until height) {
            val base = y * width
            for (x in 0 until width) {
                val px = argbPixels[base + x]
                val a = (px ushr 24) and 0xFF
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                row565[x] = if (transparentBlack) {
                    if (a < 96) 0 else {
                        val v = ((r and 0xF8) shl 8) or ((g and 0xFC) shl 3) or (b ushr 3)
                        if (v == 0) 0x0821 else v
                    }
                } else {
                    val rr = (r * a) / 255
                    val gg = (g * a) / 255
                    val bb = (b * a) / 255
                    ((rr and 0xF8) shl 8) or ((gg and 0xFC) shl 3) or (bb ushr 3)
                }
            }
            val runsColor = IntArray(width)
            val runsLen = IntArray(width)
            var nRuns = 0
            var i = 0
            while (i < width) {
                val v = row565[i]
                var j = i + 1
                val lim = min(width, i + 255)
                while (j < lim && row565[j] == v) j++
                runsColor[nRuns] = v
                runsLen[nRuns] = j - i
                nRuns++
                i = j
            }
            rb.reset()
            var idx = 0
            while (idx < nRuns) {
                val rep = runsLen[idx]
                var end = idx + 1
                val lim = min(nRuns, idx + 255)
                while (end < lim && runsLen[end] == rep) end++
                rb.write(end - idx)
                rb.write(rep)
                for (k in idx until end) {
                    val v = runsColor[k]
                    rb.write((v ushr 8) and 0xFF)
                    rb.write(v and 0xFF)
                }
                idx = end
            }
            rowBlobs.add(rb.toByteArray())
        }

        val rowOffsSize = height * 4
        var rowDataSize = 0
        for (b in rowBlobs) rowDataSize += b.size
        val blobSize = rowOffsSize + rowDataSize
        val out = ByteArray(4 + blobSize)
        putU32(out, 0, blobSize)
        var cur = rowOffsSize
        for (y in 0 until height) {
            putU32(out, 4 + y * 4, cur)
            val b = rowBlobs[y]
            System.arraycopy(b, 0, out, 4 + cur, b.size)
            cur += b.size
        }
        return out
    }

    /** Export a 410x502 RS5 watchface `.bin` with preview (0x0A), background (0x11), and HH:MM clock (0x04/0x05). */
    fun buildSimpleRs5Bin(
        dialId: Int,
        bg410x502: IntArray,
        prev410x502: IntArray,
        digitGlyphs14: List<Pair<IntArray, Pair<Int, Int>>>, // "-./0123456789:" (14 frames)
        hourX: Int, hourY: Int, minX: Int, minY: Int
    ): ByteArray {
        val prevBlob = encodeRleRgb565(prev410x502, RS5_W, RS5_H, false)
        val bgBlob = encodeRleRgb565(bg410x502, RS5_W, RS5_H, false)
        val digitStream = ByteArrayOutputStream()
        val dw = digitGlyphs14[0].second.first
        val dh = digitGlyphs14[0].second.second
        for ((px, wh) in digitGlyphs14) {
            digitStream.write(encodeRleRgb565(px, wh.first, wh.second, true))
        }
        val digitsBlob = digitStream.toByteArray()

        // Elements: 0x0A Preview, 0x11 Background, 0x04 Hour, 0x05 Min
        val elemCount = 4
        val tableBytes = elemCount * 24 + 2 // + mandatory 2-byte 0x0000 gap
        val dataBase = 24 + tableBytes

        val prevOff = dataBase
        val bgOff = prevOff + prevBlob.size
        val hrOff = bgOff + bgBlob.size
        val minOff = hrOff + digitsBlob.size

        val payload = ByteArrayOutputStream(tableBytes + prevBlob.size + bgBlob.size + digitsBlob.size * 2)
        fun writeDesc(etype: Int, w: Int, off: Int, h: Int, x: Int, y: Int, align: Int, cnt: Int, extra: Int) {
            val d = ByteArray(24)
            putU16(d, 0, etype); putU16(d, 2, w); putU32(d, 4, off)
            putU16(d, 8, h); putU16(d, 10, x); putU16(d, 12, y); putU16(d, 14, align)
            putU32(d, 16, cnt); putU32(d, 20, extra)
            payload.write(d)
        }
        writeDesc(0x0A, RS5_W, prevOff, RS5_H, 0, 0, 0, 1, 0)
        writeDesc(0x11, RS5_W, bgOff, RS5_H, 0, 0, 0, 1, 0)
        writeDesc(0x04, dw, hrOff, dh, hourX, hourY, 0, 14, 0)
        writeDesc(0x05, dw, minOff, dh, minX, minY, 0, 14, 0)
        payload.write(byteArrayOf(0, 0))
        payload.write(prevBlob)
        payload.write(bgBlob)
        payload.write(digitsBlob)
        payload.write(digitsBlob)

        val payloadBytes = payload.toByteArray()
        val crc = CRC32().apply { update(payloadBytes) }.value.toInt()
        val header = ByteArray(24)
        putU32(header, 0, dialId)
        putU32(header, 4, payloadBytes.size)
        putU32(header, 8, crc)
        putU16(header, 12, RS5_W)
        putU16(header, 14, RS5_H)
        header[16] = 1 // version
        header[17] = 1 // dial_type
        header[18] = 0xFF.toByte()
        header[19] = 2 // compress_mode = 2
        header[20] = elemCount.toByte()
        header[21] = 0xFF.toByte(); header[22] = 0xFF.toByte(); header[23] = 0xFF.toByte()

        val out = ByteArray(24 + payloadBytes.size)
        System.arraycopy(header, 0, out, 0, 24)
        System.arraycopy(payloadBytes, 0, out, 24, payloadBytes.size)
        return out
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
 * Full On-Phone Watch 4S & RS5 Watchface Renderer + Compiler.
 * Compiles any `WatchfaceConfig` directly on Android into a WatchfaceValidator-verified `.bin`!
 */
object WatchfaceStudioCompiler {

    private const val W = WatchfaceValidator.WATCH_W
    private const val H = WatchfaceValidator.WATCH_H
    private const val CX = W / 2
    private const val CY = H / 2

    private val WEEKDAYS = arrayOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")
    private val MONTHS = arrayOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    private val DAY_NIGHT_THEMES = arrayOf(
        Color.parseColor("#060B18") to Color.parseColor("#132244"),
        Color.parseColor("#1A0A04") to Color.parseColor("#4D1D08"),
        Color.parseColor("#04140A") to Color.parseColor("#0D3B1E"),
        Color.parseColor("#170512") to Color.parseColor("#3F0C2D")
    )
    private val OMNI_TAP_COLORS = intArrayOf(
        Color.parseColor("#39FF14"),
        Color.parseColor("#FF1818"),
        Color.parseColor("#00E5FF"),
        Color.parseColor("#FF4FD8")
    )

    data class CompileOutput(
        val binBytes: ByteArray,
        val previewBitmap: Bitmap,
        val validation: WatchfaceValidator.ValidationResult
    )

    /** Render live interactive 466x466 circular preview for WatchfaceCanvasView. */
    fun renderPreview(
        cfg: WatchfaceConfig,
        hour: Int = 10,
        minute: Int = 9,
        second: Int = 36,
        tapSceneIdx: Int = 0,
        animFrameIdx: Int = 0
    ): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val clip = Path().apply { addCircle(CX.toFloat(), CY.toFloat(), CX.toFloat(), Path.Direction.CW) }
        c.clipPath(clip)
        c.drawColor(Color.BLACK)

        val bg = buildBackgroundBitmap(cfg)
        c.drawBitmap(bg, 0f, 0f, null)
        bg.recycle()

        val tf = loadTypeface(cfg.clockFontPath)
        val sampleVal = 72 // 72% sample progress

        for (layer in cfg.layerOrder) {
            when (layer) {
                "tap_switch" -> if (cfg.tapSwitchEnabled) {
                    val frames = buildTapSwitchBitmaps(cfg)
                    if (frames.isNotEmpty()) {
                        val f = frames[tapSceneIdx % frames.size]
                        c.drawBitmap(f, 0f, 0f, null)
                        frames.forEach { it.recycle() }
                    }
                }
                "bezel" -> if (cfg.bezelEnabled) {
                    val bz = buildBezelBitmap(cfg, tf)
                    c.drawBitmap(bz, 0f, 0f, null)
                    bz.recycle()
                }
                "anim_sprites" -> if (cfg.animEnabled && (cfg.animFramePaths.isNotEmpty() || cfg.animGifPath.isNotBlank())) {
                    val frs = loadAnimFrames(cfg, cfg.animFrames)
                    if (frs.isNotEmpty()) {
                        val f = frs[animFrameIdx % frs.size]
                        val ax = (cfg.animX - f.width / 2).coerceIn(0, W - f.width)
                        val ay = (cfg.animY - f.height / 2).coerceIn(0, H - f.height)
                        c.drawBitmap(f, ax.toFloat(), ay.toFloat(), null)
                        frs.forEach { it.recycle() }
                    }
                }
                "gauges" -> if (cfg.gaugeEnabled) {
                    if (cfg.gaugeStyle == "native_bar") {
                        val bar = buildNativeBatteryFrame(cfg, fillFrac = sampleVal / 100f)
                        val bx = (cfg.gaugeX - bar.width / 2).coerceIn(0, W - bar.width)
                        val by = (cfg.gaugeY - bar.height / 2).coerceIn(0, H - bar.height)
                        c.drawBitmap(bar, bx.toFloat(), by.toFloat(), null)
                        bar.recycle()
                    } else {
                        val g = buildGaugeFrame(cfg, frameIdx = 7, totalFrames = 11)
                        val gx = (cfg.gaugeX - g.width / 2).coerceIn(0, W - g.width)
                        val gy = (cfg.gaugeY - g.height / 2).coerceIn(0, H - g.height)
                        c.drawBitmap(g, gx.toFloat(), gy.toFloat(), null)
                        g.recycle()
                    }
                }
                "weather" -> if (cfg.weatherEnabled) {
                    val icon = buildWeatherIconBitmap(5, 48, cfg.weatherColor) // Sunny
                    c.drawBitmap(icon, (cfg.weatherX - 24).toFloat(), (cfg.weatherY - 24).toFloat(), null)
                    icon.recycle()
                    drawStyledTextOnCanvas(c, "26°C", cfg.weatherTempX.toFloat(), cfg.weatherTempY.toFloat(), cfg.weatherFontSize.toFloat(), tf, cfg.weatherColor)
                }
                "bluetooth" -> if (cfg.btEnabled) {
                    val bt = buildBtIconBitmap(true, 26, cfg.btColor)
                    c.drawBitmap(bt, (cfg.btX - 13).toFloat(), (cfg.btY - 13).toFloat(), null)
                    bt.recycle()
                }
                "weekday" -> if (cfg.weekdayEnabled) {
                    drawStyledTextOnCanvas(c, "SUN", cfg.weekdayX.toFloat(), cfg.weekdayY.toFloat(), (cfg.dateFontSize * 0.9f), tf, cfg.dateColor)
                }
                "date" -> if (cfg.dateEnabled) {
                    val txt = buildString {
                        if (cfg.dateShowDayOnly) append("13")
                        else if (cfg.dateShowMonthName) append("DEC 13")
                        else append("12/13")
                        if (cfg.dateShowYear && !cfg.dateShowDayOnly) append(" 2026")
                    }
                    drawStyledTextOnCanvas(c, txt, cfg.dateX.toFloat(), cfg.dateY.toFloat(), cfg.dateFontSize.toFloat(), tf, cfg.dateColor)
                }
                "clock" -> if (cfg.clockEnabled) {
                    val hh = String.format("%02d", hour)
                    val mm = String.format("%02d", minute)
                    if (cfg.clockLayout == "stacked") {
                        val sp = cfg.clockFontSize * 0.92f
                        drawStyledTextOnCanvas(
                            c, hh, cfg.clockX.toFloat(), cfg.clockY - sp * 0.45f, cfg.clockFontSize.toFloat(), tf,
                            cfg.clockColor, cfg.clockColor2, cfg.clockStrokeWidth, cfg.clockStrokeColor, cfg.clockGlowRadius
                        )
                        drawStyledTextOnCanvas(
                            c, mm, cfg.clockX.toFloat(), cfg.clockY + sp * 0.50f, cfg.clockFontSize.toFloat(), tf,
                            cfg.clockColor, cfg.clockColor2, cfg.clockStrokeWidth, cfg.clockStrokeColor, cfg.clockGlowRadius
                        )
                    } else {
                        val sep = if (cfg.clockShowColon) ":" else " "
                        drawStyledTextOnCanvas(
                            c, "$hh$sep$mm", cfg.clockX.toFloat(), cfg.clockY.toFloat(), cfg.clockFontSize.toFloat(), tf,
                            cfg.clockColor, cfg.clockColor2, cfg.clockStrokeWidth, cfg.clockStrokeColor, cfg.clockGlowRadius
                        )
                        if (cfg.clockShowSeconds) {
                            drawStyledTextOnCanvas(
                                c, String.format("%02d", second),
                                cfg.clockX + cfg.clockFontSize * 1.65f, cfg.clockY + cfg.clockFontSize * 0.22f,
                                cfg.clockFontSize * 0.36f, tf, cfg.clockColor
                            )
                        }
                        if (cfg.clockShowAmPm) {
                            drawStyledTextOnCanvas(
                                c, if (hour < 12) "AM" else "PM",
                                cfg.clockX + cfg.clockFontSize * 1.65f, cfg.clockY - cfg.clockFontSize * 0.22f,
                                cfg.clockFontSize * 0.28f, tf, cfg.bezelAccentColor
                            )
                        }
                    }
                }
                "telemetry" -> if (cfg.telemEnabled) {
                    val fs = cfg.telemFontSize.toFloat()
                    if (cfg.telemSteps) drawStyledTextOnCanvas(c, if (cfg.telemShowIcons) "👣 8420" else "8420", cfg.telemStepsX.toFloat(), cfg.telemStepsY.toFloat(), fs, tf, cfg.telemColor)
                    if (cfg.telemHr) drawStyledTextOnCanvas(c, if (cfg.telemShowIcons) "♥ 72" else "72", cfg.telemHrX.toFloat(), cfg.telemHrY.toFloat(), fs, tf, cfg.telemColor)
                    if (cfg.telemCalories) drawStyledTextOnCanvas(c, if (cfg.telemShowIcons) "🔥 410" else "410", cfg.telemCalX.toFloat(), cfg.telemCalY.toFloat(), fs, tf, cfg.telemColor)
                    if (cfg.telemDistance) drawStyledTextOnCanvas(c, "6.4 km", cfg.telemDistX.toFloat(), cfg.telemDistY.toFloat(), fs, tf, cfg.telemColor)
                    if (cfg.telemBattery) drawStyledTextOnCanvas(c, "84%", cfg.telemBattX.toFloat(), cfg.telemBattY.toFloat(), fs, tf, cfg.telemColor)
                }
                "text_labels" -> if (cfg.textLabelEnabled && cfg.textLabel.isNotBlank()) {
                    drawStyledTextOnCanvas(c, cfg.textLabel, cfg.textLabelX.toFloat(), cfg.textLabelY.toFloat(), cfg.textLabelSize.toFloat(), tf, cfg.textLabelColor)
                }
                "hands" -> if (cfg.handsEnabled) {
                    drawPreviewHands(c, cfg, hour, minute, second)
                }
            }
        }
        return out
    }

    /** Compile `WatchfaceConfig` into a validated Watch 4S `.bin` (auto-quantizes if > 960 KB). */
    fun compileWatch4s(cfg: WatchfaceConfig): CompileOutput {
        val fullPrev = renderPreview(cfg)
        val prev280 = Bitmap.createScaledBitmap(fullPrev, WatchfaceValidator.PREV_W, WatchfaceValidator.PREV_H, true)
        fullPrev.recycle()
        val prevBlob = encodeBitmap(prev280, quantShift = 0)

        var lastErr: Throwable? = null
        val passes = arrayOf(0 to cfg.animFrames, 1 to cfg.animFrames, 2 to min(cfg.animFrames, 6), 3 to min(cfg.animFrames, 4))
        for ((qShift, animCap) in passes) {
            try {
                val bin = assembleWatch4sPass(cfg, prevBlob, qShift, animCap)
                val check = WatchfaceValidator.validate(bin)
                if (check.valid && bin.size <= WatchfaceValidator.MAX_WATCH_BIN_BYTES) {
                    return CompileOutput(bin, prev280, check)
                }
                lastErr = IllegalStateException(check.reason)
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        prev280.recycle()
        throw IllegalStateException("Watchface exceeds Watch 4S 960 KB limit: ${lastErr?.message}")
    }

    /** Export `WatchfaceConfig` as a Haylou RS5 (LS19, 410x502) `.bin`. */
    fun compileRs5(cfg: WatchfaceConfig): ByteArray {
        val full466 = renderPreview(cfg)
        val bg466 = buildBackgroundBitmap(cfg)
        val prev410 = scaleCenterCrop(full466, Rs5BinaryEncoder.RS5_W, Rs5BinaryEncoder.RS5_H)
        val bg410 = scaleCenterCrop(bg466, Rs5BinaryEncoder.RS5_W, Rs5BinaryEncoder.RS5_H)
        full466.recycle(); bg466.recycle()

        val tf = loadTypeface(cfg.clockFontPath)
        val chars = "-./0123456789:"
        val fs = cfg.clockFontSize.coerceIn(36, 92)
        val (dw, dh) = measureGlyphBox(fs, tf, cfg.clockStrokeWidth, cfg.clockGlowRadius)
        val glyphs = chars.map { ch ->
            val b = renderGlyphBitmap(ch.toString(), dw, dh, fs, tf, cfg.clockColor, cfg.clockColor2, cfg.clockStrokeWidth, cfg.clockStrokeColor, cfg.clockGlowRadius)
            val px = bitmapToPixels(b)
            b.recycle()
            px to (dw to dh)
        }
        val bgPx = bitmapToPixels(bg410); bg410.recycle()
        val prevPx = bitmapToPixels(prev410); prev410.recycle()
        val hx = (Rs5BinaryEncoder.RS5_W / 2 - dw * 2 - 8).coerceIn(10, Rs5BinaryEncoder.RS5_W - dw * 2)
        val mx = (Rs5BinaryEncoder.RS5_W / 2 + 8).coerceIn(10, Rs5BinaryEncoder.RS5_W - dw * 2)
        val cy = (cfg.clockY * Rs5BinaryEncoder.RS5_H / H - dh / 2).coerceIn(24, Rs5BinaryEncoder.RS5_H - dh - 24)
        return Rs5BinaryEncoder.buildSimpleRs5Bin(
            dialId = (cfg.id.hashCode() and 0x7FFFFFFF).coerceAtLeast(1000),
            bg410x502 = bgPx,
            prev410x502 = prevPx,
            digitGlyphs14 = glyphs,
            hourX = hx, hourY = cy, minX = mx, minY = cy
        )
    }

    /** Extract first embedded PNG from an Amazfit / Zepp `.bin` file to use as background artwork. */
    fun extractAmazfitBackgroundPng(rawBin: ByteArray): Bitmap? {
        val pngSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val iendSig = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
        var pos = 0
        var best: Bitmap? = null
        while (pos < rawBin.size - 16) {
            val start = indexOfBytes(rawBin, pngSig, pos)
            if (start < 0) break
            val end = indexOfBytes(rawBin, iendSig, start + 8)
            if (end < 0) break
            val sliceEnd = end + 8
            runCatching {
                val bmp = BitmapFactory.decodeByteArray(rawBin, start, sliceEnd - start)
                if (bmp != null) {
                    if (best == null || (bmp.width * bmp.height > best!!.width * best!!.height)) {
                        best?.recycle()
                        best = bmp
                    } else {
                        bmp.recycle()
                    }
                }
            }
            pos = sliceEnd
        }
        return best
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, from: Int): Int {
        outer@ for (i in from..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun assembleWatch4sPass(
        cfg: WatchfaceConfig,
        prevBlob: ByteArray,
        quantShift: Int,
        animFrameCap: Int
    ): ByteArray {
        val tf = loadTypeface(cfg.clockFontPath)
        val digitTables = ArrayList<List<WatchfaceStudioPacker.DigitGlyph>>()
        val items = ArrayList<WatchfaceStudioPacker.LayoutItem>()
        var hasAnimHdr = false
        var hasDynamic = false

        fun addDigitTable(
            fontSize: Int, color1: Int, color2: Int = color1,
            strokeW: Int = 0, strokeCol: Int = Color.BLACK, glowR: Int = 0
        ): Triple<Int, Int, Int> {
            val (dw, dh) = measureGlyphBox(fontSize, tf, strokeW, glowR)
            val glyphs = List(10) { d ->
                val bmp = renderGlyphBitmap(d.toString(), dw, dh, fontSize, tf, color1, color2, strokeW, strokeCol, glowR)
                val blob = encodeBitmap(bmp, quantShift)
                bmp.recycle()
                WatchfaceStudioPacker.DigitGlyph(blob, dw, dh)
            }
            val tid = digitTables.size
            digitTables.add(glyphs)
            return Triple(tid, dw, dh)
        }

        // Always emit full circular background first (unless full-screen tap_switch replaces solid bg)
        val fullTap = cfg.tapSwitchEnabled && cfg.bgMode == "solid"
        if (!fullTap) {
            val bg = buildBackgroundBitmap(cfg)
            items.add(WatchfaceStudioPacker.LayoutItem.Static(0, 0, W, H, encodeBitmap(bg, quantShift)))
            bg.recycle()
        }

        for (layer in cfg.layerOrder) {
            when (layer) {
                "tap_switch" -> if (cfg.tapSwitchEnabled) {
                    val frames = buildTapSwitchBitmaps(cfg)
                    if (frames.size >= 2) {
                        val blobs = frames.map { f -> val b = encodeBitmap(f, max(quantShift, 1)); f.recycle(); b }
                        items.add(WatchfaceStudioPacker.LayoutItem.TapSwitch(0, 0, W, H, blobs))
                        hasAnimHdr = true
                        hasDynamic = true
                    }
                }
                "bezel" -> if (cfg.bezelEnabled) {
                    val bz = buildBezelBitmap(cfg, tf)
                    items.add(WatchfaceStudioPacker.LayoutItem.Static(0, 0, W, H, encodeBitmap(bz, quantShift)))
                    bz.recycle()
                }
                "anim_sprites" -> if (cfg.animEnabled && (cfg.animFramePaths.isNotEmpty() || cfg.animGifPath.isNotBlank())) {
                    val frs = loadAnimFrames(cfg, animFrameCap)
                    if (frs.size >= 2) {
                        val fw = frs[0].width; val fh = frs[0].height
                        val ax = (cfg.animX - fw / 2).coerceIn(0, W - fw)
                        val ay = (cfg.animY - fh / 2).coerceIn(0, H - fh)
                        val iv = (60.0 / cfg.animFps.coerceIn(1, 15)).roundToInt().coerceIn(4, 60)
                        val blobs = frs.map { f -> val b = encodeBitmap(f, max(quantShift, 1)); f.recycle(); b }
                        items.add(WatchfaceStudioPacker.LayoutItem.Anim(ax, ay, fw, fh, iv, blobs))
                        hasAnimHdr = true
                        hasDynamic = true
                    }
                }
                "gauges" -> if (cfg.gaugeEnabled) {
                    if (cfg.gaugeStyle == "native_bar") {
                        val shell = buildNativeBatteryFrame(cfg, fillFrac = 0f)
                        val bx = (cfg.gaugeX - shell.width / 2).coerceIn(0, W - shell.width)
                        val by = (cfg.gaugeY - shell.height / 2).coerceIn(0, H - shell.height)
                        val b = encodeBitmap(shell, quantShift)
                        items.add(
                            WatchfaceStudioPacker.LayoutItem.NativeBatteryBar(
                                bx, by, shell.width, shell.height, 4, 4, shell.width - 10, shell.height - 8, 1, b
                            )
                        )
                        shell.recycle()
                        hasDynamic = true
                    } else {
                        val sub = when (cfg.gaugeMetric) {
                            "calories" -> 0x02; "distance" -> 0x03; "active" -> 0x05; "battery" -> 0x06; else -> 0x00
                        }
                        val frames = List(11) { i -> buildGaugeFrame(cfg, i, 11) }
                        val gw = frames[0].width; val gh = frames[0].height
                        val gx = (cfg.gaugeX - gw / 2).coerceIn(0, W - gw)
                        val gy = (cfg.gaugeY - gh / 2).coerceIn(0, H - gh)
                        val blobs = frames.map { f -> val b = encodeBitmap(f, quantShift); f.recycle(); b }
                        items.add(WatchfaceStudioPacker.LayoutItem.Progress(sub, gx, gy, gw, gh, blobs))
                        hasDynamic = true
                    }
                }
                "weather" -> if (cfg.weatherEnabled) {
                    val wIcons = List(9) { idx ->
                        val bmp = buildWeatherIconBitmap(idx, 48, cfg.weatherColor)
                        val b = encodeBitmap(bmp, quantShift); bmp.recycle(); b
                    }
                    items.add(
                        WatchfaceStudioPacker.LayoutItem.WeatherIcon(
                            (cfg.weatherX - 24).coerceIn(0, W - 48),
                            (cfg.weatherY - 24).coerceIn(0, H - 48),
                            48, 48, wIcons
                        )
                    )
                    val (wDt, dw, dh) = addDigitTable(cfg.weatherFontSize, cfg.weatherColor)
                    val minus = renderGlyphBitmap("-", max(10, dw / 2), dh, cfg.weatherFontSize, tf, cfg.weatherColor)
                    val degC = renderGlyphBitmap("°C", max(20, dw + 6), dh, cfg.weatherFontSize, tf, cfg.weatherColor)
                    val degF = renderGlyphBitmap("°F", max(20, dw + 6), dh, cfg.weatherFontSize, tf, cfg.weatherColor)
                    items.add(
                        WatchfaceStudioPacker.LayoutItem.Temperature(
                            wDt, 1,
                            cfg.weatherTempX.coerceIn(10, W - 10),
                            (cfg.weatherTempY - dh / 2).coerceIn(0, H - dh),
                            minus.width, minus.height, encodeBitmap(minus, quantShift),
                            degC.width, degC.height, encodeBitmap(degC, quantShift),
                            degF.width, degF.height, encodeBitmap(degF, quantShift)
                        )
                    )
                    minus.recycle(); degC.recycle(); degF.recycle()
                    hasDynamic = true
                }
                "bluetooth" -> if (cfg.btEnabled) {
                    val offB = buildBtIconBitmap(false, 26, Color.parseColor("#64748B"))
                    val onB = buildBtIconBitmap(true, 26, cfg.btColor)
                    items.add(
                        WatchfaceStudioPacker.LayoutItem.Bluetooth(
                            (cfg.btX - 13).coerceIn(0, W - 26),
                            (cfg.btY - 13).coerceIn(0, H - 26),
                            26, 26, encodeBitmap(offB, quantShift), encodeBitmap(onB, quantShift)
                        )
                    )
                    offB.recycle(); onB.recycle()
                    hasDynamic = true
                }
                "weekday" -> if (cfg.weekdayEnabled) {
                    val wfs = (cfg.dateFontSize * 0.9f).roundToInt().coerceIn(14, 48)
                    val bw = (wfs * 2.5f).roundToInt().coerceIn(36, 140)
                    val bh = (wfs * 1.35f).roundToInt().coerceIn(18, 64)
                    val blobs = WEEKDAYS.map { day ->
                        val bmp = renderGlyphBitmap(day, bw, bh, wfs, tf, cfg.dateColor)
                        val b = encodeBitmap(bmp, quantShift); bmp.recycle(); b
                    }
                    items.add(
                        WatchfaceStudioPacker.LayoutItem.Weekday(
                            (cfg.weekdayX - bw / 2).coerceIn(0, W - bw),
                            (cfg.weekdayY - bh / 2).coerceIn(0, H - bh),
                            bw, bh, blobs
                        )
                    )
                    hasDynamic = true
                }
                "date" -> if (cfg.dateEnabled) {
                    val (dDt, dw, dh) = addDigitTable(cfg.dateFontSize, cfg.dateColor)
                    val dy = (cfg.dateY - dh / 2).coerceIn(0, H - dh)
                    if (cfg.dateShowDayOnly) {
                        val sx = (cfg.dateX - dw).coerceIn(2, W - dw * 2 - 2)
                        items.add(WatchfaceStudioPacker.LayoutItem.TwoDigit(0x0D, dDt, sx, dy, sx + dw, dy))
                    } else if (cfg.dateShowMonthName) {
                        val mw = (cfg.dateFontSize * 2.4f).roundToInt().coerceIn(36, 130)
                        val mBlobs = MONTHS.map { m ->
                            val bmp = renderGlyphBitmap(m, mw, dh, cfg.dateFontSize, tf, cfg.dateColor)
                            val b = encodeBitmap(bmp, quantShift); bmp.recycle(); b
                        }
                        val totalW = mw + 6 + dw * 2
                        val sx = (cfg.dateX - totalW / 2).coerceIn(4, W - totalW - 4)
                        items.add(WatchfaceStudioPacker.LayoutItem.MonthName(sx, dy, mw, dh, mBlobs))
                        items.add(WatchfaceStudioPacker.LayoutItem.TwoDigit(0x0D, dDt, sx + mw + 6, dy, sx + mw + 6 + dw, dy))
                    } else {
                        val sepW = max(8, dw / 2)
                        val totalW = dw * 4 + sepW
                        val sx = (cfg.dateX - totalW / 2).coerceIn(4, W - totalW - 4)
                        val sepBmp = renderGlyphBitmap("/", sepW, dh, cfg.dateFontSize, tf, cfg.dateColor)
                        items.add(WatchfaceStudioPacker.LayoutItem.TwoDigit(0x0F, dDt, sx, dy, sx + dw, dy))
                        items.add(WatchfaceStudioPacker.LayoutItem.Static(sx + dw * 2, dy, sepW, dh, encodeBitmap(sepBmp, quantShift)))
                        items.add(WatchfaceStudioPacker.LayoutItem.TwoDigit(0x0D, dDt, sx + dw * 2 + sepW, dy, sx + dw * 3 + sepW, dy))
                        sepBmp.recycle()
                    }
                    if (cfg.dateShowYear && !cfg.dateShowDayOnly) {
                        val yx0 = (cfg.dateX - dw * 2).coerceIn(4, W - dw * 4 - 4)
                        val yy = (dy + dh + 2).coerceIn(0, H - dh)
                        items.add(WatchfaceStudioPacker.LayoutItem.Year(dDt, List(4) { i -> (yx0 + i * dw) to yy }))
                    }
                    hasDynamic = true
                }
                "clock" -> if (cfg.clockEnabled) {
                    val (cDt, dw, dh) = addDigitTable(
                        cfg.clockFontSize, cfg.clockColor, cfg.clockColor2,
                        cfg.clockStrokeWidth, cfg.clockStrokeColor, cfg.clockGlowRadius
                    )
                    if (cfg.clockLayout == "stacked") {
                        val gapX = max(2, dw / 12)
                        val gapY = max(2, dh / 14)
                        val lx = (cfg.clockX - dw - gapX / 2).coerceIn(0, W - dw * 2 - gapX)
                        val rx = lx + dw + gapX
                        val ty = (cfg.clockY - dh - gapY / 2).coerceIn(0, H - dh * 2 - gapY)
                        val by = ty + dh + gapY
                        items.add(WatchfaceStudioPacker.LayoutItem.Clock(cDt, cDt, cDt, cDt, listOf(lx to ty, rx to ty, lx to by, rx to by)))
                    } else {
                        val colW = if (cfg.clockShowColon) max(12, dw / 3) else max(8, dw / 4)
                        val totalW = dw * 4 + colW
                        val sx = (cfg.clockX - totalW / 2).coerceIn(2, W - totalW - 2)
                        val sy = (cfg.clockY - dh / 2).coerceIn(2, H - dh - 2)
                        val coords = listOf(sx to sy, (sx + dw) to sy, (sx + dw * 2 + colW) to sy, (sx + dw * 3 + colW) to sy)
                        val colBlob = if (cfg.clockShowColon) {
                            val cb = renderGlyphBitmap(":", colW, dh, cfg.clockFontSize, tf, cfg.clockColor, cfg.clockColor2, cfg.clockStrokeWidth, cfg.clockStrokeColor, cfg.clockGlowRadius)
                            val b = encodeBitmap(cb, quantShift); cb.recycle(); b
                        } else null
                        items.add(
                            WatchfaceStudioPacker.LayoutItem.Clock(
                                cDt, cDt, cDt, cDt, coords,
                                colonX = sx + dw * 2, colonY = sy, colonW = colW, colonH = dh, colonBlob = colBlob
                            )
                        )
                        if (cfg.clockShowSeconds) {
                            val sfs = (cfg.clockFontSize * 0.38f).roundToInt().coerceIn(14, 40)
                            val (sDt, sw, sh) = addDigitTable(sfs, cfg.clockColor)
                            val scx = (sx + totalW + 4).coerceIn(0, W - sw * 2 - 2)
                            val scy = (sy + dh - sh).coerceIn(0, H - sh)
                            items.add(WatchfaceStudioPacker.LayoutItem.TwoDigit(0x18, sDt, scx, scy, scx + sw, scy))
                        }
                        if (cfg.clockShowAmPm) {
                            val afs = (cfg.clockFontSize * 0.28f).roundToInt().coerceIn(12, 32)
                            val aw = (afs * 1.9f).roundToInt().coerceIn(24, 72)
                            val ah = (afs * 1.35f).roundToInt().coerceIn(16, 44)
                            val am = renderGlyphBitmap("AM", aw, ah, afs, tf, cfg.bezelAccentColor)
                            val pm = renderGlyphBitmap("PM", aw, ah, afs, tf, cfg.bezelAccentColor)
                            val ax = (sx + totalW + 4).coerceIn(0, W - aw - 2)
                            val ay = sy.coerceIn(0, H - ah)
                            items.add(WatchfaceStudioPacker.LayoutItem.AmPm(ax, ay, aw, ah, encodeBitmap(am, quantShift), encodeBitmap(pm, quantShift)))
                            am.recycle(); pm.recycle()
                        }
                    }
                    hasDynamic = true
                }
                "telemetry" -> if (cfg.telemEnabled) {
                    val (tDt, dw, dh) = addDigitTable(cfg.telemFontSize, cfg.telemColor)
                    if (cfg.telemSteps) {
                        items.add(WatchfaceStudioPacker.LayoutItem.Steps(tDt, 1, cfg.telemStepsX.coerceIn(10, W - 10), (cfg.telemStepsY - dh / 2).coerceIn(0, H - dh)))
                        hasDynamic = true
                    }
                    if (cfg.telemHr) {
                        val dash = renderGlyphBitmap("-", max(10, dw / 2), dh, cfg.telemFontSize, tf, cfg.telemColor)
                        items.add(WatchfaceStudioPacker.LayoutItem.DashGlyph(dash.width, dash.height, encodeBitmap(dash, quantShift)))
                        dash.recycle()
                        items.add(WatchfaceStudioPacker.LayoutItem.HeartRate(tDt, 1, cfg.telemHrX.coerceIn(10, W - 10), (cfg.telemHrY - dh / 2).coerceIn(0, H - dh)))
                        hasDynamic = true
                    }
                    if (cfg.telemCalories) {
                        items.add(WatchfaceStudioPacker.LayoutItem.Calories(tDt, 1, cfg.telemCalX.coerceIn(10, W - 10), (cfg.telemCalY - dh / 2).coerceIn(0, H - dh)))
                        hasDynamic = true
                    }
                    if (cfg.telemDistance) {
                        val dot = renderGlyphBitmap(".", max(8, dw / 3), dh, cfg.telemFontSize, tf, cfg.telemColor)
                        items.add(WatchfaceStudioPacker.LayoutItem.Distance(tDt, 1, cfg.telemDistX.coerceIn(10, W - 10), (cfg.telemDistY - dh / 2).coerceIn(0, H - dh), dot.width, dot.height, encodeBitmap(dot, quantShift)))
                        dot.recycle()
                        val uw = max(24, dw * 2)
                        val km = renderGlyphBitmap("km", uw, dh, (cfg.telemFontSize * 0.85f).roundToInt(), tf, cfg.telemColor)
                        val mi = renderGlyphBitmap("mi", uw, dh, (cfg.telemFontSize * 0.85f).roundToInt(), tf, cfg.telemColor)
                        items.add(WatchfaceStudioPacker.LayoutItem.DistUnit((cfg.telemDistX + dw * 2).coerceIn(0, W - uw), (cfg.telemDistY - dh / 2).coerceIn(0, H - dh), uw, dh, encodeBitmap(km, quantShift), encodeBitmap(mi, quantShift)))
                        km.recycle(); mi.recycle()
                        hasDynamic = true
                    }
                    if (cfg.telemBattery) {
                        items.add(WatchfaceStudioPacker.LayoutItem.BatteryPct(tDt, 1, cfg.telemBattX.coerceIn(10, W - 10), (cfg.telemBattY - dh / 2).coerceIn(0, H - dh)))
                        hasDynamic = true
                    }
                }
                "text_labels" -> if (cfg.textLabelEnabled && cfg.textLabel.isNotBlank()) {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        typeface = tf; textSize = cfg.textLabelSize.toFloat()
                    }
                    val tw = (p.measureText(cfg.textLabel) + 12).roundToInt().coerceIn(20, W - 20)
                    val th = (cfg.textLabelSize * 1.4f).roundToInt().coerceIn(16, 120)
                    val bmp = renderGlyphBitmap(cfg.textLabel, tw, th, cfg.textLabelSize, tf, cfg.textLabelColor)
                    items.add(
                        WatchfaceStudioPacker.LayoutItem.Static(
                            (cfg.textLabelX - tw / 2).coerceIn(0, W - tw),
                            (cfg.textLabelY - th / 2).coerceIn(0, H - th),
                            tw, th, encodeBitmap(bmp, quantShift)
                        )
                    )
                    bmp.recycle()
                }
                "hands" -> if (cfg.handsEnabled) {
                    val pack = buildAnalogHandSprites(cfg)
                    items.add(WatchfaceStudioPacker.LayoutItem.Hand(0, CX - pack.hr.width / 2, pack.hrY, pack.hr.width, pack.hr.height, encodeBitmap(pack.hr, quantShift)))
                    items.add(WatchfaceStudioPacker.LayoutItem.Hand(1, CX - pack.mn.width / 2, pack.mnY, pack.mn.width, pack.mn.height, encodeBitmap(pack.mn, quantShift)))
                    if (pack.sc != null) {
                        items.add(WatchfaceStudioPacker.LayoutItem.Hand(2, CX - pack.sc.width / 2, pack.scY, pack.sc.width, pack.sc.height, encodeBitmap(pack.sc, quantShift)))
                        pack.sc.recycle()
                    }
                    if (pack.cap != null) {
                        items.add(WatchfaceStudioPacker.LayoutItem.Static(CX - pack.cap.width / 2, CY - pack.cap.height / 2, pack.cap.width, pack.cap.height, encodeBitmap(pack.cap, quantShift)))
                        pack.cap.recycle()
                    }
                    pack.hr.recycle(); pack.mn.recycle()
                    hasDynamic = true
                }
            }
        }

        // Pure artwork guard: attach invisible dummy clock if no dynamic widgets exist
        if (!hasDynamic) {
            val blank = WatchfaceBinaryEncoder.encodeRleImage(IntArray(46 * 71), 46, 71)
            val tid = digitTables.size
            digitTables.add(List(10) { WatchfaceStudioPacker.DigitGlyph(blank, 46, 71) })
            items.add(WatchfaceStudioPacker.LayoutItem.Clock(tid, tid, tid, tid, listOf(105 to 344, 167 to 344, 253 to 344, 315 to 344)))
        }

        return WatchfaceStudioPacker.pack(hasAnimHdr, digitTables, items, prevBlob)
    }

    // ── Procedural Artwork & Sprite Builders ─────────────────────────────────

    private fun loadTypeface(fontPath: String): Typeface {
        if (fontPath.isNotBlank()) {
            val f = File(fontPath)
            if (f.isFile) {
                runCatching { return Typeface.createFromFile(f) }
            }
        }
        return Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun buildBackgroundBitmap(cfg: WatchfaceConfig): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val clip = Path().apply { addCircle(CX.toFloat(), CY.toFloat(), CX.toFloat(), Path.Direction.CW) }
        c.clipPath(clip)

        when (cfg.bgMode) {
            "photo" -> {
                val f = File(cfg.bgPhotoPath)
                val src = if (f.isFile) BitmapFactory.decodeFile(f.absolutePath) else null
                if (src != null) {
                    val sc = max(W.toFloat() / max(1, src.width), H.toFloat() / max(1, src.height))
                    val m = Matrix().apply {
                        postScale(sc, sc)
                        postTranslate((W - src.width * sc) * 0.5f, (H - src.height * sc) * 0.5f)
                    }
                    c.drawBitmap(src, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    src.recycle()
                } else {
                    c.drawColor(cfg.bgColor)
                }
            }
            "omnitrix" -> drawOmnitrixBackground(c, cfg.omniStyle, cfg.omniColor)
            "gradient" -> {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(0f, 0f, 0f, H.toFloat(), cfg.bgColor, cfg.bgColor2, Shader.TileMode.CLAMP)
                }
                c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
            }
            else -> c.drawColor(cfg.bgColor)
        }

        // AMOLED Dimming & Radial Vignette
        val dimAlpha = ((100 - cfg.bgBrightnessPct.coerceIn(20, 100)) * 2.55f).roundToInt().coerceIn(0, 210)
        if (dimAlpha > 0) c.drawColor(Color.argb(dimAlpha, 0, 0, 0))
        val vig = cfg.bgVignettePct.coerceIn(0, 80)
        if (vig > 0) {
            val vp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    CX.toFloat(), CY.toFloat(), CX.toFloat(),
                    intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb((vig * 2.6f).roundToInt().coerceIn(0, 220), 0, 0, 0)),
                    floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP
                )
            }
            c.drawCircle(CX.toFloat(), CY.toFloat(), CX.toFloat(), vp)
        }
        return out
    }

    private fun drawOmnitrixBackground(c: Canvas, style: String, neon: Int) {
        c.drawColor(Color.parseColor("#080B0E"))
        val pRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE; strokeWidth = 24f; color = Color.parseColor("#1D252C")
        }
        c.drawCircle(CX.toFloat(), CY.toFloat(), 218f, pRing)

        val pGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(CX.toFloat(), CY.toFloat(), 210f, neon, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            alpha = 140
        }
        c.drawCircle(CX.toFloat(), CY.toFloat(), 204f, pGlow)

        // Iconic hourglass core
        val hrGlass = Path().apply {
            moveTo(96f, 76f); lineTo(370f, 76f); lineTo(270f, 233f)
            lineTo(370f, 390f); lineTo(96f, 390f); lineTo(196f, 233f); close()
        }
        val pCore = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = neon }
        c.drawPath(hrGlass, pCore)

        // Side metallic plates
        val pPlate = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#141920") }
        val leftTri = Path().apply { moveTo(0f, 90f); lineTo(188f, 233f); lineTo(0f, 376f); close() }
        val rightTri = Path().apply { moveTo(W.toFloat(), 90f); lineTo(278f, 233f); lineTo(W.toFloat(), 376f); close() }
        c.drawPath(leftTri, pPlate)
        c.drawPath(rightTri, pPlate)

        val pEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeWidth = if (style == "omniverse") 7f else 5f
            color = Color.parseColor("#334155")
        }
        c.drawPath(leftTri, pEdge)
        c.drawPath(rightTri, pEdge)
    }

    private fun buildTapSwitchBitmaps(cfg: WatchfaceConfig): List<Bitmap> {
        if (cfg.tapSwitchMode == "custom_images" && cfg.tapSwitchFramePaths.size >= 2) {
            val loaded = cfg.tapSwitchFramePaths.mapNotNull { path ->
                val f = File(path)
                if (!f.isFile) return@mapNotNull null
                val raw = BitmapFactory.decodeFile(f.absolutePath) ?: return@mapNotNull null
                val scaled = if (raw.width == W && raw.height == H) raw else {
                    val s = scaleCenterCrop(raw, W, H, circular = true); raw.recycle(); s
                }
                scaled
            }
            if (loaded.size >= 2) return loaded
            loaded.forEach { it.recycle() }
        }
        return if (cfg.tapSwitchMode == "omnitrix_themes") {
            OMNI_TAP_COLORS.map { col ->
                val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.clipPath(Path().apply { addCircle(CX.toFloat(), CY.toFloat(), CX.toFloat(), Path.Direction.CW) })
                drawOmnitrixBackground(c, cfg.omniStyle, col)
                bmp
            }
        } else {
            DAY_NIGHT_THEMES.map { (c1, c2) ->
                val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.clipPath(Path().apply { addCircle(CX.toFloat(), CY.toFloat(), CX.toFloat(), Path.Direction.CW) })
                c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(0f, 0f, 0f, H.toFloat(), c1, c2, Shader.TileMode.CLAMP)
                })
                c.drawCircle(CX.toFloat(), CY.toFloat(), CX - 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE; strokeWidth = 3f; color = c2; alpha = 150
                })
                bmp
            }
        }
    }

    private fun buildBezelBitmap(cfg: WatchfaceConfig, tf: Typeface): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rOut = (228 - cfg.bezelInset.coerceIn(0, 48)).toFloat()
        val pPrim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cfg.bezelColor; strokeCap = Paint.Cap.ROUND }
        val pAcc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cfg.bezelAccentColor; strokeCap = Paint.Cap.ROUND }
        val pTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cfg.bezelColor; typeface = tf; textAlign = Paint.Align.CENTER; textSize = 24f
        }

        fun px(deg: Double, rad: Float) = CX + (cos(Math.toRadians(deg - 90.0)) * rad).toFloat()
        fun py(deg: Double, rad: Float) = CY + (sin(Math.toRadians(deg - 90.0)) * rad).toFloat()

        if (cfg.bezelMinuteTicks) {
            pPrim.strokeWidth = 2f; pPrim.alpha = 125
            for (i in 0 until 60) {
                if (i % 5 == 0) continue
                val deg = i * 6.0
                c.drawLine(px(deg, rOut - 9f), py(deg, rOut - 9f), px(deg, rOut - 2f), py(deg, rOut - 2f), pPrim)
            }
            pPrim.alpha = 255
        }

        when (cfg.bezelStyle) {
            "minimal_dots" -> for (h in 0 until 12) {
                val deg = h * 30.0
                val card = h % 3 == 0
                c.drawCircle(px(deg, rOut - 12f), py(deg, rOut - 12f), if (card) 6f else 3.5f, if (card) pAcc else pPrim)
            }
            "diver_indices" -> for (h in 0 until 12) {
                val deg = h * 30.0
                when {
                    h == 0 -> {
                        val tri = Path().apply {
                            moveTo(CX - 12f, CY - rOut + 4f); lineTo(CX + 12f, CY - rOut + 4f); lineTo(CX.toFloat(), CY - rOut + 26f); close()
                        }
                        c.drawPath(tri, pAcc)
                    }
                    h % 3 == 0 -> {
                        pPrim.strokeWidth = 7f
                        c.drawLine(px(deg, rOut - 24f), py(deg, rOut - 24f), px(deg, rOut - 5f), py(deg, rOut - 5f), pPrim)
                    }
                    else -> c.drawCircle(px(deg, rOut - 14f), py(deg, rOut - 14f), 6.5f, pPrim)
                }
            }
            "roman_numerals" -> {
                val rom = arrayOf("XII", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI")
                pTxt.textSize = 22f
                val fm = pTxt.fontMetrics
                for (h in 0 until 12) {
                    val deg = h * 30.0
                    pTxt.color = if (h == 0) cfg.bezelAccentColor else cfg.bezelColor
                    c.drawText(rom[h], px(deg, rOut - 20f), py(deg, rOut - 20f) - (fm.ascent + fm.descent) / 2f, pTxt)
                }
            }
            "arabic_numbers" -> {
                pTxt.textSize = 24f
                val fm = pTxt.fontMetrics
                for (h in 0 until 12) {
                    val deg = h * 30.0
                    val num = if (h == 0) "12" else h.toString()
                    pTxt.color = if (h % 3 == 0) cfg.bezelAccentColor else cfg.bezelColor
                    c.drawText(num, px(deg, rOut - 20f), py(deg, rOut - 20f) - (fm.ascent + fm.descent) / 2f, pTxt)
                }
            }
            "tachymeter" -> {
                pPrim.style = Paint.Style.STROKE; pPrim.strokeWidth = 2f; pPrim.alpha = 140
                c.drawCircle(CX.toFloat(), CY.toFloat(), rOut, pPrim)
                c.drawCircle(CX.toFloat(), CY.toFloat(), rOut - 22f, pPrim)
                pPrim.alpha = 255
                for (i in 0 until 24) {
                    val deg = i * 15.0
                    val maj = i % 2 == 0
                    val p = if (maj) pAcc else pPrim
                    p.strokeWidth = if (maj) 3.5f else 2f
                    c.drawLine(px(deg, rOut - (if (maj) 18f else 11f)), py(deg, rOut - (if (maj) 18f else 11f)), px(deg, rOut - 2f), py(deg, rOut - 2f), p)
                }
            }
            "neon_ticks" -> {
                pAcc.style = Paint.Style.STROKE; pAcc.strokeWidth = 3f
                c.drawCircle(CX.toFloat(), CY.toFloat(), rOut - 2f, pAcc)
                for (h in 0 until 12) {
                    val deg = h * 30.0
                    val p = if (h % 3 == 0) pAcc else pPrim
                    p.strokeWidth = if (h % 3 == 0) 5f else 3f
                    c.drawLine(px(deg, rOut - 22f), py(deg, rOut - 22f), px(deg, rOut - 6f), py(deg, rOut - 6f), p)
                }
            }
            "radar_hud" -> {
                pPrim.style = Paint.Style.STROKE; pPrim.strokeWidth = 1.5f; pPrim.alpha = 90
                c.drawCircle(CX.toFloat(), CY.toFloat(), rOut - 6f, pPrim)
                c.drawCircle(CX.toFloat(), CY.toFloat(), rOut * 0.66f, pPrim)
                c.drawLine(CX.toFloat(), CY - rOut + 12f, CX.toFloat(), CY + rOut - 12f, pPrim)
                c.drawLine(CX - rOut + 12f, CY.toFloat(), CX + rOut - 12f, CY.toFloat(), pPrim)
                pAcc.style = Paint.Style.STROKE; pAcc.strokeWidth = 4f
                val rf = RectF(CX - rOut + 4f, CY - rOut + 4f, CX + rOut - 4f, CY + rOut - 4f)
                c.drawArc(rf, -60f, 40f, false, pAcc)
                c.drawArc(rf, 120f, 40f, false, pAcc)
            }
            else -> { // baton_classic
                pPrim.style = Paint.Style.STROKE; pPrim.strokeWidth = 1.5f; pPrim.alpha = 80
                c.drawCircle(CX.toFloat(), CY.toFloat(), rOut, pPrim)
                pPrim.alpha = 255
                for (h in 0 until 12) {
                    val deg = h * 30.0
                    val p = if (h == 0) pAcc else pPrim
                    p.strokeWidth = if (h % 3 == 0) 5.5f else 3f
                    val len = if (h % 3 == 0) 24f else 15f
                    c.drawLine(px(deg, rOut - len), py(deg, rOut - len), px(deg, rOut - 3f), py(deg, rOut - 3f), p)
                }
            }
        }
        return bmp
    }

    private fun buildGaugeFrame(cfg: WatchfaceConfig, frameIdx: Int, totalFrames: Int): Bitmap {
        val frac = frameIdx.toFloat() / max(1, totalFrames - 1)
        val sz = cfg.gaugeSize.coerceIn(72, W)
        val thick = cfg.gaugeThickness.coerceIn(4, 28).toFloat()
        if (cfg.gaugeStyle == "bar") {
            val bw = sz.coerceIn(80, 320)
            val bh = (thick * 1.4f).roundToInt().coerceIn(12, 36)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val pTr = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cfg.gaugeTrackColor }
            val pFl = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cfg.gaugeColor }
            c.drawRoundRect(RectF(0f, 0f, bw.toFloat(), bh.toFloat()), bh / 2f, bh / 2f, pTr)
            if (frac > 0.01f) {
                c.drawRoundRect(RectF(0f, 0f, bw * frac, bh.toFloat()), bh / 2f, bh / 2f, pFl)
            }
            return bmp
        }
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val pad = thick / 2f + 2f
        val rf = RectF(pad, pad, sz - pad, sz - pad)
        val pTr = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = thick; strokeCap = Paint.Cap.ROUND; color = cfg.gaugeTrackColor
        }
        val pFl = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = thick; strokeCap = Paint.Cap.ROUND; color = cfg.gaugeColor
        }
        val startAngle = if (cfg.gaugeStyle == "arc") 135f else -90f
        val sweepMax = if (cfg.gaugeStyle == "arc") 270f else 360f
        c.drawArc(rf, startAngle, sweepMax, false, pTr)
        if (frac > 0.01f) c.drawArc(rf, startAngle, sweepMax * frac, false, pFl)
        return bmp
    }

    private fun buildNativeBatteryFrame(cfg: WatchfaceConfig, fillFrac: Float): Bitmap {
        val bw = 58; val bh = 26
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val pOut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.5f; color = cfg.gaugeColor
        }
        c.drawRoundRect(RectF(2f, 2f, bw - 6f, bh - 2f), 5f, 5f, pOut)
        val pCap = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cfg.gaugeColor }
        c.drawRoundRect(RectF(bw - 5f, 8f, bw - 1f, bh - 8f), 2f, 2f, pCap)
        if (fillFrac > 0f) {
            c.drawRoundRect(RectF(5f, 5f, 5f + (bw - 14f) * fillFrac, bh - 5f), 2f, 2f, pCap)
        }
        return bmp
    }

    private fun buildWeatherIconBitmap(stateIdx: Int, size: Int, tint: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = size / 2f; val cy = size / 2f
        val pSun = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FBBF24") }
        val pCloud = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }
        val pRain = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#54C7FC"); strokeWidth = 3f; strokeCap = Paint.Cap.ROUND }
        when (stateIdx) {
            5 -> { // Sunny
                c.drawCircle(cx, cy, size * 0.24f, pSun)
                pSun.strokeWidth = 3f; pSun.strokeCap = Paint.Cap.ROUND
                for (i in 0 until 8) {
                    val a = i * PI / 4.0
                    c.drawLine(
                        cx + (cos(a) * size * 0.31f).toFloat(), cy + (sin(a) * size * 0.31f).toFloat(),
                        cx + (cos(a) * size * 0.43f).toFloat(), cy + (sin(a) * size * 0.43f).toFloat(), pSun
                    )
                }
            }
            3 -> { // Rain
                c.drawCircle(cx - 5f, cy - 4f, size * 0.19f, pCloud)
                c.drawCircle(cx + 6f, cy - 2f, size * 0.16f, pCloud)
                c.drawRoundRect(RectF(cx - 16f, cy - 4f, cx + 16f, cy + 7f), 6f, 6f, pCloud)
                for (dx in arrayOf(-8f, 0f, 8f)) c.drawLine(cx + dx, cy + 11f, cx + dx - 3f, cy + 19f, pRain)
            }
            4 -> { // Snow
                c.drawCircle(cx - 5f, cy - 4f, size * 0.19f, pCloud)
                c.drawCircle(cx + 6f, cy - 2f, size * 0.16f, pCloud)
                c.drawRoundRect(RectF(cx - 16f, cy - 4f, cx + 16f, cy + 7f), 6f, 6f, pCloud)
                for (dx in arrayOf(-8f, 0f, 8f)) c.drawCircle(cx + dx, cy + 15f, 2.5f, pRain)
            }
            else -> { // Partly Cloudy / Cloudy / Fog / Wind
                if (stateIdx == 0) c.drawCircle(cx + 7f, cy - 9f, size * 0.17f, pSun)
                c.drawCircle(cx - 5f, cy + 1f, size * 0.19f, pCloud)
                c.drawCircle(cx + 6f, cy + 3f, size * 0.16f, pCloud)
                c.drawRoundRect(RectF(cx - 16f, cy + 1f, cx + 16f, cy + 12f), 6f, 6f, pCloud)
            }
        }
        return bmp
    }

    private fun buildBtIconBitmap(connected: Boolean, size: Int, color: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.4f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            this.color = color; alpha = if (connected) 255 else 110
        }
        val cx = size / 2f; val cy = size / 2f; val s = size * 0.34f
        val path = Path().apply {
            moveTo(cx - s * 0.6f, cy - s * 0.45f); lineTo(cx + s * 0.65f, cy + s * 0.45f)
            lineTo(cx, cy + s); lineTo(cx, cy - s)
            lineTo(cx + s * 0.65f, cy - s * 0.45f); lineTo(cx - s * 0.6f, cy + s * 0.45f)
        }
        c.drawPath(path, p)
        return bmp
    }

    private data class HandSpritePack(
        val hr: Bitmap, val hrY: Int,
        val mn: Bitmap, val mnY: Int,
        val sc: Bitmap?, val scY: Int,
        val cap: Bitmap?
    )

    private fun buildAnalogHandSprites(cfg: WatchfaceConfig): HandSpritePack {
        if (cfg.handsStyle == "custom") {
            val hr = cfg.customHandHourPath.takeIf { it.isNotBlank() && File(it).isFile }?.let { BitmapFactory.decodeFile(it) }
            val mn = cfg.customHandMinPath.takeIf { it.isNotBlank() && File(it).isFile }?.let { BitmapFactory.decodeFile(it) }
            if (hr != null && mn != null) {
                val sc = if (cfg.handShowSecond) {
                    cfg.customHandSecPath.takeIf { it.isNotBlank() && File(it).isFile }?.let { BitmapFactory.decodeFile(it) }
                } else null
                val cap = cfg.customHandCapPath.takeIf { it.isNotBlank() && File(it).isFile }?.let { BitmapFactory.decodeFile(it) }
                return HandSpritePack(hr, cfg.customHandHourY, mn, cfg.customHandMinY, sc, cfg.customHandSecY, cap)
            }
            hr?.recycle(); mn?.recycle()
        }
        fun makeHand(w: Int, h: Int, tail: Int, col: Int, isSec: Boolean): Bitmap {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val cx = w / 2f
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }
            when {
                isSec -> {
                    c.drawRoundRect(RectF(cx - 1.8f, 4f, cx + 1.8f, h.toFloat()), 2f, 2f, p)
                    c.drawCircle(cx, h - tail.toFloat(), 5.5f, p)
                }
                cfg.handsStyle == "dauphine" || cfg.handsStyle == "swiss_leaf" -> {
                    val path = Path().apply {
                        moveTo(cx, 4f); lineTo(cx + w * 0.36f, h - tail - 8f)
                        lineTo(cx, h - 2f); lineTo(cx - w * 0.36f, h - tail - 8f); close()
                    }
                    c.drawPath(path, p)
                    val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(55, 0, 0, 0) }
                    val half = Path().apply {
                        moveTo(cx, 4f); lineTo(cx + w * 0.36f, h - tail - 8f); lineTo(cx, h - 2f); close()
                    }
                    c.drawPath(half, shade)
                }
                cfg.handsStyle == "diver_mercedes" -> {
                    c.drawRoundRect(RectF(cx - w * 0.24f, 10f, cx + w * 0.24f, h - 4f), 4f, 4f, p)
                    c.drawCircle(cx, 38f, w * 0.40f, p)
                    val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B111C") }
                    c.drawCircle(cx, 38f, w * 0.24f, inner)
                }
                cfg.handsStyle == "skeleton" -> {
                    p.style = Paint.Style.STROKE; p.strokeWidth = 3f
                    c.drawRoundRect(RectF(cx - w * 0.28f, 6f, cx + w * 0.28f, h - 6f), 5f, 5f, p)
                }
                else -> {
                    c.drawRoundRect(RectF(cx - w * 0.26f, 4f, cx + w * 0.26f, h - 2f), w * 0.26f, w * 0.26f, p)
                }
            }
            return bmp
        }
        val hr = makeHand(24, 152, 24, cfg.handHourColor, false)
        val mn = makeHand(20, 206, 28, cfg.handMinColor, false)
        val sc = if (cfg.handShowSecond) makeHand(14, 224, 36, cfg.handSecColor, true) else null
        val cap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        Canvas(cap).apply {
            drawCircle(12f, 12f, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cfg.handCapColor })
            drawCircle(12f, 12f, 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cfg.handSecColor })
        }
        return HandSpritePack(hr, CY - hr.height + 24, mn, CY - mn.height + 28, sc, CY - (sc?.height ?: 224) + 36, cap)
    }

    private fun drawPreviewHands(c: Canvas, cfg: WatchfaceConfig, hour: Int, minute: Int, second: Int) {
        val pack = buildAnalogHandSprites(cfg)
        val hDeg = ((hour % 12) + minute / 60f) * 30f
        val mDeg = (minute + second / 60f) * 6f
        val sDeg = second * 6f

        fun drawRotated(bmp: Bitmap, deg: Float, yTop: Int) {
            c.save()
            c.rotate(deg, CX.toFloat(), CY.toFloat())
            c.drawBitmap(bmp, (CX - bmp.width / 2).toFloat(), yTop.toFloat(), null)
            c.restore()
        }
        drawRotated(pack.hr, hDeg, pack.hrY)
        drawRotated(pack.mn, mDeg, pack.mnY)
        if (pack.sc != null) { drawRotated(pack.sc, sDeg, pack.scY); pack.sc.recycle() }
        if (pack.cap != null) {
            c.drawBitmap(pack.cap, (CX - pack.cap.width / 2).toFloat(), (CY - pack.cap.height / 2).toFloat(), null)
            pack.cap.recycle()
        }
        pack.hr.recycle(); pack.mn.recycle()
    }

    private fun loadAnimFrames(cfg: WatchfaceConfig, maxFrames: Int): List<Bitmap> {
        if (cfg.animFramePaths.size >= 2) {
            val sz = cfg.animSize.coerceIn(60, W) and 1.inv()
            val list = cfg.animFramePaths.take(maxFrames.coerceIn(2, 16)).mapNotNull { path ->
                val f = File(path)
                if (!f.isFile) return@mapNotNull null
                val raw = BitmapFactory.decodeFile(f.absolutePath) ?: return@mapNotNull null
                if (raw.width == sz && raw.height == sz) raw else {
                    val s = scaleCenterCrop(raw, sz, sz, cfg.animCircular); raw.recycle(); s
                }
            }
            if (list.size >= 2) return list
            list.forEach { it.recycle() }
        }
        return extractGifFrames(cfg.animGifPath, cfg.animSize, maxFrames, cfg.animCircular)
    }

    /**
     * Unpack ANY bundled or external Watch 4S `.bin` template into a 100% editable `WatchfaceConfig`!
     * Preserves exact lossless 466x466 artwork, custom horology hands, multi-scene tap-switch frames,
     * animated sprites, and template-specific layout coordinates/colors from PC Studio.
     */
    fun extractTemplateToConfig(
        context: Context,
        templateId: String,
        title: String,
        binBytes: ByteArray
    ): WatchfaceConfig {
        val dir = File(WatchfacePresetStore.assetsDir(context), "tpl_$templateId").apply { mkdirs() }
        val ext = WatchfaceBinaryDecoder.extractLayers(binBytes)

        fun saveSprite(sp: WatchfaceBinaryDecoder.DecodedSprite, filename: String): String {
            val f = File(dir, filename)
            val bmp = Bitmap.createBitmap(sp.pixels, sp.w, sp.h, Bitmap.Config.ARGB_8888)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
            bmp.recycle()
            return f.absolutePath
        }

        // Start with clean base config
        val cfg = WatchfaceConfig(
            id = "edit_${templateId}_${System.currentTimeMillis()}",
            name = "$title (Custom)",
            bezelEnabled = false,
            clockEnabled = false,
            handsEnabled = false,
            dateEnabled = false,
            weekdayEnabled = false,
            weatherEnabled = false,
            btEnabled = false,
            gaugeEnabled = false,
            telemEnabled = false,
            tapSwitchEnabled = false,
            animEnabled = false,
            textLabelEnabled = false
        )

        // 1. Extract lossless RLE artwork, custom hands, tap-switch scenes & animated frames from the .bin
        if (ext != null) {
            ext.background?.let { bg ->
                cfg.bgMode = "photo"
                cfg.bgPhotoPath = saveSprite(bg, "bg.png")
                cfg.bgBrightnessPct = 100
                cfg.bgVignettePct = 0
            }
            if (ext.hands.containsKey(0) && ext.hands.containsKey(1)) {
                cfg.handsEnabled = true
                cfg.handsStyle = "custom"
                val h0 = ext.hands[0]!!; val h1 = ext.hands[1]!!; val h2 = ext.hands[2]
                cfg.customHandHourPath = saveSprite(h0, "hand_hr.png"); cfg.customHandHourY = h0.y
                cfg.customHandMinPath = saveSprite(h1, "hand_min.png"); cfg.customHandMinY = h1.y
                if (h2 != null) {
                    cfg.handShowSecond = true
                    cfg.customHandSecPath = saveSprite(h2, "hand_sec.png"); cfg.customHandSecY = h2.y
                } else {
                    cfg.handShowSecond = false
                }
                ext.centerCap?.let { cap -> cfg.customHandCapPath = saveSprite(cap, "hand_cap.png") }
            }
            if (ext.tapSwitchFrames.size >= 2) {
                cfg.tapSwitchEnabled = true
                cfg.tapSwitchMode = "custom_images"
                cfg.tapSwitchFramePaths = ext.tapSwitchFrames.mapIndexed { idx, sp ->
                    saveSprite(sp, "tap_$idx.png")
                }.toMutableList()
                if (ext.background == null) {
                    cfg.bgMode = "solid"
                    cfg.bgColor = Color.BLACK
                }
            }
            if (ext.animFrames.size >= 2) {
                val first = ext.animFrames[0]
                cfg.animEnabled = true
                cfg.animX = first.x + first.w / 2
                cfg.animY = first.y + first.h / 2
                cfg.animSize = first.w
                cfg.animFrames = ext.animFrames.size
                cfg.animFps = (60.0 / ext.animInterval.coerceIn(4, 60)).roundToInt().coerceIn(2, 12)
                cfg.animCircular = false
                cfg.animFramePaths = ext.animFrames.mapIndexed { idx, sp ->
                    saveSprite(sp, "anim_$idx.png")
                }.toMutableList()
            }
            if (ext.hasClock) {
                cfg.clockEnabled = true
                cfg.clockX = ext.clockX
                cfg.clockY = ext.clockY
            }
            cfg.dateEnabled = ext.hasDate
            cfg.weekdayEnabled = ext.hasWeekday
            cfg.weatherEnabled = ext.hasWeather
            cfg.btEnabled = ext.hasBluetooth
            cfg.gaugeEnabled = ext.hasGauge
            cfg.telemEnabled = ext.hasTelemetry
        }

        // 2. Apply exact Studio template coordinates, styles & colors for all bundled templates!
        when (templateId) {
            "seiko_presage" -> {
                cfg.dateEnabled = true; cfg.dateShowDayOnly = true; cfg.dateX = 233; cfg.dateY = 314; cfg.dateFontSize = 18; cfg.dateColor = Color.parseColor("#ECD38A")
                cfg.gaugeEnabled = false
            }
            "seiko_prospex_padi" -> {
                cfg.dateEnabled = true; cfg.dateShowDayOnly = true; cfg.dateX = 406; cfg.dateY = 233; cfg.dateFontSize = 26; cfg.dateColor = Color.parseColor("#C0CF58")
            }
            "montrex_avanti_fungus", "montrex_avanti_clean" -> {
                cfg.dateEnabled = true; cfg.dateShowDayOnly = true; cfg.dateX = 355; cfg.dateY = 233; cfg.dateFontSize = 18; cfg.dateColor = Color.parseColor("#1C2024")
            }
            "jlc_master_moon" -> {
                cfg.dateEnabled = true; cfg.dateShowDayOnly = true; cfg.dateX = 233; cfg.dateY = 372; cfg.dateFontSize = 16; cfg.dateColor = Color.parseColor("#E8F0FA")
            }
            "breguet_classique" -> {
                cfg.dateEnabled = true; cfg.dateShowDayOnly = true; cfg.dateX = 233; cfg.dateY = 365; cfg.dateFontSize = 20; cfg.dateColor = Color.parseColor("#141820")
                cfg.gaugeEnabled = false
            }
            "longines_sector" -> {
                cfg.dateEnabled = false; cfg.gaugeEnabled = false
            }
            "tissot_prx" -> {
                cfg.dateEnabled = true; cfg.dateShowDayOnly = true; cfg.dateX = 378; cfg.dateY = 231; cfg.dateFontSize = 20; cfg.dateColor = Color.parseColor("#14181C")
            }
            "tactical_hud" -> {
                cfg.bgMode = "gradient"; cfg.bgColor = Color.parseColor("#050B16"); cfg.bgColor2 = Color.parseColor("#101F38"); cfg.bgVignettePct = 20
                cfg.bezelEnabled = true; cfg.bezelStyle = "radar_hud"; cfg.bezelColor = Color.parseColor("#94A3B8"); cfg.bezelAccentColor = Color.parseColor("#00E5FF"); cfg.bezelInset = 6
                cfg.weatherEnabled = true; cfg.weatherX = 162; cfg.weatherY = 118; cfg.weatherTempX = 226; cfg.weatherTempY = 118; cfg.weatherFontSize = 23; cfg.weatherColor = Color.parseColor("#F8FAFC")
                cfg.btEnabled = true; cfg.btX = 306; cfg.btY = 118; cfg.btColor = Color.parseColor("#38BDF8")
                cfg.weekdayEnabled = true; cfg.weekdayX = 164; cfg.weekdayY = 162
                cfg.dateEnabled = true; cfg.dateShowMonthName = true; cfg.dateX = 274; cfg.dateY = 162; cfg.dateFontSize = 18; cfg.dateColor = Color.parseColor("#F1F5F9")
                cfg.clockEnabled = true; cfg.clockLayout = "horizontal"; cfg.clockX = 212; cfg.clockY = 222; cfg.clockFontSize = 62
                cfg.clockColor = Color.WHITE; cfg.clockColor2 = Color.parseColor("#38BDF8"); cfg.clockGlowRadius = 3; cfg.clockShowSeconds = true; cfg.clockShowAmPm = true
                cfg.telemEnabled = true; cfg.telemFontSize = 18; cfg.telemColor = Color.parseColor("#F1F5F9")
                cfg.telemSteps = true; cfg.telemStepsX = 156; cfg.telemStepsY = 298
                cfg.telemHr = true; cfg.telemHrX = 310; cfg.telemHrY = 298
                cfg.telemCalories = true; cfg.telemCalX = 156; cfg.telemCalY = 344
                cfg.telemDistance = true; cfg.telemDistX = 292; cfg.telemDistY = 344
                cfg.telemBattery = false
                cfg.gaugeEnabled = true; cfg.gaugeMetric = "battery"; cfg.gaugeStyle = "native_bar"; cfg.gaugeX = 233; cfg.gaugeY = 382; cfg.gaugeColor = Color.parseColor("#39FF14")
                cfg.textLabelEnabled = true; cfg.textLabel = "WATCH 4S PRO"; cfg.textLabelX = 233; cfg.textLabelY = 414; cfg.textLabelSize = 14; cfg.textLabelColor = Color.parseColor("#00E5FF")
            }
            "fitness_hud" -> {
                cfg.bgMode = "gradient"; cfg.bgColor = Color.parseColor("#060A12"); cfg.bgColor2 = Color.parseColor("#101A2D"); cfg.bgVignettePct = 20
                cfg.clockEnabled = true; cfg.clockLayout = "horizontal"; cfg.clockX = 214; cfg.clockY = 196; cfg.clockFontSize = 64
                cfg.clockColor = Color.WHITE; cfg.clockColor2 = Color.parseColor("#38BDF8"); cfg.clockGlowRadius = 3; cfg.clockShowSeconds = true
                cfg.gaugeEnabled = true; cfg.gaugeMetric = "battery"; cfg.gaugeStyle = "ring"; cfg.gaugeSize = 454; cfg.gaugeThickness = 7; cfg.gaugeColor = Color.parseColor("#38BDF8")
                cfg.weekdayEnabled = true; cfg.weekdayX = 174; cfg.weekdayY = 104
                cfg.dateEnabled = true; cfg.dateShowMonthName = false; cfg.dateX = 282; cfg.dateY = 104; cfg.dateFontSize = 22; cfg.dateColor = Color.parseColor("#F8FAFC")
                cfg.telemEnabled = true; cfg.telemFontSize = 22; cfg.telemColor = Color.parseColor("#F1F5F9")
                cfg.telemHr = true; cfg.telemHrX = 138; cfg.telemHrY = 298
                cfg.telemCalories = true; cfg.telemCalX = 328; cfg.telemCalY = 298
                cfg.telemSteps = true; cfg.telemStepsX = 233; cfg.telemStepsY = 368
                cfg.telemBattery = false; cfg.telemDistance = false
            }
            "stacked_neon" -> {
                cfg.bgMode = "gradient"; cfg.bgColor = Color.parseColor("#070B14"); cfg.bgColor2 = Color.parseColor("#160A2C")
                cfg.bezelEnabled = true; cfg.bezelStyle = "neon_ticks"; cfg.bezelColor = Color.parseColor("#38BDF8"); cfg.bezelAccentColor = Color.parseColor("#00F0FF"); cfg.bezelInset = 14
                cfg.clockEnabled = true; cfg.clockLayout = "stacked"; cfg.clockX = 233; cfg.clockY = 235; cfg.clockFontSize = 84
                cfg.clockColor = Color.WHITE; cfg.clockColor2 = Color.parseColor("#00F0FF"); cfg.clockStrokeWidth = 2; cfg.clockGlowRadius = 6
                cfg.gaugeEnabled = true; cfg.gaugeMetric = "battery"; cfg.gaugeStyle = "ring"; cfg.gaugeSize = 456; cfg.gaugeThickness = 7; cfg.gaugeColor = Color.parseColor("#00F0FF")
                cfg.weekdayEnabled = true; cfg.weekdayX = 233; cfg.weekdayY = 74; cfg.dateFontSize = 24; cfg.dateColor = Color.parseColor("#00F0FF")
                cfg.dateEnabled = false
            }
            "diver_chrono" -> {
                cfg.bgMode = "solid"; cfg.bgColor = Color.parseColor("#0A0E17")
                cfg.tapSwitchEnabled = true; cfg.tapSwitchMode = "day_night"
                cfg.bezelEnabled = true; cfg.bezelStyle = "diver_indices"; cfg.bezelColor = Color.parseColor("#F1F5F9"); cfg.bezelAccentColor = Color.parseColor("#F59E0B"); cfg.bezelInset = 6
                cfg.weatherEnabled = true; cfg.weatherX = 196; cfg.weatherY = 132; cfg.weatherTempX = 250; cfg.weatherTempY = 132; cfg.weatherFontSize = 20; cfg.weatherColor = Color.WHITE
                cfg.dateEnabled = true; cfg.dateShowMonthName = true; cfg.dateX = 233; cfg.dateY = 318; cfg.dateFontSize = 20; cfg.dateColor = Color.WHITE
                cfg.gaugeEnabled = true; cfg.gaugeMetric = "battery"; cfg.gaugeStyle = "native_bar"; cfg.gaugeX = 233; cfg.gaugeY = 364; cfg.gaugeColor = Color.parseColor("#22C55E")
                cfg.handsEnabled = true; cfg.handsStyle = "dauphine"; cfg.handHourColor = Color.parseColor("#F59E0B"); cfg.handMinColor = Color.WHITE; cfg.handSecColor = Color.parseColor("#F59E0B")
            }
            "luxury" -> {
                cfg.bgMode = "gradient"; cfg.bgColor = Color.parseColor("#0C1018"); cfg.bgColor2 = Color.parseColor("#1C2432"); cfg.bgVignettePct = 20
                cfg.bezelEnabled = true; cfg.bezelStyle = "roman_numerals"; cfg.bezelColor = Color.parseColor("#E2E8F0"); cfg.bezelAccentColor = Color.parseColor("#F59E0B"); cfg.bezelInset = 8
                cfg.handsEnabled = true; cfg.handsStyle = "dauphine"; cfg.handHourColor = Color.parseColor("#F59E0B"); cfg.handMinColor = Color.WHITE; cfg.handSecColor = Color.parseColor("#F59E0B")
                cfg.gaugeEnabled = true; cfg.gaugeMetric = "battery"; cfg.gaugeStyle = "arc"; cfg.gaugeSize = 434; cfg.gaugeThickness = 6; cfg.gaugeColor = Color.parseColor("#F59E0B")
                cfg.weekdayEnabled = true; cfg.weekdayX = 233; cfg.weekdayY = 142; cfg.dateFontSize = 20; cfg.dateColor = Color.parseColor("#E2E8F0")
            }
            "omni_tap" -> {
                cfg.bgMode = "solid"; cfg.bgColor = Color.parseColor("#040806")
                cfg.tapSwitchEnabled = true; cfg.tapSwitchMode = "omnitrix_themes"
                cfg.handsEnabled = true; cfg.handsStyle = "omnitrix"; cfg.handHourColor = Color.parseColor("#39FF14"); cfg.handMinColor = Color.WHITE; cfg.handSecColor = Color.parseColor("#EBFFE6")
                cfg.gaugeEnabled = true; cfg.gaugeMetric = "battery"; cfg.gaugeStyle = "ring"; cfg.gaugeSize = 456; cfg.gaugeThickness = 7; cfg.gaugeColor = Color.parseColor("#39FF14")
                cfg.btEnabled = true; cfg.btX = 233; cfg.btY = 46; cfg.btColor = Color.parseColor("#39FF14")
            }
            "omni_af", "omni_os", "omni_ov", "omni_5yl" -> {
                cfg.bgMode = "omnitrix"
                cfg.omniStyle = when (templateId) {
                    "omni_os" -> "os"; "omni_ov" -> "omniverse"; "omni_5yl" -> "5yl"; else -> "alien_force"
                }
                cfg.omniColor = Color.parseColor("#39FF14")
                cfg.handsEnabled = true; cfg.handsStyle = "omnitrix"; cfg.handHourColor = Color.parseColor("#39FF14"); cfg.handMinColor = Color.WHITE; cfg.handSecColor = Color.parseColor("#EBFFE6")
                cfg.gaugeEnabled = true; cfg.gaugeMetric = "battery"; cfg.gaugeStyle = "ring"; cfg.gaugeSize = 456; cfg.gaugeThickness = 7; cfg.gaugeColor = Color.parseColor("#39FF14")
            }
            "pipboy_3000", "pipboy_3000_static" -> {
                val col = if (templateId == "pipboy_3000_static") Color.parseColor("#08F17A") else Color.parseColor("#F0FFF6")
                cfg.weekdayEnabled = true; cfg.weekdayX = 233; cfg.weekdayY = 42
                cfg.dateEnabled = true; cfg.dateShowMonthName = false; cfg.dateX = 125; cfg.dateY = 90; cfg.dateFontSize = 18; cfg.dateColor = col
                cfg.weatherEnabled = true; cfg.weatherX = 332; cfg.weatherY = 92; cfg.weatherTempX = 372; cfg.weatherTempY = 92; cfg.weatherFontSize = 18; cfg.weatherColor = col
                cfg.clockEnabled = true; cfg.clockLayout = "stacked"; cfg.clockX = 372; cfg.clockY = 232; cfg.clockFontSize = 80; cfg.clockColor = col; cfg.clockColor2 = col
                cfg.telemEnabled = true; cfg.telemShowIcons = false; cfg.telemFontSize = 20; cfg.telemColor = col
                cfg.telemCalories = true; cfg.telemCalX = 58; cfg.telemCalY = 158
                cfg.telemHr = true; cfg.telemHrX = 46; cfg.telemHrY = 222
                cfg.telemDistance = true; cfg.telemDistX = 58; cfg.telemDistY = 286
                cfg.telemBattery = true; cfg.telemBattX = 94; cfg.telemBattY = 374
                cfg.telemSteps = true; cfg.telemStepsX = 233; cfg.telemStepsY = 372
                cfg.gaugeEnabled = false
            }
            "rpg_boss_battle" -> {
                cfg.weekdayEnabled = true; cfg.weekdayX = 158; cfg.weekdayY = 50
                cfg.dateEnabled = true; cfg.dateShowMonthName = false; cfg.dateX = 229; cfg.dateY = 50; cfg.dateFontSize = 15; cfg.dateColor = Color.WHITE
                cfg.weatherEnabled = true; cfg.weatherX = 283; cfg.weatherY = 50; cfg.weatherTempX = 316; cfg.weatherTempY = 50; cfg.weatherFontSize = 14; cfg.weatherColor = Color.WHITE
                cfg.clockEnabled = true; cfg.clockLayout = "horizontal"; cfg.clockX = 263; cfg.clockY = 306; cfg.clockFontSize = 42
                cfg.clockColor = Color.WHITE; cfg.clockColor2 = Color.parseColor("#FDE047"); cfg.clockStrokeWidth = 2; cfg.clockShowSeconds = true
                cfg.telemEnabled = true; cfg.telemShowIcons = false; cfg.telemFontSize = 17; cfg.telemColor = Color.WHITE
                cfg.telemSteps = true; cfg.telemStepsX = 168; cfg.telemStepsY = 396
                cfg.telemHr = true; cfg.telemHrX = 286; cfg.telemHrY = 396
                cfg.telemBattery = true; cfg.telemBattX = 354; cfg.telemBattY = 344
                cfg.gaugeEnabled = true; cfg.gaugeMetric = "steps"; cfg.gaugeStyle = "bar"; cfg.gaugeX = 248; cfg.gaugeY = 108; cfg.gaugeSize = 196; cfg.gaugeThickness = 14; cfg.gaugeColor = Color.parseColor("#EF4444")
                cfg.btEnabled = true; cfg.btX = 233; cfg.btY = 440; cfg.btColor = Color.parseColor("#38BDF8")
            }
            "xray_caseback" -> {
                cfg.weekdayEnabled = true; cfg.weekdayX = 233; cfg.weekdayY = 128
                cfg.dateEnabled = true; cfg.dateShowDayOnly = true; cfg.dateX = 348; cfg.dateY = 233; cfg.dateFontSize = 21; cfg.dateColor = Color.WHITE
                cfg.telemEnabled = true; cfg.telemShowIcons = false; cfg.telemFontSize = 16; cfg.telemColor = Color.parseColor("#E2E8F0")
                cfg.telemHr = true; cfg.telemHrX = 132; cfg.telemHrY = 219; cfg.telemSteps = false; cfg.telemBattery = false
                cfg.gaugeEnabled = false
            }
            "alien_force_holograms" -> {
                cfg.dateEnabled = false; cfg.weekdayEnabled = false; cfg.gaugeEnabled = false
            }
        }
        return cfg
    }

    @Suppress("DEPRECATION")
    private fun extractGifFrames(path: String, size: Int, maxFrames: Int, circular: Boolean): List<Bitmap> {
        val f = File(path)
        if (!f.isFile) return emptyList()
        val sz = size.coerceIn(80, W) and 1.inv()
        val movie = runCatching { Movie.decodeFile(f.absolutePath) }.getOrNull()
        if (movie != null && movie.width() > 0 && movie.height() > 0 && movie.duration() > 0) {
            val dur = movie.duration()
            val cnt = maxFrames.coerceIn(2, 16)
            return List(cnt) { idx ->
                val t = if (cnt <= 1) 0 else (idx * dur) / cnt
                movie.setTime(t)
                val raw = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
                movie.draw(Canvas(raw), 0f, 0f)
                val scaled = scaleCenterCrop(raw, sz, sz, circular)
                raw.recycle()
                scaled
            }
        }
        // Fallback single-frame image
        val single = BitmapFactory.decodeFile(f.absolutePath) ?: return emptyList()
        val scaled = scaleCenterCrop(single, sz, sz, circular)
        single.recycle()
        return listOf(scaled)
    }

    private fun scaleCenterCrop(src: Bitmap, tw: Int, th: Int, circular: Boolean = false): Bitmap {
        val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        if (circular) {
            c.clipPath(Path().apply { addCircle(tw / 2f, th / 2f, min(tw, th) / 2f, Path.Direction.CW) })
        }
        val sc = max(tw.toFloat() / max(1, src.width), th.toFloat() / max(1, src.height))
        val m = Matrix().apply {
            postScale(sc, sc)
            postTranslate((tw - src.width * sc) * 0.5f, (th - src.height * sc) * 0.5f)
        }
        c.drawBitmap(src, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun measureGlyphBox(fontSize: Int, tf: Typeface, strokeW: Int, glowR: Int): Pair<Int, Int> {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf; textSize = fontSize.coerceIn(12, 108).toFloat()
        }
        var maxW = 10f
        for (d in 0..9) maxW = max(maxW, p.measureText(d.toString()))
        val fm = p.fontMetrics
        val pad = strokeW * 2 + glowR * 2 + 4
        val dw = (maxW + pad).roundToInt().coerceIn(10, 124)
        val dh = ((fm.descent - fm.ascent) + pad).roundToInt().coerceIn(14, 144)
        return dw to dh
    }

    private fun renderGlyphBitmap(
        text: String, w: Int, h: Int, fontSize: Int, tf: Typeface,
        color1: Int, color2: Int = color1, strokeW: Int = 0, strokeCol: Int = Color.BLACK, glowR: Int = 0
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawStyledTextOnCanvas(Canvas(bmp), text, w / 2f, h / 2f, fontSize.toFloat(), tf, color1, color2, strokeW, strokeCol, glowR)
        return bmp
    }

    private fun drawStyledTextOnCanvas(
        c: Canvas, text: String, cx: Float, cy: Float, textSize: Float, tf: Typeface,
        color1: Int, color2: Int = color1, strokeW: Int = 0, strokeCol: Int = Color.BLACK, glowR: Int = 0
    ) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = tf; this.textSize = textSize; textAlign = Paint.Align.CENTER
        }
        val fm = p.fontMetrics
        val baseY = cy - (fm.ascent + fm.descent) / 2f
        if (glowR > 0) {
            val gp = Paint(p).apply {
                color = color1
                maskFilter = BlurMaskFilter(glowR.toFloat(), BlurMaskFilter.Blur.NORMAL)
            }
            c.drawText(text, cx, baseY, gp)
        }
        if (strokeW > 0) {
            val sp = Paint(p).apply {
                style = Paint.Style.STROKE; strokeWidth = strokeW * 2f; color = strokeCol; strokeJoin = Paint.Join.ROUND
            }
            c.drawText(text, cx, baseY, sp)
        }
        if (color2 != color1) {
            p.shader = LinearGradient(cx, cy - textSize * 0.5f, cx, cy + textSize * 0.5f, color1, color2, Shader.TileMode.CLAMP)
        } else {
            p.color = color1
        }
        c.drawText(text, cx, baseY, p)
    }

    private fun bitmapToPixels(bmp: Bitmap): IntArray {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return px
    }

    private fun encodeBitmap(bmp: Bitmap, quantShift: Int): ByteArray {
        val px = bitmapToPixels(bmp)
        if (quantShift > 0) {
            val mr = (0xF8 shl quantShift) and 0xFF
            val mg = (0xFC shl quantShift) and 0xFF
            val mb = (0xF8 shl quantShift) and 0xFF
            for (i in px.indices) {
                val v = px[i]
                val a = v ushr 24
                if (a == 0) continue
                val r = ((v ushr 16) and 0xFF) and mr
                val g = ((v ushr 8) and 0xFF) and mg
                val b = (v and 0xFF) and mb
                px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return WatchfaceBinaryEncoder.encodeRleImage(px, bmp.width, bmp.height)
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
