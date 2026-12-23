package com.yingsheng.hayloufun.hr.watch

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Watch4sProtocolTest {

    @Test
    fun frameEncodeAndMultiPacketReassemblyRoundTrip() {
        val payload = byteArrayOf(0x01, 0x02, 0x7F, 0xAA.toByte(), 0x55)
        val encoded = Watch4sProtocol.encodeFrame(Watch4sProtocol.CMD_WATCHFACE_CTRL, payload)
        assertEquals(0xFE.toByte(), encoded[0])
        assertEquals(0xEA.toByte(), encoded[1])
        assertEquals(Watch4sProtocol.CMD_WATCHFACE_CTRL.toByte(), encoded[4])

        // Split into 2-byte BLE chunks and reassemble
        val reasm = Watch4sProtocol.FrameReassembler()
        val frames = ArrayList<Watch4sProtocol.Frame>()
        var i = 0
        while (i < encoded.size) {
            val end = minOf(encoded.size, i + 2)
            frames.addAll(reasm.feed(encoded.copyOfRange(i, end)))
            i = end
        }
        assertEquals(1, frames.size)
        assertEquals(Watch4sProtocol.CMD_WATCHFACE_CTRL, frames[0].cmdId)
        assertArrayEquals(payload, frames[0].payload)
    }

    @Test
    fun crc16FeeaSeedMatchesIncrementalUpdate() {
        val sample = ByteArray(1024) { idx -> ((idx * 37 + 13) and 0xFF).toByte() }
        val whole = Watch4sProtocol.crc16(sample, initCrc = 0xFEEA)
        val part1 = Watch4sProtocol.crc16(sample, offset = 0, length = 333, initCrc = 0xFEEA)
        val part2 = Watch4sProtocol.crc16(sample, offset = 333, length = sample.size - 333, initCrc = part1)
        assertEquals(whole, part2)
        assertTrue(whole in 0..0xFFFF)
    }

    @Test
    fun parseJieliPackageLengthLittleEndianAndDialTransferEvents() {
        val pkgResp = byteArrayOf(0x01, 0x00, 0x01) // 0x0100 = 256 bytes LE
        assertEquals(256, Watch4sProtocol.parseJieliPackageLength(pkgResp))

        val chunkReq = Watch4sProtocol.parseDialTransEvent(byteArrayOf(0x00, 0x05))
        assertNotNull(chunkReq)
        assertFalse(chunkReq!!.isComplete)
        assertEquals(5, chunkReq.chunkIndex)

        val crcDone = Watch4sProtocol.parseDialTransEvent(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xAB.toByte(), 0xCD.toByte()))
        assertNotNull(crcDone)
        assertTrue(crcDone!!.isComplete)
        assertEquals(0xABCD, crcDone.deviceCrc16)

        val startFrame = Watch4sProtocol.buildStartWatchFaceTransfer(0x00012345)
        assertEquals(Watch4sProtocol.CMD_WATCHFACE_TRANS.toByte(), startFrame[4])
        assertEquals(0x00.toByte(), startFrame[5])
        assertEquals(0x01.toByte(), startFrame[6])
        assertEquals(0x23.toByte(), startFrame[7])
        assertEquals(0x45.toByte(), startFrame[8])

        val okFrame = Watch4sProtocol.buildWatchFaceCheckResult(true)
        assertEquals(0x00.toByte(), okFrame[5])
        val failFrame = Watch4sProtocol.buildWatchFaceCheckResult(false)
        assertEquals(0xFF.toByte(), failFrame[5])
    }

    @Test
    fun notificationAndWeatherFramesEncodeCleanly() {
        val msg = Watch4sProtocol.buildNotification(Watch4sProtocol.MSG_TYPE_WHATSAPP, "Alice 😀", "See you on the ride!")
        assertEquals(Watch4sProtocol.CMD_PUSH_NOTIFICATION.toByte(), msg[4])
        assertEquals(Watch4sProtocol.MSG_TYPE_WHATSAPP.toByte(), msg[5])
        val text = String(msg, 6, msg.size - 6, Charsets.UTF_8)
        assertTrue(text.contains("Alice"))
        assertFalse(text.contains("😀"))

        val stopCall = Watch4sProtocol.buildCallOffHook()
        assertEquals(Watch4sProtocol.CMD_PUSH_NOTIFICATION.toByte(), stopCall[4])
        assertEquals(0xFF.toByte(), stopCall[5])

        val weather = Watch4sProtocol.buildTodayWeatherExt("Dhaka", 5, 28, 25, 6, 15, 17, 45)
        assertEquals(Watch4sProtocol.CMD_EXT_WEATHER.toByte(), weather[4])
        assertTrue(weather.size > 12)
    }

    @Test
    fun healthParsersDecodeStepsSleepAndWorkouts() {
        // Steps summary: 10 bytes (3B steps LE, 3B dist LE, 3B kcal LE)
        val rawSteps = byteArrayOf(0x10, 0x27, 0x00, 0x88.toByte(), 0x13, 0x00, 0xF4.toByte(), 0x01, 0x00)
        val ss = Watch4sProtocol.parseStepSummary(rawSteps)
        assertNotNull(ss)
        assertEquals(10000, ss!!.steps)
        assertEquals(5000, ss.distanceMeters)
        assertEquals(500, ss.caloriesKcal)

        // Timing HR page: [pageIdx, bpm0, bpm1...]
        val hrPage = Watch4sProtocol.parseTimingHrPage(byteArrayOf(0x02, 72, 75, 0, 80))
        assertNotNull(hrPage)
        assertEquals(2, hrPage!!.first)
        assertEquals(listOf(72, 75, 0, 80), hrPage.second)

        // Sport name mapping
        assertEquals("Outdoor Cycling", Watch4sProtocol.sportName(2))
    }

    @Test
    fun jieliWatchFaceCommitActivateAndSlotParsersMatchHaylouFunByteExact() {
        // 1. 0xB4 11 <faceId: u32 LE> 01 (com.crrepa.f.q2.a(0x12345678, true))
        val actFrame = Watch4sProtocol.buildRegisterJieliWatchFaceId(0x12345678, activate = true)
        assertArrayEquals(
            byteArrayOf(
                0xFE.toByte(), 0xEA.toByte(), 0x20, 0x0B,
                0xB4.toByte(), 0x11,
                0x78, 0x56, 0x34, 0x12,
                0x01
            ),
            actFrame
        )

        // 2. 0xB4 11 <faceId: u32 LE> without activate (5-byte payload, total 10 bytes)
        val regOnly = Watch4sProtocol.buildRegisterJieliWatchFaceId(0x01020304, activate = false)
        assertArrayEquals(
            byteArrayOf(
                0xFE.toByte(), 0xEA.toByte(), 0x20, 0x0A,
                0xB4.toByte(), 0x11,
                0x04, 0x03, 0x02, 0x01
            ),
            regOnly
        )

        // 3. 0xB4 10 CRPJieliSupportWatchFaceInfo (com.crrepa.j.w0.e): displayId LE + maxSizeBytes LE + types
        val supportBody = byteArrayOf(
            0x03, 0x00, 0x00, 0x00,       // displayWatchFace = 3
            0x00, 0x00, 0x0F, 0x00,       // watchFaceMaxSizeBytes = 0x000F0000 = 983040 (960 KB)
            0x01, 0x02                    // supportTypes = [1, 2]
        )
        val support = Watch4sProtocol.parseJieliSupportInfo(supportBody)
        assertNotNull(support)
        assertEquals(3, support!!.displayWatchFace)
        assertEquals(983040, support.watchFaceMaxSizeBytes)
        assertEquals(listOf(1, 2), support.supportTypes)

        // 4. 0xB4 12 downloaded JieLi IDs (com.crrepa.j.w0.b): packed u32 LE starting at byte 0
        val dlBody = byteArrayOf(
            0x11, 0x22, 0x33, 0x01,       // 0x01332211
            0x44, 0x55, 0x66, 0x02        // 0x02665544
        )
        assertEquals(listOf(0x01332211, 0x02665544), Watch4sProtocol.parseJieliDownloadedIds(dlBody))

        // 5. 0xB4 02 install confirmation & 0xB4 05 delete ACK (0 == success, non-zero == error)
        assertEquals(true, Watch4sProtocol.parseJieliInstallState(byteArrayOf(0x00)))
        assertEquals(false, Watch4sProtocol.parseJieliInstallState(byteArrayOf(0x01)))
        assertEquals(true, Watch4sProtocol.parseJieliDeleteResult(byteArrayOf(0x00)))
        assertEquals(false, Watch4sProtocol.parseJieliDeleteResult(byteArrayOf(0x02)))

        // 6. 4-byte aligned sub-packet chunk calculation (com.crrepa.l.b.k)
        assertEquals(244, Watch4sProtocol.computeJieliWriteChunkSize(247))
        assertEquals(244, Watch4sProtocol.computeJieliWriteChunkSize(517))
        assertEquals(180, Watch4sProtocol.computeJieliWriteChunkSize(185))
        assertEquals(20, Watch4sProtocol.computeJieliWriteChunkSize(23))
    }

    @Test
    fun installIsOnlySuccessfulWhenTheWatchSaysSo() {
        val id = 0x0112_3456
        val v = Watch4sProtocol.InstallVerdict.UNCONFIRMED
        // The watch answered nothing: this used to be reported as installed.
        assertEquals(v, Watch4sProtocol.judgeInstall(id, null, null))
        // It answered, but knows nothing about the new face.
        assertEquals(v, Watch4sProtocol.judgeInstall(id, 7, listOf(7, 8)))
        assertEquals(v, Watch4sProtocol.judgeInstall(id, 7, emptyList()))
        assertEquals(v, Watch4sProtocol.judgeInstall(0, 0, listOf(0)))
        assertEquals(
            Watch4sProtocol.InstallVerdict.ON_WATCH_NOT_SHOWING,
            Watch4sProtocol.judgeInstall(id, 7, listOf(7, id))
        )
        assertEquals(Watch4sProtocol.InstallVerdict.SHOWING, Watch4sProtocol.judgeInstall(id, id, null))
    }

    @Test
    fun findWatchMatchesHaylouFun() {
        // com.crrepa.h.a.findDevice sends 0x61 with no payload
        assertArrayEquals(byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x20, 0x05, 0x61), Watch4sProtocol.buildFindWatch())
    }

    @Test
    fun brightnessStaysWithinWhatTheWatchReports() {
        val b = Watch4sProtocol.parseBrightness(byteArrayOf(3, 5))!!
        assertEquals(Watch4sProtocol.Brightness(3, 5), b)
        assertEquals(5, Watch4sProtocol.buildSetBrightness(9, b).last().toInt())
        assertEquals(1, Watch4sProtocol.buildSetBrightness(0, b).last().toInt())
        assertEquals(0, Watch4sProtocol.buildSetBrightness(-1, Watch4sProtocol.Brightness(0, 5)).last().toInt())
        for (bad in listOf(byteArrayOf(), byteArrayOf(3), byteArrayOf(0, 0), byteArrayOf(6, 5), byteArrayOf(1, -1))) {
            assertEquals(null, Watch4sProtocol.parseBrightness(bad))
        }
    }

    @Test
    fun zeroBrickSafetyNoFirmwareOtaUuidOrOpcodeDefined() {
        // Verify VeloPulse Watch4sProtocol NEVER defines 0xFEE5 firmware OTA UUID or 0x63 OTA command!
        val fields = Watch4sProtocol::class.java.declaredFields
        for (f in fields) {
            f.isAccessible = true
            val v = runCatching { f.get(Watch4sProtocol) }.getOrNull()
            if (v is String) {
                assertFalse("Firmware OTA UUID 0xFEE5 must never be present!", v.uppercase().contains("FEE5"))
            }
            if (f.name.startsWith("CMD_") && v is Int) {
                assertFalse("Firmware OTA command 0x63 must never be present!", v == 0x63)
            }
        }
    }
}
