package com.yingsheng.hayloufun.hr;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Pure-Java implementation of the XOSS G+ Gen2 / XOSS XLink BLE wire protocol
 * (verified byte-for-byte against co.xoss xlink BLE service and YMODEM stack).
 *
 * Zero Android dependencies so every framing, CRC-16, YMODEM reassembly, and
 * workout-list parser path can be unit-tested directly on the JVM.
 */
public final class XossProtocol {

    private XossProtocol() {}

    // Primary XOSS GATT service & characteristics (Nordic UART-derived UUID space)
    public static final UUID SERVICE_XOSS = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID CHAR_YMODEM_SEND = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID CHAR_YMODEM_RECV = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID CHAR_CMD = UUID.fromString("6e400004-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID CHAR_FEATURES = UUID.fromString("6e400005-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID CHAR_MACHINE_STATUS = UUID.fromString("6e400006-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    // Standard BLE Battery Service (0x180F / 0x2A19) for XOSS G+ Gen2 battery reporting
    public static final UUID SERVICE_BATTERY = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    public static final UUID CHAR_BATTERY_LEVEL = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");

    // Standard BLE Device Information Service (0x180A) — exposed natively by XOSS G+ Gen2 (N8)
    public static final UUID SERVICE_DEVICE_INFO = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb");
    public static final UUID CHAR_MODEL_NUMBER = UUID.fromString("00002a24-0000-1000-8000-00805f9b34fb");
    public static final UUID CHAR_SERIAL_NUMBER = UUID.fromString("00002a25-0000-1000-8000-00805f9b34fb");
    public static final UUID CHAR_FIRMWARE_REV = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb");
    public static final UUID CHAR_HARDWARE_REV = UUID.fromString("00002a27-0000-1000-8000-00805f9b34fb");
    public static final UUID CHAR_MANUFACTURER = UUID.fromString("00002a29-0000-1000-8000-00805f9b34fb");

    // XLinkCommand opcodes (CHAR_CMD 6e400004) — verified against co.xoss Lx/p; & SprintHomeModelImpl
    public static final byte STATE_IDLE = 0x04;
    public static final byte CMD_GET_FILE = 0x05;
    public static final byte STATE_POSTING = 0x06;
    public static final byte CMD_SEND_FILE = 0x07;
    public static final byte STATE_RECEIVING = 0x08;
    public static final byte CMD_REQUEST_MEMORY_CAPACITY = 0x09;
    public static final byte STATE_DEVICE_MEMORY_CAPACITY = 0x0A;
    public static final byte CMD_DELETE_FILE = 0x0D;
    public static final byte STATE_DEL_FILE_SUCCESSFUL = 0x0E;
    public static final byte STATE_FILE_NOT_FOUND = 0x12;
    public static final byte STATE_OUT_OF_MEMORY = 0x13;
    public static final byte STATE_NOT_IDLE = 0x14;
    public static final byte CMD_ABORT = 0x1F;
    public static final byte CMD_SEND_TIME_UTC = 0x54;   // 4B LE UTC seconds (verified for G+ Gen2 N8 / Sprint)
    public static final byte CMD_SEND_TIME = 0x56;       // 8B LE [utc, local] (newer Nav/X2 models)
    public static final byte CMD_REQUEST_EPHEMERIS_EXPIRED_TIME = 0x77;
    public static final byte CMD_RESPONSE_EPHEMERIS_STATUS = 0x78;
    public static final byte STATE_MOTION = (byte) 0xAC;
    public static final byte CMD_REQUEST_DEVICE_STATE = (byte) 0xFF;

    // YMODEM control bytes (CHAR_YMODEM_SEND 6e400002 / CHAR_YMODEM_RECV 6e400003)
    public static final byte YM_SOH = 0x01; // 128-byte payload (133 bytes total)
    public static final byte YM_STX = 0x02; // 1024-byte payload (1029 bytes total)
    public static final byte YM_EOT = 0x04;
    public static final byte YM_ACK = 0x06;
    public static final byte YM_NAK = 0x15;
    public static final byte YM_CAN = 0x18;
    public static final byte YM_C   = 0x43; // 'C'

    // Head-unit virtual filesystem entries (verified live on XOSS G+ Gen2 N8 FW V1.09.2980)
    public static final String FILE_WORKOUTS_JSON = "workouts.json";
    public static final String FILE_WORKOUTS_LEGACY = "filelist.txt";
    public static final String FILE_OFFLINE_GNSS = "offline.gnss";
    public static final String FILE_SETTINGS_JSON = "settings.json";
    public static final String FILE_SETTING_LEGACY = "Setting.json";
    public static final String FILE_GEAR_PROFILE = "gear_profile.json";
    public static final String FILE_USER_PROFILE = "user_profile.json";
    public static final String FILE_PANELS_JSON = "panels.json";

    // XOSS YMODEM CRC-16 nibble lookup table (identical to Garmin FIT / Modbus LSB-first 0xA001)
    private static final int[] CRC_TABLE = {
            0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
            0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400
    };

    /**
     * Computes XOSS's 16-bit CRC over data[offset .. offset+length-1].
     * Matches co.xoss vk.d.f(int, byte[]) exactly.
     */
    public static int crc16(byte[] data, int offset, int length) {
        int crc = 0;
        int end = Math.min(data.length, offset + length);
        for (int i = offset; i < end; i++) {
            int b = data[i] & 0xFF;
            int tmp = CRC_TABLE[crc & 0x0F];
            crc = ((crc >> 4) & 0x0FFF) ^ tmp ^ CRC_TABLE[b & 0x0F];
            tmp = CRC_TABLE[crc & 0x0F];
            crc = ((crc >> 4) & 0x0FFF) ^ tmp ^ CRC_TABLE[(b >> 4) & 0x0F];
        }
        return crc & 0xFFFF;
    }

    /**
     * Builds an XLinkCommand frame: [opcode, ...payload, xorChecksum].
     * xorChecksum = opcode ^ payload[0] ^ payload[1] ^ ...
     */
    public static byte[] buildCommand(byte opcode, byte[] payload) {
        int payloadLen = payload == null ? 0 : payload.length;
        byte[] frame = new byte[payloadLen + 2];
        frame[0] = opcode;
        int xor = opcode & 0xFF;
        for (int i = 0; i < payloadLen; i++) {
            frame[i + 1] = payload[i];
            xor ^= (payload[i] & 0xFF);
        }
        frame[payloadLen + 1] = (byte) (xor & 0xFF);
        return frame;
    }

    public static byte[] buildGetFileCommand(String fileName) {
        return buildCommand(CMD_GET_FILE, fileName.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] buildSendFileCommand(String fileName) {
        return buildCommand(CMD_SEND_FILE, fileName.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Builds XOSS CMD_SEND_TIME_UTC (0x54) with 4-byte LE UTC Unix seconds payload.
     * Verified against SprintHomeModelImpl$4 + xf.a.t for XOSS G+ Gen2 (N8).
     */
    public static byte[] buildSendTimeUtcCommand(long utcSeconds) {
        byte[] payload = new byte[4];
        putUInt32LE(payload, 0, utcSeconds);
        return buildCommand(CMD_SEND_TIME_UTC, payload);
    }

    /**
     * Builds XOSS CMD_SEND_TIME (0x56) with 8-byte payload: [4B UTC sec LE, 4B Local sec LE].
     * Verified against co.xoss XossService.sendTime for newer Nav/X2 models.
     */
    public static byte[] buildSendTimeCommand(long utcSeconds, long localSeconds) {
        byte[] payload = new byte[8];
        putUInt32LE(payload, 0, utcSeconds);
        putUInt32LE(payload, 4, localSeconds);
        return buildCommand(CMD_SEND_TIME, payload);
    }

    public static byte[] buildRequestEphemerisExpiredCommand() {
        return buildCommand(CMD_REQUEST_EPHEMERIS_EXPIRED_TIME, null);
    }

    public static byte[] buildRequestMemoryCapacityCommand() {
        return buildCommand(CMD_REQUEST_MEMORY_CAPACITY, null);
    }

    public static byte[] buildRequestStateCommand() {
        return buildCommand(CMD_REQUEST_DEVICE_STATE, null);
    }

    public static byte[] buildAbortCommand() {
        return buildCommand(CMD_ABORT, null);
    }

    /**
     * Builds a 133-byte XOSS YMODEM Block 0 upload packet ("<fileName> <fileSize>" zero-padded
     * to 128 bytes + 2-byte big-endian CRC-16). Verified byte-for-byte against co.xoss rj.b.d / rj.c.
     */
    public static byte[] buildYmodemHeaderBlock0(String fileName, long fileSize) {
        byte[] hdrBytes = (fileName + " " + fileSize).getBytes(StandardCharsets.UTF_8);
        return buildYmodemDataPacket(0, hdrBytes, 0, Math.min(128, hdrBytes.length), false);
    }

    /**
     * Builds a complete XOSS YMODEM SOH (133B) or STX (1029B) data packet with zero-padding
     * and 2-byte big-endian CRC-16 trailer. Verified against co.xoss rj.c.<init>.
     */
    public static byte[] buildYmodemDataPacket(int seq, byte[] src, int offset, int length, boolean use1k) {
        int blockSize = use1k ? 1024 : 128;
        byte[] pkt = new byte[3 + blockSize + 2];
        pkt[0] = use1k ? YM_STX : YM_SOH;
        pkt[1] = (byte) (seq & 0xFF);
        pkt[2] = (byte) ((~seq) & 0xFF);
        if (src != null && length > 0 && offset < src.length) {
            int copy = Math.min(blockSize, Math.min(length, src.length - offset));
            System.arraycopy(src, offset, pkt, 3, copy);
        }
        int crc = crc16(pkt, 3, blockSize);
        pkt[3 + blockSize] = (byte) ((crc >>> 8) & 0xFF);
        pkt[4 + blockSize] = (byte) (crc & 0xFF);
        return pkt;
    }

    public static long readUInt32LE(byte[] b, int off) {
        if (b == null || off < 0 || off + 4 > b.length) return -1L;
        return (b[off] & 0xFFL)
                | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    public static long readUInt64LE(byte[] b, int off) {
        if (b == null || off < 0 || off + 8 > b.length) return 0L;
        return (readUInt32LE(b, off) & 0xFFFFFFFFL) | ((readUInt32LE(b, off + 4) & 0xFFFFFFFFL) << 32);
    }

    private static void putUInt32LE(byte[] b, int off, long val) {
        b[off] = (byte) (val & 0xFFL);
        b[off + 1] = (byte) ((val >>> 8) & 0xFFL);
        b[off + 2] = (byte) ((val >>> 16) & 0xFFL);
        b[off + 3] = (byte) ((val >>> 24) & 0xFFL);
    }

    /**
     * Decodes the 28-byte XOSS CHAR_FEATURES (6e400005) hardware capability bitmask.
     * Layout verified against co.imxingzhe.xlink.core.model.data.XossFeatures.
     */
    public static final class XossFeaturesInfo {
        public final long basicRaw;
        public final int screenRaw;
        public final int navRaw;
        public final int mapRaw;
        public final long sensorRaw;

        public final boolean gnss;
        public final boolean offlineEphemeris;
        public final boolean bleOta;
        public final boolean autoSync;
        public final boolean teamMode;
        public final boolean airTag;
        public final boolean customKey;
        public final boolean customSportScreen;
        public final boolean antSensor;
        public final boolean bleSensor;
        public final boolean hrSensor;
        public final boolean cadenceSpeedSensor;
        public final boolean powerSensor;

        public XossFeaturesInfo(long basicRaw, int screenRaw, int navRaw, int mapRaw, long sensorRaw) {
            this.basicRaw = basicRaw;
            this.screenRaw = screenRaw;
            this.navRaw = navRaw;
            this.mapRaw = mapRaw;
            this.sensorRaw = sensorRaw;

            this.gnss = (basicRaw & (1L << 0)) != 0;
            this.offlineEphemeris = (basicRaw & (1L << 1)) != 0;
            this.bleOta = (basicRaw & (1L << 2)) != 0;
            this.autoSync = (basicRaw & (1L << 4)) != 0;
            this.teamMode = (basicRaw & (1L << 7)) != 0;
            this.airTag = (basicRaw & (1L << 8)) != 0;
            this.customKey = (basicRaw & (1L << 10)) != 0;
            this.customSportScreen = (screenRaw & (1 << 2)) != 0;
            this.antSensor = (sensorRaw & (1L << 0)) != 0;
            this.bleSensor = (sensorRaw & (1L << 1)) != 0;
            this.hrSensor = (sensorRaw & (1L << 2)) != 0;
            this.cadenceSpeedSensor = (sensorRaw & (1L << 3)) != 0;
            this.powerSensor = (sensorRaw & (1L << 4)) != 0;
        }

        public List<String> summaryTags() {
            List<String> tags = new ArrayList<>();
            if (gnss) tags.add("GNSS");
            if (offlineEphemeris) tags.add("AGPS");
            if (bleOta) tags.add("BLE OTA");
            if (customSportScreen) tags.add("Custom Screens");
            if (antSensor) tags.add("ANT+");
            if (bleSensor) tags.add("BLE Sensors");
            if (hrSensor) tags.add("HR");
            if (cadenceSpeedSensor) tags.add("Speed/Cadence");
            if (powerSensor) tags.add("Power");
            if (airTag) tags.add("FindMy");
            if (customKey) tags.add("Custom Keys");
            return tags;
        }
    }

    public static XossFeaturesInfo parseFeatures(byte[] raw) {
        if (raw == null || raw.length < 28) return null;
        long basic = readUInt64LE(raw, 0);
        int screen = (int) readUInt32LE(raw, 8);
        int nav = (int) readUInt32LE(raw, 12);
        int map = (int) readUInt32LE(raw, 16);
        long sensor = readUInt64LE(raw, 20);
        return new XossFeaturesInfo(basic, screen, nav, map, sensor);
    }

    /**
     * Parsed XOSS flash storage capacity from opcode 0x0A payload ("<remainingKb>/<totalKb>", e.g. "224/8104").
     * Verified against co.xoss SprintHomeModelImpl$2 and XossDeviceHomeUI.setMemoryInfo.
     */
    public static final class StorageInfo {
        public final long remainingKb;
        public final long totalKb;

        public StorageInfo(long remainingKb, long totalKb) {
            this.remainingKb = Math.max(0L, remainingKb);
            this.totalKb = Math.max(1L, totalKb);
        }

        public int usedPercent() {
            long usedKb = Math.max(0L, totalKb - remainingKb);
            int pct = (int) Math.round((usedKb * 100.0) / totalKb);
            return Math.max(0, Math.min(100, pct));
        }

        public double remainingMb() {
            return remainingKb / 1024.0;
        }

        public double totalMb() {
            return totalKb / 1024.0;
        }

        /** Estimated recording hours left using XOSS's exact formula: (remainingKb * 1024) / 30 / 3600. */
        public int remainingHours() {
            return (int) ((remainingKb * 1024L) / 30L / 3600L);
        }
    }

    public static StorageInfo parseStorageCapacity(byte[] payload) {
        if (payload == null || payload.length < 3) return null;
        String s = new String(payload, StandardCharsets.US_ASCII).trim();
        int slash = s.indexOf('/');
        if (slash <= 0 || slash >= s.length() - 1) return null;
        long rem = parseLeadingLong(s.substring(0, slash).trim());
        long tot = parseLeadingLong(s.substring(slash + 1).trim());
        if (rem < 0L || tot <= 0L) return null;
        return new StorageInfo(rem, tot);
    }

    /**
     * Pure-Java representation and safe in-place JSON patcher for XOSS head-unit settings
     * (verified live against XOSS G+ Gen2 N8 settings.json v2.0.0 and co.xoss SGSettingsConstants).
     *
     * Verified enum semantics (SGSettingsConstants):
     *   auto_pause:       0 = On (TYPE_ON),       1 = Off (TYPE_OFF)
     *   backlight:        0 = Auto,               1 = Always On,      2 = Off
     *   keytone:          true = On,              false = Off
     *   unit:             0 = Metric (km),        1 = Imperial (mi)
     *   temperature_unit: 0 = °C,                 1 = °F
     *   time_formatter:   0 = 24h,                1 = 12h
     *   overwrite:        0 = Auto/On,            1 = Off
     */
    public static final class DeviceSettings {
        public final String sourceFileName; // "settings.json" or "Setting.json"
        public final String rawJson;
        public final boolean hasAutoPause;
        public final boolean hasBacklight;
        public final boolean hasKeytone;
        public final boolean hasUnit;
        public final boolean hasTemperatureUnit;
        public final boolean hasTimeFormatter;
        public final boolean hasOverwrite;
        public final boolean hasGpsModel;
        public final boolean hasWheelSize;

        public int autoPause;        // 0 = On, 1 = Off
        public int backlight;        // 0 = Auto, 1 = Always On, 2 = Off
        public boolean keytone;      // true = On, false = Off
        public int unit;             // 0 = Metric, 1 = Imperial
        public int temperatureUnit;  // 0 = °C, 1 = °F
        public int timeFormatter;    // 0 = 24h, 1 = 12h
        public int overwrite;        // 0 = Auto (On), 1 = Off
        public int gpsModel;         // Only present on models with gps_model key
        public int wheelSizeMm;      // Only in legacy settings; on N8 lives in gear_profile.json

        public DeviceSettings(String sourceFileName, String rawJson,
                              boolean hasAutoPause, int autoPause,
                              boolean hasBacklight, int backlight,
                              boolean hasKeytone, boolean keytone,
                              boolean hasUnit, int unit,
                              boolean hasTemperatureUnit, int temperatureUnit,
                              boolean hasTimeFormatter, int timeFormatter,
                              boolean hasOverwrite, int overwrite,
                              boolean hasGpsModel, int gpsModel,
                              boolean hasWheelSize, int wheelSizeMm) {
            this.sourceFileName = sourceFileName;
            this.rawJson = rawJson;
            this.hasAutoPause = hasAutoPause;
            this.autoPause = autoPause;
            this.hasBacklight = hasBacklight;
            this.backlight = backlight;
            this.hasKeytone = hasKeytone;
            this.keytone = keytone;
            this.hasUnit = hasUnit;
            this.unit = unit;
            this.hasTemperatureUnit = hasTemperatureUnit;
            this.temperatureUnit = temperatureUnit;
            this.hasTimeFormatter = hasTimeFormatter;
            this.timeFormatter = timeFormatter;
            this.hasOverwrite = hasOverwrite;
            this.overwrite = overwrite;
            this.hasGpsModel = hasGpsModel;
            this.gpsModel = gpsModel;
            this.hasWheelSize = hasWheelSize;
            this.wheelSizeMm = wheelSizeMm;
        }

        public boolean isAutoPauseOn() { return autoPause == 0; }
        public void setAutoPauseOn(boolean on) { this.autoPause = on ? 0 : 1; }
        public boolean isOverwriteOn() { return overwrite == 0; }
        public void setOverwriteOn(boolean on) { this.overwrite = on ? 0 : 1; }
    }

    public static DeviceSettings parseDeviceSettings(String fileName, String json) {
        if (json == null || json.trim().isEmpty()) return null;
        boolean hasAp = hasJsonKey(json, "auto_pause");
        boolean hasBl = hasJsonKey(json, "backlight");
        boolean hasKt = hasJsonKey(json, "keytone");
        boolean hasUn = hasJsonKey(json, "unit");
        boolean hasTmp = hasJsonKey(json, "temperature_unit");
        boolean hasTf = hasJsonKey(json, "time_formatter");
        boolean hasOw = hasJsonKey(json, "overwrite");
        boolean hasGps = hasJsonKey(json, "gps_model");
        boolean hasWh = hasJsonKey(json, "wheel_size");
        return new DeviceSettings(
                fileName, json,
                hasAp, extractJsonInt(json, "auto_pause", 0),
                hasBl, extractJsonInt(json, "backlight", 0),
                hasKt, extractJsonBool(json, "keytone", true),
                hasUn, extractJsonInt(json, "unit", 0),
                hasTmp, extractJsonInt(json, "temperature_unit", 0),
                hasTf, extractJsonInt(json, "time_formatter", 0),
                hasOw, extractJsonInt(json, "overwrite", 0),
                hasGps, extractJsonInt(json, "gps_model", 0),
                hasWh, extractJsonInt(json, "wheel_size", 0));
    }

    /**
     * Safely updates edited keys inside the original settings JSON while preserving all
     * unknown firmware metadata (sn, device_model, version, language_i18n, lap, etc.).
     */
    public static String patchDeviceSettingsJson(DeviceSettings s) {
        return patchDeviceSettingsJson(s, System.currentTimeMillis() / 1000L);
    }

    public static String patchDeviceSettingsJson(DeviceSettings s, long nowUnixSec) {
        if (s == null) return "{}";
        String out = (s.rawJson == null || s.rawJson.trim().isEmpty())
                ? "{\"settings\":{\"auto_pause\":0,\"backlight\":0,\"keytone\":true,\"unit\":0}}"
                : s.rawJson;
        if (s.hasAutoPause) out = replaceJsonNumber(out, "auto_pause", s.autoPause);
        if (s.hasBacklight) out = replaceJsonNumber(out, "backlight", s.backlight);
        if (s.hasKeytone) out = replaceJsonBool(out, "keytone", s.keytone);
        if (s.hasUnit) out = replaceJsonNumber(out, "unit", s.unit);
        if (s.hasTemperatureUnit) out = replaceJsonNumber(out, "temperature_unit", s.temperatureUnit);
        if (s.hasTimeFormatter) out = replaceJsonNumber(out, "time_formatter", s.timeFormatter);
        if (s.hasOverwrite) out = replaceJsonNumber(out, "overwrite", s.overwrite);
        if (s.hasGpsModel) out = replaceJsonNumber(out, "gps_model", s.gpsModel);
        if (s.hasWheelSize && s.wheelSizeMm > 0) {
            out = replaceJsonNumber(out, "wheel_size", s.wheelSizeMm);
        }
        if (nowUnixSec > 0L && hasJsonKey(out, "update_at")) {
            out = replaceJsonLong(out, "update_at", nowUnixSec);
        }
        return out;
    }

    /**
     * Parsed active bike profile from gear_profile.json on XOSS G+ Gen2 (N8).
     * Example: {"gears":[{"gid":0,"weight":11000,"wheel_size":2096,"activated":true,"name":"Vi","type":"bike"}]}
     */
    public static final class GearProfile {
        public final String rawJson;
        public final String bikeName;
        public final int weightGrams;
        public int wheelSizeMm;

        public GearProfile(String rawJson, String bikeName, int weightGrams, int wheelSizeMm) {
            this.rawJson = rawJson;
            this.bikeName = bikeName == null ? "" : bikeName;
            this.weightGrams = weightGrams;
            this.wheelSizeMm = wheelSizeMm;
        }
    }

    public static GearProfile parseGearProfile(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        int[] range = findActiveGearRange(json);
        String sub = json.substring(range[0], range[1]);
        int wheel = extractJsonInt(sub, "wheel_size", 0);
        int weight = extractJsonInt(sub, "weight", 0);
        String name = extractJsonString(sub, "name", "");
        if (wheel <= 0 && name.isEmpty()) return null;
        return new GearProfile(json, name, weight, wheel);
    }

    public static String patchGearProfileJson(GearProfile g) {
        return patchGearProfileJson(g, System.currentTimeMillis() / 1000L);
    }

    public static String patchGearProfileJson(GearProfile g, long nowUnixSec) {
        if (g == null || g.rawJson == null || g.rawJson.trim().isEmpty()) return "{}";
        String out = g.rawJson;
        if (g.wheelSizeMm > 0) {
            int[] range = findActiveGearRange(out);
            String sub = out.substring(range[0], range[1]);
            if (hasJsonKey(sub, "wheel_size")) {
                String patchedSub = replaceJsonNumber(sub, "wheel_size", g.wheelSizeMm);
                out = out.substring(0, range[0]) + patchedSub + out.substring(range[1]);
            }
        }
        if (nowUnixSec > 0L && hasJsonKey(out, "update_at")) {
            out = replaceJsonLong(out, "update_at", nowUnixSec);
        }
        return out;
    }

    private static int[] findActiveGearRange(String json) {
        int keyIdx = json.indexOf("\"gears\"");
        if (keyIdx < 0) return new int[]{0, json.length()};
        int arrStart = json.indexOf('[', keyIdx);
        if (arrStart < 0) return new int[]{0, json.length()};
        int depth = 0;
        int objStart = -1;
        boolean inQuotes = false;
        int[] firstRange = null;
        for (int i = arrStart + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"' && (i == 0 || json.charAt(i - 1) != '\\')) {
                inQuotes = !inQuotes;
                continue;
            }
            if (inQuotes) continue;
            if (c == ']' && depth == 0) break;
            if (c == '{') {
                if (depth == 0) objStart = i;
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && objStart >= 0) {
                    int[] r = new int[]{objStart, i + 1};
                    if (firstRange == null) firstRange = r;
                    String sub = json.substring(r[0], r[1]);
                    if (extractJsonBool(sub, "activated", false)) {
                        return r;
                    }
                    objStart = -1;
                }
            }
        }
        return firstRange != null ? firstRange : new int[]{0, json.length()};
    }

    /**
     * Parsed rider profile from user_profile.json on XOSS G+ Gen2 (N8).
     */
    public static final class UserProfile {
        public final String userName;
        public final int maxHr;
        public final int lthr;
        public final int ftp;
        public final int alertHr;
        public final int alertSpeed;
        public final int weightGrams;
        public final int heightMm;
        public final int timeZoneSec;

        public UserProfile(String userName, int maxHr, int lthr, int ftp,
                           int alertHr, int alertSpeed, int weightGrams, int heightMm, int timeZoneSec) {
            this.userName = userName == null ? "" : userName;
            this.maxHr = maxHr;
            this.lthr = lthr;
            this.ftp = ftp;
            this.alertHr = alertHr;
            this.alertSpeed = alertSpeed;
            this.weightGrams = weightGrams;
            this.heightMm = heightMm;
            this.timeZoneSec = timeZoneSec;
        }
    }

    public static UserProfile parseUserProfile(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        int maxHr = extractJsonInt(json, "MAXHR", 0);
        int lthr = extractJsonInt(json, "LTHR", 0);
        int ftp = extractJsonInt(json, "FTP", 0);
        int alaHr = extractJsonInt(json, "ALAHR", 0);
        int alaSpd = extractJsonInt(json, "ALASPEED", 0);
        int wt = extractJsonInt(json, "weight", 0);
        int ht = extractJsonInt(json, "height", 0);
        int tz = extractJsonInt(json, "time_zone", 0);
        String nm = extractJsonString(json, "user_name", "");
        if (maxHr <= 0 && lthr <= 0 && ftp <= 0 && nm.isEmpty()) return null;
        return new UserProfile(nm, maxHr, lthr, ftp, alaHr, alaSpd, wt, ht, tz);
    }

    private static boolean hasJsonKey(String json, String key) {
        return json != null && json.contains("\"" + key + "\"");
    }

    private static String extractJsonString(String json, String key, String defVal) {
        String pat = "\"" + key + "\"";
        int idx = json.indexOf(pat);
        if (idx < 0) return defVal;
        int colon = json.indexOf(':', idx + pat.length());
        if (colon < 0) return defVal;
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) return defVal;
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) return defVal;
        return json.substring(q1 + 1, q2);
    }

    private static String replaceJsonLong(String json, String key, long newVal) {
        String pat = "\"" + key + "\"";
        int idx = json.indexOf(pat);
        if (idx < 0) return json;
        int colon = json.indexOf(':', idx + pat.length());
        if (colon < 0) return json;
        int p = colon + 1;
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) p++;
        int start = p;
        if (p < json.length() && json.charAt(p) == '-') p++;
        while (p < json.length() && json.charAt(p) >= '0' && json.charAt(p) <= '9') p++;
        if (p == start) return json;
        return json.substring(0, start) + newVal + json.substring(p);
    }

    private static int extractJsonInt(String json, String key, int defVal) {
        String pat = "\"" + key + "\"";
        int idx = json.indexOf(pat);
        if (idx < 0) return defVal;
        int colon = json.indexOf(':', idx + pat.length());
        if (colon < 0) return defVal;
        int p = colon + 1;
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) p++;
        if (p < json.length() && json.startsWith("true", p)) return 1;
        if (p < json.length() && json.startsWith("false", p)) return 0;
        int start = p;
        if (p < json.length() && json.charAt(p) == '-') p++;
        while (p < json.length() && json.charAt(p) >= '0' && json.charAt(p) <= '9') p++;
        if (p == start || (p == start + 1 && json.charAt(start) == '-')) return defVal;
        try {
            return Integer.parseInt(json.substring(start, p));
        } catch (NumberFormatException e) {
            return defVal;
        }
    }

