package com.yingsheng.hayloufun.hr;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Direct BLE GATT + YMODEM client for XOSS G+ Gen2 (and compatible XOSS units).
 * Runs synchronously on a worker thread, never deletes files from the bike computer,
 * and aborts cleanly if the unit is actively recording (STATE_MOTION / STATE_NOT_IDLE).
 */
public final class XossBleClient {

    private static final String TAG = "XossBleClient";
    private static final long CONNECT_TIMEOUT_MS = 9_000L;
    private static final long GATT_OP_TIMEOUT_MS = 5_000L;
    private static final long CMD_TIMEOUT_MS = 5_500L;
    private static final long PACKET_TIMEOUT_MS = 5_000L;
    private static final int MAX_NEW_PER_SYNC = 5;

    public interface ProgressListener {
        void onProgress(String message);
        default void onTransferProgress(String fileName, int percent, int bytesDone, int totalBytes) {}
    }

    public static final class SyncResult {
        public final boolean connected;
        public final boolean deviceBusy;
        public final int totalOnDevice;
        public final int downloadedCount;
        public final List<File> downloadedFiles;
        public final String message;

        public SyncResult(boolean connected, boolean deviceBusy, int totalOnDevice,
                          int downloadedCount, List<File> downloadedFiles, String message) {
            this.connected = connected;
            this.deviceBusy = deviceBusy;
            this.totalOnDevice = totalOnDevice;
            this.downloadedCount = downloadedCount;
            this.downloadedFiles = downloadedFiles;
            this.message = message;
        }
    }

    public static final class OpResult {
        public final boolean success;
        public final boolean connected;
        public final String message;
        public final long extraLong;

        public OpResult(boolean success, boolean connected, String message) {
            this(success, connected, message, 0L);
        }

        public OpResult(boolean success, boolean connected, String message, long extraLong) {
            this.success = success;
            this.connected = connected;
            this.message = message;
            this.extraLong = extraLong;
        }
    }

    public static final class HeadUnitInfo {
        public final boolean connected;
        public final boolean deviceBusy;
        public final int batteryPct;
        public final String modelNumber;
        public final String serialNumber;
        public final String hardwareRev;
        public final String firmwareRev;
        public final XossProtocol.StorageInfo storage;
        public final long ephemerisExpireSec;
        public final XossProtocol.XossFeaturesInfo features;
        public final XossProtocol.DeviceSettings settings;
        public final XossProtocol.GearProfile gearProfile;
        public final XossProtocol.UserProfile userProfile;
        public final String message;

        public HeadUnitInfo(boolean connected, boolean deviceBusy, int batteryPct,
                            String modelNumber, String serialNumber, String hardwareRev, String firmwareRev,
                            XossProtocol.StorageInfo storage, long ephemerisExpireSec,
                            XossProtocol.XossFeaturesInfo features,
                            XossProtocol.DeviceSettings settings,
                            XossProtocol.GearProfile gearProfile,
                            XossProtocol.UserProfile userProfile,
                            String message) {
            this.connected = connected;
            this.deviceBusy = deviceBusy;
            this.batteryPct = batteryPct;
            this.modelNumber = modelNumber == null ? "" : modelNumber;
            this.serialNumber = serialNumber == null ? "" : serialNumber;
            this.hardwareRev = hardwareRev == null ? "" : hardwareRev;
            this.firmwareRev = firmwareRev == null ? "" : firmwareRev;
            this.storage = storage;
            this.ephemerisExpireSec = ephemerisExpireSec;
            this.features = features;
            this.settings = settings;
            this.gearProfile = gearProfile;
            this.userProfile = userProfile;
            this.message = message;
        }

        public static HeadUnitInfo error(boolean connected, boolean deviceBusy, int batteryPct, String message) {
            return new HeadUnitInfo(connected, deviceBusy, batteryPct,
                    "", "", "", "", null, 0L, null, null, null, null, message);
        }
    }

    private final Context ctx;
    private final ProgressListener listener;

    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic cmdChar;
    private BluetoothGattCharacteristic ymSendChar;
    private BluetoothGattCharacteristic ymRecvChar;
    private BluetoothGattCharacteristic featuresChar;
    private BluetoothGattCharacteristic statusChar;

    private final XossProtocol.YmodemPacketAssembler assembler = new XossProtocol.YmodemPacketAssembler();
    private final LinkedBlockingQueue<XossProtocol.CommandFrame> cmdQueue = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<XossProtocol.YmodemPacket> ymQueue = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<Byte> ymCtrlQueue = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<byte[]> readQueue = new LinkedBlockingQueue<>();

    private volatile CountDownLatch connectLatch;
    private volatile CountDownLatch servicesLatch;
    private volatile CountDownLatch mtuLatch;
    private volatile CountDownLatch descriptorLatch;
    private volatile CountDownLatch writeLatch;
    private volatile boolean isConnected = false;
    private volatile boolean servicesOk = false;
    private volatile boolean writeOk = false;
    private volatile boolean uploadMode = false;
    private volatile int negotiatedMtu = 23;

