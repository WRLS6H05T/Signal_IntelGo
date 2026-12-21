package dev.skyward.rf.desktop.peer

import dev.skyward.rf.core.FileStore
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.wardrive.WardrivePoint
import dev.skyward.rf.desktop.wardrive.DeskDrives
import dev.skyward.rf.peer.PeerBudget
import dev.skyward.rf.peer.PeerFiles
import dev.skyward.rf.peer.PeerFrames
import dev.skyward.rf.peer.PeerIntel
import dev.skyward.rf.peer.PeerProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.simplejavable.Adapter
import org.simplejavable.BluetoothUUID
import org.simplejavable.Peripheral
import java.io.File

/**
 * The handset's peer link, pulled from the desk.
 *
 * The phone's link is a BLE GATT service: each side advertises it, and one GATT connection carries
 * both directions, the peripheral notifying on `UP` and the central writing on `DOWN`. The desk is
 * only ever the central here - it listens to the phone's snapshots and holds what they carry, which
 * is exactly what [PeerProtocol] calls data.
 *
 * Windows does not hand a JVM a Bluetooth API at all, so the GATT client is SimpleBLE's WinRT
 * backend through SimpleJavaBLE. Two consequences shape the scan loop below:
 *
 *  - the binding exposes a peripheral's address, RSSI and manufacturer data, but not the service
 *    UUIDs it advertises, so the phone cannot be picked out of a scan. Each candidate is therefore
 *    connected and its GATT table read; a device whose table does not hold the peer service is
 *    left alone for half a minute and then looked at again, because one reading of a table taken
 *    the instant the link comes up is evidence, not a verdict.
 *  - connecting is slow, so one round probes a handful of the strongest signals rather than every
 *    peripheral in range. A desk in a room full of BLE would otherwise spend all its time dialling
 *    other people's headphones.
 *
 * Nothing travels the other way yet: the desk has no board intel the phone needs more than it
 * needs the link to stay up, and a link that only listens cannot misconfigure the far end.
 */
class DeskPeer(private val scope: CoroutineScope, private val drives: DeskDrives, home: File) {

    /** What the desk knows about the other device, for the Setup pane. */
    data class State(
        val enabled: Boolean = false,
        val linked: Boolean = false,
        val name: String = "",
        val note: String = "off",
        val sats: Int = 0,
        val fix: LatLon? = null,
        val gpsUsed: Boolean = false,
        val wifi: Int = 0,
        val ble: Int = 0,
        /** How many shared entities this desk holds, and how many the phone has caught. */
        val entities: Int = 0,
        val entityTotal: Int = 0,
        val at: Long = 0L,
        /** Drives already on this desk, newest first. */
        val saved: List<DeskDrives.Row> = emptyList(),
        /** Frames heard on the notify characteristic since the link came up. */
        val frames: Int = 0,
        /** The last file received from the phone, or why it did not arrive. */
        val fileNote: String = "",
    )

