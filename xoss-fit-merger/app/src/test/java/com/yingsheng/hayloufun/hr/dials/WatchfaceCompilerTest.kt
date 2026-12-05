package com.yingsheng.hayloufun.hr.dials

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WatchfaceCompilerTest {

    @Test
    fun compileAndValidateSyntheticWatchface() {
        val bg = IntArray(WatchfaceValidator.WATCH_W * WatchfaceValidator.WATCH_H) { i ->
            val x = i % WatchfaceValidator.WATCH_W
            val y = i / WatchfaceValidator.WATCH_W
            val r = (x * 255) / WatchfaceValidator.WATCH_W
            val g = (y * 255) / WatchfaceValidator.WATCH_H
            val b = ((x + y) and 0xFF)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val prev = IntArray(WatchfaceValidator.PREV_W * WatchfaceValidator.PREV_H) { i ->
            val x = i % WatchfaceValidator.PREV_W
            (0xFF shl 24) or (x shl 16) or (0x40 shl 8) or 0x80
        }
        val digits = List(10) { d ->
            IntArray(WatchfaceValidator.DIGIT_W * WatchfaceValidator.DIGIT_H) { idx ->
                if ((idx + d) % 7 == 0) 0xFFFFFFFF.toInt() else 0x00000000
            }
        }

        val bin = WatchfaceBinaryEncoder.buildWatchfaceBin(
            bg466 = bg,
            prev280 = prev,
            digits46x71 = digits,
            clockPos = WatchfaceBinaryEncoder.ClockPosition.TOP
        )

        val res = WatchfaceValidator.validate(bin)
        assertTrue("Expected compiled watchface to pass validation: ${res.reason}", res.valid)
        assertEquals(0, bin.size % 4)
        assertTrue(bin.size in WatchfaceValidator.MIN_WATCH_BIN_BYTES..WatchfaceValidator.MAX_WATCH_BIN_BYTES)
        assertEquals(2, res.numElements)
    }

    @Test
    fun validatorRejectsTruncatedAndCorruptBinaries() {
        val bg = IntArray(WatchfaceValidator.WATCH_W * WatchfaceValidator.WATCH_H) { 0xFF102030.toInt() }
        val prev = IntArray(WatchfaceValidator.PREV_W * WatchfaceValidator.PREV_H) { 0xFF102030.toInt() }
        val digits = List(10) { IntArray(WatchfaceValidator.DIGIT_W * WatchfaceValidator.DIGIT_H) }
        val validBin = WatchfaceBinaryEncoder.buildWatchfaceBin(
            bg, prev, digits, WatchfaceBinaryEncoder.ClockPosition.NONE
        )
        assertTrue(WatchfaceValidator.validate(validBin).valid)

        // 1. Too small
        assertFalse(WatchfaceValidator.validate(ByteArray(512)).valid)

        // 2. Oversized (> 960 KB)
        assertFalse(WatchfaceValidator.validate(ByteArray(WatchfaceValidator.MAX_WATCH_BIN_BYTES + 4)).valid)

        // 3. Unaligned size
        val unaligned = validBin.copyOf(validBin.size - 1)
        assertFalse(WatchfaceValidator.validate(unaligned).valid)

        // 4. Truncated by 128 bytes
        val truncated = validBin.copyOf(validBin.size - 128)
        assertFalse(WatchfaceValidator.validate(truncated).valid)

        // 5. Corrupt magic
        val badMagic = validBin.copyOf()
        badMagic[2] = 0x00
        assertFalse(WatchfaceValidator.validate(badMagic).valid)

        // 6. Corrupt RLE pixel count in background row 0
        val badRle = validBin.copyOf()
        val bgRow0DataOff = WatchfaceValidator.HEADER_SIMPLE_SIZE + WatchfaceValidator.WATCH_H * 4
        badRle[bgRow0DataOff] = 0x81.toByte() // run of 1 instead of full row
        assertFalse(WatchfaceValidator.validate(badRle).valid)
    }

    @Test
    fun validatorAcceptsAllBundledAssetDials() {
        val assetsDials = File("src/main/assets/dials")
        assertTrue("Bundled dials directory must exist at ${assetsDials.absolutePath}", assetsDials.isDirectory)
        val bins = assetsDials.listFiles { f -> f.isFile && f.name.endsWith(".bin") }?.sortedBy { it.name }.orEmpty()
        assertTrue("Expected at least 23 bundled Studio templates, found ${bins.size}", bins.size >= 23)
        for (f in bins) {
            val res = WatchfaceValidator.validate(f.readBytes())
            assertTrue("Bundled dial ${f.name} MUST validate cleanly: ${res.reason}", res.valid)
        }
    }
}
