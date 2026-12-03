package com.yingsheng.hayloufun.hr;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Live BLE Heart Rate Monitor Bridge (connectedDevice ForegroundService):
 *   1) Connects as a secondary BLE GATT Client to Haylou Watch 4S (multiplexed by Android
 *      over Haylou Fun's existing ACL link — zero disconnection from Haylou Fun!) and listens
 *      for live BPM on standard 0x180D/0x2A37 + Watch 4S 0xFEEA/0xFEE1/0xFEE3.
 *      If no beat arrives within 6s (e.g. outside a watch workout), optionally wakes the PPG
 *      via Watch 4S cmd 0x68 (FE EA 20 06 68 00) and cleanly stops it (68 FF) on bridge stop.
 *   2) Hosts a standard Bluetooth SIG Heart Rate Monitor GATT Server (0x180D / 0x2A37 + 0x2A38
 *      + 0x180F Battery + 0x180A Device Info) and advertises 0x180D so XOSS G+ Gen2 pairs
 *      with the phone as a real BLE HR sensor — displaying live BPM on the handlebar screen
 *      AND recording HR directly inside the XOSS .fit file!
 */
public final class WatchHrBridgeService extends Service {

    private static final String TAG = "WatchHrBridge";
    private static final String PREFS = "watch_hr_bridge_v1";
    private static final String K_WATCH_MAC = "watch_mac";
    private static final String K_WATCH_NAME = "watch_name";
    private static final String K_AUTO_PPG = "auto_trigger_ppg";

    public static final String CHANNEL_BRIDGE = "xoss_live_hr_bridge";
    public static final int NOTIF_ID_BRIDGE = 4150;

    public static final String ACTION_START = "com.yingsheng.hayloufun.hr.ACTION_BRIDGE_START";
    public static final String ACTION_STOP = "com.yingsheng.hayloufun.hr.ACTION_BRIDGE_STOP";
    public static final String ACTION_BRIDGE_STATE = "com.yingsheng.hayloufun.hr.BRIDGE_STATE";

    public static final String EXTRA_RUNNING = "running";
    public static final String EXTRA_BPM = "bpm";
    public static final String EXTRA_WATCH_CONNECTED = "watch_connected";
    public static final String EXTRA_CLIENT_COUNT = "client_count";
    public static final String EXTRA_ADVERTISING = "advertising";
    public static final String EXTRA_STATUS = "status";

    private static final long STALE_BPM_MS = 14_000L;
    private static final long PPG_WAKE_DELAY_MS = 3_000L;
    private static final long PPG_RETRIGGER_MS = 35_000L;
    private static final long RECONNECT_DELAY_MS = 4_000L;

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile int sLastBpm = 0;
    private static volatile boolean sWatchConnected = false;
    private static volatile int sClientCount = 0;
    private static volatile boolean sAdvertising = false;
    private static volatile String sStatusText = "Off";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, BluetoothDevice> subscribedDevices = new ConcurrentHashMap<>();
    private final Map<String, BluetoothDevice> connectedCentrals = new ConcurrentHashMap<>();
    private final Deque<Runnable> gattOpQueue = new ArrayDeque<>();
    private boolean gattOpInFlight = false;

    private BluetoothManager bluetoothManager;
    private BluetoothAdapter bluetoothAdapter;
    private BluetoothGattServer gattServer;
    private BluetoothGattCharacteristic serverHrChar;
    private BluetoothGattCharacteristic serverBatChar;
    private BluetoothLeAdvertiser advertiser;
    private boolean isAdvertisingNow = false;

    private BluetoothGatt watchGatt;
    private BluetoothGattCharacteristic watchTxChar;
    private boolean watchConnected = false;
    private boolean sentDynamicHrStart = false;
    private long watchServicesReadyMs = 0L;
    private long lastPpgWakeMs = 0L;
    private volatile int currentBpm = 0;
    private volatile long lastBpmMs = 0L;
    private volatile int watchBatteryPct = -1;
    private volatile String lastHrSource = "";
    private boolean stopping = false;

    // ── Static state & preference helpers ──────────────────────────────────────

    public static boolean isRunning() {
        return RUNNING.get();
    }

    public static int getLastBpm() {
        return sLastBpm;
    }

    public static boolean isWatchConnected() {
        return sWatchConnected;
    }

    public static int getConnectedClientCount() {
        return sClientCount;
    }

    public static boolean isAdvertising() {
        return sAdvertising;
    }

