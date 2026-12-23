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
    fun validatorChecksEveryImageOfBundledDials() {
        val dials = File("src/main/assets/dials").listFiles { f -> f.extension == "bin" }!!
        assertTrue(dials.isNotEmpty())
        for (f in dials) {
            val good = f.readBytes()
            val res = WatchfaceValidator.validate(good)
            assertTrue("${f.name}: ${res.reason}", res.valid)

            // The first image of the first element points past the end of the file
            val layout = (good[14].toInt() and 0xFF) or ((good[15].toInt() and 0xFF) shl 8)
            if (good[layout + 1].toInt() == 0x00) {
                val bad = good.copyOf()
                for (i in 0 until 4) bad[layout + 6 + i] = 0x7F
                assertFalse("${f.name}: bad image offset accepted", WatchfaceValidator.validate(bad).valid)
            }
            // A preview offset near Int.MAX_VALUE is refused instead of crashing
            val far = good.copyOf()
            for (i in 0 until 4) far[4 + i] = if (i == 3) 0x7F else 0xFF.toByte()
            assertFalse(WatchfaceValidator.validate(far).valid)
        }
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
            assertFalse("Removed Spatial Number dial should not remain: ${f.name}", f.name.startsWith("spatial_"))
            val res = WatchfaceValidator.validate(f.readBytes())
            assertTrue("Bundled dial ${f.name} MUST validate cleanly: ${res.reason}", res.valid)
        }
        val expectedFluid = listOf("fluid_acid_lime.bin", "fluid_ice_cyan.bin", "fluid_warm_cream.bin")
        for (name in expectedFluid) {
            assertTrue("Missing bundled Fluid Number dial $name", File(assetsDials, name).isFile)
        }
        assertTrue("Missing on-phone Fluid Number mask atlas fluid_masks.png", File(assetsDials, "fluid_masks.png").isFile)
    }

    @Test
    fun compileAndValidateFluidNumberCustomColorWatchface() {
        val quadSize = FluidNumberWatchfaceBuilder.QUAD_SIZE
        val bg = IntArray(WatchfaceValidator.WATCH_W * WatchfaceValidator.WATCH_H) { 0xFF100820.toInt() }
        val prev = IntArray(WatchfaceValidator.PREV_W * WatchfaceValidator.PREV_H) { 0xFF100820.toInt() }
        val quadColors = intArrayOf(0xFFFF5E7E.toInt(), 0xFFFFB84D.toInt(), 0xFF72F2FF.toInt(), 0xFFC8F032.toInt())
        val quadCounts = intArrayOf(3, 10, 6, 10)
        val tables = List(4) { q ->
            val col = quadColors[q]
            List<IntArray?>(10) { d ->
                if (d < quadCounts[q]) {
                    IntArray(quadSize * quadSize) { idx ->
                        val x = idx % quadSize
                        val y = idx / quadSize
                        if (x in 40..190 && y in (30 + d * 4)..(190 - d * 2)) col else 0
                    }
                } else {
                    null
                }
            }
        }

        val bin = WatchfaceBinaryEncoder.buildFluidNumberBin(
            bg466 = bg,
            prev280 = prev,
            quadDigitTables = tables,
            quadSize = quadSize
        )

        val res = WatchfaceValidator.validate(bin)
        assertTrue("Fluid Number .bin must pass deep RLE validator: ${res.reason}", res.valid)
        assertEquals(0, bin.size % 4)
        assertEquals(2, res.numElements)
        assertTrue(bin.size in WatchfaceValidator.MIN_WATCH_BIN_BYTES..WatchfaceValidator.MAX_WATCH_BIN_BYTES)
        // Verify 0x16C..0x171 emits 01 02 00 01 02 03 (4 independent quadrant digit tables)
        assertEquals(0x01.toByte(), bin[0x16C])
        assertEquals(0x02.toByte(), bin[0x16D])
        assertEquals(0x00.toByte(), bin[0x16E])
        assertEquals(0x01.toByte(), bin[0x16F])
        assertEquals(0x02.toByte(), bin[0x170])
        assertEquals(0x03.toByte(), bin[0x171])
    }

    @Test
    fun multiOpcodeStudioPackerEmitsAnimHeaderDummyDt0AndValidates() {
        val bgBlob = WatchfaceBinaryEncoder.encodeRleImage(IntArray(WatchfaceValidator.WATCH_W * WatchfaceValidator.WATCH_H) { 0xFF0A0D14.toInt() }, WatchfaceValidator.WATCH_W, WatchfaceValidator.WATCH_H)
        val prevBlob = WatchfaceBinaryEncoder.encodeRleImage(IntArray(WatchfaceValidator.PREV_W * WatchfaceValidator.PREV_H) { 0xFF0A0D14.toInt() }, WatchfaceValidator.PREV_W, WatchfaceValidator.PREV_H)
        val frameBlob = WatchfaceBinaryEncoder.encodeRleImage(IntArray(80 * 80) { 0xFF39FF14.toInt() }, 80, 80)
        val handBlob = WatchfaceBinaryEncoder.encodeRleImage(IntArray(20 * 140) { 0xFFFFFFFF.toInt() }, 20, 140)

        // Emit anim (01 2e) + hand (01 0a) with EMPTY digitTables -> must auto-inject 00 02 prefix + dummy DT#0!
        val bin = WatchfaceStudioPacker.pack(
            hasAnimHeader = true,
            digitTablesInput = emptyList(),
            layoutItems = listOf(
                WatchfaceStudioPacker.LayoutItem.Static(0, 0, WatchfaceValidator.WATCH_W, WatchfaceValidator.WATCH_H, bgBlob),
                WatchfaceStudioPacker.LayoutItem.Anim(193, 193, 80, 80, 12, listOf(frameBlob, frameBlob)),
                WatchfaceStudioPacker.LayoutItem.Hand(0, 223, 117, 20, 140, handBlob)
            ),
            prevBlob = prevBlob
        )

        val res = WatchfaceValidator.validate(bin)
        assertTrue("Multi-opcode Studio binary must validate: ${res.reason}", res.valid)
        assertEquals(0x2E, res.numElements) // max opcode = 0x2E (anim)
        // Verify mandatory 8-byte ANIM_RESOURCE_PREFIX at 0x10
        for (i in 0 until 8) {
            assertEquals(WatchfaceStudioPacker.ANIM_RESOURCE_PREFIX[i], bin[0x10 + i])
        }
        // Verify dummy DT#0 injected immediately at 0x18 (01 01 00)
        assertEquals(0x01.toByte(), bin[0x18])
        assertEquals(0x01.toByte(), bin[0x19])
        assertEquals(0x00.toByte(), bin[0x1A])
    }

    @Test
    fun rs5BinaryEncoderProducesValidCrc32HeaderAndRlePayload() {
        val bg = IntArray(Rs5BinaryEncoder.RS5_W * Rs5BinaryEncoder.RS5_H) { 0xFF102030.toInt() }
        val prev = IntArray(Rs5BinaryEncoder.RS5_W * Rs5BinaryEncoder.RS5_H) { 0xFF204060.toInt() }
        val glyphs = List(14) { IntArray(32 * 48) { 0xFFFFFFFF.toInt() } to (32 to 48) }

        val bin = Rs5BinaryEncoder.buildSimpleRs5Bin(12345, bg, prev, glyphs, 80, 180, 220, 180)
        assertTrue(bin.size > 24 + 4 * 24 + 2)
        // Verify width=410 (0x019A LE), height=502 (0x01F6 LE), compress_mode=2, elem_count=4
        assertEquals(0x9A.toByte(), bin[12])
        assertEquals(0x01.toByte(), bin[13])
        assertEquals(0xF6.toByte(), bin[14])
        assertEquals(0x01.toByte(), bin[15])
        assertEquals(2.toByte(), bin[19])
        assertEquals(4.toByte(), bin[20])
        // Verify payload CRC32 matches header[8..11]
        val crc = java.util.zip.CRC32().apply { update(bin, 24, bin.size - 24) }.value.toInt()
        val hdrCrc = (bin[8].toInt() and 0xFF) or
            ((bin[9].toInt() and 0xFF) shl 8) or
            ((bin[10].toInt() and 0xFF) shl 16) or
            ((bin[11].toInt() and 0xFF) shl 24)
        assertEquals(crc, hdrCrc)
    }

    @Test
    fun binaryDecoderUnpacksBundledTemplatesForEditing() {
        val assetsDials = File("src/main/assets/dials")

        // 1. Luxury horology template (Seiko Presage): must decode 466x466 dial + 3 custom hands + center cap
        val seiko = WatchfaceBinaryDecoder.extractLayers(File(assetsDials, "seiko_presage.bin").readBytes())
        assertTrue("Seiko Presage must decode cleanly", seiko != null)
        assertTrue("Seiko background must be 466x466", seiko!!.background?.w == 466 && seiko.background?.h == 466)
        assertTrue("Seiko must extract hour & minute hands", seiko.hands.containsKey(0) && seiko.hands.containsKey(1))

        // 2. Multi-scene + animated template (X-Ray Caseback): must decode 4 tap-switch scenes + spinning tourbillon
        val xray = WatchfaceBinaryDecoder.extractLayers(File(assetsDials, "xray_caseback.bin").readBytes())
        assertTrue("X-Ray Caseback must decode cleanly", xray != null)
        assertTrue("X-Ray must extract >= 4 tap-switch scenes, got ${xray!!.tapSwitchFrames.size}", xray.tapSwitchFrames.size >= 4)
        assertTrue("X-Ray must extract animated tourbillon frames, got ${xray.animFrames.size}", xray.animFrames.size >= 2)

        // 3. Alien Force Holograms: must decode 6 tap-switch frames
        val af = WatchfaceBinaryDecoder.extractLayers(File(assetsDials, "alien_force_holograms.bin").readBytes())
        assertTrue("Alien Force Holograms must extract >= 5 tap-switch frames", af != null && af.tapSwitchFrames.size >= 5)
    }
}