    private companion object {
        /** Same service and notify characteristic the phone's `BlePeer` advertises. */
        val SERVICE = BluetoothUUID("7a1f5e10-3c6b-4a2e-9f1d-5b8c2d4e6f70")
        val UP = BluetoothUUID("7a1f5e11-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        /** Central to peripheral: the desk's requests, written rather than notified. */
        val DOWN = BluetoothUUID("7a1f5e12-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        const val SCAN_MS = 6_000

        /** Below this a candidate is another room's device, not a phone on the desk. */
        const val RSSI_FLOOR = -88

        /**
         * Peripherals probed per round: each probe is a full connect and service discovery.
         *
         * Six of the strongest is not many in a room with a TV, a watch and a headset in it, and
         * the tablet three feet away can be seventh. Ten probes still finish in the scan window.
         */
        const val PROBES = 10

        /** How often what the link shared is written out; the notify callback never touches disk. */
        const val SAVE_MS = 15_000L
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private var job: Job? = null
    private var saveJob: Job? = null

    /**
     * The intel the phone shared, kept on the desk.
     *
     * Counted and thrown away, a share lasted exactly as long as the snapshot that carried it.
     * Kept here it survives the link dropping and the desk restarting, which is what makes a
     * share something the desk has rather than something it saw.
     */
    private val shared = PeerIntel(FileStore(File(home, "peer").apply { mkdirs() }))

    private var link: Peripheral? = null
    private val assembler = PeerFrames.Assembler()

    /** Files arriving in parts from the phone, keyed by the sender's file id. */
    private class IncomingFile(val info: PeerProtocol.FileInfo) {
        val parts = arrayOfNulls<String>(info.total.coerceAtLeast(1))
        var filled = 0
        var touchedAt = System.currentTimeMillis()
    }

    private val incomingLock = Any()
    private val incoming = HashMap<String, IncomingFile>()
    private val filesDir = File(home, "shared").apply { mkdirs() }

    /** When a device that turned out not to be the phone may be probed again. */
    private val skipUntil = HashMap<String, Long>()

    private var sendId = 0
    private var frames = 0

    /** Complete messages that arrived and still did not parse: two builds that disagree. */
    private var unreadable = 0

    /**
     * One thread for the link's writes.
     *
     * `writeRequest` is a blocking native call - it waits for the ATT response, which is what
     * serialises the frames of one message - and it used to run on whichever thread pressed the
     * button. A request is one to sixteen frames of a twenty-byte link, so half a second with the
     * window frozen; queued here they go out in order and leave the caller free.
     */
    private val writer = Dispatchers.IO.limitedParallelism(1)

    fun start() {
        if (job != null) return
        _state.value = State(
            enabled = true,
            note = "starting",
            saved = drives.list(),
            entities = shared.count(),
        )
        saveJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(SAVE_MS)
                shared.saveIfDirty()
            }
        }
        job = scope.launch(Dispatchers.IO) {
            runCatching { loop() }.onFailure { failure ->
                // A missing adapter, a radio switched off in Windows, or a native library that
                // will not load all end here, and each of them is a fact the operator needs to
                // see rather than a link that quietly never comes up.
                _state.value = _state.value.copy(note = "no link: ${failure.message ?: failure::class.simpleName}")
            }
        }
    }

    /** A drive's fixes, for the map. */
    fun track(id: String): List<LatLon> = drives.track(id)

    /** The same drive with its scores, for the dot-per-fix drawing. */
    fun points(id: String): List<WardrivePoint> = drives.points(id)

    /** One row per signal the saved drives heard, for the logged table. */
    fun signals(): List<DeskDrives.SignalRow> = drives.signals()

    /** The intel other devices shared, newest first. */
    fun sharedIntel(): List<PeerProtocol.Entity> = shared.newestFirst()

    /** Re-reads the folder, so a drive pulled since the pane was drawn is listed too. */
    fun refreshSaved() {
        _state.value = _state.value.copy(saved = drives.list())
    }

    fun stop() {
        job?.cancel()
        job = null
        runCatching { shared.saveIfDirty() }
        saveJob?.cancel()
        saveJob = null
        link?.let { runCatching { it.disconnect() } }
        link = null
        synchronized(assembler) { assembler.reset() }
        synchronized(incomingLock) { incoming.clear() }
        _state.value = State()
    }

    /**
     * Writes one message on [DOWN].
     *
     * The phone reads this characteristic through the same frame assembler it feeds its own
     * notifications into, so a request longer than the MTU has to be cut the same way the sweeps
     * are - and the frame size comes from [PeerBudget], the arithmetic the phone frames its own
     * writes with. A frame has to fit one write, header included.
     */
    private fun send(message: PeerProtocol.Message) {
        scope.launch(writer) { writeNow(message) }
    }

    private fun writeNow(message: PeerProtocol.Message) {
        val peripheral = link ?: return
        val payload = PeerProtocol.encode(message).toByteArray(Charsets.UTF_8)
        // The body, not the frame. A write carries MTU-3 bytes *including* the four-byte frame
        // header, and sizing this from the MTU alone put three bytes on every write: the phone
        // truncates it, both stacks report success, and the request is never read.
        val chunk = PeerBudget.payload(peripheral.mtu)
        val frames = PeerFrames.split(payload, chunk, sendId++ and 0xFF)
        if (frames.isEmpty()) {
            _state.value = _state.value.copy(note = "that request is too large to send")
            return
        }
        runCatching {
            frames.forEach { frame -> peripheral.writeRequest(SERVICE, DOWN, frame) }
        }.onFailure {
            _state.value = _state.value.copy(note = "write refused · ${it.message ?: "link busy"}")
        }
    }

    private suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            val adapter = runCatching { Adapter.getAdapters().firstOrNull() }.getOrNull()
            if (adapter == null) {
                _state.value = _state.value.copy(linked = false, note = "no Bluetooth adapter")
                delay(15_000)
                continue
            }
            // A radio that is off is the commonest reason a link never comes up, and from the
            // outside it looks identical to a phone in the next room: say which one it is.
            if (!runCatching { Adapter.isBluetoothEnabled() }.getOrDefault(false)) {
                _state.value = _state.value.copy(linked = false, note = "Bluetooth is off in Windows")
                delay(10_000)
                continue
            }
            _state.value = _state.value.copy(note = "scanning")
            val found = runCatching {
                adapter.scanFor(SCAN_MS)
                adapter.scanGetResults()
            }.getOrElse { emptyList() }

            val candidates = found
                .filter { it.isConnectable && it.rssi > RSSI_FLOOR }
                .sortedByDescending { it.rssi }
                .take(PROBES)

            var linked = false
            for (candidate in candidates) {
                val until = skipUntil[candidate.identifier] ?: 0L
                if (System.currentTimeMillis() < until) continue
                if (tryLink(candidate)) {
                    linked = true
                    break
                }
            }
            if (!linked) {
                _state.value = _state.value.copy(
                    linked = false,
                    note = if (found.isEmpty()) "searching · nothing in range" else "searching · ${found.size} in range",
                )
                delay(1_500)
            }
        }
    }

    /** Connects, keeps the subscription for as long as the link holds, and reports whether it did. */
    private suspend fun tryLink(peripheral: Peripheral): Boolean {
        _state.value = _state.value.copy(note = "connecting to ${peripheral.identifier}")
        val connected = runCatching {
            peripheral.connect()
            peripheral.isConnected
        }.getOrDefault(false)
        if (!connected) {
            skipUntil[peripheral.identifier] = System.currentTimeMillis() + 20_000
            return false
        }

        val ours = runCatching {
            peripheral.services().any { it.uuid().equals(SERVICE.toString(), ignoreCase = true) }
        }.getOrDefault(false)
        if (!ours) {
            runCatching { peripheral.disconnect() }
            // Half a minute, not two. The table is read the instant the link comes up, and a
            // device that has only just started advertising may not have registered its service
            // yet: the first read says "stranger", the next one after it settles says "ours".
            // Two minutes of being invisible is long enough to conclude the desk cannot see it.
            skipUntil[peripheral.identifier] = System.currentTimeMillis() + 30_000
            return false
        }

        synchronized(assembler) { assembler.reset() }
        frames = 0
        unreadable = 0
        link = peripheral
        val subscribed = runCatching {
            peripheral.notify(SERVICE, UP) { bytes -> onFrames(bytes) }
        }.isSuccess
        _state.value = _state.value.copy(
            linked = true,
            name = peripheral.identifier,
            note = if (subscribed) "linked · waiting for a snapshot" else "linked · subscription refused",
            saved = drives.list(),
        )

        // The binding has no disconnect callback of its own that carries the reason, so the link
        // is watched rather than waited on.
        while (peripheral.isConnected) {
            delay(1_000)
        }
        // Switched off mid-link: the switch owns the state from here, not this loop.
        if (!currentCoroutineContext().isActive) return true
        link = null
        synchronized(assembler) { assembler.reset() }
        _state.value = _state.value.copy(linked = false, note = "link dropped · scanning")
        return true
    }

    /** Runs on SimpleBLE's callback thread: reassemble, decode, publish. */
    private fun onFrames(bytes: ByteArray) {
        // Counted before decoding: "the phone says nothing" and "the phone is sending something
        // this build cannot read" need different answers, and from the outside they look the same.
        frames++
        val payload = synchronized(assembler) { assembler.add(bytes) }
        if (payload == null) {
            if (frames == 1 || frames % 40 == 0) {
                _state.value = _state.value.copy(frames = frames, note = "linked · $frames frames · nothing complete yet")
            }
            return
        }
        val message = PeerProtocol.decode(String(payload, Charsets.UTF_8))
        if (message == null) {
            // A line that arrived whole and still did not parse is a protocol the two builds do
            // not share - the version is refused rather than guessed. Counting frames without
            // saying so reads exactly like a device with nothing to send.
            unreadable++
            if (unreadable == 1) {
                _state.value = _state.value.copy(
                    note = "linked · the other build does not speak this link",
                )
            }
            return
        }
        if (message.kind == PeerProtocol.KIND_FILE) {
            takeFile(message)
            return
        }
        if (message.kind != PeerProtocol.KIND_SKY) return
        val lat = message.lat
        val lon = message.lon
        if (message.entities.isNotEmpty()) {
            // Kept, not merely counted: what the phone shared is still here when the link drops
            // or the desk is restarted.
            shared.merge(message.entities, from = message.name.ifBlank { _state.value.name })
        }
        _state.value = _state.value.copy(
            linked = true,
            name = message.name.ifBlank { _state.value.name },
            sats = message.sats,
            fix = if (lat != null && lon != null) LatLon(lat, lon) else null,
            gpsUsed = message.gpsUsed,
            wifi = message.wifiTotal,
            ble = message.bleTotal,
            entities = shared.count(),
            entityTotal = message.entityTotal,
            at = message.at,
            note = "receiving snapshots",
            frames = frames,
        )
    }

    /** Receives one file from the phone: its header, its parts, then saves and confirms it. */
    private fun takeFile(message: PeerProtocol.Message) {
        val info = message.fileInfo
        if (info != null) {
            if (info.id.isBlank() || info.total <= 0 || info.total > PeerFiles.MAX_PARTS ||
                info.size < 0 || info.size > PeerFiles.MAX_BYTES
            ) {
                replyAck(info.id, false, "the file header was not valid")
                return
            }
            synchronized(incomingLock) {
                val cutoff = System.currentTimeMillis() - 60_000L
                incoming.entries.removeAll { it.value.touchedAt < cutoff }
                incoming[info.id] = IncomingFile(info)
            }
            _state.value = _state.value.copy(
                note = "receiving ${info.name} · 0%",
                fileNote = "receiving ${info.name} · 0%",
            )
            return
        }
        val part = message.filePart ?: return
        var header: PeerProtocol.FileInfo? = null
        var parts: List<String?> = emptyList()
        synchronized(incomingLock) {
            val entry = incoming[part.id] ?: return
            if (part.idx !in 0 until entry.info.total) return
            if (part.data.length > PeerFiles.PART_CHARS) return
            entry.touchedAt = System.currentTimeMillis()
            if (entry.parts[part.idx] == null) {
                entry.parts[part.idx] = part.data
                entry.filled++
            }
            if (entry.filled < entry.info.total) {
                val pct = entry.filled * 100 / entry.info.total
                _state.value = _state.value.copy(
                    note = "receiving ${entry.info.name} · $pct%",
                    fileNote = "receiving ${entry.info.name} · $pct%",
                )
                return
            }
            incoming.remove(part.id)
            header = entry.info
            parts = entry.parts.toList()
        }
        val h = header ?: return
        when (val unpacked = PeerFiles.unpack(h, parts)) {
            is PeerFiles.Unpack.Ok -> {
                val saved = saveReceived(h.name, unpacked.bytes)
                if (saved == null) {
                    _state.value = _state.value.copy(
                        note = "could not save ${h.name}",
                        fileNote = "could not save ${h.name}",
                    )
                    replyAck(h.id, false, "the receiver could not save the file")
                } else {
                    _state.value = _state.value.copy(
                        note = "file saved · ${saved.absolutePath}",
                        fileNote = "saved ${saved.name} · ${saved.absolutePath}",
                    )
                    replyAck(h.id, true, "")
                }
            }
            is PeerFiles.Unpack.Refused -> {
                _state.value = _state.value.copy(
                    note = "file ${h.name} failed · ${unpacked.why}",
                    fileNote = "file ${h.name} failed · ${unpacked.why}",
                )
                replyAck(h.id, false, unpacked.why)
            }
        }
    }

    private fun saveReceived(rawName: String, bytes: ByteArray): File? = runCatching {
        if (!filesDir.exists()) filesDir.mkdirs()
        val file = PeerFiles.uniqueFile(filesDir, rawName)
        file.writeBytes(bytes)
        file
    }.getOrNull()

    private fun replyAck(fileId: String, ok: Boolean, why: String) {
        send(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_FILE,
                id = "desk",
                name = "Desk",
                at = System.currentTimeMillis(),
                fileAck = PeerProtocol.FileAck(fileId, ok, why.take(80)),
            ),
        )
    }
}
