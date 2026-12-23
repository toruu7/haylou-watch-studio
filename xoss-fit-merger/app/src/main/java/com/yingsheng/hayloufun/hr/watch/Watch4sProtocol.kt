package com.yingsheng.hayloufun.hr.watch

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-JVM, zero-Android-dependency MoYoung / CRREPA BLE wire protocol codec for
 * Haylou Watch 4S (LS26 / JL7012A7).
 *
 * Strictly user-level commands only — NEVER emits firmware OTA (0x63), factory test,
 * or raw flash partition commands. Watchface flashing strictly targets the official
 * cloud dial slot (0x74 + 0xFEE6) with mandatory 0xFEEA-seeded CRC16 verification.
 */
object Watch4sProtocol {

    // Verified Watch 4S GATT UUIDs
    const val UUID_SVC_HR = "0000180d-0000-1000-8000-00805f9b34fb"
    const val UUID_CHAR_HR_MEAS = "00002a37-0000-1000-8000-00805f9b34fb"
    const val UUID_SVC_BATTERY = "0000180f-0000-1000-8000-00805f9b34fb"
    const val UUID_CHAR_BATTERY = "00002a19-0000-1000-8000-00805f9b34fb"
    const val UUID_SVC_DIS = "0000180a-0000-1000-8000-00805f9b34fb"
    const val UUID_CHAR_FW_REV = "00002a26-0000-1000-8000-00805f9b34fb"
    const val UUID_CHAR_SW_REV = "00002a28-0000-1000-8000-00805f9b34fb"
    const val UUID_SVC_WECHAT = "0000fee7-0000-1000-8000-00805f9b34fb"
    const val UUID_CHAR_WECHAT_STEPS = "0000fea1-0000-1000-8000-00805f9b34fb"

    const val UUID_SVC_FEEA = "0000feea-0000-1000-8000-00805f9b34fb"
    const val UUID_CHAR_FEE1_RX = "0000fee1-0000-1000-8000-00805f9b34fb"
    const val UUID_CHAR_FEE2_TX = "0000fee2-0000-1000-8000-00805f9b34fb"
    const val UUID_CHAR_FEE3_BULK_RX = "0000fee3-0000-1000-8000-00805f9b34fb"
    // Note: 0xFEE5 is firmware OTA (0x63) — intentionally NOT defined or used!
    const val UUID_CHAR_FEE6_DIAL_TX = "0000fee6-0000-1000-8000-00805f9b34fb"
    const val UUID_CCCD = "00002902-0000-1000-8000-00805f9b34fb"

    // CRREPA FE EA Command Opcodes (all verified against Watch 4S / com.crrepa.*)
    const val CMD_SET_DOMINANT_HAND = 0x14
    const val CMD_SET_GOAL_STEPS = 0x16
    const val CMD_SET_TIME_SYSTEM = 0x17
    const val CMD_SET_QUICK_VIEW = 0x18
    const val CMD_SET_DISPLAY_WATCHFACE = 0x19
    const val CMD_SET_METRIC_SYSTEM = 0x1A
    const val CMD_SET_LANGUAGE = 0x1B
    const val CMD_SET_SEDENTARY = 0x1D
    const val CMD_SET_TIMING_HR = 0x1F
    const val CMD_QUERY_ALARM_LEGACY = 0x21
    const val CMD_QUERY_DOMINANT_HAND = 0x24
    const val CMD_QUERY_DISPLAY_FUNCS = 0x25
    const val CMD_QUERY_GOAL_STEPS = 0x26
    const val CMD_QUERY_TIME_SYSTEM = 0x27
    const val CMD_QUERY_QUICK_VIEW = 0x28
    const val CMD_QUERY_DISPLAY_WATCHFACE = 0x29
    const val CMD_QUERY_LANGUAGE = 0x2B
    const val CMD_QUERY_SEDENTARY = 0x2D
    const val CMD_QUERY_TIMING_HR = 0x2F
    const val CMD_SET_TIME = 0x31
    const val CMD_SYNC_SLEEP = 0x32
    const val CMD_SYNC_HISTORY_SLEEP = 0x33
    const val CMD_QUERY_DYNAMIC_HR = 0x34
    const val CMD_QUERY_TODAY_HR = 0x35
    const val CMD_QUERY_CONTINUOUS_HR = 0x36
    const val CMD_QUERY_MOVEMENT_HR = 0x37
    const val CMD_QUERY_TIMING_SPO2 = 0x3C
    const val CMD_QUERY_24H_SPO2 = 0x3E
    const val CMD_PUSH_NOTIFICATION = 0x41
    const val CMD_SET_FUTURE_WEATHER = 0x42
    const val CMD_SET_TODAY_WEATHER = 0x43
    const val CMD_SET_MUSIC = 0x44
    const val CMD_EXIT_CAMERA = 0x53
    const val CMD_QUERY_STEPS_CATEGORY = 0x59
    const val CMD_QUERY_AVAILABLE_STORAGE = 0x5A
    const val CMD_QUERY_CALORIES_CATEGORY = 0x5C
    const val CMD_QUERY_EXERCISE_CATEGORY = 0x5D
    const val CMD_FIND_WATCH = 0x61
    const val CMD_FIND_PHONE_EVENT = 0x62
    const val CMD_WEATHER_REQUEST_EVENT = 0x64
    const val CMD_ENTER_CAMERA = 0x66
    const val CMD_MEASURE_HR_LIVE = 0x68
    const val CMD_MEASURE_SPO2 = 0x6B
    const val CMD_MEASURE_HR_ONCE = 0x6D
    const val CMD_SET_DND_TIME = 0x71
    const val CMD_SET_QUICK_VIEW_TIME = 0x72
    const val CMD_SET_SEDENTARY_PERIOD = 0x73
    const val CMD_WATCHFACE_TRANS = 0x74
    const val CMD_SET_REMINDER_OR_HR_ALERT = 0x77
    const val CMD_SET_DISPLAY_TIME = 0x7D
    const val CMD_SET_BRIGHTNESS = 0x7F
    const val CMD_QUERY_DND_TIME = 0x81
    const val CMD_QUERY_QUICK_VIEW_TIME = 0x82
    const val CMD_QUERY_SEDENTARY_PERIOD = 0x83
    const val CMD_QUERY_SUPPORT_WATCHFACE = 0x84
    const val CMD_QUERY_REMINDER_OR_HR_ALERT = 0x87
    const val CMD_QUERY_DISPLAY_TIME = 0x8D
    const val CMD_QUERY_SPO2_STATE = 0x8E
    const val CMD_QUERY_BATTERY_SAVING = 0xA4
    const val CMD_QUERY_HISTORY_BIOMETRICS = 0xAB
    const val CMD_SOS_CONTROL = 0xB0
    const val CMD_GPS_EPO = 0xB3
    const val CMD_WATCHFACE_CTRL = 0xB4
    const val CMD_EXT_WEATHER = 0xB5
    const val CMD_HISTORY_EXT = 0xB6
    const val CMD_VIBRATION_OR_SLEEP_TIME = 0xB8
    const val CMD_ALARMS_GOALS_STRESS_ECARD = 0xB9
    const val CMD_JIELI_INFO = 0xBA
    const val CMD_WORLD_CLOCK_TZ = 0xBB
    const val CMD_NAP_SLEEP = 0xBC
    const val CMD_CONTACTS = 0xF2

