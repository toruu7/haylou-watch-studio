package com.yingsheng.hayloufun.hr.pulse

import android.Manifest
import android.annotation.SuppressLint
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
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.UUID

/**
 * On-demand direct BLE Heart Rate client for Haylou Watch 4S (standard GATT 0x180D / 0x2A37).
 * Connects strictly when requested by the user on the Pulse tab and disconnects cleanly
 * on toggle or lifecycle stop (zero background battery drain).
 */
class WatchLiveHrBleClient(
    private val context: Context,
    private val onStatus: (connected: Boolean, label: String) -> Unit,
    private val onBpm: (bpm: Int) -> Unit
) {
    companion object {
        private val UUID_HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        private val UUID_HR_MEASUREMENT = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        private val UUID_CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private var connected = false

    fun isActive(): Boolean = scanning || connected || gatt != null

    fun hasBlePermissions(): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun toggle() {
        if (isActive()) {
            disconnect("Live BLE off")
            return
        }
        if (!hasBlePermissions()) {
            onStatus(false, "Grant Nearby Devices permission in Sync tab first")
            return
        }
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = bm?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onStatus(false, "Turn on Bluetooth first")
            return
        }

        // Fast path: check already-bonded Haylou Watch 4S first
        val bondedWatch = adapter.bondedDevices?.firstOrNull { d ->
            val n = d.name ?: ""
            n.contains("HAYLOU", ignoreCase = true) || n.contains("Watch 4S", ignoreCase = true)
        }
        if (bondedWatch != null) {
            connectDevice(bondedWatch)
            return
        }

        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            onStatus(false, "BLE scanner unavailable")
            return
        }
        scanning = true
        onStatus(false, "Scanning Watch 4S...")
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, scanCallback)
        mainHandler.postDelayed({
            if (scanning) {
                stopScanOnly()
                onStatus(false, "Watch 4S not found")
            }
        }, 10_000L)
    }

    @SuppressLint("MissingPermission")
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: result.scanRecord?.deviceName ?: ""
            if (name.contains("HAYLOU", ignoreCase = true) || name.contains("Watch 4S", ignoreCase = true)) {
                stopScanOnly()
                connectDevice(dev)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScanOnly() {
        if (!scanning) return
        scanning = false
        try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bm?.adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Throwable) {}
    }

    @SuppressLint("MissingPermission")
    private fun connectDevice(device: BluetoothDevice) {
        onStatus(false, "Connecting ${device.name ?: "Watch 4S"}...")
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true
                mainHandler.post { onStatus(true, "Live BLE · Connected") }
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false
                mainHandler.post { disconnect("Live BLE disconnected") }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val hrSvc = g.getService(UUID_HR_SERVICE)
            val hrChar = hrSvc?.getCharacteristic(UUID_HR_MEASUREMENT)
            if (hrChar == null) {
                mainHandler.post { onStatus(true, "Connected (no 0x180D stream)") }
                return
            }
            g.setCharacteristicNotification(hrChar, true)
            val cccd = hrChar.getDescriptor(UUID_CCCD)
            if (cccd != null) {
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
            }
            mainHandler.post { onStatus(true, "Live BLE · Streaming HR") }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            handleHrBytes(characteristic.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            handleHrBytes(value)
        }
    }

    private fun handleHrBytes(data: ByteArray?) {
        if (data == null || data.size < 2) return
        val flags = data[0].toInt() and 0xFF
        val bpm = if ((flags and 0x01) != 0 && data.size >= 3) {
            (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8)
        } else {
            data[1].toInt() and 0xFF
        }
        if (bpm in 35..220) {
            mainHandler.post { onBpm(bpm) }
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect(reason: String = "Live BLE off") {
        stopScanOnly()
        connected = false
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Throwable) {}
        gatt = null
        mainHandler.post { onStatus(false, reason) }
    }
}
