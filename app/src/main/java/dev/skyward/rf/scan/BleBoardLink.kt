package dev.skyward.rf.scan

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import dev.skyward.rf.core.CrashLog
import java.util.UUID

/**
 * The Attaky field tool without a cable.
 *
 * The firmware advertises one service and streams the same transcript its USB console prints -
 * `AP <mac> RSSI <dbm> CH <n> SSID=<name>` and `BLE <addr> RSSI <dbm> NAME=<name>` - split into
 * notifications and closed by an `END` line. Nothing new is decoded here: a dump goes through the
 * same [Esp32Console] parser a wired poll uses, so a sweep heard over the air lands in the drive,
 * the map and the log exactly as one heard through the bridge would.
 *
 * The link is a single central, retried on its own: a tool that walks out of range and back is
 * picked up again without the user touching anything.
 */
class BleBoardLink(
    private val context: Context,
    private val onDump: (String, String) -> Unit,
    private val onGone: (String) -> Unit,
) {

    companion object {
        /** Advertised by `firmware/AttakyField`; the service the phone scans for. */
        val SERVICE: UUID = UUID.fromString("7a1f5e20-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        /** Notifications carrying the transcript, chunked. */
        val DATA: UUID = UUID.fromString("7a1f5e21-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** How long to wait before looking for the tool again. */
        private const val RETRY_MS = 8_000L

        /** A tool that streams faster than this without an `END` is out of step; start over. */
        private const val MAX_TEXT = 64 * 1024
    }

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var running = false

    private var gatt: BluetoothGatt? = null
    private var key = ""
    private val text = StringBuilder()
    private val lines = ArrayList<String>(64)

    fun start() {
        if (running) return
        if (!permitted()) return
        running = true
        scan()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        drop()
        text.setLength(0)
        lines.clear()
    }

    private fun permitted(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        granted(Manifest.permission.BLUETOOTH) && granted(Manifest.permission.BLUETOOTH_ADMIN)
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun scan() {
        if (!running) return
        val manager = context.getSystemService(BluetoothManager::class.java) ?: return
        val adapter = manager.adapter ?: return
        if (!adapter.isEnabled) {
            retry()
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching { scanner.startScan(listOf(filter), settings, scanCallback) }
            .onFailure { CrashLog.recordQuiet(context, "ble-board-scan", it) }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!running || gatt != null) return
            val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?.bluetoothLeScanner
            runCatching { scanner?.stopScan(this) }
            connect(result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            CrashLog.recordQuiet(context, "ble-board-scan", IllegalStateException("scan $errorCode"))
            retry()
        }
    }

    private fun connect(device: BluetoothDevice) {
        key = device.address ?: return
        text.setLength(0)
        lines.clear()
        gatt = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(context, false, gattCallback)
            }
        }.onFailure { CrashLog.recordQuiet(context, "ble-board-connect", it) }.getOrNull()
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                runCatching { g.discoverServices() }
                return
            }
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val gone = key
                drop()
                if (gone.isNotBlank()) onGone(gone)
                retry()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val characteristic = g.getService(SERVICE)?.getCharacteristic(DATA) ?: return
            if (!g.setCharacteristicNotification(characteristic, true)) return
            val descriptor = characteristic.getDescriptor(CCCD) ?: return
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(descriptor)
                }
            }.onFailure { CrashLog.recordQuiet(context, "ble-board-subscribe", it) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val bytes = characteristic.value ?: return
            if (bytes.isEmpty()) return
            append(String(bytes, Charsets.UTF_8))
        }
    }

    private fun append(chunk: String) {
        if (text.length + chunk.length > MAX_TEXT) {
            // A stream that never reached END is out of step: the next dump will
            // start a fresh one rather than glue two halves together.
            text.setLength(0)
            lines.clear()
        }
        text.append(chunk)

        var newline = text.indexOf("\n")
        while (newline >= 0) {
            val line = text.substring(0, newline).trimEnd('\r')
            text.delete(0, newline + 1)
            if (line == "END") {
                flush()
            } else {
                lines.add(line)
            }
            newline = text.indexOf("\n")
        }
    }

    private fun flush() {
        if (lines.isEmpty()) return
        val dump = lines.joinToString("\n")
        lines.clear()
        // The address is the board's identity until it says otherwise: two tools
        // on the same walk must not overwrite each other's readings.
        onDump(key, dump)
    }

    private fun retry() {
        if (!running) return
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ if (running) scan() }, RETRY_MS)
    }

    private fun drop() {
        val g = gatt
        gatt = null
        if (g != null) runCatching { g.disconnect() }
        if (g != null) runCatching { g.close() }
    }
}
