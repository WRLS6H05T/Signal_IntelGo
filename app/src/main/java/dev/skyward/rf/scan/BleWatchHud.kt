package dev.skyward.rf.scan

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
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
import androidx.core.content.ContextCompat
import dev.skyward.rf.core.CrashLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/**
 * Sends the phone's live signal counters to the Watch HUD over BLE.
 *
 * The Watch is a display, not a field board: it advertises [SERVICE] and accepts one short
 * write on [HUD] carrying three comma-separated integers: Wi-Fi, BLE and cellular counts.
 * The phone scans, connects, and rewrites the values as the scanners and boards change them.
 */
class BleWatchHud(private val context: Context) {

    companion object {
        /** Advertised by `firmware/WatchField` for the HUD link. */
        val SERVICE: UUID = UUID.fromString("7a1f5e30-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        /** Write characteristic: `wifi,ble,cell`. */
        val HUD: UUID = UUID.fromString("7a1f5e31-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        private const val RETRY_MS = 8_000L
        private const val CONNECT_TIMEOUT_MS = 12_000L
        private const val DISCOVER_TRIES = 3
        private const val DEVICE_NAME = "IntelGo-Watch"
    }

    enum class Phase { OFF, NO_PERMISSION, SEARCHING, CONNECTING, CONNECTED, FAILED }

    data class State(
        val enabled: Boolean = false,
        val connected: Boolean = false,
        val phase: Phase = Phase.OFF,
        /** Short, plain-language status line shown under the watch icon. */
        val detail: String = "",
        /** Reason for the most recent failed attempt; kept while the link retries. */
        val lastError: String? = null,
        val wifi: Int = 0,
        val ble: Int = 0,
        val cell: Int = 0,
    )

    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private var running = false
    private var gatt: BluetoothGatt? = null
    private var ready = false
    private var key = ""
    private var wantWifi = 0
    private var wantBle = 0
    private var wantCell = 0
    private var discoverTries = 0

    private val retryRunnable = Runnable { scanLocked() }
    private val connectTimeoutRunnable = Runnable {
        if (running && gatt != null && !ready) {
            failLocked(gatt, "Connection timed out. The Watch may be asleep or out of range.")
        }
    }

    fun setEnabled(on: Boolean) {
        if (on) start() else stop()
    }

    fun start() {
        main.post {
            if (running) return@post
            running = true
            _state.value = State(enabled = true, phase = Phase.SEARCHING, detail = "Looking for IntelGo-Watch")
            scanLocked()
        }
    }

    /** Drops any stale link and scans again at once; used by tapping the watch icon. */
    fun retryNow() {
        main.post {
            if (!running) {
                start()
                return@post
            }
            main.removeCallbacks(retryRunnable)
            main.removeCallbacks(connectTimeoutRunnable)
            stopScanLocked()
            closeGattLocked()
            ready = false
            _state.value = _state.value.copy(
                enabled = true,
                connected = false,
                phase = Phase.SEARCHING,
                detail = "Looking for IntelGo-Watch",
                lastError = null,
            )
            scanLocked()
        }
    }

    fun stop() {
        main.post {
            running = false
            main.removeCallbacks(retryRunnable)
            main.removeCallbacks(connectTimeoutRunnable)
            stopScanLocked()
            closeGattLocked()
            ready = false
            _state.value = State(
                enabled = false,
                phase = Phase.OFF,
                detail = "Tap the watch icon to start the HUD link",
            )
        }
    }

    /** Gives the HUD its newest counters; safe to call often from any thread. */
    fun update(wifi: Int, ble: Int, cell: Int) {
        if (wifi == wantWifi && ble == wantBle && cell == wantCell) return
        wantWifi = wifi.coerceAtLeast(0)
        wantBle = ble.coerceAtLeast(0)
        wantCell = cell.coerceAtLeast(0)
        main.post { writeLocked() }
    }

    private fun permitted(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        (granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT))

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun scanLocked() {
        if (!running || gatt != null) return
        if (!permitted()) {
            _state.value = _state.value.copy(
                connected = false,
                phase = Phase.NO_PERMISSION,
                detail = "Bluetooth permission missing. Allow Nearby devices for this app.",
                lastError = null,
            )
            retryLocked()
            return
        }
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        if (adapter == null) {
            failLocked(null, "This phone has no Bluetooth adapter.")
            return
        }
        if (!adapter.isEnabled) {
            failLocked(null, "Bluetooth is off. Turn Bluetooth on.")
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            failLocked(null, "Bluetooth LE scanner is not available.")
            return
        }
        _state.value = _state.value.copy(
            connected = false,
            phase = Phase.SEARCHING,
            detail = "Looking for IntelGo-Watch",
        )
        // No scan filter: Android stacks differ on whether a 128-bit UUID in the
        // scan response matches a filter, so every advert is checked below instead.
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching { scanner.startScan(null, settings, scanCallback) }
            .onFailure {
                CrashLog.recordQuiet(context, "ble-watch-hud-scan", it)
                failLocked(null, "Could not start BLE scan: ${it.message ?: it.javaClass.simpleName}")
            }
    }

    private fun stopScanLocked() {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return
        runCatching { scanner.stopScan(scanCallback) }
    }

    private fun scanFailText(errorCode: Int): String = when (errorCode) {
        ScanCallback.SCAN_FAILED_ALREADY_STARTED -> "BLE scan already running"
        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "Bluetooth scan registration failed"
        ScanCallback.SCAN_FAILED_INTERNAL_ERROR -> "Bluetooth scan internal error"
        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "BLE scan is not supported on this phone"
        ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES -> "Bluetooth scan is out of resources"
        ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY -> "Bluetooth scan started too often"
        else -> "Bluetooth scan error code $errorCode"
    }

    private fun isWatchResult(result: ScanResult): Boolean {
        val record = result.scanRecord
        val uuidMatch = record?.serviceUuids?.any { it.uuid == SERVICE } == true
        val name = record?.deviceName
            ?: runCatching { result.device.name }.getOrNull()
        return uuidMatch || name == DEVICE_NAME
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!isWatchResult(result)) return
            main.post {
                if (!running || gatt != null) return@post
                stopScanLocked()
                connectLocked(result.device)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                if (running && gatt == null) {
                    failLocked(null, "BLE scan failed: ${scanFailText(errorCode)}")
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectLocked(device: BluetoothDevice) {
        if (!running || gatt != null) return
        key = runCatching { device.address }.getOrNull().orEmpty()
        if (key.isBlank()) {
            failLocked(null, "The Watch advert has no Bluetooth address.")
            return
        }
        ready = false
        discoverTries = 0
        _state.value = _state.value.copy(
            phase = Phase.CONNECTING,
            detail = "Connecting to IntelGo-Watch…",
        )
        var failure: Throwable? = null
        val opened = runCatching {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }.onFailure {
            failure = it
            CrashLog.recordQuiet(context, "ble-watch-hud-connect", it)
        }.getOrNull()
        if (opened == null) {
            failLocked(null, "Could not open a Bluetooth connection: ${failure?.message ?: "unknown error"}")
            return
        }
        gatt = opened
        main.removeCallbacks(connectTimeoutRunnable)
        main.postDelayed(connectTimeoutRunnable, CONNECT_TIMEOUT_MS)
    }

    /** Converts Android/HCI/GATT status numbers to a short reason a person can read. */
    private fun gattReason(status: Int): String = when (status) {
        BluetoothGatt.GATT_SUCCESS -> "the connection closed"
        8 -> "connection timed out"
        19 -> "the Watch closed the connection"
        22 -> "the phone closed the connection"
        62 -> "connection failed"
        133 -> "Android Bluetooth error 133 (connection failed)"
        else -> "Bluetooth error $status"
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (!running || g != gatt) {
                    runCatching { g.disconnect() }
                    runCatching { g.close() }
                    return@post
                }
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            failLocked(g, "Connection failed: ${gattReason(status)}")
                            return@post
                        }
                        _state.value = _state.value.copy(
                            phase = Phase.CONNECTING,
                            detail = "Checking the Watch HUD service…",
                        )
                        // Android may keep the old GATT table for this Watch from an earlier
                        // firmware. Refresh it before asking for the HUD service.
                        refreshGattCache(g)
                        main.postDelayed({
                            if (running && gatt === g && ready.not()) {
                                val discovered = runCatching { g.discoverServices() }.getOrDefault(false)
                                if (!discovered) {
                                    failLocked(g, "Could not start service discovery.")
                                }
                            }
                        }, 250L)
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        val wasReady = ready
                        failLocked(
                            g,
                            if (wasReady) "Watch disconnected: ${gattReason(status)}"
                            else "Connection failed: ${gattReason(status)}",
                            close = false,
                        )
                    }
                    else -> {
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            failLocked(g, "Connection failed: ${gattReason(status)}")
                        }
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                if (!running || g != gatt) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failLocked(g, "Service discovery failed: ${gattReason(status)}")
                    return@post
                }
                val characteristic = g.getService(SERVICE)?.getCharacteristic(HUD)
                if (characteristic == null) {
                    // The Watch may still be publishing its table right after the link opens,
                    // or Android is holding an old cached table from the previous firmware.
                    if (discoverTries < DISCOVER_TRIES) {
                        if (discoverTries == 0) refreshGattCache(g)
                        discoverTries++
                        main.postDelayed({
                            if (running && gatt === g && ready.not()) {
                                runCatching { g.discoverServices() }
                            }
                        }, 450L)
                    } else {
                        failLocked(g, "Watch HUD service not found. Update the Watch firmware and tap the icon to retry.")
                    }
                    return@post
                }
                main.removeCallbacks(connectTimeoutRunnable)
                ready = true
                _state.value = _state.value.copy(
                    connected = true,
                    phase = Phase.CONNECTED,
                    detail = "Counters are sent to the Watch HUD",
                    lastError = null,
                )
                writeLocked()
            }
        }
    }

    private fun writeLocked() {
        if (!running || !ready) return
        val g = gatt ?: return
        val characteristic = g.getService(SERVICE)?.getCharacteristic(HUD) ?: run {
            failLocked(g, "Watch HUD characteristic not found.")
            return
        }
        val w = wantWifi
        val b = wantBle
        val c = wantCell
        val bytes = "$w,$b,$c".toByteArray(Charsets.UTF_8)
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(
                    characteristic,
                    bytes,
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
                ) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = bytes
                @Suppress("DEPRECATION")
                g.writeCharacteristic(characteristic)
            }
        }.getOrDefault(false)
        if (!ok) {
            failLocked(g, "Could not send counters to the Watch.")
            return
        }
        _state.value = _state.value.copy(
            connected = true,
            phase = Phase.CONNECTED,
            detail = "Counters are sent to the Watch HUD",
            lastError = null,
            wifi = w,
            ble = b,
            cell = c,
        )
    }

    /** Clears Android's cached GATT table for this device so the HUD service is seen. */
    @SuppressLint("PrivateApi")
    private fun refreshGattCache(g: BluetoothGatt) {
        runCatching {
            val method = g.javaClass.getMethod("refresh")
            method.invoke(g)
        }
    }

    /**
     * Marks one attempt as failed with a plain reason, drops the link and schedules a retry.
     * The reason stays in [State.lastError] while the next attempt runs, so it remains readable.
     */
    private fun failLocked(g: BluetoothGatt?, reason: String, close: Boolean = true) {
        if (g != null && g != gatt) return
        if (close) closeGattLocked() else closeGattOnlyLocked()
        ready = false
        _state.value = _state.value.copy(
            connected = false,
            phase = Phase.FAILED,
            detail = reason,
            lastError = reason,
        )
        retryLocked()
    }

    private fun closeGattLocked() {
        main.removeCallbacks(connectTimeoutRunnable)
        closeGattOnlyLocked()
    }

    private fun closeGattOnlyLocked() {
        val g = gatt
        gatt = null
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
    }

    private fun retryLocked() {
        if (!running) return
        main.removeCallbacks(retryRunnable)
        main.postDelayed(retryRunnable, RETRY_MS)
    }
}