    public XossBleClient(Context ctx, ProgressListener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    private void emit(String msg) {
        Log.i(TAG, msg);
        if (listener != null) listener.onProgress(msg);
    }

    public SyncResult syncNewRides(String macAddress, boolean downloadAll) {
        List<File> downloaded = new ArrayList<>();
        if (macAddress == null || macAddress.trim().isEmpty()) {
            return new SyncResult(false, false, 0, 0, downloaded, "No XOSS device paired.");
        }
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            return new SyncResult(false, false, 0, 0, downloaded, "Bluetooth is off.");
        }

        try {
            BluetoothDevice device = adapter.getRemoteDevice(macAddress.trim().toUpperCase(Locale.US));
            emit("Connecting to " + XossSyncStore.getPairedName(ctx) + "...");
            if (!connectAndSetup(device)) {
                return new SyncResult(false, false, 0, 0, downloaded,
                        "Could not reach XOSS G+ Gen2 (make sure unit is powered on).");
            }

            // 1. Check whether XOSS is actively recording so we never interrupt a live ride
            if (isActivelyRecording()) {
                return new SyncResult(true, true, 0, 0, downloaded,
                        "XOSS is actively recording a ride — will sync after you stop & save.");
            }

            // Switch to high-priority BLE link ONLY after confirming device is idle (saves radio power)
            try {
                if (gatt != null) gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
            } catch (Throwable ignored) {}

            // 2. Download workout list (workouts.json on Gen2; fallback to filelist.txt)
            emit("Reading workout list from XOSS...");
            List<XossProtocol.WorkoutEntry> entries = fetchWorkoutList();
            if (entries == null) {
                return new SyncResult(true, false, 0, 0, downloaded,
                        "Connected, but could not read workouts.json / filelist.txt.");
            }
            if (entries.isEmpty()) {
                return new SyncResult(true, false, 0, 0, downloaded, "Connected — no rides on XOSS yet.");
            }

            // Order newest-first (filenames are timestamp-sorted ascending on XOSS)
            Collections.reverse(entries);

            // First-time baseline: mark OLD pre-existing rides (> 12h before pairing) as already synced,
            // while still downloading any recent ride recorded within the last 12h (so a ride you just
            // finished before pairing/syncing loads immediately instead of getting skipped!).
            long sinceMs = XossSyncStore.getSyncSinceMs(ctx);
            if (!downloadAll && !XossSyncStore.isBaselineDone(ctx)) {
                long cutoffMs = sinceMs > 0L ? sinceMs : (System.currentTimeMillis() - 12L * 3600_000L);
                List<XossProtocol.WorkoutEntry> oldEntries = new ArrayList<>();
                for (XossProtocol.WorkoutEntry e : entries) {
                    long rideTsMs = XossProtocol.parseWorkoutTimestampMs(e.fileName);
                    if (rideTsMs > 0L && rideTsMs < cutoffMs) {
                        oldEntries.add(e);
                    }
                }
                if (!oldEntries.isEmpty()) {
                    XossSyncStore.markSyncedKeys(ctx, oldEntries);
                }
                XossSyncStore.setBaselineDone(ctx, true);
                if (oldEntries.size() == entries.size()) {
                    String bMsg = String.format(Locale.US,
                            "Baselined %d older ride(s) on XOSS — any new ride will sync automatically.",
                            oldEntries.size());
                    Log.i(TAG, bMsg);
                    return new SyncResult(true, false, entries.size(), 0, downloaded, bMsg);
                }
                Log.i(TAG, "First-sync baseline skipped " + oldEntries.size()
                        + " older ride(s) and kept " + (entries.size() - oldEntries.size()) + " recent ride(s).");
            }

            Set<String> synced = XossSyncStore.getSyncedKeys(ctx);
            List<XossProtocol.WorkoutEntry> todo = new ArrayList<>();
            for (XossProtocol.WorkoutEntry e : entries) {
                if (synced.contains(e.syncKey())) {
                    continue;
                }
                if (!downloadAll && sinceMs > 0L) {
                    long rideTsMs = XossProtocol.parseWorkoutTimestampMs(e.fileName);
                    if (rideTsMs > 0L && rideTsMs < sinceMs) {
                        // Old ride recorded before setup/baseline — record as skipped so we never pull it
                        XossSyncStore.markSyncedKey(ctx, e.syncKey());
                        continue;
                    }
                }
                todo.add(e);
                if (!downloadAll && todo.size() >= MAX_NEW_PER_SYNC) {
                    break;
                }
            }

            if (todo.isEmpty()) {
                return new SyncResult(true, false, entries.size(), 0, downloaded,
                        "Up to date (" + entries.size() + " rides on XOSS already synced).");
            }

            // 3. Download each new .fit file (non-destructive; original remains on XOSS)
            int idx = 0;
            for (XossProtocol.WorkoutEntry entry : todo) {
                idx++;
                emit(String.format(Locale.US, "Downloading %s (%d/%d, %d KB)...",
                        entry.fileName, idx, todo.size(), Math.max(1L, entry.size / 1024L)));
                byte[] fitBytes = downloadFile(entry.fileName);
                if (fitBytes != null && XossProtocol.looksLikeValidFit(fitBytes)) {
                    File saved = XossSyncStore.savePendingFit(ctx, entry.fileName, fitBytes);
                    XossSyncStore.markSyncedKey(ctx, entry.syncKey());
                    downloaded.add(saved);
                    Log.i(TAG, "Downloaded valid FIT: " + entry.fileName + " (" + fitBytes.length + " B)");
                } else {
                    Log.w(TAG, "Skipping invalid/incomplete FIT download: " + entry.fileName);
                }
            }

            String msg = downloaded.isEmpty()
                    ? "Connected, but download failed — keep XOSS awake and retry."
                    : String.format(Locale.US, "Pulled %d new ride(s) from XOSS G+ Gen2.", downloaded.size());
            return new SyncResult(true, false, entries.size(), downloaded.size(), downloaded, msg);
        } catch (SecurityException se) {
            return new SyncResult(false, false, 0, downloaded.size(), downloaded,
                    "Bluetooth permission missing — grant Nearby Devices permission.");
        } catch (Exception e) {
            Log.w(TAG, "BLE sync error: " + e.getMessage(), e);
            return new SyncResult(isConnected, false, 0, downloaded.size(), downloaded,
                    "Sync error: " + e.getMessage());
        } finally {
            closeGatt();
        }
    }

    private boolean connectAndSetup(BluetoothDevice device) throws Exception {
        connectLatch = new CountDownLatch(1);
        servicesLatch = new CountDownLatch(1);
        isConnected = false;
        servicesOk = false;
        negotiatedMtu = 23;

        gatt = device.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) return false;

