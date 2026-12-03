package com.yingsheng.hayloufun.hr;

import java.util.Locale;
import java.util.UUID;

/**
 * Pure-Java BLE Heart Rate (0x180D / 0x2A37) and Watch 4S MoYoung (0xFEEA / cmd 0x68)
 * packet encoder/decoder for the S24 Live Heart Rate Bridge.
 *
 * Verified directly against Haylou Watch 4S firmware ATT database and Haylou Fun v4.0.8
 * (com.crrepa.m.a.m1 / O1 and com.crrepa.f.q0.a(Z)).
 * Zero android.* dependencies for standalone JVM unit testing.
 */
public final class BleHrProtocol {

    // Standard Bluetooth SIG Heart Rate Service (exposed by Watch 4S AND hosted by S24 GATT Server)
    public static final UUID UUID_HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_HR_MEASUREMENT = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_BODY_SENSOR_LOCATION = UUID.fromString("00002a38-0000-1000-8000-00805f9b34fb");

    // Standard Bluetooth SIG Battery & Device Information Services (for bike computer compatibility)
    public static final UUID UUID_BATTERY_SERVICE = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_BATTERY_LEVEL = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_DEVICE_INFO_SERVICE = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_MANUFACTURER_NAME = UUID.fromString("00002a29-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_MODEL_NUMBER = UUID.fromString("00002a24-0000-1000-8000-00805f9b34fb");

    // Client Characteristic Configuration Descriptor (CCCD)
    public static final UUID UUID_CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    // Watch 4S MoYoung / CRREPA proprietary service (used only if 0x2A37 needs cmd 0x68 wake-up)
    public static final UUID UUID_MOYOUNG_SERVICE = UUID.fromString("0000feea-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_MOYOUNG_RX1 = UUID.fromString("0000fee1-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_MOYOUNG_TX = UUID.fromString("0000fee2-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_MOYOUNG_RX3 = UUID.fromString("0000fee3-0000-1000-8000-00805f9b34fb");

    // Bluetooth SIG Body Sensor Location = 0x02 (Wrist)
    public static final byte BODY_SENSOR_LOCATION_WRIST = 0x02;

    // Watch 4S dynamic heart rate measurement command (com.crrepa.f.q0.a(Z) -> cmd 0x68)
    public static final int MOYOUNG_CMD_DYNAMIC_HR = 0x68;
    public static final int MOYOUNG_CMD_ONCE_HR = 0x6D;

    public static final int MIN_VALID_BPM = 25;
    public static final int MAX_VALID_BPM = 240;

    private BleHrProtocol() {}

    /**
     * Decodes a standard Bluetooth SIG 0x2A37 Heart Rate Measurement notification.
     * Supports both 8-bit (flags bit 0 == 0) and 16-bit (flags bit 0 == 1) BPM values.
     * Returns BPM in [MIN_VALID_BPM, MAX_VALID_BPM], or -1 if invalid / no reading.
     */
    public static int parseHeartRateMeasurement(byte[] data) {
        if (data == null || data.length < 2) {
            return -1;
        }
        int flags = data[0] & 0xFF;
        boolean is16Bit = (flags & 0x01) != 0;
        int bpm;
        if (is16Bit) {
            if (data.length < 3) return -1;
            bpm = (data[1] & 0xFF) | ((data[2] & 0xFF) << 8);
        } else {
            bpm = data[1] & 0xFF;
        }
        if (bpm < MIN_VALID_BPM || bpm > MAX_VALID_BPM) {
            return -1;
        }
        return bpm;
    }

    /**
     * Encodes a standard Bluetooth SIG 0x2A37 Heart Rate Measurement notification payload
     * for bike computers (XOSS G+ Gen2, Garmin, Wahoo, Zwift, etc.).
     *
     * Flags bits:
     *   bit 0 = 0 (UINT8 BPM) or 1 (UINT16 BPM if > 255)
     *   bit 1 = sensor contact detected (1 when contactDetected && valid bpm)
     *   bit 2 = sensor contact feature supported (1)
     */
    public static byte[] encodeHeartRateMeasurement(int bpm, boolean contactDetected) {
        boolean valid = contactDetected && bpm >= MIN_VALID_BPM && bpm <= MAX_VALID_BPM;
        if (!valid) {
            // Contact supported, NOT detected, 0 bpm -> bike computer shows "--" cleanly
            return new byte[]{0x04, 0x00};
        }
        if (bpm <= 255) {
            return new byte[]{0x06, (byte) (bpm & 0xFF)};
        }
        return new byte[]{0x07, (byte) (bpm & 0xFF), (byte) ((bpm >>> 8) & 0xFF)};
    }

    /**
     * Builds the exact Watch 4S FE EA command frame for com.crrepa.f.q0.a(boolean start)
     * (startMeasureDynamicRate / stopMeasureDynamicRtae):
     *   start=true  -> FE EA 20 06 68 00 (or 0x10 at byte 2 when MTU == 20)
     *   start=false -> FE EA 20 06 68 FF
     */
    public static byte[] buildMoYoungDynamicHrCommand(boolean start, boolean mtu20) {
        byte modeByte = mtu20 ? (byte) 0x10 : (byte) 0x20;
        byte arg = start ? (byte) 0x00 : (byte) 0xFF;
        return new byte[]{
                (byte) 0xFE,
                (byte) 0xEA,
                modeByte,
                0x06,
                (byte) MOYOUNG_CMD_DYNAMIC_HR,
                arg
        };
    }

    /**
     * Parses a Watch 4S FE EA notification arriving on 0xFEE1 / 0xFEE3 for live HR frames
     * (cmd 0x68 or 0x6D, matching com.crrepa.m.a.O1 + com.crrepa.j.u.h).
     * Returns BPM in [MIN_VALID_BPM, MAX_VALID_BPM], or -1 if not a live HR sample.
     */
    public static int parseMoYoungLiveHrPacket(byte[] frame) {
        if (frame == null || frame.length < 6) {
            return -1;
        }
        if ((frame[0] & 0xFF) != 0xFE || (frame[1] & 0xFF) != 0xEA) {
            return -1;
        }
        int cmd = frame[4] & 0xFF;
        if (cmd != MOYOUNG_CMD_DYNAMIC_HR && cmd != MOYOUNG_CMD_ONCE_HR) {
            return -1;
        }
        int payloadLen = frame.length - 5;
        if (payloadLen <= 0) {
            return -1;
        }
        // Per com.crrepa.m.a.O1: 2-byte ack where payload[1] == 1 is NOT a BPM measurement
        if (payloadLen == 2 && (frame[6] & 0xFF) == 1) {
            return -1;
        }
        int bpm = frame[5] & 0xFF;
        if (bpm < MIN_VALID_BPM || bpm > MAX_VALID_BPM) {
            return -1;
        }
        return bpm;
    }

    /**
     * Heuristic check for identifying a Haylou Watch 4S (or MoYoung watch) in bonded/connected devices.
     */
    public static boolean looksLikeWatch4S(String deviceName) {
        if (deviceName == null) return false;
        String lower = deviceName.trim().toLowerCase(Locale.US);
        return lower.contains("haylou")
                || lower.contains("watch 4s")
                || lower.contains("watch4s")
                || lower.contains("ls26")
                || lower.contains("moyoung");
    }
}
