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
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * ESP32 field boards without a cable: CYD, Attaky and other ESP32 boards advertise this service.
 * The Watch is not a board peer: it uses a separate HUD service and only displays counters.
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
        /** Advertised by `firmware/AttakyField`, `firmware/CydField` and other ESP32 boards. */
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

    @Volatile
    private var gatt: BluetoothGatt? = null

    @Volatile
    private var key = ""

    private val assembler = BleTranscriptAssembler(MAX_TEXT)

    fun isRunning(): Boolean = running

    fun start() {
        if (running) return
        running = true
        if (!permitted()) {
            retry()
            return
        }
        scan()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        drop()
        synchronized(assembler) { assembler.reset() }
    }

    // Before Android 12 the Bluetooth permissions are granted at install time.
    private fun permitted(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        (granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT))

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun scan() {
        if (!running || gatt != null) return
        if (!permitted()) {
            retry()
            return
        }
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
        if (scanner == null) {
            retry()
            return
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching { scanner.startScan(listOf(filter), settings, scanCallback) }
            .onFailure {
                CrashLog.recordQuiet(context, "ble-board-scan", it)
                retry()
            }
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
            // A refused scan is routine - adapter off, too many scanners, a
            // permission pulled mid-walk - so it retries rather than filing a crash.
            retry()
        }
    }

    private fun connect(device: BluetoothDevice) {
        if (!running || gatt != null) return
        key = runCatching { device.address }.getOrNull().orEmpty()
        if (key.isBlank()) {
            retry()
            return
        }
        synchronized(assembler) { assembler.reset() }
        val opened = runCatching {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }.onFailure { CrashLog.recordQuiet(context, "ble-board-connect", it) }.getOrNull()
        if (opened == null) {
            retry()
            return
        }
        gatt = opened
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!running) {
                drop(g)
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                val discovered = runCatching { g.discoverServices() }.getOrDefault(false)
                if (!discovered) fail(g)
                return
            }
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val gone = key
                drop(g)
                if (gone.isNotBlank()) onGone(gone)
                retry()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (!running || status != BluetoothGatt.GATT_SUCCESS) {
                fail(g)
                return
            }
            val characteristic = g.getService(SERVICE)?.getCharacteristic(DATA)
            if (characteristic == null) {
                fail(g)
                return
            }
            val enabled = runCatching { g.setCharacteristicNotification(characteristic, true) }
                .getOrDefault(false)
            val descriptor = characteristic.getDescriptor(CCCD)
            if (!enabled || descriptor == null) {
                fail(g)
                return
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(descriptor)
                }
            }.onFailure {
                CrashLog.recordQuiet(context, "ble-board-subscribe", it)
                fail(g)
            }
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) fail(g)
        }

        @Deprecated("Used on Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (!running) return
            @Suppress("DEPRECATION")
            val bytes = characteristic.value ?: return
            handleValue(g, characteristic, bytes)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (!running) return
            handleValue(g, characteristic, value)
        }
    }

    private fun handleValue(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        bytes: ByteArray,
    ) {
        if (g != gatt || characteristic.uuid != DATA || bytes.isEmpty()) return
        val dump = synchronized(assembler) { assembler.feed(bytes) } ?: return
        if (dump.isNotBlank()) onDump(key, dump)
    }

    /** A link that cannot get notifications is dropped and found again on the next scan. */
    private fun fail(g: BluetoothGatt) {
        if (gatt !== g && gatt != null) return
        drop(g)
        retry()
    }

    private fun retry() {
        if (!running) return
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ if (running && gatt == null) scan() }, RETRY_MS)
    }

    private fun drop(g: BluetoothGatt? = gatt) {
        if (g != null && gatt === g) gatt = null
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        synchronized(assembler) { assembler.reset() }
    }
}

/**
 * Joins BLE notification chunks into whole lines and returns one transcript at `END`.
 *
 * The firmware cuts text at 20 bytes with no regard for line or UTF-8 boundaries, so bytes are
 * buffered and decoded only once a complete line exists. Keeping this free of Android types lets
 * the chunking edge cases be tested on the JVM.
 */
internal class BleTranscriptAssembler(private val maxBytes: Int = 64 * 1024) {
    private val current = ByteArrayOutputStream()
    private val lines = ArrayList<String>()
    private var total = 0

    fun feed(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        if (total + bytes.size > maxBytes) reset()
        total += bytes.size
        var dump: String? = null
        for (b in bytes) {
            if (b == '\n'.code.toByte()) {
                val line = String(current.toByteArray(), Charsets.UTF_8).trimEnd('\r')
                current.reset()
                if (line == "END") {
                    if (lines.isNotEmpty()) dump = lines.joinToString("\n")
                    lines.clear()
                    total = 0
                } else {
                    lines.add(line)
                }
            } else {
                current.write(b.toInt())
            }
        }
        return dump
    }

    fun reset() {
        current.reset()
        lines.clear()
        total = 0
    }
}