    // Notification icon/type IDs (CRPMessageInfo)
    const val MSG_TYPE_CALL = 0x00
    const val MSG_TYPE_SMS = 0x01
    const val MSG_TYPE_WECHAT = 0x02
    const val MSG_TYPE_QQ = 0x03
    const val MSG_TYPE_FACEBOOK = 0x04
    const val MSG_TYPE_TWITTER = 0x05
    const val MSG_TYPE_WHATSAPP = 0x06
    const val MSG_TYPE_INSTAGRAM = 0x07
    const val MSG_TYPE_SKYPE = 0x08
    const val MSG_TYPE_KAKAOTALK = 0x09
    const val MSG_TYPE_LINE = 0x0A
    const val MSG_TYPE_GMAIL = 0x0B
    const val MSG_TYPE_MESSENGER = 0x0C
    const val MSG_TYPE_TELEGRAM = 0x0D
    const val MSG_TYPE_VIBER = 0x0E
    const val MSG_TYPE_OTHER = 0x10

    data class Frame(
        val cmdId: Int,
        val payload: ByteArray,
        val totalLen: Int
    )

    /**
     * Reassembles multi-packet BLE notifications arriving on 0xFEE1 / 0xFEE3.
     * Watch 4S splits frames larger than MTU across consecutive notifications.
     */
    class FrameReassembler {
        private val buf = ByteArrayOutputStream()

        fun reset() {
            buf.reset()
        }

        fun feed(chunk: ByteArray): List<Frame> {
            val out = ArrayList<Frame>()
            if (chunk.isEmpty()) return out
            buf.write(chunk)
            var data = buf.toByteArray()
            var pos = 0

            while (pos < data.size) {
                // Scan forward to FE EA sync header
                var sync = -1
                for (i in pos until data.size - 1) {
                    if ((data[i].toInt() and 0xFF) == 0xFE && (data[i + 1].toInt() and 0xFF) == 0xEA) {
                        sync = i
                        break
                    }
                }
                if (sync < 0) {
                    // Preserve single trailing 0xFE byte in case header splits across packets
                    pos = if ((data[data.size - 1].toInt() and 0xFF) == 0xFE) data.size - 1 else data.size
                    break
                }
                pos = sync
                if (data.size - pos < 5) break // wait for full 5-byte header

                val b2 = data[pos + 2].toInt() and 0xFF
                val b3 = data[pos + 3].toInt() and 0xFF
                val hi = if (b2 == 0x10) 0 else (b2 and 0x0F)
                val totalLen = (hi shl 8) or b3
                if (totalLen < 5 || totalLen > 4096) {
                    // False sync; advance past 0xFE and keep scanning
                    pos += 2
                    continue
                }
                if (data.size - pos < totalLen) break // wait for remaining payload bytes

                val cmd = data[pos + 4].toInt() and 0xFF
                val payload = data.copyOfRange(pos + 5, pos + totalLen)
                out.add(Frame(cmd, payload, totalLen))
                pos += totalLen
            }

            buf.reset()
            if (pos < data.size) {
                buf.write(data, pos, data.size - pos)
            }
            return out
        }
    }

