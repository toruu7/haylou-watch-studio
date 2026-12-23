package com.yingsheng.hayloufun.hr.watch

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.yingsheng.hayloufun.hr.MainActivity
import com.yingsheng.hayloufun.hr.dials.WatchfaceValidator
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Strictly On-Demand Watch 4S (LS26) BLE Service — Zero Idle Battery Drain, Zero All-Day Notification.
 *
 * Designed to coexist cleanly alongside Haylou Fun:
 *  - NEVER auto-starts on app launch or boot (`START_NOT_STICKY`, zero reconnect loops).
 *  - Opens BLE ONLY when the user explicitly requests one of three tasks:
 *      1. Direct Zero-Brick Watchface Flash (`connectAndFlashDial` -> 0xBA 01 / 0x74 / 0xFEE6 / CRC16 0xFEEA)
 *         -> Automatically disconnects, removes notification, and stops itself ~1.4s after commit.
 *      2. Watchface 3-Slot Inspection & Management (`connectAndQuerySlots` -> 0xB4 10 / 12 / 13 / 0x19)
 *         -> Also shows brightness (0x7F) if the watch reports it, and can ask the watch to ring (0x61).
 *         -> Automatically disconnects and stops itself after 45s of inactivity (or instant Disconnect tap).
 *      3. User-Toggled Live HR (`startLiveHr` / `stopLiveHr` -> 0x2A37 CCCD enable/disable)
 *         -> OFF by default; turning it OFF unsubscribes 0x2A37, disconnects BLE, removes notification, and stops itself.
 */
class Watch4sBleService : Service() {

    enum class ConnState { DISCONNECTED, SCANNING, CONNECTING, CONNECTED }

    data class LiveState(
        val connState: ConnState = ConnState.DISCONNECTED,
        val deviceName: String = "HAYLOU Watch 4S",
        val deviceMac: String = "",
        val batteryPct: Int = -1,
        val liveBpm: Int? = null,
        val liveHrStreaming: Boolean = false,
        val firmwareRev: String = "",
        val statusText: String = "Idle (BLE released)",
        val flashingDial: Boolean = false,
        val flashProgressPct: Int = 0,
        val flashLabel: String = "",
        val jieliSupport: Watch4sProtocol.JieliSupportInfo? = null,
        val downloadedFaceIds: List<Int> = emptyList(),
        /** Null until the watch reports it; stays null on watches without this setting. */
        val brightness: Watch4sProtocol.Brightness? = null,
        /** True once the watch has had time to answer the brightness question. */
        val brightnessChecked: Boolean = false
    )

    interface Listener {
        fun onWatchStateChanged(state: LiveState)
    }

    companion object {
        const val ACTION_QUERY_SLOTS = "com.yingsheng.hayloufun.hr.WATCH_QUERY_SLOTS"
        const val ACTION_FLASH_DIAL = "com.yingsheng.hayloufun.hr.WATCH_FLASH_DIAL"
        const val ACTION_START_LIVE_HR = "com.yingsheng.hayloufun.hr.WATCH_START_LIVE_HR"
        const val ACTION_STOP_LIVE_HR = "com.yingsheng.hayloufun.hr.WATCH_STOP_LIVE_HR"
        const val ACTION_DISCONNECT = "com.yingsheng.hayloufun.hr.WATCH_DISCONNECT"

        private const val NOTIF_CHANNEL_ID = "velopulse_watch4s_ble"
        private const val NOTIF_ID = 4101
        private const val SLOT_IDLE_RELEASE_MS = 45_000L

        private val listeners = CopyOnWriteArraySet<Listener>()

        @Volatile
        var currentState: LiveState = LiveState()
            private set

        @Volatile
        private var instance: Watch4sBleService? = null

        private data class PendingFlash(
            val binBytes: ByteArray,
            val title: String,
            val onDone: (ok: Boolean, msg: String) -> Unit
        )

        @Volatile
        private var pendingOneShotFlash: PendingFlash? = null

        @Volatile
        private var pendingFind: ((ok: Boolean, msg: String) -> Unit)? = null

        fun addListener(l: Listener) {
            listeners.add(l)
            l.onWatchStateChanged(currentState)
        }

        fun removeListener(l: Listener) {
            listeners.remove(l)
        }

        fun getInstance(): Watch4sBleService? = instance

        /** Prompt for Android 12+ Nearby Devices permission if missing; returns true when ready. */
        fun ensureBlePermissions(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 31) return true
            val missing = ArrayList<String>()
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (missing.isEmpty()) return true
            if (context is android.app.Activity) {
                context.requestPermissions(missing.toTypedArray(), 1011)
            }
            return false
        }

        /**
         * 1-Tap On-Demand Watchface Flasher:
         * Connects over BLE, validates & flashes via 0x74/0xFEE6 + CRC16(0xFEEA),
         * then automatically disconnects & removes the notification so Haylou Fun resumes cleanly.
         */
        fun connectAndFlashDial(
            context: Context,
            binBytes: ByteArray,
            title: String,
            onDone: (ok: Boolean, msg: String) -> Unit
        ) {
            if (!ensureBlePermissions(context)) {
                onDone(false, "Allow Nearby Devices permission, then tap Flash again")
                return
            }
            val check = WatchfaceValidator.validate(binBytes)
            if (!check.valid) {
                onDone(false, "Safety Validator blocked flash: ${check.reason}")
                return
            }
            val svc = instance
            if (svc != null && currentState.connState == ConnState.CONNECTED) {
                svc.releaseAfterCurrentFlash = !svc.wantLiveHr
                svc.startDirectDialFlash(binBytes, title, onDone)
                return
            }
            pendingOneShotFlash = PendingFlash(binBytes, title, onDone)
            val i = Intent(context, Watch4sBleService::class.java).setAction(ACTION_FLASH_DIAL)
            startFg(context, i)
        }

        /** On-demand Watchface 3-slot inspection (auto-releases BLE after 45s idle). */
        fun connectAndQuerySlots(context: Context) {
            if (!ensureBlePermissions(context)) return
            val svc = instance
            if (svc != null && currentState.connState == ConnState.CONNECTED) {
                svc.queryForInspection()
                svc.resetIdleReleaseTimer()
                return
            }
            val i = Intent(context, Watch4sBleService::class.java).setAction(ACTION_QUERY_SLOTS)
            startFg(context, i)
        }

        /**
         * Ask the watch to ring, connecting first if needed. The watch sends no answer to this command, so
         * success only means the request was sent.
         */
        fun connectAndFindWatch(context: Context, onDone: (ok: Boolean, msg: String) -> Unit) {
            if (!ensureBlePermissions(context)) {
                onDone(false, "Allow Nearby Devices permission, then tap Find My Watch again")
                return
            }
            val svc = instance
            if (svc != null && svc.flashPhase != FlashPhase.IDLE) {
                onDone(false, "Busy sending a watch face. Try again when it's done.")
                return
            }
            pendingFind = onDone
            if (svc != null && currentState.connState == ConnState.CONNECTED) {
                svc.sendPendingFind()
                svc.resetIdleReleaseTimer()
                return
            }
            startFg(context, Intent(context, Watch4sBleService::class.java).setAction(ACTION_QUERY_SLOTS))
        }