    public static String getStatusText() {
        return sStatusText;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void saveWatchDevice(Context ctx, String mac, String name) {
        prefs(ctx).edit()
                .putString(K_WATCH_MAC, mac == null ? "" : mac.trim().toUpperCase(Locale.US))
                .putString(K_WATCH_NAME, name == null || name.trim().isEmpty() ? "Haylou Watch 4S" : name.trim())
                .apply();
    }

    public static String getWatchMac(Context ctx) {
        return prefs(ctx).getString(K_WATCH_MAC, "");
    }

    public static String getWatchName(Context ctx) {
        return prefs(ctx).getString(K_WATCH_NAME, "Haylou Watch 4S");
    }

    public static boolean isAutoTriggerPpgEnabled(Context ctx) {
        return prefs(ctx).getBoolean(K_AUTO_PPG, true);
    }

    public static void setAutoTriggerPpgEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(K_AUTO_PPG, enabled).apply();
    }

    public static boolean hasBridgePermissions(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31) {
            return ctx.checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED
                    && ctx.checkSelfPermission("android.permission.BLUETOOTH_ADVERTISE") == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    /**
     * Auto-discovers a bonded or currently GATT-connected Haylou Watch 4S so the user
     * doesn't have to hunt for a MAC address.
     */
    public static BluetoothDevice findDefaultWatchDevice(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31
                && ctx.checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm == null) return null;
        BluetoothAdapter adapter = bm.getAdapter();
        if (adapter == null) return null;

        String savedMac = getWatchMac(ctx);
        if (!savedMac.isEmpty()) {
            try {
                return adapter.getRemoteDevice(savedMac);
            } catch (IllegalArgumentException ignored) {}
        }

        // 1. Check currently GATT-connected devices first
        try {
            for (BluetoothDevice d : bm.getConnectedDevices(BluetoothProfile.GATT)) {
                if (d != null && BleHrProtocol.looksLikeWatch4S(safeName(d))) {
                    saveWatchDevice(ctx, d.getAddress(), safeName(d));
                    return d;
                }
            }
        } catch (Throwable ignored) {}

        // 2. Check bonded devices
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (d != null && BleHrProtocol.looksLikeWatch4S(safeName(d))) {
                        saveWatchDevice(ctx, d.getAddress(), safeName(d));
                        return d;
                    }
                }
            }
        } catch (Throwable ignored) {}

        return null;
    }

    public static boolean startBridge(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (!hasBridgePermissions(app)) {
            return false;
        }
        Intent i = new Intent(app, WatchHrBridgeService.class);
        i.setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Could not start WatchHrBridgeService: " + t.getMessage());
            return false;
        }
    }

    public static void stopBridge(Context ctx) {
        Context app = ctx.getApplicationContext();
        Intent i = new Intent(app, WatchHrBridgeService.class);
        i.setAction(ACTION_STOP);
        try {
            app.startService(i);
        } catch (Throwable t) {
            app.stopService(new Intent(app, WatchHrBridgeService.class));
        }
    }

    private static String safeName(BluetoothDevice dev) {
        if (dev == null) return "";
        try {
            String n = dev.getName();
            return n == null ? "" : n;
        } catch (SecurityException se) {
            return "";
        }
    }

    // ── Service Lifecycle ──────────────────────────────────────────────────────

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdownBridge();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        ensureBridgeChannel();
        Notification notif = buildNotification("Starting Live HR Bridge...");
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID_BRIDGE, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID_BRIDGE, notif);
            }
        } catch (Throwable t) {
            Log.w(TAG, "startForeground failed: " + t.getMessage());
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        if (RUNNING.compareAndSet(false, true)) {
            stopping = false;
            startBridgeInternal();
        } else {
            publishState("Bridge running");
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        shutdownBridge();
        super.onDestroy();
    }

    private void ensureBridgeChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_BRIDGE, "Live HR Bridge (Watch 4S -> XOSS)", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Relays live heart rate from Watch 4S to XOSS G+ Gen2 over standard BLE 0x180D");
        nm.createNotificationChannel(ch);
    }

    private void startBridgeInternal() {
        bluetoothManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        bluetoothAdapter = bluetoothManager == null ? null : bluetoothManager.getAdapter();
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled()) {
            publishState("Bluetooth is OFF — turn on Bluetooth to broadcast live HR.");
            RUNNING.set(false);
            stopForeground(true);
            stopSelf();
            return;
        }

        if (!hasBridgePermissions(this)) {
            publishState("Missing BLUETOOTH_CONNECT or BLUETOOTH_ADVERTISE permission.");
            RUNNING.set(false);
            stopForeground(true);
            stopSelf();
            return;
        }

        boolean gattOk = openHeartRateGattServer();
        if (!gattOk) {
            publishState("Could not start BLE HR GATT Server on this phone.");
            shutdownBridge();
            stopForeground(true);
            stopSelf();
            return;
        }

        startAdvertisingHr();
        connectWatch4S();
        handler.postDelayed(heartbeatTick, 1000L);
        publishState("Broadcasting BLE HR (0x180D) — connecting to " + getWatchName(this) + "...");
    }

    private void shutdownBridge() {
        stopping = true;
        RUNNING.set(false);
        handler.removeCallbacks(heartbeatTick);
        handler.removeCallbacks(reconnectWatchRunnable);

        // Cleanly turn off Watch 4S PPG if WE triggered dynamic HR
        if (sentDynamicHrStart && watchGatt != null && watchTxChar != null && watchConnected) {
            try {
                byte[] stopCmd = BleHrProtocol.buildMoYoungDynamicHrCommand(false, false);
                writeCharCompat(watchGatt, watchTxChar, stopCmd, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                Log.i(TAG, "Sent Watch 4S dynamic HR stop command (0x68 FF)");
            } catch (Throwable ignored) {}
        }
        sentDynamicHrStart = false;

        stopAdvertisingHr();

        synchronized (gattOpQueue) {
            gattOpQueue.clear();
            gattOpInFlight = false;
        }
        if (watchGatt != null) {
            try {
                watchGatt.disconnect();
                watchGatt.close();
            } catch (Throwable ignored) {}
            watchGatt = null;
        }
        watchTxChar = null;
        watchConnected = false;

        if (gattServer != null) {
            try {
                gattServer.clearServices();
                gattServer.close();
            } catch (Throwable ignored) {}
            gattServer = null;
        }
        subscribedDevices.clear();
        connectedCentrals.clear();

        currentBpm = 0;
        lastBpmMs = 0L;
        sLastBpm = 0;
        sWatchConnected = false;
        sClientCount = 0;
        sAdvertising = false;
        sStatusText = "Stopped";
        broadcastState();
    }

    // ── Output Side: Standard Bluetooth SIG 0x180D GATT Server & Advertiser ───

    private boolean openHeartRateGattServer() {
        try {
            gattServer = bluetoothManager.openGattServer(this, gattServerCallback);
            if (gattServer == null) {
                Log.w(TAG, "openGattServer returned null");
                return false;
            }

            // 1) Primary Service: 0x180D Heart Rate Service
            BluetoothGattService hrService = new BluetoothGattService(
                    BleHrProtocol.UUID_HR_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);

            serverHrChar = new BluetoothGattCharacteristic(
                    BleHrProtocol.UUID_HR_MEASUREMENT,
                    BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                    BluetoothGattCharacteristic.PERMISSION_READ);
            BluetoothGattDescriptor hrCccd = new BluetoothGattDescriptor(
                    BleHrProtocol.UUID_CCCD,
                    BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE);
            hrCccd.setValue(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE);
            serverHrChar.addDescriptor(hrCccd);
            hrService.addCharacteristic(serverHrChar);

            BluetoothGattCharacteristic bodyLocChar = new BluetoothGattCharacteristic(
                    BleHrProtocol.UUID_BODY_SENSOR_LOCATION,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ);
            bodyLocChar.setValue(new byte[]{BleHrProtocol.BODY_SENSOR_LOCATION_WRIST});
            hrService.addCharacteristic(bodyLocChar);

            // 2) Secondary Service: 0x180F Battery Service (optional, improves bike computer display)
            BluetoothGattService batService = new BluetoothGattService(
                    BleHrProtocol.UUID_BATTERY_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
            serverBatChar = new BluetoothGattCharacteristic(
                    BleHrProtocol.UUID_BATTERY_LEVEL,
                    BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                    BluetoothGattCharacteristic.PERMISSION_READ);
            BluetoothGattDescriptor batCccd = new BluetoothGattDescriptor(
                    BleHrProtocol.UUID_CCCD,
                    BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE);
            serverBatChar.addDescriptor(batCccd);
            serverBatChar.setValue(new byte[]{(byte) currentBatteryPercent()});
            batService.addCharacteristic(serverBatChar);

            // 3) Device Information Service 0x180A
            BluetoothGattService disService = new BluetoothGattService(
                    BleHrProtocol.UUID_DEVICE_INFO_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
            BluetoothGattCharacteristic mfgChar = new BluetoothGattCharacteristic(
                    BleHrProtocol.UUID_MANUFACTURER_NAME,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ);
            mfgChar.setValue("Haylou Bridge".getBytes(StandardCharsets.UTF_8));
            BluetoothGattCharacteristic modelChar = new BluetoothGattCharacteristic(
                    BleHrProtocol.UUID_MODEL_NUMBER,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ);
            modelChar.setValue("Watch4S-HR".getBytes(StandardCharsets.UTF_8));
            disService.addCharacteristic(mfgChar);
            disService.addCharacteristic(modelChar);

            // Add services sequentially via handler-safe queue (addService is async on Android!)
            boolean added = gattServer.addService(hrService);
            Log.i(TAG, "addService(0x180D) -> " + added);
            pendingServicesToAdd.clear();
            pendingServicesToAdd.add(batService);
            pendingServicesToAdd.add(disService);
            return added;
        } catch (Throwable t) {
            Log.e(TAG, "openHeartRateGattServer error", t);
            return false;
        }
    }

    private final Deque<BluetoothGattService> pendingServicesToAdd = new ArrayDeque<>();

    private final BluetoothGattServerCallback gattServerCallback = new BluetoothGattServerCallback() {
        @Override
        public void onServiceAdded(int status, BluetoothGattService service) {
            Log.i(TAG, "GATT Server service added: " + (service != null ? service.getUuid() : "null") + " status=" + status);
            BluetoothGattService next = pendingServicesToAdd.poll();
            if (next != null && gattServer != null && !stopping) {
                try {
                    gattServer.addService(next);
                } catch (Throwable ignored) {}
            }
        }

        @Override
        public void onConnectionStateChange(BluetoothDevice device, int status, int newState) {
            if (device == null) return;
            String addr = device.getAddress();
            String watchMac = getWatchMac(WatchHrBridgeService.this);
            // Ignore the source Watch 4S itself (Android reports all active BLE ACL peers to GATT Server)
            if (addr != null && !watchMac.isEmpty() && addr.equalsIgnoreCase(watchMac)) {
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectedCentrals.put(addr, device);
                Log.i(TAG, "Bike computer connected to HR GATT Server: " + safeName(device) + " (" + addr + ")");
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connectedCentrals.remove(addr);
                subscribedDevices.remove(addr);
                Log.i(TAG, "Bike computer disconnected from HR GATT Server: " + addr);
                // Re-ensure advertising is active so XOSS can auto-reconnect after stops
                if (!stopping && RUNNING.get() && !isAdvertisingNow) {
                    handler.postDelayed(() -> {
                        if (!stopping && RUNNING.get()) startAdvertisingHr();
                    }, 500L);
                }
            }
            handler.post(() -> publishState(buildStatusSummary()));
        }

        @Override
        public void onCharacteristicReadRequest(
                BluetoothDevice device, int requestId, int offset, BluetoothGattCharacteristic characteristic) {
            if (gattServer == null || characteristic == null) return;
            byte[] val;
            UUID u = characteristic.getUuid();
            if (BleHrProtocol.UUID_BODY_SENSOR_LOCATION.equals(u)) {
                val = new byte[]{BleHrProtocol.BODY_SENSOR_LOCATION_WRIST};
            } else if (BleHrProtocol.UUID_BATTERY_LEVEL.equals(u)) {
                val = new byte[]{(byte) currentBatteryPercent()};
            } else if (BleHrProtocol.UUID_MANUFACTURER_NAME.equals(u)) {
                val = "Haylou Bridge".getBytes(StandardCharsets.UTF_8);
            } else if (BleHrProtocol.UUID_MODEL_NUMBER.equals(u)) {
                val = "Watch4S-HR".getBytes(StandardCharsets.UTF_8);
            } else {
                val = characteristic.getValue() != null ? characteristic.getValue() : new byte[0];
            }
            byte[] slice = offset >= val.length ? new byte[0] : Arrays.copyOfRange(val, offset, val.length);
            try {
                gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice);
            } catch (SecurityException ignored) {}
        }

        @Override
        public void onDescriptorReadRequest(
                BluetoothDevice device, int requestId, int offset, BluetoothGattDescriptor descriptor) {
            if (gattServer == null) return;
            boolean subscribed = device != null && subscribedDevices.containsKey(device.getAddress());
            byte[] val = subscribed
                    ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
            try {
                gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, val);
            } catch (SecurityException ignored) {}
        }

        @Override
        public void onDescriptorWriteRequest(
                BluetoothDevice device, int requestId, BluetoothGattDescriptor descriptor,
                boolean preparedWrite, boolean responseNeeded, int offset, byte[] value) {
            if (device != null && descriptor != null && BleHrProtocol.UUID_CCCD.equals(descriptor.getUuid())) {
                boolean enable = value != null && value.length >= 1 && (value[0] & 0x01) != 0;
                BluetoothGattCharacteristic ch = descriptor.getCharacteristic();
                if (ch != null && BleHrProtocol.UUID_HR_MEASUREMENT.equals(ch.getUuid())) {
                    if (enable) {
                        subscribedDevices.put(device.getAddress(), device);
                        Log.i(TAG, "Central SUBSCRIBED to 0x2A37 HR notifications: " + device.getAddress());
                    } else {
                        subscribedDevices.remove(device.getAddress());
                        Log.i(TAG, "Central unsubscribed from 0x2A37: " + device.getAddress());
                    }
                    handler.post(() -> publishState(buildStatusSummary()));
                }
            }
            if (responseNeeded && gattServer != null) {
                try {
                    gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value);
                } catch (SecurityException ignored) {}
            }
        }
    };

    private void startAdvertisingHr() {
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled()) return;
        advertiser = bluetoothAdapter.getBluetoothLeAdvertiser();
        if (advertiser == null) {
            Log.w(TAG, "BluetoothLeAdvertiser unavailable on this device.");
            sAdvertising = false;
            return;
        }
        try {
            AdvertiseSettings settings = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                    .setConnectable(true)
                    .setTimeout(0)
                    .build();

            // Keep primary ADV packet small: only 16-bit Service UUID 0x180D (fits well inside 31 bytes)
            AdvertiseData advData = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .setIncludeTxPowerLevel(false)
                    .addServiceUuid(new ParcelUuid(BleHrProtocol.UUID_HR_SERVICE))
                    .build();

            // Put phone name in Scan Response so XOSS sensor search shows a clear label without overflowing ADV
            AdvertiseData scanResp = new AdvertiseData.Builder()
                    .setIncludeDeviceName(true)
                    .build();

            advertiser.startAdvertising(settings, advData, scanResp, advertiseCallback);
        } catch (Throwable t) {
            Log.e(TAG, "startAdvertisingHr failed", t);
            isAdvertisingNow = false;
            sAdvertising = false;
        }
    }

    private void stopAdvertisingHr() {
        if (advertiser != null && isAdvertisingNow) {
            try {
                advertiser.stopAdvertising(advertiseCallback);
            } catch (Throwable ignored) {}
        }
        isAdvertisingNow = false;
        sAdvertising = false;
    }

    private final AdvertiseCallback advertiseCallback = new AdvertiseCallback() {
        @Override
        public void onStartSuccess(AdvertiseSettings settingsInEffect) {
            isAdvertisingNow = true;
            sAdvertising = true;
            Log.i(TAG, "BLE Advertising 0x180D Heart Rate Service STARTED!");
            handler.post(() -> publishState(buildStatusSummary()));
        }

        @Override
        public void onStartFailure(int errorCode) {
            isAdvertisingNow = false;
            sAdvertising = false;
            Log.w(TAG, "BLE Advertising 0x180D FAILED errorCode=" + errorCode);
            handler.post(() -> publishState("BLE HR advertising error #" + errorCode));
        }
    };

    // ── Input Side: Secondary BLE GATT Client -> Haylou Watch 4S ──────────────

    private void connectWatch4S() {
        if (stopping || !RUNNING.get()) return;
        BluetoothDevice watch = findDefaultWatchDevice(this);
        if (watch == null) {
            publishState("No Watch 4S found — tap 'Select Watch' to pick your watch.");
            return;
        }
        Log.i(TAG, "Connecting secondary GATT client to Watch 4S: " + safeName(watch) + " (" + watch.getAddress() + ")");
        if (watchGatt != null) {
            try {
                watchGatt.close();
            } catch (Throwable ignored) {}
            watchGatt = null;
        }
        synchronized (gattOpQueue) {
            gattOpQueue.clear();
            gattOpInFlight = false;
        }
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                watchGatt = watch.connectGatt(this, false, watchGattCallback, BluetoothDevice.TRANSPORT_LE);
            } else {
                watchGatt = watch.connectGatt(this, false, watchGattCallback);
            }
        } catch (Throwable t) {
            Log.w(TAG, "connectGatt(Watch 4S) failed: " + t.getMessage());
            scheduleWatchReconnect();
        }
    }

    private final Runnable reconnectWatchRunnable = new Runnable() {
        @Override
        public void run() {
            if (!stopping && RUNNING.get() && !watchConnected) {
                connectWatch4S();
            }
        }
    };

    private void scheduleWatchReconnect() {
        handler.removeCallbacks(reconnectWatchRunnable);
        if (!stopping && RUNNING.get()) {
            handler.postDelayed(reconnectWatchRunnable, RECONNECT_DELAY_MS);
        }
    }

    private void enqueueGattOp(Runnable op) {
        synchronized (gattOpQueue) {
            gattOpQueue.add(op);
            if (!gattOpInFlight) {
                runNextGattOpLocked();
            }
        }
    }

    private void completeGattOp() {
        synchronized (gattOpQueue) {
            gattOpInFlight = false;
            runNextGattOpLocked();
        }
    }

    private void runNextGattOpLocked() {
        Runnable next = gattOpQueue.poll();
        if (next == null) return;
        gattOpInFlight = true;
        handler.post(() -> {
            try {
                next.run();
            } catch (Throwable t) {
                Log.w(TAG, "GATT op error: " + t.getMessage());
                completeGattOp();
            }
        });
    }

    private final BluetoothGattCallback watchGattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                watchConnected = true;
                sWatchConnected = true;
                Log.i(TAG, "Secondary GATT connected to Watch 4S — discovering services...");
                handler.post(() -> publishState(buildStatusSummary()));
                try {
                    gatt.discoverServices();
                } catch (SecurityException se) {
                    Log.w(TAG, "discoverServices permission denied: " + se.getMessage());
                }
            } else {
                watchConnected = false;
                sWatchConnected = false;
                watchTxChar = null;
                Log.i(TAG, "Watch 4S GATT disconnected (status=" + status + ", state=" + newState + ")");
                synchronized (gattOpQueue) {
                    gattOpQueue.clear();
                    gattOpInFlight = false;
                }
                try {
                    gatt.close();
                } catch (Throwable ignored) {}
                if (watchGatt == gatt) watchGatt = null;
                handler.post(() -> publishState(buildStatusSummary()));
                scheduleWatchReconnect();
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "Watch 4S service discovery failed: status=" + status);
                return;
            }
            watchServicesReadyMs = System.currentTimeMillis();
            Log.i(TAG, "Watch 4S services discovered (" + gatt.getServices().size() + " services)");

            // 1) Subscribe to standard Bluetooth SIG 0x180D -> 0x2A37 Heart Rate Measurement
            BluetoothGattService hrSvc = gatt.getService(BleHrProtocol.UUID_HR_SERVICE);
            if (hrSvc != null) {
                BluetoothGattCharacteristic hrCh = hrSvc.getCharacteristic(BleHrProtocol.UUID_HR_MEASUREMENT);
                if (hrCh != null) {
                    enqueueEnableNotify(gatt, hrCh, "0x2A37");
                }
            } else {
                Log.w(TAG, "Watch 4S 0x180D service not found");
            }

            // 2) Subscribe to Watch 4S 0xFEEA -> 0xFEE3 & 0xFEE1 + cache 0xFEE2 TX
            BluetoothGattService mySvc = gatt.getService(BleHrProtocol.UUID_MOYOUNG_SERVICE);
            if (mySvc != null) {
                watchTxChar = mySvc.getCharacteristic(BleHrProtocol.UUID_MOYOUNG_TX);
                BluetoothGattCharacteristic rx3 = mySvc.getCharacteristic(BleHrProtocol.UUID_MOYOUNG_RX3);
                BluetoothGattCharacteristic rx1 = mySvc.getCharacteristic(BleHrProtocol.UUID_MOYOUNG_RX1);
                if (rx3 != null) enqueueEnableNotify(gatt, rx3, "0xFEE3");
                if (rx1 != null) enqueueEnableNotify(gatt, rx1, "0xFEE1");
            }

            // 3) Read Watch 4S 0x180F Battery Level once
            BluetoothGattService batSvc = gatt.getService(BleHrProtocol.UUID_BATTERY_SERVICE);
            if (batSvc != null) {
                BluetoothGattCharacteristic batCh = batSvc.getCharacteristic(BleHrProtocol.UUID_BATTERY_LEVEL);
                if (batCh != null) {
                    enqueueGattOp(() -> {
                        try {
                            if (!gatt.readCharacteristic(batCh)) {
                                completeGattOp();
                            }
                        } catch (SecurityException se) {
                            completeGattOp();
                        }
                    });
                }
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
            Log.i(TAG, "Watch 4S CCCD write complete (" +
                    (descriptor != null && descriptor.getCharacteristic() != null
                            ? descriptor.getCharacteristic().getUuid().toString().substring(4, 8) : "?")
                    + ") status=" + status);
            completeGattOp();
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, byte[] value, int status) {
            handleBatteryRead(characteristic, value, status);
            completeGattOp();
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
            if (Build.VERSION.SDK_INT < 33) {
                handleBatteryRead(characteristic, characteristic != null ? characteristic.getValue() : null, status);
                completeGattOp();
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
            completeGattOp();
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, byte[] value) {
            handleWatchNotify(characteristic, value);
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
            if (Build.VERSION.SDK_INT < 33 && characteristic != null) {
                handleWatchNotify(characteristic, characteristic.getValue());
            }
        }
    };

    private void enqueueEnableNotify(BluetoothGatt gatt, BluetoothGattCharacteristic ch, String label) {
        enqueueGattOp(() -> {
            try {
                boolean localOk = gatt.setCharacteristicNotification(ch, true);
                BluetoothGattDescriptor cccd = ch.getDescriptor(BleHrProtocol.UUID_CCCD);
                if (cccd == null) {
                    Log.i(TAG, "Watch 4S " + label + " local notify=" + localOk + " (no CCCD)");
                    completeGattOp();
                    return;
                }
                boolean started = writeDescriptorCompat(gatt, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                Log.i(TAG, "Watch 4S enable notify " + label + " -> started=" + started);
                if (!started) completeGattOp();
            } catch (Throwable t) {
                Log.w(TAG, "Watch 4S enable notify " + label + " failed: " + t.getMessage());
                completeGattOp();
            }
        });
    }

    private void handleBatteryRead(BluetoothGattCharacteristic ch, byte[] value, int status) {
        if (status == BluetoothGatt.GATT_SUCCESS && ch != null
                && BleHrProtocol.UUID_BATTERY_LEVEL.equals(ch.getUuid())
                && value != null && value.length >= 1) {
            int pct = value[0] & 0xFF;
            if (pct >= 0 && pct <= 100) {
                watchBatteryPct = pct;
                Log.i(TAG, "Watch 4S battery: " + pct + "%");
            }
        }
    }

    private void handleWatchNotify(BluetoothGattCharacteristic ch, byte[] value) {
        if (ch == null || value == null || value.length == 0) return;
        UUID u = ch.getUuid();
        int bpm = -1;
        String src = "";
        if (BleHrProtocol.UUID_HR_MEASUREMENT.equals(u)) {
            bpm = BleHrProtocol.parseHeartRateMeasurement(value);
            src = "0x2A37";
        } else if (BleHrProtocol.UUID_MOYOUNG_RX3.equals(u) || BleHrProtocol.UUID_MOYOUNG_RX1.equals(u)) {
            bpm = BleHrProtocol.parseMoYoungLiveHrPacket(value);
            src = "0xFEEA";
        }
        if (bpm > 0) {
            boolean firstBeat = (lastBpmMs == 0L);
            currentBpm = bpm;
            lastBpmMs = System.currentTimeMillis();
            lastHrSource = src;
            sLastBpm = bpm;
            if (firstBeat) {
                Log.i(TAG, "Watch 4S live BPM locked (" + src + "): " + bpm + " bpm");
            } else {
                Log.d(TAG, "Watch 4S live BPM (" + src + "): " + bpm);
            }
        }
    }

    // ── 1 Hz Relay Ticker & PPG Watchdog ──────────────────────────────────────

    private final Runnable heartbeatTick = new Runnable() {
        @Override
        public void run() {
            if (stopping || !RUNNING.get()) return;
            long now = System.currentTimeMillis();

            // 1) Watch 4S PPG wake-up: if Watch 4S is connected and hasn't sent a live beat
            //    yet (e.g., user hasn't opened a workout on the watch), gently send cmd 0x68 00.
            if (watchConnected && watchTxChar != null && watchGatt != null
                    && isAutoTriggerPpgEnabled(WatchHrBridgeService.this)
                    && watchServicesReadyMs > 0L) {
                boolean stale = (lastBpmMs == 0L && (now - watchServicesReadyMs) >= PPG_WAKE_DELAY_MS)
                        || (lastBpmMs > 0L && (now - lastBpmMs) >= PPG_RETRIGGER_MS);
                if (stale && (now - lastPpgWakeMs) >= PPG_RETRIGGER_MS) {
                    lastPpgWakeMs = now;
                    triggerWatchDynamicHr();
                }
            }

            // 2) Push 1 Hz standard Bluetooth SIG 0x2A37 HR notification to connected bike computers
            boolean fresh = lastBpmMs > 0L && (now - lastBpmMs) <= STALE_BPM_MS && currentBpm >= BleHrProtocol.MIN_VALID_BPM;
            int outBpm = fresh ? currentBpm : 0;
            sLastBpm = outBpm;
            byte[] hrPayload = BleHrProtocol.encodeHeartRateMeasurement(outBpm, fresh);

            if (gattServer != null && serverHrChar != null && !subscribedDevices.isEmpty()) {
                for (BluetoothDevice central : subscribedDevices.values()) {
                    try {
                        notifyCharCompat(gattServer, central, serverHrChar, hrPayload);
                    } catch (Throwable t) {
                        Log.w(TAG, "notifyCharacteristicChanged failed for " + central.getAddress() + ": " + t.getMessage());
                    }
                }
            }

            // 3) Refresh ongoing notification + MainActivity live HUD
            publishState(buildStatusSummary());
            handler.postDelayed(this, 1000L);
        }
    };

    private void triggerWatchDynamicHr() {
        BluetoothGatt g = watchGatt;
        BluetoothGattCharacteristic tx = watchTxChar;
        if (g == null || tx == null) return;
        enqueueGattOp(() -> {
            try {
                byte[] cmd = BleHrProtocol.buildMoYoungDynamicHrCommand(true, false);
                boolean ok = writeCharCompat(g, tx, cmd, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                if (ok) {
                    sentDynamicHrStart = true;
                    Log.i(TAG, "Sent Watch 4S dynamic HR wake command (FE EA 20 06 68 00)");
                }
            } catch (Throwable t) {
                Log.w(TAG, "triggerWatchDynamicHr error: " + t.getMessage());
            } finally {
                // WRITE_TYPE_NO_RESPONSE may not fire onCharacteristicWrite on all stacks
                handler.postDelayed(this::completeGattOp, 150L);
            }
        });
    }

    private int currentBatteryPercent() {
        if (watchBatteryPct >= 0 && watchBatteryPct <= 100) {
            return watchBatteryPct;
        }
        try {
            BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int p = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (p >= 0 && p <= 100) return p;
            }
        } catch (Throwable ignored) {}
        return 100;
    }

    private String buildStatusSummary() {
        String watchPart = watchConnected
                ? (sLastBpm > 0 ? (sLastBpm + " bpm" + (lastHrSource.isEmpty() ? "" : " via " + lastHrSource))
                        : "Watch 4S connected (waiting for pulse...)")
                : "Connecting to " + getWatchName(this) + "...";

        int subCount = subscribedDevices.size();
        int connCount = Math.max(subCount, connectedCentrals.size());
        String xossPart;
        if (subCount > 0) {
            xossPart = "Streaming to " + subCount + " bike computer(s)";
        } else if (connCount > 0) {
            xossPart = "Bike computer connected";
        } else if (isAdvertisingNow) {
            String devName = "";
            try {
                if (bluetoothAdapter != null && bluetoothAdapter.getName() != null) {
                    devName = " as \"" + bluetoothAdapter.getName() + "\"";
                }
            } catch (SecurityException ignored) {}
            xossPart = "Advertising HR 0x180D" + devName + " (ready to pair on XOSS)";
        } else {
            xossPart = "Starting HR advertiser...";
        }
        return watchPart + "  •  " + xossPart;
    }

    private void publishState(String status) {
        sStatusText = status;
        sWatchConnected = watchConnected;
        sClientCount = Math.max(subscribedDevices.size(), connectedCentrals.size());
        sAdvertising = isAdvertisingNow;
        updateNotification(status);
        broadcastState();
    }

    private void broadcastState() {
        Intent i = new Intent(ACTION_BRIDGE_STATE);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_RUNNING, RUNNING.get());
        i.putExtra(EXTRA_BPM, sLastBpm);
        i.putExtra(EXTRA_WATCH_CONNECTED, sWatchConnected);
        i.putExtra(EXTRA_CLIENT_COUNT, sClientCount);
        i.putExtra(EXTRA_ADVERTISING, sAdvertising);
        i.putExtra(EXTRA_STATUS, sStatusText);
        sendBroadcast(i);
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 10, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, WatchHrBridgeService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this, 11, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title = sLastBpm > 0
                ? String.format(Locale.US, "Live HR Bridge: %d bpm", sLastBpm)
                : "Live HR Bridge (Watch 4S -> XOSS)";

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_BRIDGE)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(
                        null, "Stop Bridge", stopPi).build());
        return b.build();
    }

    private void updateNotification(String text) {
        if (!RUNNING.get()) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID_BRIDGE, buildNotification(text));
            }
        } catch (Throwable ignored) {}
    }

    // ── API 26–36 BLE Compatibility Helpers ───────────────────────────────────

    @SuppressWarnings("deprecation")
    private static boolean writeDescriptorCompat(BluetoothGatt gatt, BluetoothGattDescriptor d, byte[] value) {
        if (Build.VERSION.SDK_INT >= 33) {
            return gatt.writeDescriptor(d, value) == android.bluetooth.BluetoothStatusCodes.SUCCESS;
        }
        d.setValue(value);
        return gatt.writeDescriptor(d);
    }

    @SuppressWarnings("deprecation")
    private static boolean writeCharCompat(
            BluetoothGatt gatt, BluetoothGattCharacteristic c, byte[] value, int writeType) {
        if (Build.VERSION.SDK_INT >= 33) {
            return gatt.writeCharacteristic(c, value, writeType) == android.bluetooth.BluetoothStatusCodes.SUCCESS;
        }
        c.setWriteType(writeType);
        c.setValue(value);
        return gatt.writeCharacteristic(c);
    }

    @SuppressWarnings("deprecation")
    private static void notifyCharCompat(
            BluetoothGattServer server, BluetoothDevice device, BluetoothGattCharacteristic ch, byte[] value) {
        if (Build.VERSION.SDK_INT >= 33) {
            server.notifyCharacteristicChanged(device, ch, false, value);
        } else {
            ch.setValue(value);
            server.notifyCharacteristicChanged(device, ch, false);
        }
    }
}