        if (!connectLatch.await(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS) || !isConnected) {
            return false;
        }

        // Negotiate larger MTU (247/512) for fast YMODEM transfers; non-fatal if ignored
        mtuLatch = new CountDownLatch(1);
        if (gatt.requestMtu(512)) {
            mtuLatch.await(1500, TimeUnit.MILLISECONDS);
        }

        if (!gatt.discoverServices()) return false;
        if (!servicesLatch.await(GATT_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS) || !servicesOk) {
            return false;
        }

        android.bluetooth.BluetoothGattService svc = gatt.getService(XossProtocol.SERVICE_XOSS);
        if (svc == null) {
            Log.w(TAG, "XOSS service 6e400001 not found on device");
            return false;
        }
        cmdChar = svc.getCharacteristic(XossProtocol.CHAR_CMD);
        ymSendChar = svc.getCharacteristic(XossProtocol.CHAR_YMODEM_SEND);
        ymRecvChar = svc.getCharacteristic(XossProtocol.CHAR_YMODEM_RECV);
        featuresChar = svc.getCharacteristic(XossProtocol.CHAR_FEATURES);
        statusChar = svc.getCharacteristic(XossProtocol.CHAR_MACHINE_STATUS);
        if (cmdChar == null || ymSendChar == null || ymRecvChar == null) {
            Log.w(TAG, "Missing required XOSS characteristics (cmd/send/recv)");
            return false;
        }

        // Enable notifications sequentially (never race two writeDescriptor calls on Android BLE)
        if (!enableNotifications(cmdChar)) return false;
        if (!enableNotifications(ymRecvChar)) return false;
        Thread.sleep(150);