    /** Encode a CRREPA FE EA frame (bit-exact with com.crrepa.f.c2.a). */
    fun encodeFrame(cmdId: Int, payload: ByteArray = ByteArray(0), mtu: Int = 247): ByteArray {
        val totalLen = payload.size + 5
        require(totalLen <= 0xFFF) { "FE EA frame too large: $totalLen" }
        val b2 = if (mtu <= 23 && totalLen <= 20) 0x10 else (0x20 or ((totalLen ushr 8) and 0x0F))
        val out = ByteArray(totalLen)
        out[0] = 0xFE.toByte()
        out[1] = 0xEA.toByte()
        out[2] = b2.toByte()
        out[3] = (totalLen and 0xFF).toByte()
        out[4] = (cmdId and 0xFF).toByte()
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, out, 5, payload.size)
        }
        return out
    }

    /**
     * Exact CRREPA CRC16-CCITT (seed = 0xFEEA) verified against com.crrepa.l0.c.a.
     * Processes arbitrary slices identically to Watch 4S's 4096-byte streaming CRC.
     */
    fun crc16(data: ByteArray, offset: Int = 0, length: Int = data.size - offset, initCrc: Int = 0xFEEA): Int {
        var crc = initCrc and 0xFFFF
        val end = offset + length
        var i = offset
        while (i < end) {
            val b = data[i].toInt() and 0xFF
            crc = ((crc and 0xFF) shl 8) or ((crc and 0xFF00) ushr 8)
            crc = crc xor b
            crc = crc xor ((crc and 0xFF) ushr 4)
            crc = crc xor ((crc and 0xFF) shl 12)
            crc = crc xor ((crc and 0xFF) shl 5)
            crc = crc and 0xFFFF
            i++
        }
        return crc
    }

    // ── Watchface Direct BLE Transfer & Slot Commands (ZERO-BRICK CLOUD DIAL SLOT) ──

    /** Step 1 of dial flash: ask Watch 4S for optimal JieLi DFU/dial chunk length (0xBA 01). */
    fun buildQueryJieliPackageLength(): ByteArray = encodeFrame(CMD_JIELI_INFO, byteArrayOf(0x01))

    /** Query Watch 4S JieLi watchface slot metadata (0xBA 02). */
    fun buildQueryJieliWatchFaceInfo(): ByteArray = encodeFrame(CMD_JIELI_INFO, byteArrayOf(0x02))

    /** Query JieLi supported watchface info: active ID + remaining flash bytes (0xB4 10, com.crrepa.f.q2.c). */
    fun buildQueryWatchFaceList(): ByteArray = encodeFrame(CMD_WATCHFACE_CTRL, byteArrayOf(0x10))

    /** Query JieLi downloaded cloud watchface IDs (0xB4 12, com.crrepa.f.q2.b). */
    fun buildQueryJieliWatchFaceSlots(): ByteArray = encodeFrame(CMD_WATCHFACE_CTRL, byteArrayOf(0x12))

    /**
     * Mandatory post-transfer JieLi commit & activation command (0xB4 11 <faceId: u32 LE> [0x01]).
     * Bit-exact with com.crrepa.f.q2.a(int id, boolean activate):
     *   - activate=true  -> [0x11, id_le0, id_le1, id_le2, id_le3, 0x01] (6 bytes)
     *   - activate=false -> [0x11, id_le0, id_le1, id_le2, id_le3]       (5 bytes)
     * Watch 4S stays on its loading screen after 0x74 CRC commit until this command registers & activates the ID.
     */
    fun buildRegisterJieliWatchFaceId(faceId: Int, activate: Boolean = true): ByteArray {
        val payload = ByteArray(if (activate) 6 else 5)
        payload[0] = 0x11
        putU32Le(payload, 1, faceId.toLong() and 0xFFFFFFFFL)
        if (activate) {
            payload[5] = 0x01
        }
        return encodeFrame(CMD_WATCHFACE_CTRL, payload)
    }

    /** Query available watchface flash storage (0x5A 08). */
    fun buildQueryAvailableStorage(): ByteArray = encodeFrame(CMD_QUERY_AVAILABLE_STORAGE, byteArrayOf(0x08))

    /** Query current displayed watchface index (0x29). */
    fun buildQueryDisplayWatchFace(): ByteArray = encodeFrame(CMD_QUERY_DISPLAY_WATCHFACE)

    /** Switch active watchface on Watch 4S (0x19 <slotIndex>). */
    fun buildSetDisplayWatchFace(index: Int): ByteArray =
        encodeFrame(CMD_SET_DISPLAY_WATCHFACE, byteArrayOf((index and 0xFF).toByte()))

    /** Delete one or more JieLi cloud watchface IDs (0xB4 13 <count> <u32 LE ids...>, com.crrepa.f.q2.a([I)). */
    fun buildDeleteJieliWatchFaces(faceIds: IntArray): ByteArray {
        val payload = ByteArray(2 + faceIds.size * 4)
        payload[0] = 0x13
        payload[1] = (faceIds.size and 0xFF).toByte()
        for (i in faceIds.indices) {
            putU32Le(payload, 2 + i * 4, faceIds[i].toLong() and 0xFFFFFFFFL)
        }
        return encodeFrame(CMD_WATCHFACE_CTRL, payload)
    }

    /** Delete single watchface ID (0xB4 04 <u32 LE id>). */
    fun buildDeleteWatchFace(faceId: Int): ByteArray {
        val payload = ByteArray(5)
        payload[0] = 0x04
        putU32Le(payload, 1, faceId.toLong() and 0xFFFFFFFFL)
        return encodeFrame(CMD_WATCHFACE_CTRL, payload)
    }

    /** Step 2 of dial flash: initiate cloud watchface stream with 4-byte BIG-ENDIAN file size (0x74). */
    fun buildStartWatchFaceTransfer(fileSizeBytes: Int): ByteArray {
        val payload = ByteArray(4)
        putU32Be(payload, 0, fileSizeBytes.toLong())
        return encodeFrame(CMD_WATCHFACE_TRANS, payload)
    }

    /** Step 4 of dial flash: commit (00 00 00 00) or abort (FF FF FF FF) watchface transfer (0x74). */
    fun buildWatchFaceCheckResult(crcOk: Boolean): ByteArray {
        val b = if (crcOk) 0x00.toByte() else 0xFF.toByte()
        return encodeFrame(CMD_WATCHFACE_TRANS, byteArrayOf(b, b, b, b))
    }

    data class DialTransEvent(
        val isComplete: Boolean,
        val chunkIndex: Int,
        val deviceCrc16: Int
    )

    /** Parse incoming 0x74 notification from Watch 4S during dial upload (matches com.crrepa.z0.a). */
    fun parseDialTransEvent(payload: ByteArray): DialTransEvent? {
        if (payload.size < 2) return null
        val off = u16Be(payload, 0)
        if (off == 0xFFFF) {
            val crc = if (payload.size >= 4) u16Be(payload, 2) else u16Le(payload, 0)
            return DialTransEvent(isComplete = true, chunkIndex = -1, deviceCrc16 = crc)
        }
        return DialTransEvent(isComplete = false, chunkIndex = off, deviceCrc16 = 0)
    }

    /** Parse 0xBA 01 response -> package length in bytes (e.g. 256 / 512 / 4096, com.crrepa.m.a.z0). */
    fun parseJieliPackageLength(payload: ByteArray): Int? {
        if (payload.size < 3 || (payload[0].toInt() and 0xFF) != 0x01) return null
        val len = u16Le(payload, 1)
        return if (len in 64..8192) len else null
    }

    /**
     * Parsed 0xB4 10 response (CRPJieliSupportWatchFaceInfo — bit-exact with com.crrepa.j.w0.e):
     *   body[0..3] = displayWatchFace (u32 LE)
     *   body[4..7] = watchFaceMaxSizeBytes (u32 LE — remaining free flash bytes for cloud dials)
     *   body[8..]  = supportTypes (u8 list)
     */
    data class JieliSupportInfo(
        val displayWatchFace: Int,
        val watchFaceMaxSizeBytes: Int,
        val supportTypes: List<Int>
    )

    fun parseJieliSupportInfo(body: ByteArray): JieliSupportInfo? {
        if (body.size < 9) return null
        val displayId = u32Le(body, 0).toInt()
        val maxSizeBytes = u32Le(body, 4).toInt()
        val types = ArrayList<Int>(body.size - 8)
        for (i in 8 until body.size) {
            types.add(body[i].toInt() and 0xFF)
        }
        return JieliSupportInfo(displayId, maxSizeBytes, types)
    }

    /**
     * Parsed 0xB4 12 response (downloaded JieLi cloud watchface IDs — bit-exact with com.crrepa.j.w0.b):
     *   body = packed sequence of u32 LE IDs starting at offset 0 (4 bytes per ID, zero header bytes).
     */
    fun parseJieliDownloadedIds(body: ByteArray): List<Int> {
        if (body.size < 4) return emptyList()
        val count = body.size / 4
        val ids = ArrayList<Int>(count)
        for (i in 0 until count) {
            ids.add(u32Le(body, i * 4).toInt())
        }
        return ids
    }

    /**
     * Parse 0xB4 02 watchface install state confirmation (bit-exact with com.crrepa.m.a.X0 offset 0111..0121).
     * Returns true when body[0] == 0 (install succeeded), false otherwise.
     */
    fun parseJieliInstallState(body: ByteArray): Boolean? {
        if (body.isEmpty()) return null
        return (body[0].toInt() and 0xFF) == 0
    }

    /** What the watch itself says about a watchface that was just sent to it. */
    enum class InstallVerdict { SHOWING, ON_WATCH_NOT_SHOWING, UNCONFIRMED }

    /**
     * Judge an install from the watch's own answers. Pass null for a question the watch did not answer:
     * silence is never counted as success.
     */
    fun judgeInstall(faceId: Int, displayedFaceId: Int?, faceIdsOnWatch: List<Int>?): InstallVerdict = when {
        faceId == 0 -> InstallVerdict.UNCONFIRMED
        displayedFaceId == faceId -> InstallVerdict.SHOWING
        faceIdsOnWatch?.contains(faceId) == true -> InstallVerdict.ON_WATCH_NOT_SHOWING
        else -> InstallVerdict.UNCONFIRMED
    }

    /**
     * Parse 0xB4 05 watchface delete completion ACK (bit-exact with com.crrepa.m.a.X0 offset 00fe..0110).
     * Returns true when body[0] == 0 (delete succeeded), false otherwise.
     */
    fun parseJieliDeleteResult(body: ByteArray): Boolean? {
        if (body.isEmpty()) return null
        return (body[0].toInt() and 0xFF) == 0
    }

    /**
     * Compute CRREPA sub-packet chunk size (bit-exact with com.crrepa.l.b.k):
     *   raw = min(negotiatedMtu, 250) - 3; aligned down to multiple of 4 (min 20).
     */
    fun computeJieliWriteChunkSize(negotiatedMtu: Int): Int {
        val raw = minOf(negotiatedMtu, 250) - 3
        return if (raw <= 0) 20 else (raw - (raw % 4)).coerceAtLeast(20)
    }

    // ── Time, Device Controls & Hidden Watch 4S Hardware Settings ──

    /** Sync local wall-clock time using CRREPA's GMT+8 epoch convention (0x31). */
    fun buildSyncTime(nowMs: Long = System.currentTimeMillis()): ByteArray {
        val localFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val wallStr = localFmt.format(Date(nowMs))
        val gmt8Fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT+8")
        }
        val gmt8Sec = (gmt8Fmt.parse(wallStr)?.time ?: nowMs) / 1000L
        val payload = ByteArray(5)
        putU32Be(payload, 0, gmt8Sec)
        payload[4] = 8
        return encodeFrame(CMD_SET_TIME, payload)
    }

    /** Send local UTC timezone offset in seconds (0xBB 07 00 <s32 LE>). */
    fun buildSyncTimezone(nowMs: Long = System.currentTimeMillis()): ByteArray {
        val offsetSec = TimeZone.getDefault().getOffset(nowMs) / 1000
        val payload = ByteArray(6)
        payload[0] = 0x07
        payload[1] = 0x00
        putU32Le(payload, 2, offsetSec.toLong())
        return encodeFrame(CMD_WORLD_CLOCK_TZ, payload)
    }

    fun buildFindWatch(): ByteArray = encodeFrame(CMD_FIND_WATCH)
    fun buildEnterCamera(): ByteArray = encodeFrame(CMD_ENTER_CAMERA)
    fun buildExitCamera(): ByteArray = encodeFrame(CMD_EXIT_CAMERA, byteArrayOf(0x0E))

    // Hidden / Device settings
    fun buildQueryBrightness(): ByteArray = encodeFrame(CMD_SET_BRIGHTNESS)

    /** Set one of the levels the watch itself reported; [Brightness.max] is never exceeded. */
    fun buildSetBrightness(level: Int, reported: Brightness): ByteArray =
        encodeFrame(CMD_SET_BRIGHTNESS, byteArrayOf(level.coerceIn(reported.min, reported.max).toByte()))

    data class Brightness(val current: Int, val max: Int) {
        /** Level 0 is offered only if the watch is already using it, so the screen can't be set to black by mistake. */
        val min: Int get() = minOf(1, current)
    }

    /** Parse a 0x7F reply (CRPDeviceBrightnessCallback: current level, highest level); null if it isn't one. */
    fun parseBrightness(payload: ByteArray): Brightness? {
        if (payload.size < 2) return null
        val current = payload[0].toInt() and 0xFF
        val max = payload[1].toInt() and 0xFF
        return if (max in 1..100 && current <= max) Brightness(current, max) else null
    }

    fun buildQueryDisplayTime(): ByteArray = encodeFrame(CMD_QUERY_DISPLAY_TIME)
    fun buildSetDisplayTime(seconds: Int): ByteArray = encodeFrame(CMD_SET_DISPLAY_TIME, byteArrayOf(seconds.coerceIn(5, 60).toByte()))

    fun buildQueryVibration(): ByteArray = encodeFrame(CMD_VIBRATION_OR_SLEEP_TIME, byteArrayOf(0x01))
    fun buildSetVibration(level: Int): ByteArray = encodeFrame(CMD_VIBRATION_OR_SLEEP_TIME, byteArrayOf(0x00, level.coerceIn(0, 3).toByte()))

    fun buildQueryDominantHand(): ByteArray = encodeFrame(CMD_QUERY_DOMINANT_HAND)
    fun buildSetDominantHand(rightHand: Boolean): ByteArray = encodeFrame(CMD_SET_DOMINANT_HAND, byteArrayOf(if (rightHand) 1 else 0))

    fun buildQueryQuickView(): ByteArray = encodeFrame(CMD_QUERY_QUICK_VIEW)
    fun buildSetQuickView(enabled: Boolean): ByteArray = encodeFrame(CMD_SET_QUICK_VIEW, byteArrayOf(if (enabled) 1 else 0))

    fun buildQueryQuickViewTime(): ByteArray = encodeFrame(CMD_QUERY_QUICK_VIEW_TIME)
    fun buildSetQuickViewTime(startH: Int, startM: Int, endH: Int, endM: Int): ByteArray =
        encodeFrame(CMD_SET_QUICK_VIEW_TIME, byteArrayOf(startH.toByte(), startM.toByte(), endH.toByte(), endM.toByte()))

    fun buildQueryDndTime(): ByteArray = encodeFrame(CMD_QUERY_DND_TIME)
    fun buildSetDndTime(startH: Int, startM: Int, endH: Int, endM: Int): ByteArray =
        encodeFrame(CMD_SET_DND_TIME, byteArrayOf(startH.toByte(), startM.toByte(), endH.toByte(), endM.toByte()))

    fun buildSetTimeSystem(is24Hour: Boolean): ByteArray = encodeFrame(CMD_SET_TIME_SYSTEM, byteArrayOf(if (is24Hour) 1 else 0))
    fun buildSetMetricSystem(imperial: Boolean): ByteArray = encodeFrame(CMD_SET_METRIC_SYSTEM, byteArrayOf(if (imperial) 1 else 0))
    fun buildSetGoalSteps(steps: Int): ByteArray {
        val p = ByteArray(4)
        putU32Be(p, 0, steps.coerceIn(1000, 100000).toLong())
        return encodeFrame(CMD_SET_GOAL_STEPS, p)
    }

    fun buildQueryHrAlert(): ByteArray = encodeFrame(CMD_QUERY_REMINDER_OR_HR_ALERT, byteArrayOf(0x02))
    fun buildSetHrAlert(enabled: Boolean, highBpm: Int, lowBpm: Int = 45): ByteArray =
        encodeFrame(
            CMD_SET_REMINDER_OR_HR_ALERT,
            byteArrayOf(0x02, if (enabled) 1 else 0, highBpm.coerceIn(100, 210).toByte(), lowBpm.coerceIn(35, 80).toByte())
        )

    fun buildSetSedentary(enabled: Boolean): ByteArray = encodeFrame(CMD_SET_SEDENTARY, byteArrayOf(if (enabled) 1 else 0))
    fun buildSetSedentaryPeriod(periodMin: Int, minSteps: Int, startH: Int, endH: Int): ByteArray =
        encodeFrame(CMD_SET_SEDENTARY_PERIOD, byteArrayOf(periodMin.toByte(), minSteps.toByte(), startH.toByte(), endH.toByte()))

    fun buildSetDrinkWater(enabled: Boolean, startH: Int, startM: Int, count: Int, intervalMin: Int): ByteArray =
        encodeFrame(
            CMD_SET_REMINDER_OR_HR_ALERT,
            byteArrayOf(0x01, if (enabled) 1 else 0, startH.toByte(), startM.toByte(), count.toByte(), intervalMin.toByte(), 0)
        )

    fun buildSetTimingHr(intervalMinutes: Int): ByteArray {
        // 0 or negative disables; typical Watch 4S intervals: 5, 10, 15, 30 min (encoded as units of 5 min)
        val v = if (intervalMinutes <= 0) 0 else (intervalMinutes / 5).coerceIn(1, 12)
        return encodeFrame(CMD_SET_TIMING_HR, byteArrayOf(v.toByte()))
    }

    fun buildSetTimingStress(enabled: Boolean): ByteArray =
        encodeFrame(CMD_ALARMS_GOALS_STRESS_ECARD, byteArrayOf(0x01, 0x01, if (enabled) 1 else 0))

    fun buildQueryDisplayFunctions(): ByteArray = encodeFrame(CMD_QUERY_DISPLAY_FUNCS)

    // ── Alarms, SOS, Contacts, QR E-Cards, World Clock, Music ──

    /** Set or update alarm slot (0xB9 05 00 <8-byte CRPAlarmInfo>). */
    fun buildSetNewAlarm(id: Int, enabled: Boolean, hour: Int, minute: Int, repeatMask: Int): ByteArray {
        // repeatMask: 0 = once, 0x7F = every day, bit0=Sun..bit6=Sat
        val p = byteArrayOf(
            0x05, 0x00,
            (id and 0xFF).toByte(),
            if (enabled) 1 else 0,
            if (repeatMask == 0) 0 else 2,
            0, 0, // year/month unused for weekly
            hour.coerceIn(0, 23).toByte(),
            minute.coerceIn(0, 59).toByte(),
            (repeatMask and 0x7F).toByte()
        )
        return encodeFrame(CMD_ALARMS_GOALS_STRESS_ECARD, p)
    }

    fun buildDeleteNewAlarm(id: Int): ByteArray =
        encodeFrame(CMD_ALARMS_GOALS_STRESS_ECARD, byteArrayOf(0x05, 0x02, (id and 0xFF).toByte()))

    /** Push SOS emergency contact (0xB0 01 <20B UTF8 name><20B UTF8 phone>). */
    fun buildSetSosContact(name: String, phone: String): ByteArray {
        val p = ByteArray(41)
        p[0] = 0x01
        val nb = truncateUtf8(name, 20)
        val pb = truncateUtf8(phone, 20)
        System.arraycopy(nb, 0, p, 1, nb.size)
        System.arraycopy(pb, 0, p, 21, pb.size)
        return encodeFrame(CMD_SOS_CONTROL, p)
    }

    fun buildSetSosEnabled(enabled: Boolean): ByteArray =
        encodeFrame(CMD_SOS_CONTROL, byteArrayOf(0x04, if (enabled) 1 else 0))

    /** Push Favorite Contact (0xF2 02 <id> 01 <w> <h> <addr4B> <20B name> <20B phone>). */
    fun buildSetContact(id: Int, name: String, phone: String): ByteArray {
        val nb = truncateUtf8(name, 20)
        val pb = truncateUtf8(phone, 20)
        val p = ByteArray(9 + 20 + 20)
        p[0] = 0x02
        p[1] = (id and 0xFF).toByte()
        p[2] = 0x01
        System.arraycopy(nb, 0, p, 9, nb.size)
        System.arraycopy(pb, 0, p, 29, pb.size)
        return encodeFrame(CMD_CONTACTS, p)
    }

    fun buildDeleteContact(id: Int): ByteArray = encodeFrame(CMD_CONTACTS, byteArrayOf(0x00, (id and 0xFF).toByte()))

    /** Push E-Card / QR Business Card (0xB9 12 00 02 <id> <titleLen> <title> <urlLen> <url>). */
    fun buildSetElectronicCard(id: Int, title: String, qrPayload: String): ByteArray {
        val tb = truncateUtf8(title, 32)
        val ub = truncateUtf8(qrPayload, 128)
        val p = ByteArray(6 + tb.size + ub.size)
        p[0] = 0x12
        p[1] = 0x00
        p[2] = 0x02
        p[3] = (id and 0xFF).toByte()
        p[4] = tb.size.toByte()
        System.arraycopy(tb, 0, p, 5, tb.size)
        p[5 + tb.size] = ub.size.toByte()
        System.arraycopy(ub, 0, p, 6 + tb.size, ub.size)
        return encodeFrame(CMD_ALARMS_GOALS_STRESS_ECARD, p)
    }

    fun buildDeleteElectronicCard(id: Int): ByteArray =
        encodeFrame(CMD_ALARMS_GOALS_STRESS_ECARD, byteArrayOf(0x12, 0x00, 0x03, (id and 0xFF).toByte()))

    /** Push currently playing song title (0x44 00 <UTF8>) or close music (0x44 FF). */
    fun buildMusicTitle(title: String): ByteArray {
        val tb = truncateUtf8(title, 120)
        val p = ByteArray(1 + tb.size)
        p[0] = 0x00
        System.arraycopy(tb, 0, p, 1, tb.size)
        return encodeFrame(CMD_SET_MUSIC, p)
    }

    fun buildCloseMusic(): ByteArray = encodeFrame(CMD_SET_MUSIC, byteArrayOf(0xFF.toByte()))

    // ── Notifications & VoIP / Phone Call Alerts (0x41) ──

    /** Push notification message (0x41 <type> <UTF8 "Title: Content">, max 230B). */
    fun buildNotification(typeId: Int, title: String, content: String): ByteArray {
        val cleanTitle = stripUnsupportedEmoji(title).take(48)
        val cleanBody = stripUnsupportedEmoji(content)
        val combined = if (cleanTitle.isNotEmpty() && cleanBody.isNotEmpty()) "$cleanTitle: $cleanBody" else (cleanTitle + cleanBody)
        val bytes = truncateUtf8(combined, 224)
        val p = ByteArray(1 + bytes.size)
        p[0] = (typeId and 0xFF).toByte()
        System.arraycopy(bytes, 0, p, 1, bytes.size)
        return encodeFrame(CMD_PUSH_NOTIFICATION, p)
    }

    /** Ring Watch 4S for incoming cellular or VoIP call (0x41 00 <UTF8 callerName>). */
    fun buildIncomingCall(callerName: String): ByteArray {
        val bytes = truncateUtf8(stripUnsupportedEmoji(callerName).ifBlank { "Incoming Call" }, 38)
        val p = ByteArray(1 + bytes.size)
        p[0] = MSG_TYPE_CALL.toByte()
        System.arraycopy(bytes, 0, p, 1, bytes.size)
        return encodeFrame(CMD_PUSH_NOTIFICATION, p)
    }

    /** Stop Watch 4S ringing when call is answered or missed (0x41 FF). */
    fun buildCallOffHook(): ByteArray = encodeFrame(CMD_PUSH_NOTIFICATION, byteArrayOf(0xFF.toByte()))

    // ── Weather Push (0xB5 extended today + 0x43 legacy today + 0x42 7-day forecast) ──

    /**
     * Watch 4S Weather IDs (verified in watchface 01 1b & CRPTodayWeatherInfo):
     *   0=PartlyCloudy, 1=Fog, 2=Cloudy, 3=Rain, 4=Snow, 5=Sunny, 6=Wind, 7=Haze, 8=Unknown
     */
    fun wmoCodeToWatchWeatherId(wmo: Int): Int = when (wmo) {
        0 -> 5                          // Clear / Sunny
        1, 2 -> 0                       // Partly Cloudy
        3 -> 2                          // Overcast / Cloudy
        45, 48 -> 1                     // Fog / Mist
        51, 53, 55, 56, 57,
        61, 63, 65, 66, 67,
        80, 81, 82, 95, 96, 99 -> 3     // Rain / Showers / Thunderstorm
        71, 73, 75, 77, 85, 86 -> 4     // Snow
        else -> 0
    }

    fun buildTodayWeatherExt(
        city: String,
        weatherId: Int,
        tempC: Int,
        pm25: Int = 25,
        sunriseH: Int = 6,
        sunriseM: Int = 15,
        sunsetH: Int = 18,
        sunsetM: Int = 0
    ): ByteArray {
        val cityBytes = truncateUtf8(city, 25)
        val p = ByteArray(9 + cityBytes.size)
        p[0] = 0x00
        p[1] = (weatherId and 0xFF).toByte()
        p[2] = tempC.coerceIn(-50, 60).toByte()
        p[3] = (pm25 and 0xFF).toByte()
        p[4] = ((pm25 ushr 8) and 0xFF).toByte()
        p[5] = sunriseH.coerceIn(0, 23).toByte()
        p[6] = sunriseM.coerceIn(0, 59).toByte()
        p[7] = sunsetH.coerceIn(0, 23).toByte()
        p[8] = sunsetM.coerceIn(0, 59).toByte()
        System.arraycopy(cityBytes, 0, p, 9, cityBytes.size)
        return encodeFrame(CMD_EXT_WEATHER, p)
    }

    data class FutureWeatherDay(val weatherId: Int, val lowC: Int, val highC: Int)

    fun buildFutureWeather(days: List<FutureWeatherDay>): ByteArray {
        val p = ByteArray(21)
        val cnt = minOf(7, days.size)
        for (i in 0 until cnt) {
            val d = days[i]
            p[i * 3] = (d.weatherId and 0xFF).toByte()
            p[i * 3 + 1] = d.lowC.coerceIn(-50, 60).toByte()
            p[i * 3 + 2] = d.highC.coerceIn(-50, 60).toByte()
        }
        return encodeFrame(CMD_SET_FUTURE_WEATHER, p)
    }

    // ── Direct Health & Workout History Queries & Parsers ──

    /** Query 30-min step histograms (0x59): 0=Today AM, 1=Today PM, 2=Yest AM, 3=Yest PM. */
    fun buildQueryStepsCategory(pageIdx: Int): ByteArray =
        encodeFrame(CMD_QUERY_STEPS_CATEGORY, byteArrayOf((pageIdx and 0xFF).toByte()))

    /** Query today's 5-min timing heart rate pages (0x35): page 0..3 = Today, 4..7 = Yesterday. */
    fun buildQueryTimingHrPage(pageIdx: Int): ByteArray =
        encodeFrame(CMD_QUERY_TODAY_HR, byteArrayOf((pageIdx and 0xFF).toByte()))

    /** Query last night's sleep (0x32) or past sleep (0x33, day=3 yest / 4 day-before). */
    fun buildSyncSleep(): ByteArray = encodeFrame(CMD_SYNC_SLEEP)
    fun buildQueryHistorySleep(daysAgo: Int): ByteArray =
        encodeFrame(CMD_SYNC_HISTORY_SLEEP, byteArrayOf(if (daysAgo <= 1) 3 else 4))

    /** Query daytime naps (0xBC 01 <day: 0=Today, 1=Yest>). */
    fun buildQueryNapSleep(daysAgo: Int): ByteArray =
        if (daysAgo <= 0) encodeFrame(CMD_NAP_SLEEP, byteArrayOf(0x01, 0x00))
        else encodeFrame(CMD_NAP_SLEEP, byteArrayOf(0x01, 0x01, daysAgo.coerceIn(1, 6).toByte()))

    /** Query 24h SpO2 history (0xAB 02) & 30-min timing stress (0xB9 11 03 <day>). */
    fun buildQueryHistorySpo2(): ByteArray = encodeFrame(CMD_QUERY_HISTORY_BIOMETRICS, byteArrayOf(0x02))
    fun buildQueryTimingStress(dayIdx: Int = 0): ByteArray =
        encodeFrame(CMD_ALARMS_GOALS_STRESS_ECARD, byteArrayOf(0x11, 0x03, (dayIdx and 0xFF).toByte()))

    /** Query movement/workout summaries (0x37) & GPS track index list (0xB3 00). */
    fun buildQueryMovementHr(): ByteArray = encodeFrame(CMD_QUERY_MOVEMENT_HR)
    fun buildQueryHistoryGps(): ByteArray = encodeFrame(CMD_GPS_EPO, byteArrayOf(0x00))

    // ── RX Health & Telemetry Decoders ──

    data class StepSummary(val steps: Int, val distanceMeters: Int, val caloriesKcal: Int, val activeMinutes: Int)

    /** Parse 0xFEE1 read / step summary (3-byte LE fields, com.crrepa.j.q0.b). */
    fun parseStepSummary(raw: ByteArray): StepSummary? {
        if (raw.size < 9) return null
        if (raw.size >= 12 && raw.size % 4 == 0) {
            val steps = u24Le(raw, 0)
            val cal = u24Le(raw, 4) / 10000
            val dist = u24Le(raw, 8) / 100
            val time = if (raw.size >= 16) u24Le(raw, 12) else 0
            return StepSummary(steps, dist, cal, time)
        }
        val steps = u24Le(raw, 0)
        val dist = u24Le(raw, 3)
        val cal = u24Le(raw, 6)
        val time = if (raw.size >= 12) u24Le(raw, 9) else 0
        return StepSummary(steps, dist, cal, time)
    }

    /** Parse WeChat Sports 0xFEA1 live steps. */
    fun parseWechatSteps(raw: ByteArray): Int? {
        if (raw.size < 4 || ((raw[0].toInt() and 0x01) == 0)) return null
        return u24Le(raw, 1)
    }

    /** Parse standard Bluetooth SIG 0x2A37 Heart Rate BPM. */
    fun parseSigHeartRate(raw: ByteArray): Int? {
        if (raw.size < 2) return null
        val flags = raw[0].toInt() and 0xFF
        val bpm = if ((flags and 0x01) != 0 && raw.size >= 3) u16Le(raw, 1) else (raw[1].toInt() and 0xFF)
        return if (bpm in 30..230) bpm else null
    }

    /** Parse 0x59 30-min step histogram page: returns (pageIdx, list of 24 half-hour step counts). */
    fun parseStepsCategoryPage(payload: ByteArray): Pair<Int, List<Int>>? {
        if (payload.size < 3) return null
        val page = payload[0].toInt() and 0xFF
        val counts = ArrayList<Int>((payload.size - 1) / 2)
        var i = 1
        while (i + 1 < payload.size) {
            counts.add(u16Le(payload, i))
            i += 2
        }
        return page to counts
    }

    data class SleepStageSpan(val type: Int, val startMin: Int, val endMin: Int, val durationMin: Int)
    data class SleepSummary(
        val deepMin: Int,
        val lightMin: Int,
        val remMin: Int,
        val awakeMin: Int,
        val totalMin: Int,
        val stages: List<SleepStageSpan>
    )

    /** Parse 0x32 / 0x33 CRPSleepInfo 3-byte tuples [type, hour, minute] (matches com.crrepa.j.p0.a). */
    fun parseSleepPayload(payload: ByteArray): SleepSummary? {
        if (payload.size < 6 || payload.size % 3 != 0) return null
        var deep = 0
        var light = 0
        var rem = 0
        var awake = 0
        val spans = ArrayList<SleepStageSpan>()
        var prevType = -1
        var prevMin = 0
        var i = 0
        while (i + 2 < payload.size) {
            val type = payload[i].toInt() and 0xFF
            val h = (payload[i + 1].toInt() and 0xFF) % 24
            val m = (payload[i + 2].toInt() and 0xFF) % 60
            val curMin = h * 60 + m
            if (prevType >= 0) {
                var dur = curMin - prevMin
                if (dur < 0) dur += 1440
                if (dur in 1..600) {
                    spans.add(SleepStageSpan(prevType, prevMin, curMin, dur))
                    when (prevType) {
                        0 -> awake += dur
                        1 -> light += dur
                        2 -> deep += dur
                        3 -> rem += dur
                    }
                }
            }
            prevType = type
            prevMin = curMin
            i += 3
        }
        val total = deep + light + rem
        return if (total > 0) SleepSummary(deep, light, rem, awake, total, spans) else null
    }

    /** Parse 0x35 timing HR page: returns (pageIdx, bpm list). */
    fun parseTimingHrPage(payload: ByteArray): Pair<Int, List<Int>>? {
        if (payload.size < 2) return null
        val page = payload[0].toInt() and 0xFF
        val out = ArrayList<Int>(payload.size - 1)
        for (i in 1 until payload.size) {
            out.add(payload[i].toInt() and 0xFF)
        }
        return page to out
    }

    /** Parse 0xB9 timing stress payload (48 half-hour stress values 0..100, com.crrepa.j.s0.b). */
    fun parseTimingStress(payload: ByteArray): Pair<Int, List<Int>>? {
        if (payload.size < 50) return null
        val dayIdx = payload[2].toInt() and 0xFF
        val out = ArrayList<Int>(payload.size - 3)
        for (i in 3 until payload.size) {
            out.add(payload[i].toInt() and 0xFF)
        }
        return dayIdx to out
    }

    /** Parse 0xAB 02 historical SpO2 records (5-byte tuples: [spo2, u32 LE gmt8 sec], com.crrepa.j.f.c). */
    fun parseHistorySpo2(payload: ByteArray): List<Pair<Long, Int>> {
        if (payload.size < 7) return emptyList()
        val out = ArrayList<Pair<Long, Int>>()
        var i = 2
        while (i + 4 < payload.size) {
            val pct = payload[i].toInt() and 0xFF
            val sec = u32Le(payload, i + 1)
            if (pct in 70..100 && sec > 1_500_000_000L) {
                out.add(gmt8SecToLocalEpochMs(sec) to pct)
            }
            i += 5
        }
        return out
    }

    data class WatchWorkoutRecord(
        val sportType: Int,
        val startEpochMs: Long,
        val endEpochMs: Long,
        val validSec: Int,
        val steps: Int,
        val distanceMeters: Int,
        val caloriesKcal: Int
    )

    /** Parse 0x37 72-byte (3 × 24B) movement/workout summaries (matches com.crrepa.j.z.a/b). */
    fun parseMovementWorkouts(payload: ByteArray): List<WatchWorkoutRecord> {
        if (payload.size < 24) return emptyList()
        val count = payload.size / 24
        val out = ArrayList<WatchWorkoutRecord>(count)
        for (idx in 0 until count) {
            val off = idx * 24
            val startSec = u32Le(payload, off)
            val endSec = u32Le(payload, off + 4)
            if (startSec <= 1_500_000_000L || endSec <= startSec) continue
            val validSec = u16Le(payload, off + 8)
            val type = payload[off + 11].toInt() and 0xFF
            val steps = u32Le(payload, off + 12).toInt()
            val dist = u32Le(payload, off + 16).toInt()
            val kcal = u16Le(payload, off + 20)
            out.add(
                WatchWorkoutRecord(
                    sportType = type,
                    startEpochMs = gmt8SecToLocalEpochMs(startSec),
                    endEpochMs = gmt8SecToLocalEpochMs(endSec),
                    validSec = validSec,
                    steps = steps,
                    distanceMeters = dist,
                    caloriesKcal = kcal
                )
            )
        }
        return out
    }

    fun gmt8SecToLocalEpochMs(gmt8Sec: Long): Long {
        val ms = gmt8Sec * 1000L
        val localTz = TimeZone.getDefault()
        val gmt8Raw = TimeZone.getTimeZone("GMT+8").rawOffset
        val delta = localTz.getOffset(ms) - gmt8Raw
        return ms - delta
    }

    // ── Byte & String Utilities ──

    fun u16Be(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    fun u16Le(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    fun u24Le(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16)

    fun u32Le(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFFL) or
            ((b[off + 1].toLong() and 0xFFL) shl 8) or
            ((b[off + 2].toLong() and 0xFFL) shl 16) or
            ((b[off + 3].toLong() and 0xFFL) shl 24)

    fun putU32Le(dst: ByteArray, off: Int, v: Long) {
        dst[off] = (v and 0xFF).toByte()
        dst[off + 1] = ((v ushr 8) and 0xFF).toByte()
        dst[off + 2] = ((v ushr 16) and 0xFF).toByte()
        dst[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    fun putU32Be(dst: ByteArray, off: Int, v: Long) {
        dst[off] = ((v ushr 24) and 0xFF).toByte()
        dst[off + 1] = ((v ushr 16) and 0xFF).toByte()
        dst[off + 2] = ((v ushr 8) and 0xFF).toByte()
        dst[off + 3] = (v and 0xFF).toByte()
    }

    fun truncateUtf8(s: String, maxBytes: Int): ByteArray {
        if (s.isEmpty() || maxBytes <= 0) return ByteArray(0)
        var cur = s
        while (cur.isNotEmpty()) {
            val b = cur.toByteArray(StandardCharsets.UTF_8)
            if (b.size <= maxBytes) return b
            cur = cur.substring(0, cur.length - 1)
        }
        return ByteArray(0)
    }

    fun stripUnsupportedEmoji(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (cp < 0x10000) sb.append(s, i, i + charCount)
            i += charCount
        }
        return sb.toString().trim()
    }

    fun sportName(type: Int): String = when (type) {
        0 -> "Walking"
        1 -> "Outdoor Run"
        2 -> "Outdoor Cycling"
        3 -> "Jump Rope"
        4 -> "Badminton"
        5 -> "Basketball"
        6 -> "Football"
        7 -> "Swimming"
        8 -> "Mountaineering"
        9 -> "Tennis"
        10 -> "Rugby"
        11 -> "Golf"
        12 -> "Yoga"
        13 -> "Workout / Gym"
        14 -> "Dance"
        15 -> "Baseball"
        16 -> "Elliptical"
        17 -> "Indoor Run"
        18 -> "Indoor Cycling"
        22 -> "Mountain Biking"
        23 -> "Road Cycling"
        24 -> "HIIT"
        25 -> "Strength Training"
        else -> "Workout #$type"
    }
}
