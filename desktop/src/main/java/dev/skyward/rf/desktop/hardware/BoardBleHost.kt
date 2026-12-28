package dev.skyward.rf.desktop.hardware

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.simplejavable.Adapter
import org.simplejavable.BluetoothUUID
import org.simplejavable.Peripheral
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads Signal IntelGo boards over BLE, without a cable.
 *
 * WatchField, CydField and AttakyField all advertise one GATT service and notify the same
 * transcript their USB console prints, in 20-byte chunks, ending with `END`. This host scans,
 * subscribes, rebuilds the text and hands one complete transcript to [onDump]. Parsing and
 * recording happen in [SensorHost], so a board heard over the air lands in the roster, console
 * and session log exactly as one on a cable does.
 *
 * Windows has no JVM Bluetooth API, so this uses the same SimpleBLE binding [dev.skyward.rf.desktop.peer.DeskPeer]
 * uses. The binding does not expose advertised service UUIDs, so the strongest candidates are
 * connected and their GATT table is read. One board is linked at a time; a Watch, CYD or Attaky
 * in range is found again after a drop without touching anything.
 */
class BoardBleHost(
    private val scope: CoroutineScope,
    private val onDump: (String, String) -> Unit,
    private val onGone: (String) -> Unit,
    private val onNote: (String) -> Unit = {},
) {

    private companion object {
        val SERVICE = BluetoothUUID("7a1f5e20-3c6b-4a2e-9f1d-5b8c2d4e6f70")
        val DATA = BluetoothUUID("7a1f5e21-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        const val SCAN_MS = 6_000
        const val RSSI_FLOOR = -90
        const val PROBES = 10
        const val QUIET_MS = 1_500L
    }

    private var job: Job? = null
    private var link: Peripheral? = null
    private val skipUntil = ConcurrentHashMap<String, Long>()
    private val transcript = BleTranscript()

    @Volatile
    private var current = ""

    fun start() {
        if (job != null) return
        skipUntil.clear()
        onNote("searching")
        job = scope.launch(Dispatchers.IO) {
            runCatching { loop() }.onFailure { failure ->
                // A missing adapter, Bluetooth off or a native library that will not load:
                // report it instead of letting the desk look like no board exists.
                onNote("no BLE: ${failure.message ?: failure::class.simpleName}")
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        dismiss(current)
        current = ""
        link?.let { runCatching { it.disconnect() } }
        link = null
        transcript.reset()
        onNote("off")
    }

    /** Stops probing one board for a minute, for the STOP button on its row. */
    fun dismiss(identifier: String) {
        if (identifier.isBlank()) return
        skipUntil[identifier] = System.currentTimeMillis() + 60_000L
        if (current == identifier) {
            link?.let { runCatching { it.disconnect() } }
            link = null
            current = ""
        }
    }

    private suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            val adapter = runCatching { Adapter.getAdapters().firstOrNull() }.getOrNull()
            if (adapter == null) {
                onNote("no Bluetooth adapter")
                delay(15_000)
                continue
            }
            if (!runCatching { Adapter.isBluetoothEnabled() }.getOrDefault(false)) {
                onNote("Bluetooth is off in Windows")
                delay(10_000)
                continue
            }
            onNote("scanning for Signal IntelGo boards")
            val found = runCatching {
                adapter.scanFor(SCAN_MS)
                adapter.scanGetResults()
            }.getOrElse { emptyList() }

            val now = System.currentTimeMillis()
            val candidates = found
                .filter { it.isConnectable && it.rssi > RSSI_FLOOR }
                .filter { (skipUntil[it.identifier] ?: 0L) <= now }
                .sortedByDescending { it.rssi }
                .take(PROBES)

            var linked = false
            for (candidate in candidates) {
                if (!currentCoroutineContext().isActive) return
                if (tryLink(candidate)) {
                    linked = true
                    break
                }
            }
            if (!linked) {
                onNote(
                    if (found.isEmpty()) "searching · nothing in range"
                    else "searching · ${found.size} in range",
                )
                delay(QUIET_MS)
            }
        }
    }

    /** Connects, subscribes and stays until the link drops. Returns true if this board was ours. */
    private suspend fun tryLink(peripheral: Peripheral): Boolean {
        val id = peripheral.identifier
        onNote("connecting to $id")
        val connected = runCatching {
            peripheral.connect()
            peripheral.isConnected
        }.getOrDefault(false)
        if (!connected) {
            skipUntil[id] = System.currentTimeMillis() + 20_000L
            return false
        }
        val ours = runCatching {
            peripheral.services().any { it.uuid().equals(SERVICE.toString(), ignoreCase = true) }
        }.getOrDefault(false)
        if (!ours) {
            runCatching { peripheral.disconnect() }
            skipUntil[id] = System.currentTimeMillis() + 30_000L
            return false
        }

        transcript.reset()
        link = peripheral
        current = id
        val subscribed = runCatching {
            peripheral.notify(SERVICE, DATA) { bytes ->
                val dumps = transcript.feed(bytes)
                for (dump in dumps) if (dump.isNotBlank()) onDump(id, dump)
            }
        }.isSuccess
        if (!subscribed) {
            onNote("linked · subscription refused")
            current = ""
            link = null
            runCatching { peripheral.disconnect() }
            skipUntil[id] = System.currentTimeMillis() + 20_000L
            return false
        }
        onNote("linked · $id")

        while (peripheral.isConnected) {
            delay(500)
        }
        if (!currentCoroutineContext().isActive) return true
        transcript.reset()
        link = null
        current = ""
        onGone(id)
        onNote("link dropped · searching")
        return true
    }
}