        // Opportunistically read standard BLE Battery Service (0x180F / 0x2A19) if exposed
        readBatteryLevelQuietly();
        return true;
    }

    private void readBatteryLevelQuietly() {
        try {
            if (gatt == null) return;
            android.bluetooth.BluetoothGattService batSvc = gatt.getService(XossProtocol.SERVICE_BATTERY);
            if (batSvc == null) return;
            BluetoothGattCharacteristic batChar = batSvc.getCharacteristic(XossProtocol.CHAR_BATTERY_LEVEL);
            if (batChar == null) return;
            readQueue.clear();
            if (gatt.readCharacteristic(batChar)) {
                byte[] val = readQueue.poll(1200, TimeUnit.MILLISECONDS);
                if (val != null && val.length > 0) {
                    int pct = val[0] & 0xFF;
                    if (pct >= 0 && pct <= 100) {
                        XossSyncStore.saveDeviceBattery(ctx, pct);
                        Log.i(TAG, "Read XOSS G+ Gen2 battery level: " + pct + "%");
                        if (pct > 0 && pct <= 20) {
                            XossSyncStore.postLowBatteryNotification(ctx, pct);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.d(TAG, "Battery level read skipped: " + t.getMessage());
        }
    }

    private boolean isActivelyRecording() {
        try {
            cmdQueue.clear();
            if (writeChar(cmdChar, XossProtocol.buildRequestStateCommand())) {
                XossProtocol.CommandFrame rsp = cmdQueue.poll(1800, TimeUnit.MILLISECONDS);
                if (rsp != null && (rsp.opcode == XossProtocol.STATE_MOTION || rsp.opcode == XossProtocol.STATE_NOT_IDLE)) {
                    return true;
                }
            }
            if (statusChar != null) {
                readQueue.clear();
                if (gatt.readCharacteristic(statusChar)) {
                    byte[] val = readQueue.poll(1500, TimeUnit.MILLISECONDS);
                    if (val != null && val.length > 0 && val[0] == XossProtocol.STATE_MOTION) {
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Status pre-check skipped: " + e.getMessage());
        }
        return false;
    }

    private List<XossProtocol.WorkoutEntry> fetchWorkoutList() throws Exception {
        byte[] jsonBytes = downloadFile(XossProtocol.FILE_WORKOUTS_JSON);
        if (jsonBytes != null && jsonBytes.length > 0) {
            String json = new String(jsonBytes, StandardCharsets.UTF_8);
            List<XossProtocol.WorkoutEntry> parsed = XossProtocol.parseWorkoutsJson(json);
            if (!parsed.isEmpty() || json.contains("\"workouts\"")) {
                return parsed;
            }
        }
        byte[] txtBytes = downloadFile(XossProtocol.FILE_WORKOUTS_LEGACY);
        if (txtBytes != null && txtBytes.length > 0) {
            String txt = new String(txtBytes, StandardCharsets.UTF_8);
            return XossProtocol.parseFilelistTxt(txt);
        }
        return null;
    }

    /**
     * Downloads a single file from XOSS G+ Gen2 using the exact co.xoss YMODEM flow:
     *   1. Write CMD_GET_FILE(filename) to CHAR_CMD -> expect STATE_POSTING (0x06)
     *   2. Write 'C' (0x43) to CHAR_YMODEM_SEND -> receive Block 0 (filename + size)
     *   3. Write ACK (0x06), then second 'C' (0x43) -> receive data blocks until fileSize bytes
     *   4. Receive 1st EOT -> write NAK -> receive 2nd EOT -> write ACK
     *   5. Wait briefly for STATE_IDLE on CHAR_CMD
     */
    private byte[] downloadFile(String fileName) throws Exception {
        cmdQueue.clear();
        ymQueue.clear();
        assembler.reset();

        if (!writeChar(cmdChar, XossProtocol.buildGetFileCommand(fileName))) {
            return null;
        }
        XossProtocol.CommandFrame rsp = cmdQueue.poll(CMD_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        if (rsp == null) {
            Log.w(TAG, "Timeout waiting for STATE_POSTING for " + fileName);
            return null;
        }
        if (rsp.opcode == XossProtocol.STATE_FILE_NOT_FOUND) {
            Log.i(TAG, "File not found on XOSS: " + fileName);
            return null;
        }
        if (rsp.opcode != XossProtocol.STATE_POSTING) {
            Log.w(TAG, String.format(Locale.US, "Unexpected CMD reply 0x%02X for %s", rsp.opcode & 0xFF, fileName));
            return null;
        }

        // Request Block 0 with 'C'
        if (!writeYmByte(XossProtocol.YM_C)) return null;

        XossProtocol.HeaderInfo hdr = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            XossProtocol.YmodemPacket p0 = ymQueue.poll(PACKET_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (p0 == null || !p0.crcValid || p0.isEot) {
                writeYmByte(XossProtocol.YM_NAK);
                continue;
            }
            hdr = XossProtocol.parseHeaderBlock0(p0.data);
            if (hdr != null) {
                writeYmByte(XossProtocol.YM_ACK);
                break;
            }
            writeYmByte(XossProtocol.YM_NAK);
        }
        if (hdr == null) {
            safeAbort();
            return null;
        }

        // Send second 'C' to start data stream (verified in co.xoss XossYmodem.a)
        if (!writeYmByte(XossProtocol.YM_C)) {
            safeAbort();
            return null;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(256L, Math.min(hdr.fileSize, 4_000_000L)));
        int expectedSeq = 1;
        int retries = 0;
        int lastEmittedPct = -1;
        boolean trackPct = fileName != null && fileName.toLowerCase(Locale.US).endsWith(".fit") && hdr.fileSize > 0;
        if (trackPct && listener != null) {
            listener.onTransferProgress(fileName, 0, 0, (int) hdr.fileSize);
        }

        while (out.size() < hdr.fileSize) {
            XossProtocol.YmodemPacket pkt = ymQueue.poll(PACKET_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (pkt == null) {
                if (++retries > 5) {
                    safeAbort();
                    return null;
                }
                writeYmByte(XossProtocol.YM_NAK);
                continue;
            }
            if (pkt.isEot) {
                // Early EOT — handle below
                writeYmByte(XossProtocol.YM_NAK);
                XossProtocol.YmodemPacket eot2 = ymQueue.poll(3000, TimeUnit.MILLISECONDS);
                if (eot2 != null && eot2.isEot) {
                    writeYmByte(XossProtocol.YM_ACK);
                }
                break;
            }
            if (pkt.header == XossProtocol.YM_CAN) {
                return null;
            }
            if (!pkt.crcValid) {
                if (++retries > 5) {
                    safeAbort();
                    return null;
                }
                writeYmByte(XossProtocol.YM_NAK);
                continue;
            }
            retries = 0;
            if (pkt.seq == expectedSeq) {
                int remain = (int) (hdr.fileSize - out.size());
                int writeLen = Math.min(remain, pkt.data.length);
                out.write(pkt.data, 0, writeLen);
                expectedSeq = (expectedSeq + 1) & 0xFF;
                if (trackPct && listener != null) {
                    int pct = Math.min(100, (int) ((out.size() * 100L) / hdr.fileSize));
                    if (pct >= lastEmittedPct + 5 || pct == 100) {
                        lastEmittedPct = pct;
                        listener.onTransferProgress(fileName, pct, out.size(), (int) hdr.fileSize);
                    }
                }
            }
            writeYmByte(XossProtocol.YM_ACK);
        }

        // Standard XOSS dual-EOT handshake: EOT -> NAK -> EOT -> ACK
        XossProtocol.YmodemPacket e1 = ymQueue.poll(3500, TimeUnit.MILLISECONDS);
        if (e1 != null && e1.isEot) {
            writeYmByte(XossProtocol.YM_NAK);
            XossProtocol.YmodemPacket e2 = ymQueue.poll(3500, TimeUnit.MILLISECONDS);
            if (e2 != null && e2.isEot) {
                writeYmByte(XossProtocol.YM_ACK);
            }
        }
        // Wait briefly for device to emit STATE_IDLE on CMD_POINT before next file
        cmdQueue.poll(800, TimeUnit.MILLISECONDS);

        byte[] result = out.toByteArray();
        if (result.length < hdr.fileSize) {
            Log.w(TAG, "Incomplete YMODEM transfer for " + fileName + ": " + result.length + "/" + hdr.fileSize);
            return null;
        }
        return result;
    }

    /**
     * Reads live head-unit diagnostics & settings in one short BLE session:
     * battery % (0x180F), hardware/firmware/model/serial (0x180A DIS), flash storage (0x09 -> 0x0A),
     * optional 28-byte features (6e400005), optional AGPS expiry (0x77 -> 0x78),
     * settings.json (with legacy Setting.json fallback), gear_profile.json, and user_profile.json.
     */
    public HeadUnitInfo readHeadUnitInfo(String macAddress) {
        BluetoothDevice device = resolveDevice(macAddress);
        if (device == null) {
            return HeadUnitInfo.error(false, false, -1, "Bluetooth off or no XOSS paired.");
        }
        try {
            emit("Connecting to " + XossSyncStore.getPairedName(ctx) + "...");
            if (!connectAndSetup(device)) {
                return HeadUnitInfo.error(false, false, -1, "Could not connect — wake your XOSS unit.");
            }
            if (isActivelyRecording()) {
                return HeadUnitInfo.error(true, true, XossSyncStore.getDeviceBatteryPct(ctx),
                        "XOSS is actively recording — stop ride before editing head-unit settings.");
            }
            try {
                if (gatt != null) gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
            } catch (Throwable ignored) {}

            // 1. Standard BLE Device Information Service (0x180A)
            String model = "";
            String serial = "";
            String hwRev = "";
            String fwRev = "";
            android.bluetooth.BluetoothGattService dis = gatt.getService(XossProtocol.SERVICE_DEVICE_INFO);
            if (dis != null) {
                model = readDisString(dis, XossProtocol.CHAR_MODEL_NUMBER);
                serial = readDisString(dis, XossProtocol.CHAR_SERIAL_NUMBER);
                hwRev = readDisString(dis, XossProtocol.CHAR_HARDWARE_REV);
                fwRev = readDisString(dis, XossProtocol.CHAR_FIRMWARE_REV);
                XossSyncStore.saveDeviceHardwareInfo(ctx, model, serial, hwRev, fwRev);
            }

            // 2. Optional 6e400005 capability bitmask (Nav/X2; absent on G+ Gen2 N8)
            XossProtocol.XossFeaturesInfo feats = readFeaturesQuietly();

            // 3. Flash storage capacity (0x09 -> 0x0A "<remainingKb>/<totalKb>")
            XossProtocol.StorageInfo storage = queryStorageCapacity();
            if (storage != null) {
                XossSyncStore.saveDeviceStorage(ctx, storage);
            }

            // 4. Optional AGPS expiry query (short 700ms timeout because N8 FW does not reply to 0x77)
            long agpsExpire = queryEphemerisExpiredSec();
            if (agpsExpire > 0L) {
                XossAgpsClient.saveDeviceExpireSec(ctx, agpsExpire);
            }

            // 5. Device settings (settings.json on Gen2, fallback Setting.json)
            emit("Reading settings & bike profile from XOSS...");
            XossProtocol.DeviceSettings cfg = null;
            byte[] modern = downloadFile(XossProtocol.FILE_SETTINGS_JSON);
            if (modern != null && modern.length > 2) {
                cfg = XossProtocol.parseDeviceSettings(
                        XossProtocol.FILE_SETTINGS_JSON, new String(modern, StandardCharsets.UTF_8));
            } else {
                byte[] legacy = downloadFile(XossProtocol.FILE_SETTING_LEGACY);
                if (legacy != null && legacy.length > 2) {
                    cfg = XossProtocol.parseDeviceSettings(
                            XossProtocol.FILE_SETTING_LEGACY, new String(legacy, StandardCharsets.UTF_8));
                }
            }

            // 6. Active bike profile (gear_profile.json — holds real wheel_size & bike name on N8)
            XossProtocol.GearProfile gear = null;
            byte[] gearBytes = downloadFile(XossProtocol.FILE_GEAR_PROFILE);
            if (gearBytes != null && gearBytes.length > 2) {
                gear = XossProtocol.parseGearProfile(new String(gearBytes, StandardCharsets.UTF_8));
            }

            // 7. Rider profile (user_profile.json — MAXHR, LTHR, FTP, weight, timezone)
            XossProtocol.UserProfile rider = null;
            byte[] userBytes = downloadFile(XossProtocol.FILE_USER_PROFILE);
            if (userBytes != null && userBytes.length > 2) {
                rider = XossProtocol.parseUserProfile(new String(userBytes, StandardCharsets.UTF_8));
            }

            int bat = XossSyncStore.getDeviceBatteryPct(ctx);
            String msg = cfg != null
                    ? ("Synced live data from " + (model.isEmpty() ? XossSyncStore.getPairedName(ctx) : model)
                            + (fwRev.isEmpty() ? "" : (" (" + fwRev + ")")))
                    : "Connected (settings file not present on unit).";
            return new HeadUnitInfo(true, false, bat, model, serial, hwRev, fwRev,
                    storage, agpsExpire, feats, cfg, gear, rider, msg);
        } catch (SecurityException se) {
            return HeadUnitInfo.error(false, false, -1, "Grant Bluetooth (Nearby Devices) permission.");
        } catch (Exception e) {
            Log.w(TAG, "readHeadUnitInfo error: " + e.getMessage(), e);
            return HeadUnitInfo.error(isConnected, false, XossSyncStore.getDeviceBatteryPct(ctx),
                    "Read failed: " + e.getMessage());
        } finally {
            closeGatt();
        }
    }

    /**
     * Sends exact phone clock to XOSS head unit:
     *   - G+ Gen2 (N8 / Sprint family, no 6e400005): CMD_SEND_TIME_UTC (0x54, 4B LE UTC seconds)
     *   - Newer Nav/X2 models (with 6e400005): CMD_SEND_TIME (0x56, 8B LE [utc, local])
     */
    public OpResult syncDeviceTime(String macAddress) {
        BluetoothDevice device = resolveDevice(macAddress);
        if (device == null) return new OpResult(false, false, "Bluetooth off or no XOSS paired.");
        try {
            emit("Connecting to sync clock...");
            if (!connectAndSetup(device)) {
                return new OpResult(false, false, "Could not connect — make sure XOSS is powered on.");
            }
            if (isActivelyRecording()) {
                return new OpResult(false, true, "XOSS is recording — sync time after saving ride.");
            }
            long nowMs = System.currentTimeMillis();
            long utcSec = nowMs / 1000L;
            boolean ok = sendClockSyncCommand(nowMs);
            if (ok) {
                cmdQueue.poll(800, TimeUnit.MILLISECONDS);
                return new OpResult(true, true, "Clock synced to phone time.", utcSec);
            }
            return new OpResult(false, true, "Failed to write clock sync command.");
        } catch (SecurityException se) {
            return new OpResult(false, false, "Grant Bluetooth (Nearby Devices) permission.");
        } catch (Exception e) {
            return new OpResult(false, isConnected, "Clock sync error: " + e.getMessage());
        } finally {
            closeGatt();
        }
    }

    /**
     * Uploads offline.gnss AGPS ephemeris to XOSS G+ Gen2 over verified XOSS YMODEM upload,
     * after syncing exact UTC time so orbital ephemeris math matches the unit clock.
     */
    public OpResult pushAgpsFile(String macAddress, byte[] gnssBytes) {
        if (gnssBytes == null || gnssBytes.length < 64) {
            return new OpResult(false, false, "Invalid AGPS file (empty or too small).");
        }
        BluetoothDevice device = resolveDevice(macAddress);
        if (device == null) return new OpResult(false, false, "Bluetooth off or no XOSS paired.");
        try {
            emit("Connecting to push AGPS ephemeris...");
            if (!connectAndSetup(device)) {
                return new OpResult(false, false, "Could not connect — wake your XOSS G+ Gen2.");
            }
            if (isActivelyRecording()) {
                return new OpResult(false, true, "XOSS is recording — push AGPS after stopping ride.");
            }
            try {
                if (gatt != null) gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
            } catch (Throwable ignored) {}

            // Sync exact clock first so ephemeris orbital math matches current UTC
            sendClockSyncCommand(System.currentTimeMillis());
            cmdQueue.poll(500, TimeUnit.MILLISECONDS);

            emit(String.format(Locale.US, "Uploading offline.gnss (%d KB)...", Math.max(1, gnssBytes.length / 1024)));
            boolean ok = uploadFile(XossProtocol.FILE_OFFLINE_GNSS, gnssBytes);
            if (!ok) {
                return new OpResult(false, true, "AGPS upload failed — keep XOSS awake and retry.");
            }
            XossAgpsClient.markPushedNow(ctx);
            Thread.sleep(300);
            long exp = queryEphemerisExpiredSec();
            if (exp > 0L) {
                XossAgpsClient.saveDeviceExpireSec(ctx, exp);
            }
            return new OpResult(true, true,
                    String.format(Locale.US, "Pushed offline.gnss (%d KB) to XOSS G+ Gen2!", Math.max(1, gnssBytes.length / 1024)),
                    exp);
        } catch (SecurityException se) {
            return new OpResult(false, false, "Grant Bluetooth (Nearby Devices) permission.");
        } catch (Exception e) {
            return new OpResult(false, isConnected, "AGPS push error: " + e.getMessage());
        } finally {
            closeGatt();
        }
    }

    public OpResult writeDeviceSettings(String macAddress, XossProtocol.DeviceSettings settings) {
        return writeDeviceSettings(macAddress, settings, null);
    }

    /**
     * Writes updated settings.json (and optionally gear_profile.json when bike wheel size changed)
     * back to XOSS G+ Gen2 in one BLE session.
     */
    public OpResult writeDeviceSettings(String macAddress, XossProtocol.DeviceSettings settings,
                                        XossProtocol.GearProfile gearToSave) {
        if (settings == null) return new OpResult(false, false, "No settings to save.");
        BluetoothDevice device = resolveDevice(macAddress);
        if (device == null) return new OpResult(false, false, "Bluetooth off or no XOSS paired.");
        try {
            emit("Connecting to save head-unit settings...");
            if (!connectAndSetup(device)) {
                return new OpResult(false, false, "Could not connect — wake your XOSS G+ Gen2.");
            }
            if (isActivelyRecording()) {
                return new OpResult(false, true, "XOSS is recording — save settings after stopping ride.");
            }
            try {
                if (gatt != null) gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
            } catch (Throwable ignored) {}

            long nowSec = System.currentTimeMillis() / 1000L;
            String patched = XossProtocol.patchDeviceSettingsJson(settings, nowSec);
            byte[] payload = patched.getBytes(StandardCharsets.UTF_8);
            String remote = (settings.sourceFileName != null && !settings.sourceFileName.isEmpty())
                    ? settings.sourceFileName : XossProtocol.FILE_SETTINGS_JSON;
            emit("Uploading " + remote + "...");
            boolean ok = uploadFile(remote, payload);
            if (!ok) {
                return new OpResult(false, true, "Failed to write " + remote + " — keep XOSS awake.");
            }

            if (gearToSave != null && gearToSave.wheelSizeMm > 0) {
                Thread.sleep(250);
                emit("Uploading " + XossProtocol.FILE_GEAR_PROFILE + "...");
                String patchedGear = XossProtocol.patchGearProfileJson(gearToSave, nowSec);
                boolean gearOk = uploadFile(XossProtocol.FILE_GEAR_PROFILE, patchedGear.getBytes(StandardCharsets.UTF_8));
                if (!gearOk) {
                    return new OpResult(false, true, "Saved " + remote + ", but failed to write " + XossProtocol.FILE_GEAR_PROFILE + ".");
                }
                return new OpResult(true, true, "Saved settings & bike wheel size to XOSS.");
            }
            return new OpResult(true, true, "Saved " + remote + " to XOSS.");
        } catch (SecurityException se) {
            return new OpResult(false, false, "Grant Bluetooth (Nearby Devices) permission.");
        } catch (Exception e) {
            return new OpResult(false, isConnected, "Settings write error: " + e.getMessage());
        } finally {
            closeGatt();
        }
    }

    private boolean sendClockSyncCommand(long nowMs) throws Exception {
        long utcSec = nowMs / 1000L;
        cmdQueue.clear();
        if (featuresChar == null) {
            // Verified against co.xoss SprintHomeModelImpl$4 + xf.a.t for G+ Gen2 (N8): 0x54 + 4B LE UTC
            return writeChar(cmdChar, XossProtocol.buildSendTimeUtcCommand(utcSec));
        }
        int tzOffSec = java.util.TimeZone.getDefault().getOffset(nowMs) / 1000;
        return writeChar(cmdChar, XossProtocol.buildSendTimeCommand(utcSec, utcSec + tzOffSec));
    }

    private BluetoothDevice resolveDevice(String macAddress) {
        if (macAddress == null || macAddress.trim().isEmpty()) return null;
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) return null;
        return adapter.getRemoteDevice(macAddress.trim().toUpperCase(Locale.US));
    }

    private String readDisString(android.bluetooth.BluetoothGattService dis, java.util.UUID charUuid) {
        try {
            BluetoothGattCharacteristic ch = dis.getCharacteristic(charUuid);
            if (ch == null) return "";
            readQueue.clear();
            if (gatt.readCharacteristic(ch)) {
                byte[] v = readQueue.poll(1000, TimeUnit.MILLISECONDS);
                if (v != null && v.length > 0) {
                    return new String(v, StandardCharsets.UTF_8).replace("\0", "").trim();
                }
            }
        } catch (Throwable t) {
            Log.d(TAG, "DIS read skipped for " + charUuid + ": " + t.getMessage());
        }
        return "";
    }

    private XossProtocol.XossFeaturesInfo readFeaturesQuietly() {
        try {
            if (gatt == null || featuresChar == null) return null;
            readQueue.clear();
            if (gatt.readCharacteristic(featuresChar)) {
                byte[] val = readQueue.poll(1200, TimeUnit.MILLISECONDS);
                return XossProtocol.parseFeatures(val);
            }
        } catch (Throwable t) {
            Log.d(TAG, "Features read skipped: " + t.getMessage());
        }
        return null;
    }

    private XossProtocol.StorageInfo queryStorageCapacity() {
        try {
            cmdQueue.clear();
            if (!writeChar(cmdChar, XossProtocol.buildRequestMemoryCapacityCommand())) {
                return null;
            }
            XossProtocol.CommandFrame rsp = cmdQueue.poll(1500, TimeUnit.MILLISECONDS);
            if (rsp != null && rsp.opcode == XossProtocol.STATE_DEVICE_MEMORY_CAPACITY) {
                return XossProtocol.parseStorageCapacity(rsp.payload);
            }
        } catch (Throwable t) {
            Log.d(TAG, "Storage capacity query skipped: " + t.getMessage());
        }
        return null;
    }

    private long queryEphemerisExpiredSec() {
        try {
            cmdQueue.clear();
            if (!writeChar(cmdChar, XossProtocol.buildRequestEphemerisExpiredCommand())) {
                return 0L;
            }
            XossProtocol.CommandFrame rsp = cmdQueue.poll(700, TimeUnit.MILLISECONDS);
            if (rsp != null && rsp.opcode == XossProtocol.CMD_RESPONSE_EPHEMERIS_STATUS
                    && rsp.payload != null && rsp.payload.length >= 4) {
                long sec = XossProtocol.readUInt32LE(rsp.payload, 0);
                if (sec > 1_500_000_000L && sec < 4_000_000_000L) {
                    return sec;
                }
            }
        } catch (Throwable t) {
            Log.d(TAG, "Ephemeris expiry query skipped: " + t.getMessage());
        }
        return 0L;
    }

    /**
     * Uploads a file to XOSS G+ Gen2 using the exact co.xoss YMODEM upload protocol
     * (verified against XossYmodem.a / rj.b / rj.c):
     *   1. Write CMD_SEND_FILE(0x07, filename) on CHAR_CMD -> expect STATE_RECEIVING (0x08)
     *   2. Wait for 'C' (0x43) on CHAR_YMODEM_RECV
     *   3. Send Block 0 ("<filename> <size>", 133B SOH, chunked at MTU-3) -> wait ACK + second 'C'
     *   4. Send data blocks (STX 1024B for >1KB files, SOH 128B otherwise), wait ACK per block
     *   5. Send 1st EOT -> wait NAK -> send 2nd EOT -> wait ACK -> wait STATE_IDLE (800ms)
     */
    private boolean uploadFile(String fileName, byte[] data) throws Exception {
        cmdQueue.clear();
        ymCtrlQueue.clear();
        uploadMode = true;
        try {
            if (!writeChar(cmdChar, XossProtocol.buildSendFileCommand(fileName))) {
                return false;
            }
            XossProtocol.CommandFrame rsp = cmdQueue.poll(CMD_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (rsp == null || rsp.opcode != XossProtocol.STATE_RECEIVING) {
                Log.w(TAG, "Expected STATE_RECEIVING (0x08) for " + fileName + ", got "
                        + (rsp == null ? "timeout" : String.format(Locale.US, "0x%02X", rsp.opcode & 0xFF)));
                return false;
            }

            // Wait for initial 'C' from head unit
            Byte c1 = pollCtrlByte(CMD_TIMEOUT_MS);
            if (c1 == null || c1 != XossProtocol.YM_C) {
                safeAbort();
                return false;
            }

            // Send Block 0 ("<fileName> <size>", 133B SOH) and await ACK (and optional second 'C')
            byte[] block0 = XossProtocol.buildYmodemHeaderBlock0(fileName, data.length);
            if (!sendYmodemPacketWithRetry(block0)) {
                safeAbort();
                return false;
            }
            Byte c2 = pollCtrlByte(CMD_TIMEOUT_MS);
            if (c2 == null || c2 != XossProtocol.YM_C) {
                safeAbort();
                return false;
            }

            boolean use1k = data.length > 512;
            int blockSize = use1k ? 1024 : 128;
            int seq = 1;
            int offset = 0;
            int lastPct = -1;
            while (offset < data.length) {
                int len = Math.min(blockSize, data.length - offset);
                byte[] pkt = XossProtocol.buildYmodemDataPacket(seq, data, offset, len, use1k);
                if (!sendYmodemPacketWithRetry(pkt)) {
                    safeAbort();
                    return false;
                }
                offset += len;
                seq = (seq + 1) & 0xFF;
                if (listener != null) {
                    int pct = Math.min(100, (int) ((offset * 100L) / data.length));
                    if (pct >= lastPct + 10 || pct == 100) {
                        lastPct = pct;
                        listener.onTransferProgress(fileName, pct, offset, data.length);
                    }
                }
            }

            // Verified XOSS dual-EOT upload termination (XossYmodem.b & .c)
            if (!writeYmByte(XossProtocol.YM_EOT)) return false;
            Byte nak = pollCtrlByte(PACKET_TIMEOUT_MS);
            if (nak == null || (nak != XossProtocol.YM_NAK && nak != XossProtocol.YM_ACK)) {
                safeAbort();
                return false;
            }
            if (nak == XossProtocol.YM_NAK) {
                if (!writeYmByte(XossProtocol.YM_EOT)) return false;
                Byte ack = pollCtrlByte(PACKET_TIMEOUT_MS);
                if (ack == null || ack != XossProtocol.YM_ACK) {
                    safeAbort();
                    return false;
                }
            }
            cmdQueue.poll(800, TimeUnit.MILLISECONDS);
            return true;
        } finally {
            uploadMode = false;
            ymCtrlQueue.clear();
        }
    }

    private boolean sendYmodemPacketWithRetry(byte[] packet) throws Exception {
        int chunkMax = Math.max(20, negotiatedMtu - 3);
        for (int attempt = 0; attempt < 4; attempt++) {
            int pos = 0;
            while (pos < packet.length) {
                int end = Math.min(packet.length, pos + chunkMax);
                byte[] slice = java.util.Arrays.copyOfRange(packet, pos, end);
                if (!writeChar(ymSendChar, slice)) {
                    return false;
                }
                pos = end;
            }
            Byte reply = pollCtrlByte(PACKET_TIMEOUT_MS);
            if (reply != null && reply == XossProtocol.YM_ACK) {
                return true;
            }
            if (reply != null && reply == XossProtocol.YM_CAN) {
                return false;
            }
        }
        return false;
    }

    private Byte pollCtrlByte(long timeoutMs) throws InterruptedException {
        return ymCtrlQueue.poll(timeoutMs, TimeUnit.MILLISECONDS);
    }

    private void safeAbort() {
        try {
            writeChar(cmdChar, XossProtocol.buildAbortCommand());
            Thread.sleep(200);
        } catch (Exception ignored) {}
    }

    private boolean writeYmByte(byte b) throws Exception {
        return writeChar(ymSendChar, new byte[]{b});
    }

    @SuppressWarnings("deprecation")
    private boolean writeChar(BluetoothGattCharacteristic ch, byte[] value) throws Exception {
        if (gatt == null || ch == null || !isConnected) return false;
        int props = ch.getProperties();
        int writeType = (props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
        writeLatch = new CountDownLatch(1);
        writeOk = false;
        boolean started;
        if (Build.VERSION.SDK_INT >= 33) {
            started = gatt.writeCharacteristic(ch, value, writeType) == android.bluetooth.BluetoothStatusCodes.SUCCESS;
        } else {
            ch.setWriteType(writeType);
            ch.setValue(value);
            started = gatt.writeCharacteristic(ch);
        }
        if (!started) return false;
        return writeLatch.await(GATT_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS) && writeOk;
    }

    @SuppressWarnings("deprecation")
    private boolean enableNotifications(BluetoothGattCharacteristic ch) throws Exception {
        if (gatt == null || ch == null) return false;
        if (!gatt.setCharacteristicNotification(ch, true)) return false;
        BluetoothGattDescriptor cccd = ch.getDescriptor(XossProtocol.CCCD_UUID);
        if (cccd == null) return true;
        descriptorLatch = new CountDownLatch(1);
        boolean started;
        if (Build.VERSION.SDK_INT >= 33) {
            started = gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    == android.bluetooth.BluetoothStatusCodes.SUCCESS;
        } else {
            cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            started = gatt.writeDescriptor(cccd);
        }
        if (!started) return false;
        return descriptorLatch.await(GATT_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void closeGatt() {
        try {
            if (gatt != null) {
                gatt.disconnect();
                gatt.close();
            }
        } catch (Throwable ignored) {}
        gatt = null;
        isConnected = false;
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                isConnected = true;
                if (connectLatch != null) connectLatch.countDown();
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                isConnected = false;
                if (connectLatch != null) connectLatch.countDown();
                if (servicesLatch != null) servicesLatch.countDown();
                if (writeLatch != null) writeLatch.countDown();
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) {
                negotiatedMtu = mtu;
            }
            Log.i(TAG, "Negotiated BLE MTU: " + mtu + " (status=" + status + ")");
            if (mtuLatch != null) mtuLatch.countDown();
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            servicesOk = (status == BluetoothGatt.GATT_SUCCESS);
            if (servicesLatch != null) servicesLatch.countDown();
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            if (descriptorLatch != null) descriptorLatch.countDown();
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic characteristic, int status) {
            writeOk = (status == BluetoothGatt.GATT_SUCCESS);
            if (writeLatch != null) writeLatch.countDown();
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic characteristic, byte[] value, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS && value != null) {
                readQueue.offer(value);
            }
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic characteristic, int status) {
            if (Build.VERSION.SDK_INT < 33 && status == BluetoothGatt.GATT_SUCCESS) {
                byte[] val = characteristic.getValue();
                if (val != null) readQueue.offer(val);
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic, byte[] value) {
            handleNotification(characteristic, value);
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                handleNotification(characteristic, characteristic.getValue());
            }
        }

        private void handleNotification(BluetoothGattCharacteristic ch, byte[] value) {
            if (ch == null || value == null || value.length == 0) return;
            java.util.UUID uuid = ch.getUuid();
            if (XossProtocol.CHAR_CMD.equals(uuid)) {
                XossProtocol.CommandFrame frame = XossProtocol.parseCommand(value);
                if (frame != null) {
                    cmdQueue.offer(frame);
                }
            } else if (XossProtocol.CHAR_YMODEM_RECV.equals(uuid)) {
                if (uploadMode) {
                    for (byte b : value) {
                        ymCtrlQueue.offer(b);
                    }
                } else {
                    List<XossProtocol.YmodemPacket> packets = assembler.feed(value);
                    for (XossProtocol.YmodemPacket p : packets) {
                        ymQueue.offer(p);
                    }
                }
            }
        }
    };
}