    private static boolean extractJsonBool(String json, String key, boolean defVal) {
        String pat = "\"" + key + "\"";
        int idx = json.indexOf(pat);
        if (idx < 0) return defVal;
        int colon = json.indexOf(':', idx + pat.length());
        if (colon < 0) return defVal;
        int p = colon + 1;
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) p++;
        if (json.startsWith("true", p)) return true;
        if (json.startsWith("false", p)) return false;
        if (p < json.length() && json.charAt(p) == '1') return true;
        if (p < json.length() && json.charAt(p) == '0') return false;
        return defVal;
    }

    private static String replaceJsonNumber(String json, String key, int newVal) {
        String pat = "\"" + key + "\"";
        int idx = json.indexOf(pat);
        if (idx < 0) return json;
        int colon = json.indexOf(':', idx + pat.length());
        if (colon < 0) return json;
        int p = colon + 1;
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) p++;
        int start = p;
        if (json.startsWith("true", p)) {
            return json.substring(0, start) + (newVal != 0 ? "true" : "false") + json.substring(start + 4);
        }
        if (json.startsWith("false", p)) {
            return json.substring(0, start) + (newVal != 0 ? "true" : "false") + json.substring(start + 5);
        }
        if (p < json.length() && json.charAt(p) == '-') p++;
        while (p < json.length() && json.charAt(p) >= '0' && json.charAt(p) <= '9') p++;
        if (p == start) return json;
        return json.substring(0, start) + newVal + json.substring(p);
    }

    private static String replaceJsonBool(String json, String key, boolean newVal) {
        String pat = "\"" + key + "\"";
        int idx = json.indexOf(pat);
        if (idx < 0) return json;
        int colon = json.indexOf(':', idx + pat.length());
        if (colon < 0) return json;
        int p = colon + 1;
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) p++;
        if (json.startsWith("true", p)) {
            return json.substring(0, p) + (newVal ? "true" : "false") + json.substring(p + 4);
        }
        if (json.startsWith("false", p)) {
            return json.substring(0, p) + (newVal ? "true" : "false") + json.substring(p + 5);
        }
        // Some older firmwares encode keytone as 0/1 integer
        if (p < json.length() && (json.charAt(p) == '0' || json.charAt(p) == '1')) {
            return json.substring(0, p) + (newVal ? "1" : "0") + json.substring(p + 1);
        }
        return json;
    }

    public static final class CommandFrame {
        public final byte opcode;
        public final byte[] payload;
        public final byte checksum;
        public final boolean checksumValid;

        public CommandFrame(byte opcode, byte[] payload, byte checksum, boolean checksumValid) {
            this.opcode = opcode;
            this.payload = payload;
            this.checksum = checksum;
            this.checksumValid = checksumValid;
        }
    }

    public static CommandFrame parseCommand(byte[] raw) {
        if (raw == null || raw.length < 2) {
            return null;
        }
        byte opcode = raw[0];
        int payloadLen = raw.length - 2;
        byte[] payload = new byte[payloadLen];
        int xor = opcode & 0xFF;
        for (int i = 0; i < payloadLen; i++) {
            payload[i] = raw[i + 1];
            xor ^= (raw[i + 1] & 0xFF);
        }
        byte chk = raw[raw.length - 1];
        return new CommandFrame(opcode, payload, chk, (chk & 0xFF) == (xor & 0xFF));
    }

    public static final class YmodemPacket {
        public final byte header;
        public final int seq;
        public final byte[] data;
        public final boolean crcValid;
        public final boolean isEot;

        public YmodemPacket(byte header, int seq, byte[] data, boolean crcValid, boolean isEot) {
            this.header = header;
            this.seq = seq;
            this.data = data;
            this.crcValid = crcValid;
            this.isEot = isEot;
        }
    }

    /**
     * Reassembles fragmented BLE notifications from CHAR_YMODEM_RECV (6e400003) into
     * complete YMODEM SOH (133B), STX (1029B), or single-byte EOT (0x04) packets.
     */
    public static final class YmodemPacketAssembler {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream(1040);
        private int expectedSize = 0;

        public void reset() {
            buf.reset();
            expectedSize = 0;
        }

        /**
         * Feeds one BLE notification chunk and returns any completed packets (usually 0 or 1).
         */
        public List<YmodemPacket> feed(byte[] chunk) {
            List<YmodemPacket> out = new ArrayList<>();
            if (chunk == null || chunk.length == 0) {
                return out;
            }
            int pos = 0;
            while (pos < chunk.length) {
                if (expectedSize == 0) {
                    byte hdr = chunk[pos];
                    if (hdr == YM_EOT) {
                        out.add(new YmodemPacket(YM_EOT, 0, new byte[0], true, true));
                        pos++;
                        continue;
                    } else if (hdr == YM_SOH) {
                        expectedSize = 133;
                        buf.reset();
                    } else if (hdr == YM_STX) {
                        expectedSize = 1029;
                        buf.reset();
                    } else if (hdr == YM_CAN) {
                        out.add(new YmodemPacket(YM_CAN, 0, new byte[0], true, false));
                        pos++;
                        continue;
                    } else {
                        // Skip stray leading byte
                        pos++;
                        continue;
                    }
                }
                int need = expectedSize - buf.size();
                int take = Math.min(need, chunk.length - pos);
                buf.write(chunk, pos, take);
                pos += take;

                if (buf.size() >= expectedSize) {
                    byte[] pkt = buf.toByteArray();
                    buf.reset();
                    expectedSize = 0;
                    out.add(decodePacket(pkt));
                }
            }
            return out;
        }

        private static YmodemPacket decodePacket(byte[] pkt) {
            byte hdr = pkt[0];
            int seq = pkt[1] & 0xFF;
            int invSeq = pkt[2] & 0xFF;
            int payloadLen = (hdr == YM_STX) ? 1024 : 128;
            byte[] payload = new byte[payloadLen];
            System.arraycopy(pkt, 3, payload, 0, payloadLen);

            int computedCrc = crc16(payload, 0, payloadLen);
            // Verified against co.xoss rj.a.d: 2-byte CRC trailer is BIG-ENDIAN!
            int rxHi = pkt[3 + payloadLen] & 0xFF;
            int rxLo = pkt[4 + payloadLen] & 0xFF;
            int rxCrc = (rxHi << 8) | rxLo;

            boolean seqOk = ((seq + invSeq) & 0xFF) == 0xFF;
            boolean crcOk = seqOk && (rxCrc == computedCrc);
            return new YmodemPacket(hdr, seq, payload, crcOk, false);
        }
    }

    public static final class HeaderInfo {
        public final String fileName;
        public final long fileSize;

        public HeaderInfo(String fileName, long fileSize) {
            this.fileName = fileName;
            this.fileSize = fileSize;
        }
    }

    /**
     * Parses YMODEM Block 0 header payload.
     * Supports BOTH XOSS space-separated format ("workouts.json 1234\0...")
     * and standard YMODEM null-separated format ("workouts.json\01234\0...").
     */
    public static HeaderInfo parseHeaderBlock0(byte[] payload) {
        if (payload == null || payload.length == 0) {
            return null;
        }
        boolean anyNonZero = false;
        for (byte b : payload) {
            if (b != 0) {
                anyNonZero = true;
                break;
            }
        }
        if (!anyNonZero) {
            return null; // Empty termination packet
        }

        // Check for standard null-separated "filename\0size\0"
        int firstZero = -1;
        for (int i = 0; i < payload.length; i++) {
            if (payload[i] == 0) {
                firstZero = i;
                break;
            }
        }
        String firstPart = firstZero > 0
                ? new String(payload, 0, firstZero, StandardCharsets.ISO_8859_1).trim()
                : new String(payload, StandardCharsets.ISO_8859_1).trim();

        // Format A (XOSS verified in vk.d.b): "filename size" separated by space
        int sp = firstPart.indexOf(' ');
        if (sp > 0) {
            String name = firstPart.substring(0, sp).trim();
            String rest = firstPart.substring(sp + 1).trim();
            int sp2 = rest.indexOf(' ');
            String sizeStr = sp2 > 0 ? rest.substring(0, sp2) : rest;
            long size = parseLeadingLong(sizeStr);
            if (!name.isEmpty() && size >= 0) {
                return new HeaderInfo(name, size);
            }
        }

        // Format B (standard YMODEM): "filename\0size..."
        if (firstZero > 0 && firstZero + 1 < payload.length) {
            int secondZero = firstZero + 1;
            while (secondZero < payload.length && payload[secondZero] != 0) {
                secondZero++;
            }
            String sizeToken = new String(payload, firstZero + 1, secondZero - (firstZero + 1), StandardCharsets.ISO_8859_1).trim();
            int sp2 = sizeToken.indexOf(' ');
            if (sp2 > 0) {
                sizeToken = sizeToken.substring(0, sp2);
            }
            long size = parseLeadingLong(sizeToken);
            if (!firstPart.isEmpty() && size >= 0) {
                return new HeaderInfo(firstPart, size);
            }
        }
        return null;
    }

    private static long parseLeadingLong(String s) {
        if (s == null || s.isEmpty()) return -1L;
        int end = 0;
        while (end < s.length() && s.charAt(end) >= '0' && s.charAt(end) <= '9') {
            end++;
        }
        if (end == 0) return -1L;
        try {
            return Long.parseLong(s.substring(0, end));
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    public static final class WorkoutEntry {
        public final String fileName;
        public final long size;
        public final int state;

        public WorkoutEntry(String fileName, long size, int state) {
            this.fileName = fileName;
            this.size = size;
            this.state = state;
        }

        public String syncKey() {
            return fileName + ":" + size;
        }
    }

    /**
     * Parses XOSS G+ Gen2 workouts.json (verified against WorkoutStruct$Companion.fromWorkoutList):
     * {"workouts": [[id, size, state], ...]} where id may be numeric or quoted string.
     * Appends ".fit" when absent and skips entries with size <= 0.
     */
    public static List<WorkoutEntry> parseWorkoutsJson(String json) {
        List<WorkoutEntry> out = new ArrayList<>();
        if (json == null || json.isEmpty()) {
            return out;
        }
        int keyIdx = json.indexOf("\"workouts\"");
        if (keyIdx < 0) {
            return out;
        }
        int arrStart = json.indexOf('[', keyIdx);
        if (arrStart < 0) {
            return out;
        }

        // Scan nested [id, size, state] arrays inside "workouts": [...]
        int depth = 0;
        int itemStart = -1;
        boolean inQuotes = false;
        for (int i = arrStart; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"' && (i == 0 || json.charAt(i - 1) != '\\')) {
                inQuotes = !inQuotes;
                continue;
            }
            if (inQuotes) continue;
            if (c == '[') {
                depth++;
                if (depth == 2) {
                    itemStart = i + 1;
                }
            } else if (c == ']') {
                if (depth == 2 && itemStart >= 0) {
                    String inner = json.substring(itemStart, i).trim();
                    WorkoutEntry e = parseWorkoutTuple(inner);
                    if (e != null) {
                        out.add(e);
                    }
                    itemStart = -1;
                }
                depth--;
                if (depth == 0) {
                    break;
                }
            }
        }
        return out;
    }

    private static WorkoutEntry parseWorkoutTuple(String inner) {
        String[] parts = inner.split(",");
        if (parts.length < 2) {
            return null;
        }
        String rawId = parts[0].trim();
        if (rawId.length() >= 2 && rawId.startsWith("\"") && rawId.endsWith("\"")) {
            rawId = rawId.substring(1, rawId.length() - 1).trim();
        }
        if (rawId.isEmpty()) {
            return null;
        }
        long size = parseLeadingLong(parts[1].trim());
        if (size <= 0) {
            return null;
        }
        int state = 0;
        if (parts.length >= 3) {
            long st = parseLeadingLong(parts[2].trim());
            if (st >= 0) state = (int) st;
        }
        String fileName = rawId.toLowerCase(Locale.US).endsWith(".fit") ? rawId : (rawId + ".fit");
        return new WorkoutEntry(fileName, size, state);
    }

    /**
     * Parses legacy XOSS filelist.txt (space-separated lines: "<filename> <size> ...").
     */
    public static List<WorkoutEntry> parseFilelistTxt(String text) {
        List<WorkoutEntry> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        String[] lines = text.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            String[] toks = line.split("\\s+");
            if (toks.length < 2) continue;
            String name = toks[0].trim();
            long size = parseLeadingLong(toks[1].trim());
            if (!name.isEmpty() && name.toLowerCase(Locale.US).endsWith(".fit") && size > 0) {
                out.add(new WorkoutEntry(name, size, 0));
            }
        }
        return out;
    }

    /**
     * Quick heuristic to identify XOSS / compatible bike computers by advertised name.
     */
    public static boolean looksLikeXossDevice(String name) {
        if (name == null) return false;
        String u = name.toUpperCase(Locale.US).trim();
        return u.startsWith("XOSS") || u.startsWith("G+") || u.startsWith("G2")
                || u.startsWith("G N8") || u.contains("XOSS") || u.startsWith("CYCPLUS");
    }

    /**
     * Validates that downloaded bytes begin with a genuine Garmin FIT header ("...FIT").
     */
    public static boolean looksLikeValidFit(byte[] bytes) {
        return bytes != null && bytes.length >= 16
                && bytes[8] == '.' && bytes[9] == 'F' && bytes[10] == 'I' && bytes[11] == 'T';
    }

    /**
     * Parses XOSS workout filename timestamps ("yyyyMMddHHmmss.fit", e.g. "20261110195425.fit")
     * into epoch milliseconds in the local timezone (returns 0 if filename is not timestamped).
     */
    public static long parseWorkoutTimestampMs(String fileName) {
        if (fileName == null) return 0L;
        String base = fileName.trim();
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) base = base.substring(slash + 1);
        int dot = base.indexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        if (base.length() < 14) return 0L;
        for (int i = 0; i < 14; i++) {
            char c = base.charAt(i);
            if (c < '0' || c > '9') return 0L;
        }
        try {
            int y = Integer.parseInt(base.substring(0, 4));
            int mo = Integer.parseInt(base.substring(4, 6));
            int d = Integer.parseInt(base.substring(6, 8));
            int h = Integer.parseInt(base.substring(8, 10));
            int mi = Integer.parseInt(base.substring(10, 12));
            int s = Integer.parseInt(base.substring(12, 14));
            if (y < 2015 || y > 2100 || mo < 1 || mo > 12 || d < 1 || d > 31) return 0L;
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.set(y, mo - 1, d, h, mi, s);
            cal.set(java.util.Calendar.MILLISECOND, 0);
            return cal.getTimeInMillis();
        } catch (Exception e) {
            return 0L;
        }
    }
}