        /** Returns false (without calling [onDone]) when the watch isn't connected or never reported a brightness. */
        fun setBrightnessIfConnected(level: Int, onDone: (ok: Boolean, msg: String) -> Unit): Boolean {
            val svc = instance ?: return false
            val reported = currentState.brightness ?: return false
            if (currentState.connState != ConnState.CONNECTED || svc.flashPhase != FlashPhase.IDLE) return false
            svc.startBrightnessChange(level.coerceIn(reported.min, reported.max), reported, onDone)
            svc.resetIdleReleaseTimer()
            return true
        }

        /** Explicitly turn Live HR streaming ON. */
        fun startLiveHr(context: Context) {
            if (!ensureBlePermissions(context)) return
            val i = Intent(context, Watch4sBleService::class.java).setAction(ACTION_START_LIVE_HR)
            startFg(context, i)
        }

        /** Explicitly turn Live HR streaming OFF, disconnect BLE, and clear notification immediately. */
        fun stopLiveHr(context: Context) {
            val svc = instance
            if (svc != null) {
                svc.stopLiveHrInternal()
            } else {
                requestDisconnect(context)
            }
        }

        /** Immediately disconnect Watch 4S BLE, remove notification, and stop service. */
        fun requestDisconnect(context: Context) {
            pendingOneShotFlash?.let { p ->
                pendingOneShotFlash = null
                p.onDone(false, "Cancelled by user")
            }
            val svc = instance
            if (svc != null) {
                svc.shutdownAndClearNotification("Idle (BLE released)")
            } else {
                currentState = currentState.copy(
                    connState = ConnState.DISCONNECTED,
                    liveBpm = null,
                    liveHrStreaming = false,
                    flashingDial = false,
                    flashProgressPct = 0,
                    flashLabel = "",
                    statusText = "Idle (BLE released)"
                )
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID)
                for (l in listeners) l.onWatchStateChanged(currentState)
            }
        }

        fun sendCommandIfConnected(frame: ByteArray): Boolean {
            val svc = instance ?: return false
            if (currentState.connState != ConnState.CONNECTED) return false
            svc.enqueueFee2Command(frame)
            svc.resetIdleReleaseTimer()
            return true
        }

        /**
         * Switch the watch to a face it already holds. [onDone] reports true only once the watch confirms it.
         * Returns false (without calling [onDone]) when the watch is not connected or is busy.
         */
        fun activateFaceIfConnected(faceId: Int, onDone: (ok: Boolean, msg: String) -> Unit): Boolean {
            val svc = instance ?: return false
            if (currentState.connState != ConnState.CONNECTED || svc.flashPhase != FlashPhase.IDLE) return false
            svc.startActivation(faceId, onDone)
            svc.resetIdleReleaseTimer()
            return true
        }

        fun querySlotsIfConnected(): Boolean {
            val svc = instance ?: return false
            if (currentState.connState != ConnState.CONNECTED) return false
            if (svc.flashPhase != FlashPhase.IDLE) return false
            svc.queryForInspection()
            svc.resetIdleReleaseTimer()
            return true
        }

        private fun startFg(context: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private sealed class GattOp {
        class EnableNotify(val charUuid: String, val enable: Boolean = true) : GattOp()
        class ReadChar(val charUuid: String) : GattOp()
        class WriteCmd(val bytes: ByteArray, var retriesLeft: Int = 3) : GattOp()
        class WriteBulk(val bytes: ByteArray, var retriesLeft: Int = 3) : GattOp()
    }

    private enum class FlashPhase {
        IDLE,
        QUERYING_SLOTS,
        FREEING_SLOT,
        AWAITING_PKG_LEN,
        STREAMING,
        COMMITTING_CRC,
        ACTIVATING_ID,
        VERIFYING
    }

    private class PendingBrightness(val level: Int, val onDone: (Boolean, String) -> Unit)
    private class PendingActivation(val faceId: Int, val onDone: (Boolean, String) -> Unit)

    private lateinit var store: Watch4sStore
    private val mainHandler = Handler(Looper.getMainLooper())

    private var gatt: BluetoothGatt? = null
    private var negotiatedMtu = 247
    private var scanning = false
    private var foregroundActive = false
    private var wantLiveHr = false
    private var wantSlotInspect = false

    private val opQueue = ArrayDeque<GattOp>()
    private var opInFlight = false
    private val fee1Reassembler = Watch4sProtocol.FrameReassembler()
    private val fee3Reassembler = Watch4sProtocol.FrameReassembler()

    // Active direct BLE JieLi watchface transfer state machine (0xB4 12/10/13/05 -> 0xBA 01 -> 0x74/0xFEE6 -> 0xB4 11/02)
    private var flashPhase: FlashPhase = FlashPhase.IDLE
    private var flashBin: ByteArray? = null
    private var flashTitle: String = ""
    private var flashPkgLen: Int = 256
    private var flashCallback: ((Boolean, String) -> Unit)? = null
    private var releaseAfterCurrentFlash = true
    private var flashDeleteAttempts = 0
    private var flashMaxByteSent = 0
    private var flashLocalCrc = 0
    private var flashAllocatedFaceId = 0
    private var verifyAttemptsLeft = 0
    private var pendingActivation: PendingActivation? = null
    private var pendingBrightness: PendingBrightness? = null
    private var gotDownloadedIdsThisQuery = false
    private var gotSupportInfoThisQuery = false
    private var pendingPhaseTimer: Runnable? = null

    private val flashTimeoutRunnable = Runnable {
        if (flashPhase != FlashPhase.IDLE) {
            abortDialFlash("Watchface transfer timed out — safe abort sent")
        }
    }

    private val activationTimeoutRunnable = Runnable {
        finishActivation(false, "The watch didn't confirm the switch. Check which face it shows.")
    }

    private val brightnessCheckedRunnable = Runnable {
        if (currentState.connState == ConnState.CONNECTED) updateState(currentState.copy(brightnessChecked = true))
    }

    private val brightnessTimeoutRunnable = Runnable {
        finishBrightness(false, "The watch didn't confirm the change. It last reported level ${currentState.brightness?.current ?: "unknown"}.")
    }

    private val idleReleaseRunnable = Runnable {
        if (!wantLiveHr && flashBin == null && pendingOneShotFlash == null) {
            shutdownAndClearNotification("Idle (BLE released)")
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = Watch4sStore(this)
        ensureChannel()
        updateState(
            currentState.copy(
                deviceName = store.watchName,
                deviceMac = store.watchMac,
                batteryPct = store.lastBatteryPct,
                firmwareRev = store.firmwareRev
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == null || action == ACTION_DISCONNECT) {
            shutdownAndClearNotification("Idle (BLE released)")
            return START_NOT_STICKY
        }
        if (action == ACTION_STOP_LIVE_HR) {
            stopLiveHrInternal()
            return START_NOT_STICKY
        }

        beginForeground(currentState)

        when (action) {
            ACTION_START_LIVE_HR -> {
                wantLiveHr = true
                mainHandler.removeCallbacks(idleReleaseRunnable)
                if (currentState.connState == ConnState.CONNECTED) {
                    enqueueOp(GattOp.EnableNotify(Watch4sProtocol.UUID_CHAR_HR_MEAS, enable = true))
                    updateState(currentState.copy(liveHrStreaming = true, statusText = "Live HR active"))
                } else {
                    updateState(currentState.copy(liveHrStreaming = true, statusText = "Starting Live HR…"))
                    connectOrScan()
                }
            }
            ACTION_FLASH_DIAL -> {
                mainHandler.removeCallbacks(idleReleaseRunnable)
                val pending = pendingOneShotFlash
                if (pending == null) {
                    if (!wantLiveHr) shutdownAndClearNotification("Idle (BLE released)")
                    return START_NOT_STICKY
                }
                if (currentState.connState == ConnState.CONNECTED) {
                    pendingOneShotFlash = null
                    releaseAfterCurrentFlash = !wantLiveHr
                    startDirectDialFlash(pending.binBytes, pending.title, pending.onDone)
                } else {
                    connectOrScan()
                }
            }
            ACTION_QUERY_SLOTS -> {
                wantSlotInspect = true
                if (currentState.connState == ConnState.CONNECTED) {
                    queryForInspection()
                    sendPendingFind()
                    resetIdleReleaseTimer()
                } else {
                    connectOrScan()
                }
            }
            else -> {
                if (!wantLiveHr && flashBin == null) {
                    shutdownAndClearNotification("Idle (BLE released)")
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun beginForeground(st: LiveState) {
        foregroundActive = true
        val notif = buildNotification(st)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Throwable) {
            try {
                startForeground(NOTIF_ID, notif)
            } catch (_: Throwable) {}
        }
    }

    private fun stopLiveHrInternal() {
        wantLiveHr = false
        val wasConnected = currentState.connState == ConnState.CONNECTED
        if (wasConnected) {
            enqueueOp(GattOp.EnableNotify(Watch4sProtocol.UUID_CHAR_HR_MEAS, enable = false))
        }
        updateState(
            currentState.copy(
                liveBpm = null,
                liveHrStreaming = false,
                statusText = "Live HR stopped"
            )
        )
        if (flashBin == null && pendingOneShotFlash == null) {
            if (wasConnected) {
                // Give CCCD disable write ~280ms to flush to the watch, then close GATT & stop service completely.
                mainHandler.postDelayed({
                    if (!wantLiveHr && flashBin == null && pendingOneShotFlash == null) {
                        shutdownAndClearNotification("Idle (BLE released)")
                    }
                }, 280L)
            } else {
                shutdownAndClearNotification("Idle (BLE released)")
            }
        }
    }

    private fun resetIdleReleaseTimer() {
        mainHandler.removeCallbacks(idleReleaseRunnable)
        if (!wantLiveHr && flashBin == null && pendingOneShotFlash == null) {
            mainHandler.postDelayed(idleReleaseRunnable, SLOT_IDLE_RELEASE_MS)
        }
    }

    private fun shutdownAndClearNotification(reason: String) {
        wantLiveHr = false
        wantSlotInspect = false
        mainHandler.removeCallbacksAndMessages(null)
        pendingOneShotFlash?.let { p ->
            pendingOneShotFlash = null
            p.onDone(false, reason)
        }
        pendingFind?.let { done ->
            pendingFind = null
            done(false, reason)
        }
        foregroundActive = false
        disconnectInternal(reason)
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        foregroundActive = false
        wantLiveHr = false
        wantSlotInspect = false
        mainHandler.removeCallbacksAndMessages(null)
        disconnectInternal("Idle (BLE released)")
        (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID)
        if (instance === this) instance = null
    }

    private fun hasBlePermissions(): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    private fun connectOrScan() {
        if (!hasBlePermissions()) {
            shutdownAndClearNotification("Grant Nearby Devices permission in Android Settings")
            return
        }
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            shutdownAndClearNotification("Bluetooth is turned off")
            return
        }

        // 1. Direct MAC connect if remembered
        val savedMac = store.watchMac
        if (savedMac.isNotBlank() && BluetoothAdapter.checkBluetoothAddress(savedMac)) {
            connectDevice(adapter.getRemoteDevice(savedMac))
            return
        }

        // 2. Fast path: already-bonded Haylou Watch 4S
        val bonded = adapter.bondedDevices?.firstOrNull { d ->
            val n = d.name ?: ""
            n.contains("HAYLOU", ignoreCase = true) || n.contains("Watch 4S", ignoreCase = true) || n.contains("LS26", ignoreCase = true)
        }
        if (bonded != null) {
            connectDevice(bonded)
            return
        }

        // 3. One-shot 12s BLE scan (never continuous!)
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            shutdownAndClearNotification("Bluetooth scanner unavailable")
            return
        }
        scanning = true
        updateState(currentState.copy(connState = ConnState.SCANNING, statusText = "Scanning for Watch 4S…"))
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, scanCb)
        mainHandler.postDelayed({
            if (scanning) {
                stopScan()
                shutdownAndClearNotification("Watch 4S not found nearby — wake watch screen & retry")
            }
        }, 12_000L)
    }

    @SuppressLint("MissingPermission")
    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: result.scanRecord?.deviceName ?: ""
            val hasFeea = result.scanRecord?.serviceUuids?.any {
                it.uuid.toString().contains("feea", ignoreCase = true)
            } == true
            if (name.contains("HAYLOU", ignoreCase = true) || name.contains("Watch 4S", ignoreCase = true) || hasFeea) {
                stopScan()
                connectDevice(dev)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.bluetoothLeScanner?.stopScan(scanCb)
        } catch (_: Throwable) {}
    }

    @SuppressLint("MissingPermission")
    private fun connectDevice(device: BluetoothDevice) {
        stopScan()
        try { gatt?.close() } catch (_: Throwable) {}
        gatt = null
        opQueue.clear()
        opInFlight = false
        fee1Reassembler.reset()
        fee3Reassembler.reset()

        val name = device.name?.takeIf { it.isNotBlank() } ?: store.watchName
        store.watchMac = device.address
        store.watchName = name
        updateState(
            currentState.copy(
                connState = ConnState.CONNECTING,
                deviceName = name,
                deviceMac = device.address,
                statusText = "Connecting to $name…"
            )
        )
        gatt = device.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE)
        // Safety guard: never hang forever if Watch 4S is out of range
        mainHandler.postDelayed({
            if (currentState.connState == ConnState.CONNECTING) {
                shutdownAndClearNotification("Could not reach Watch 4S — keep watch nearby & retry")
            }
        }, 15_000L)
    }

    @SuppressLint("MissingPermission")
    private fun disconnectInternal(reason: String) {
        stopScan()
        mainHandler.removeCallbacks(flashTimeoutRunnable)
        mainHandler.removeCallbacks(idleReleaseRunnable)
        cancelPhaseTimer()
        if (flashPhase != FlashPhase.IDLE || flashBin != null) {
            val cb = flashCallback
            val fileWasSent = flashPhase == FlashPhase.COMMITTING_CRC ||
                flashPhase == FlashPhase.ACTIVATING_ID || flashPhase == FlashPhase.VERIFYING
            flashPhase = FlashPhase.IDLE
            flashBin = null
            flashCallback = null
            cb?.invoke(
                false,
                if (fileWasSent) {
                    "$flashTitle was sent, but the watch disconnected before confirming it. Check the watch."
                } else {
                    "Disconnected during watchface transfer"
                }
            )
        }
        finishActivation(false, "The watch disconnected before confirming the switch.")
        finishBrightness(false, "The watch disconnected before confirming the change.")
        opQueue.clear()
        opInFlight = false
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Throwable) {}
        gatt = null
        updateState(
            currentState.copy(
                connState = ConnState.DISCONNECTED,
                liveBpm = null,
                liveHrStreaming = false,
                flashingDial = false,
                flashProgressPct = 0,
                flashLabel = "",
                brightness = null,
                brightnessChecked = false,
                statusText = reason
            )
        )
    }

    @SuppressLint("MissingPermission")
    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                updateState(currentState.copy(connState = ConnState.CONNECTING, statusText = "Negotiating MTU…"))
                if (!g.requestMtu(247)) {
                    g.discoverServices()
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                mainHandler.post {
                    // Never auto-reconnect in background — release everything cleanly!
                    shutdownAndClearNotification("Watch 4S disconnected")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            negotiatedMtu = if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) mtu else 23
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post { shutdownAndClearNotification("GATT discovery failed ($status)") }
                return
            }
            mainHandler.post {
                updateState(
                    currentState.copy(
                        connState = ConnState.CONNECTED,
                        statusText = if (wantLiveHr) "Live HR active" else "Connected · MTU $negotiatedMtu"
                    )
                )
                enqueueOp(GattOp.EnableNotify(Watch4sProtocol.UUID_CHAR_FEE1_RX, enable = true))
                enqueueOp(GattOp.EnableNotify(Watch4sProtocol.UUID_CHAR_FEE3_BULK_RX, enable = true))
                enqueueOp(GattOp.ReadChar(Watch4sProtocol.UUID_CHAR_BATTERY))

                if (wantLiveHr) {
                    enqueueOp(GattOp.EnableNotify(Watch4sProtocol.UUID_CHAR_HR_MEAS, enable = true))
                    updateState(currentState.copy(liveHrStreaming = true, statusText = "Live HR streaming"))
                }

                val pending = pendingOneShotFlash
                if (pending != null) {
                    pendingOneShotFlash = null
                    releaseAfterCurrentFlash = !wantLiveHr
                    // Enqueues 0xB4 12 + 0xB4 10 strictly AFTER EnableNotify(FEE1/FEE3) completes via opQueue
                    startDirectDialFlash(pending.binBytes, pending.title, pending.onDone)
                } else if (wantSlotInspect) {
                    queryForInspection()
                    sendPendingFind()
                    resetIdleReleaseTimer()
                } else if (!wantLiveHr) {
                    // Nothing active — never linger!
                    shutdownAndClearNotification("Idle (BLE released)")
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            mainHandler.post { completeOp() }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            val v = c.value ?: ByteArray(0)
            mainHandler.post {
                handleCharRead(c.uuid.toString().lowercase(), v)
                completeOp()
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            mainHandler.post {
                handleCharRead(c.uuid.toString().lowercase(), value)
                completeOp()
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            mainHandler.post { completeOp() }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val v = c.value ?: return
            mainHandler.post { handleCharNotify(c.uuid.toString().lowercase(), v) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            mainHandler.post { handleCharNotify(c.uuid.toString().lowercase(), value) }
        }
    }

    private fun querySlotsInternal() {
        // Exact order from com.crrepa.h.a.querySupportWatchFace: 0xB4 12 (downloaded IDs) then 0xB4 10 (free flash + active ID)
        enqueueFee2Command(Watch4sProtocol.buildQueryJieliWatchFaceSlots())
        enqueueFee2Command(Watch4sProtocol.buildQueryWatchFaceList())
    }

    private fun queryForInspection() {
        querySlotsInternal()
        enqueueFee2Command(Watch4sProtocol.buildQueryBrightness())
        mainHandler.removeCallbacks(brightnessCheckedRunnable)
        mainHandler.postDelayed(brightnessCheckedRunnable, 2500L)
    }

    private fun sendPendingFind() {
        val done = pendingFind ?: return
        pendingFind = null
        if (findChar(Watch4sProtocol.UUID_CHAR_FEE2_TX) == null) {
            done(false, "This watch doesn't accept the request to ring")
            return
        }
        enqueueFee2Command(Watch4sProtocol.buildFindWatch())
        done(true, "Asked the watch to ring. Listen for it nearby.")
    }

    private fun startBrightnessChange(
        level: Int,
        reported: Watch4sProtocol.Brightness,
        onDone: (Boolean, String) -> Unit
    ) {
        mainHandler.removeCallbacks(brightnessTimeoutRunnable)
        pendingBrightness = PendingBrightness(level, onDone) // a newer tap simply replaces an older one
        enqueueFee2Command(Watch4sProtocol.buildSetBrightness(level, reported))
        // Read it back: only the watch's own answer counts as done.
        for (delay in longArrayOf(400L, 1500L)) {
            mainHandler.postDelayed({
                if (pendingBrightness != null && currentState.connState == ConnState.CONNECTED) {
                    enqueueFee2Command(Watch4sProtocol.buildQueryBrightness())
                }
            }, delay)
        }
        mainHandler.postDelayed(brightnessTimeoutRunnable, 3000L)
    }

    private fun finishBrightness(ok: Boolean, msg: String) {
        val p = pendingBrightness ?: return
        pendingBrightness = null
        mainHandler.removeCallbacks(brightnessTimeoutRunnable)
        p.onDone(ok, msg)
    }

    // ── Serialized GATT Operation Queue ──

    private fun enqueueOp(op: GattOp) {
        opQueue.addLast(op)
        drainQueue()
    }

    fun enqueueFee2Command(frame: ByteArray) {
        val maxPayload = Watch4sProtocol.computeJieliWriteChunkSize(negotiatedMtu)
        var pos = 0
        while (pos < frame.size) {
            val end = minOf(frame.size, pos + maxPayload)
            enqueueOp(GattOp.WriteCmd(frame.copyOfRange(pos, end)))
            pos = end
        }
    }

    private fun enqueueFee6Chunk(chunk: ByteArray) {
        // Strict multiple-of-4 sub-packet size matching com.crrepa.l.b.k (244B for MTU 247)
        val maxPayload = Watch4sProtocol.computeJieliWriteChunkSize(negotiatedMtu)
        var pos = 0
        while (pos < chunk.size) {
            val end = minOf(chunk.size, pos + maxPayload)
            enqueueOp(GattOp.WriteBulk(chunk.copyOfRange(pos, end)))
            pos = end
        }
    }

    private fun findChar(uuidStr: String): BluetoothGattCharacteristic? {
        val g = gatt ?: return null
        val target = UUID.fromString(uuidStr)
        for (svc in g.services) {
            val c = svc.getCharacteristic(target)
            if (c != null) return c
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun drainQueue() {
        if (opInFlight) return
        val g = gatt ?: return
        val next = opQueue.pollFirst() ?: return
        opInFlight = true
        when (next) {
            is GattOp.EnableNotify -> {
                val c = findChar(next.charUuid)
                if (c == null) {
                    completeOp(); return
                }
                g.setCharacteristicNotification(c, next.enable)
                val cccd = c.getDescriptor(UUID.fromString(Watch4sProtocol.UUID_CCCD))
                if (cccd == null) {
                    completeOp(); return
                }
                val descVal = if (next.enable) {
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                } else {
                    BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                }
                val ok = if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(cccd, descVal) == 0
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = descVal
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
                if (!ok) completeOp()
            }
            is GattOp.ReadChar -> {
                val c = findChar(next.charUuid)
                if (c == null || !g.readCharacteristic(c)) completeOp()
            }
            is GattOp.WriteCmd -> {
                val c = findChar(Watch4sProtocol.UUID_CHAR_FEE2_TX)
                if (c == null) {
                    completeOp(); return
                }
                val ok = writeCharBytes(g, c, next.bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                if (!ok) {
                    if (next.retriesLeft > 0) {
                        next.retriesLeft--
                        opQueue.addFirst(next)
                        opInFlight = false
                        mainHandler.postDelayed({ drainQueue() }, 25L)
                    } else {
                        completeOp()
                    }
                }
            }
            is GattOp.WriteBulk -> {
                val c = findChar(Watch4sProtocol.UUID_CHAR_FEE6_DIAL_TX)
                if (c == null) {
                    completeOp(); return
                }
                val ok = writeCharBytes(g, c, next.bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                if (!ok) {
                    if (next.retriesLeft > 0) {
                        next.retriesLeft--
                        opQueue.addFirst(next)
                        opInFlight = false
                        mainHandler.postDelayed({ drainQueue() }, 25L)
                    } else {
                        completeOp()
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeCharBytes(
        g: BluetoothGatt,
        c: BluetoothGattCharacteristic,
        data: ByteArray,
        writeType: Int
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, data, writeType) == 0
        } else {
            @Suppress("DEPRECATION")
            c.writeType = writeType
            @Suppress("DEPRECATION")
            c.value = data
            @Suppress("DEPRECATION")
            g.writeCharacteristic(c)
        }
    }

    private fun completeOp() {
        opInFlight = false
        if (opQueue.isNotEmpty()) drainQueue()
    }

    // ── Incoming GATT Reads & Notifications ──

    private fun handleCharRead(uuid: String, data: ByteArray) {
        when {
            uuid.contains("2a19") && data.isNotEmpty() -> {
                val pct = data[0].toInt() and 0xFF
                store.recordBatterySample(pct)
                updateState(currentState.copy(batteryPct = pct))
            }
            (uuid.contains("2a26") || uuid.contains("2a28")) && data.isNotEmpty() -> {
                val fw = String(data, StandardCharsets.UTF_8).trim('\u0000', ' ')
                store.firmwareRev = fw
                updateState(currentState.copy(firmwareRev = fw))
            }
        }
    }

    private fun handleCharNotify(uuid: String, data: ByteArray) {
        when {
            uuid.contains("2a37") -> {
                if (!wantLiveHr) return
                val bpm = Watch4sProtocol.parseSigHeartRate(data)
                if (bpm != null) {
                    updateState(currentState.copy(liveBpm = bpm, liveHrStreaming = true))
                }
            }
            uuid.contains("fee1") -> {
                for (f in fee1Reassembler.feed(data)) handleFeeaFrame(f)
            }
            uuid.contains("fee3") -> {
                for (f in fee3Reassembler.feed(data)) handleFeeaFrame(f)
            }
        }
    }

    private fun handleFeeaFrame(frame: Watch4sProtocol.Frame) {
        when (frame.cmdId) {
            Watch4sProtocol.CMD_JIELI_INFO -> {
                val pkgLen = Watch4sProtocol.parseJieliPackageLength(frame.payload)
                if (pkgLen != null && flashBin != null) {
                    flashPkgLen = pkgLen
                    if (flashPhase == FlashPhase.AWAITING_PKG_LEN) {
                        beginWatchFaceStream()
                    }
                }
            }
            Watch4sProtocol.CMD_SET_BRIGHTNESS -> {
                Watch4sProtocol.parseBrightness(frame.payload)?.let { b ->
                    updateState(currentState.copy(brightness = b, brightnessChecked = true))
                    if (pendingBrightness?.level == b.current) finishBrightness(true, "Brightness is now ${b.current} of ${b.max}")
                }
            }
            Watch4sProtocol.CMD_WATCHFACE_TRANS -> {
                handleWatchFaceTransFrame(frame.payload)
            }
            Watch4sProtocol.CMD_WATCHFACE_CTRL -> {
                if (frame.payload.isEmpty()) return
                val sub = frame.payload[0].toInt() and 0xFF
                val body = frame.payload.copyOfRange(1, frame.payload.size)
                when (sub) {
                    0x12 -> {
                        // 0xB4 12 -> packed u32 LE downloaded JieLi cloud watchface IDs (com.crrepa.j.w0.b)
                        val ids = Watch4sProtocol.parseJieliDownloadedIds(body)
                        updateState(currentState.copy(downloadedFaceIds = ids))
                        if (flashPhase == FlashPhase.QUERYING_SLOTS) {
                            gotDownloadedIdsThisQuery = true
                            if (gotSupportInfoThisQuery) {
                                cancelPhaseTimer()
                                evaluateSpaceOrProceed()
                            }
                        } else if (flashPhase == FlashPhase.VERIFYING) {
                            gotDownloadedIdsThisQuery = true
                            if (gotSupportInfoThisQuery) concludeVerification()
                        }
                    }
                    0x10 -> {
                        // 0xB4 10 -> CRPJieliSupportWatchFaceInfo: displayWatchFace + remaining free bytes (com.crrepa.j.w0.e)
                        Watch4sProtocol.parseJieliSupportInfo(body)?.let { info ->
                            updateState(currentState.copy(jieliSupport = info))
                            if (pendingActivation?.faceId == info.displayWatchFace) {
                                finishActivation(true, "The watch is now showing this face")
                            }
                            if (flashPhase == FlashPhase.VERIFYING) {
                                gotSupportInfoThisQuery = true
                                if (gotDownloadedIdsThisQuery || info.displayWatchFace == flashAllocatedFaceId) {
                                    concludeVerification()
                                }
                            }
                            if (flashPhase == FlashPhase.QUERYING_SLOTS) {
                                gotSupportInfoThisQuery = true
                                if (gotDownloadedIdsThisQuery) {
                                    cancelPhaseTimer()
                                    evaluateSpaceOrProceed()
                                } else {
                                    // Brief grace window in case 0xB4 12 arrives right after (or watch has 0 cloud faces)
                                    schedulePhaseTimer(350L) {
                                        if (flashPhase == FlashPhase.QUERYING_SLOTS) {
                                            evaluateSpaceOrProceed()
                                        }
                                    }
                                }
                            }
                        }
                    }
                    0x05 -> {
                        // 0xB4 05 -> JieLi delete completion ACK (com.crrepa.m.a.X0 offset 00fe..0110)
                        val ok = Watch4sProtocol.parseJieliDeleteResult(body) == true
                        if (flashPhase == FlashPhase.FREEING_SLOT) {
                            cancelPhaseTimer()
                            resetFlashTimeout()
                            if (ok) {
                                schedulePhaseTimer(250L) {
                                    if (flashPhase == FlashPhase.FREEING_SLOT) {
                                        querySlotsAndCheckSpace()
                                    }
                                }
                            } else {
                                failDialFlash(
                                    "Watch 4S could not delete old dial slot — remove a dial on watch & retry",
                                    sendAbort0x74 = false
                                )
                            }
                        } else if (wantSlotInspect) {
                            mainHandler.postDelayed({
                                if (currentState.connState == ConnState.CONNECTED && flashPhase == FlashPhase.IDLE) {
                                    querySlotsInternal()
                                }
                            }, 250L)
                        }
                    }
                    0x02 -> {
                        // 0xB4 02 -> Watchface install/activation state (com.crrepa.m.a.X0 offset 0111..0121)
                        val ok = Watch4sProtocol.parseJieliInstallState(body) ?: return
                        if (flashPhase == FlashPhase.IDLE && pendingActivation != null) {
                            finishActivation(ok, if (ok) "The watch switched to this face" else "The watch refused to switch to this face")
                        }
                        if (flashPhase == FlashPhase.ACTIVATING_ID || flashPhase == FlashPhase.VERIFYING) {
                            cancelPhaseTimer()
                            if (ok) {
                                finishDialFlashSuccess()
                            } else {
                                failDialFlash(
                                    "Watch 4S rejected watchface activation — retry or free a watch slot",
                                    sendAbort0x74 = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // ── Zero-Brick Direct BLE JieLi Watchface State Machine ──
    // Bit-exact with Haylou Fun (CrpWatchControlHelper -> com.crrepa.b1.a -> com.crrepa.l0.d -> e0.onTransCompleted):
    //   1. Query 0xB4 12 (downloaded IDs) + 0xB4 10 (remaining free flash bytes)
    //   2. If free bytes <= fileSize + 4096, delete oldest cloud ID via 0xB4 13, WAIT for 0xB4 05 ACK, and re-query
    //   3. Query optimal JieLi chunk size via 0xBA 01
    //   4. Stream binary via 0x74 <size BE> + 0xFEE6 (4-byte aligned sub-packets)
    //   5. Verify Watch 4S CRC16 (seed 0xFEEA) -> send 0x74 00 00 00 00
    //   6. Wait 1,000 ms (exact com.crrepa.l0.d.checkFileCRC) -> send MANDATORY 0xB4 11 <uniqueFaceId LE> 01
    //      so Watch 4S registers the dial ID, exits the loading screen, and activates the new watchface!

    private fun startDirectDialFlash(
        binBytes: ByteArray,
        title: String,
        onDone: (Boolean, String) -> Unit
    ) {
        if (flashPhase != FlashPhase.IDLE || flashBin != null) {
            onDone(false, "Another watchface transfer is already running")
            return
        }
        val check = WatchfaceValidator.validate(binBytes)
        if (!check.valid) {
            onDone(false, "Safety Validator blocked flash: ${check.reason}")
            return
        }

        mainHandler.removeCallbacks(idleReleaseRunnable)
        cancelPhaseTimer()
        flashBin = binBytes
        flashTitle = title
        flashPkgLen = 256
        flashCallback = onDone
        flashDeleteAttempts = 0
        flashMaxByteSent = 0
        flashLocalCrc = Watch4sProtocol.crc16(binBytes, 0, binBytes.size, initCrc = 0xFEEA)
        flashAllocatedFaceId = 0

        querySlotsAndCheckSpace()
    }

    private fun querySlotsAndCheckSpace() {
        val bin = flashBin ?: return
        flashPhase = FlashPhase.QUERYING_SLOTS
        gotDownloadedIdsThisQuery = false
        gotSupportInfoThisQuery = false
        updateState(
            currentState.copy(
                flashingDial = true,
                flashProgressPct = 1,
                flashLabel = "Checking Watch 4S storage for $flashTitle (${bin.size / 1024} KB)…",
                statusText = "Checking watchface storage…"
            )
        )
        querySlotsInternal()
        resetFlashTimeout()
        schedulePhaseTimer(2500L) {
            if (flashPhase == FlashPhase.QUERYING_SLOTS && flashBin != null) {
                evaluateSpaceOrProceed()
            }
        }
    }

    private fun evaluateSpaceOrProceed() {
        val bin = flashBin ?: return
        val support = currentState.jieliSupport
        val downloaded = currentState.downloadedFaceIds
        val neededBytes = bin.size + 4096

        if (support != null && support.watchFaceMaxSizeBytes <= neededBytes) {
            if (downloaded.isNotEmpty() && flashDeleteAttempts < 5) {
                flashDeleteAttempts++
                val victimId = downloaded.firstOrNull { it != support.displayWatchFace } ?: downloaded.first()
                flashPhase = FlashPhase.FREEING_SLOT
                updateState(
                    currentState.copy(
                        flashingDial = true,
                        flashProgressPct = 1,
                        flashLabel = "Freeing watch slot #${victimId.toString(16).uppercase()} (${support.watchFaceMaxSizeBytes / 1024} KB free)…",
                        statusText = "Clearing oldest watchface to make room…"
                    )
                )
                enqueueFee2Command(Watch4sProtocol.buildDeleteJieliWatchFaces(intArrayOf(victimId)))
                resetFlashTimeout()
                schedulePhaseTimer(4500L) {
                    if (flashPhase == FlashPhase.FREEING_SLOT && flashBin != null) {
                        querySlotsAndCheckSpace()
                    }
                }
                return
            }
            failDialFlash(
                "Not enough watchface storage on Watch 4S (${support.watchFaceMaxSizeBytes / 1024} KB free, need ${(neededBytes + 1023) / 1024} KB)",
                sendAbort0x74 = false
            )
            return
        }

        requestPackageLengthAndStream()
    }

    private fun requestPackageLengthAndStream() {
        val bin = flashBin ?: return
        flashPhase = FlashPhase.AWAITING_PKG_LEN
        updateState(
            currentState.copy(
                flashingDial = true,
                flashProgressPct = 2,
                flashLabel = "Preparing $flashTitle (${bin.size / 1024} KB)…",
                statusText = "Querying JieLi block size (0xBA 01)…"
            )
        )
        enqueueFee2Command(Watch4sProtocol.buildQueryJieliPackageLength())
        resetFlashTimeout()
        schedulePhaseTimer(2500L) {
            if (flashPhase == FlashPhase.AWAITING_PKG_LEN && flashBin != null) {
                flashPkgLen = 256
                beginWatchFaceStream()
            }
        }
    }

    private fun beginWatchFaceStream() {
        val bin = flashBin ?: return
        cancelPhaseTimer()
        flashPhase = FlashPhase.STREAMING
        flashMaxByteSent = 0
        updateState(
            currentState.copy(
                flashingDial = true,
                flashProgressPct = 2,
                flashLabel = "Streaming $flashTitle (${bin.size / 1024} KB · ${flashPkgLen}B blocks)…",
                statusText = "Sending watchface binary…"
            )
        )
        enqueueFee2Command(Watch4sProtocol.buildStartWatchFaceTransfer(bin.size))
        resetFlashTimeout()
    }

    private fun handleWatchFaceTransFrame(payload: ByteArray) {
        val bin = flashBin ?: return
        if (flashPhase != FlashPhase.STREAMING) return
        val ev = Watch4sProtocol.parseDialTransEvent(payload) ?: return
        resetFlashTimeout()

        if (ev.isComplete) {
            // Distinguish Watch 4S early transfer rejection (e.g. 0x74 FF FF 00 01 before full binary sent) from end-of-file CRC16
            if (flashMaxByteSent < bin.size) {
                failDialFlash(
                    "Watch 4S stopped transfer early at ${flashMaxByteSent / 1024}/${bin.size / 1024} KB (code 0x${ev.deviceCrc16.toString(16)}) — free a watch slot & retry",
                    sendAbort0x74 = true
                )
                return
            }

            val crcOk = (flashLocalCrc == ev.deviceCrc16)
            if (!crcOk) {
                failDialFlash(
                    "CRC16 mismatch (watch 0x${ev.deviceCrc16.toString(16)} vs local 0x${flashLocalCrc.toString(16)}) — safely discarded",
                    sendAbort0x74 = true
                )
                return
            }

            // CRC16 matched! Send 0x74 00 00 00 00, wait 1000ms (com.crrepa.l0.d.checkFileCRC), then send 0xB4 11 <faceId LE> 01!
            enqueueFee2Command(Watch4sProtocol.buildWatchFaceCheckResult(true))
            flashPhase = FlashPhase.COMMITTING_CRC
            updateState(
                currentState.copy(
                    flashingDial = true,
                    flashProgressPct = 99,
                    flashLabel = "Activating $flashTitle on Watch 4S…",
                    statusText = "CRC16 0x${flashLocalCrc.toString(16).uppercase()} verified · registering dial ID…"
                )
            )
            resetFlashTimeout()
            schedulePhaseTimer(1000L) {
                if (flashPhase == FlashPhase.COMMITTING_CRC && flashBin != null) {
                    sendJieliActivateCommit()
                }
            }
            return
        }

        val startOff = ev.chunkIndex * flashPkgLen
        if (startOff >= bin.size) {
            failDialFlash("Invalid chunk offset ${ev.chunkIndex} from watch", sendAbort0x74 = true)
            return
        }
        val endOff = minOf(bin.size, startOff + flashPkgLen)
        if (endOff > flashMaxByteSent) flashMaxByteSent = endOff
        val chunk = bin.copyOfRange(startOff, endOff)
        enqueueFee6Chunk(chunk)

        val pct = ((endOff.toLong() * 98L) / bin.size).toInt().coerceIn(2, 98)
        updateState(
            currentState.copy(
                flashingDial = true,
                flashProgressPct = pct,
                flashLabel = "Flashing $flashTitle · $pct%",
                statusText = "Transferring ${endOff / 1024} / ${bin.size / 1024} KB…"
            )
        )
    }

    private fun sendJieliActivateCommit() {
        flashPhase = FlashPhase.ACTIVATING_ID
        val faceId = allocateUniqueJieliFaceId(flashTitle, flashLocalCrc, currentState.downloadedFaceIds)
        flashAllocatedFaceId = faceId
        enqueueFee2Command(Watch4sProtocol.buildRegisterJieliWatchFaceId(faceId, activate = true))
        updateState(
            currentState.copy(
                flashingDial = true,
                flashProgressPct = 100,
                flashLabel = "Switching Watch 4S to $flashTitle…",
                statusText = "Activating dial #${faceId.toString(16).uppercase()}…"
            )
        )
        resetFlashTimeout()
        // Normally the watch answers 0xB4 02 00. If it stays silent, ask it what it is showing instead of assuming.
        verifyAttemptsLeft = 2
        schedulePhaseTimer(2800L) {
            if (flashPhase == FlashPhase.ACTIVATING_ID) {
                verifyInstall()
            }
        }
    }

    private fun verifyInstall() {
        verifyAttemptsLeft--
        flashPhase = FlashPhase.VERIFYING
        gotDownloadedIdsThisQuery = false
        gotSupportInfoThisQuery = false
        updateState(
            currentState.copy(
                flashLabel = "Asking the watch about $flashTitle…",
                statusText = "Waiting for the watch to confirm…"
            )
        )
        querySlotsInternal()
        resetFlashTimeout()
        schedulePhaseTimer(3000L) {
            if (flashPhase == FlashPhase.VERIFYING) concludeVerification()
        }
    }

    private fun concludeVerification() {
        cancelPhaseTimer()
        val verdict = Watch4sProtocol.judgeInstall(
            faceId = flashAllocatedFaceId,
            displayedFaceId = if (gotSupportInfoThisQuery) currentState.jieliSupport?.displayWatchFace else null,
            faceIdsOnWatch = if (gotDownloadedIdsThisQuery) currentState.downloadedFaceIds else null
        )
        if (verdict == Watch4sProtocol.InstallVerdict.SHOWING) {
            finishDialFlashSuccess()
            return
        }
        if (verifyAttemptsLeft > 0) {
            // The watch may still be registering the face: ask once more.
            schedulePhaseTimer(1500L) {
                if (flashPhase == FlashPhase.VERIFYING) verifyInstall()
            }
            return
        }
        failDialFlash(
            if (verdict == Watch4sProtocol.InstallVerdict.ON_WATCH_NOT_SHOWING) {
                "$flashTitle is on the watch, but the watch hasn't switched to it. Choose it on the watch."
            } else {
                "$flashTitle was sent, but the watch didn't confirm it. Check the watch before trying again."
            },
            sendAbort0x74 = false
        )
    }

    private fun startActivation(faceId: Int, onDone: (Boolean, String) -> Unit) {
        finishActivation(false, "Replaced by a newer request")
        pendingActivation = PendingActivation(faceId, onDone)
        enqueueFee2Command(Watch4sProtocol.buildRegisterJieliWatchFaceId(faceId, activate = true))
        mainHandler.postDelayed({
            if (currentState.connState == ConnState.CONNECTED && flashPhase == FlashPhase.IDLE) querySlotsInternal()
        }, 900L)
        mainHandler.postDelayed(activationTimeoutRunnable, 5000L)
    }

    private fun finishActivation(ok: Boolean, msg: String) {
        val p = pendingActivation ?: return
        pendingActivation = null
        mainHandler.removeCallbacks(activationTimeoutRunnable)
        p.onDone(ok, msg)
    }

    private fun allocateUniqueJieliFaceId(title: String, crc16: Int, existingIds: List<Int>): Int {
        var candidate = 0x0100_0000 + (((title.hashCode() * 31) xor crc16) and 0x00FF_FFFF)
        while (candidate <= 0x0000_FFFF || existingIds.contains(candidate)) {
            candidate = 0x0100_0000 + ((candidate + 1) and 0x00FF_FFFF)
        }
        return candidate
    }

    private fun finishDialFlashSuccess() {
        mainHandler.removeCallbacks(flashTimeoutRunnable)
        cancelPhaseTimer()
        val title = flashTitle
        val cb = flashCallback
        val crc = flashLocalCrc
        val faceId = flashAllocatedFaceId
        val shouldRelease = releaseAfterCurrentFlash && !wantLiveHr

        flashPhase = FlashPhase.IDLE
        flashBin = null
        flashCallback = null
        releaseAfterCurrentFlash = true

        store.activeDialTitle = title
        val updatedIds = if (faceId > 0 && !currentState.downloadedFaceIds.contains(faceId)) {
            currentState.downloadedFaceIds + faceId
        } else {
            currentState.downloadedFaceIds
        }
        val updatedSupport = currentState.jieliSupport?.copy(displayWatchFace = faceId)
        updateState(
            currentState.copy(
                flashingDial = false,
                flashProgressPct = 100,
                flashLabel = "Installed $title ✓",
                statusText = "Installed $title on Watch 4S",
                jieliSupport = updatedSupport,
                downloadedFaceIds = updatedIds
            )
        )
        cb?.invoke(
            true,
            "Installed $title on Watch 4S (CRC16 0x${crc.toString(16).uppercase()} · ID #${faceId.toString(16).uppercase()})!"
        )
        if (shouldRelease) {
            // Release BLE cleanly back to Haylou Fun once 0xB4 11 activation has settled
            mainHandler.postDelayed({
                if (!wantLiveHr && flashPhase == FlashPhase.IDLE && flashBin == null) {
                    shutdownAndClearNotification("Installed $title · BLE released")
                }
            }, 700L)
        }
    }

    private fun failDialFlash(reason: String, sendAbort0x74: Boolean) {
        mainHandler.removeCallbacks(flashTimeoutRunnable)
        cancelPhaseTimer()
        if (sendAbort0x74 && flashBin != null) {
            enqueueFee2Command(Watch4sProtocol.buildWatchFaceCheckResult(false))
        }
        val cb = flashCallback
        val shouldRelease = releaseAfterCurrentFlash && !wantLiveHr
        flashPhase = FlashPhase.IDLE
        flashBin = null
        flashCallback = null
        releaseAfterCurrentFlash = true

        updateState(
            currentState.copy(
                flashingDial = false,
                flashProgressPct = 0,
                flashLabel = reason,
                statusText = reason
            )
        )
        cb?.invoke(false, reason)
        if (shouldRelease) {
            mainHandler.postDelayed({
                if (!wantLiveHr && flashPhase == FlashPhase.IDLE && flashBin == null) {
                    shutdownAndClearNotification(reason)
                }
            }, 650L)
        }
    }

    fun abortDialFlash(reason: String = "Cancelled by user") {
        val sendAbort = (flashPhase == FlashPhase.STREAMING || flashPhase == FlashPhase.AWAITING_PKG_LEN)
        failDialFlash(reason, sendAbort0x74 = sendAbort)
    }

    private fun schedulePhaseTimer(delayMs: Long, action: () -> Unit) {
        cancelPhaseTimer()
        val r = Runnable {
            pendingPhaseTimer = null
            action()
        }
        pendingPhaseTimer = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelPhaseTimer() {
        pendingPhaseTimer?.let { mainHandler.removeCallbacks(it) }
        pendingPhaseTimer = null
    }

    private fun resetFlashTimeout() {
        mainHandler.removeCallbacks(flashTimeoutRunnable)
        mainHandler.postDelayed(flashTimeoutRunnable, 30_000L)
    }

    // ── Transient Active-Task Notification & State Dispatch ──

    private fun updateState(newState: LiveState) {
        currentState = newState
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (foregroundActive && newState.connState != ConnState.DISCONNECTED) {
            nm?.notify(NOTIF_ID, buildNotification(newState))
        } else {
            nm?.cancel(NOTIF_ID)
        }
        for (l in listeners) {
            mainHandler.post { l.onWatchStateChanged(newState) }
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(NOTIF_CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                NOTIF_CHANNEL_ID,
                "Watch 4S Active Transfer",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shown only while flashing a watchface or streaming Live HR"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(st: LiveState): Notification {
        val openPi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = when {
            st.flashingDial -> "Flashing Watchface · ${st.flashProgressPct}%"
            st.liveHrStreaming -> st.liveBpm?.let { "Live Heart Rate · $it bpm" } ?: "Live Heart Rate active"
            st.connState == ConnState.CONNECTED -> "${st.deviceName} (On-Demand)"
            st.connState == ConnState.SCANNING -> "Finding Watch 4S…"
            st.connState == ConnState.CONNECTING -> "Connecting to Watch 4S…"
            else -> "Watch 4S"
        }
        val text = if (st.flashingDial) st.flashLabel else st.statusText
        val b = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, NOTIF_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val stopAction = if (st.liveHrStreaming && !st.flashingDial) ACTION_STOP_LIVE_HR else ACTION_DISCONNECT
        val stopLabel = if (st.liveHrStreaming && !st.flashingDial) "Stop Live HR" else "Disconnect"
        val disconnectPi = PendingIntent.getService(
            this, 1,
            Intent(this, Watch4sBleService::class.java).setAction(stopAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openPi)
            .addAction(0, stopLabel, disconnectPi)
            .setOngoing(false)
            .build()
    }
}
