package dev.skyward.rf.desktop.peer

import dev.skyward.rf.core.FileStore
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.wardrive.WardrivePoint
import dev.skyward.rf.desktop.wardrive.DeskDrives
import dev.skyward.rf.peer.PeerBudget
import dev.skyward.rf.peer.PeerFrames
import dev.skyward.rf.peer.PeerIntel
import dev.skyward.rf.peer.PeerLogs
import dev.skyward.rf.peer.PeerPace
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
        /** The drives the phone says it has, as last offered. */
        val offered: List<PeerProtocol.LogInfo> = emptyList(),
        /** The drive being pulled right now, and how many of its parts have arrived. */
        val fetching: String = "",
        val progress: Int = 0,
        val progressTotal: Int = 0,
        /** Drives already on this desk, newest first. */
        val saved: List<DeskDrives.Row> = emptyList(),
        /** The last drive that finished arriving, for a line of confirmation. */
        val lastSave: String = "",
        /** Frames heard on the notify characteristic since the link came up. */
        val frames: Int = 0,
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

    /** When a device that turned out not to be the phone may be probed again. */
    private val skipUntil = HashMap<String, Long>()

    /** Frames of a drive arriving, keyed by drive id and then by slice index. */
    private val inParts = HashMap<String, HashMap<Int, String>>()
    private val inTotals = HashMap<String, Int>()
    private var sendId = 0
    private var frames = 0

    /** When a slice of the drive being fetched last arrived, for [PeerPace.fetchQuiet]. */
    @Volatile
    private var fetchHeardAt = 0L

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

    /** Asks the phone for the drives it is willing to hand over. */
    fun requestList() {
        send(PeerProtocol.Message(kind = PeerProtocol.KIND_LOGS, wantList = true))
    }

    /** Asks for one drive by id; it arrives as a run of parts. */
    fun fetch(id: String) {
        if (id.isBlank()) return
        if (link == null) {
            // Nothing is linked, so no request would leave: the pane said "fetching" for a drive
            // that was never asked for, and said nothing about why.
            _state.value = _state.value.copy(
                fetching = "",
                lastSave = "",
                note = "no link · nothing to fetch from",
            )
            return
        }
        inParts.remove(id)
        inTotals.remove(id)
        fetchHeardAt = System.currentTimeMillis()
        _state.value = _state.value.copy(
            fetching = id,
            progress = 0,
            progressTotal = 0,
            lastSave = "",
            note = "asking the phone for that drive",
        )
        send(PeerProtocol.Message(kind = PeerProtocol.KIND_LOGS, want = id))
    }

    /** A drive's fixes, for the map. */
    fun track(id: String): List<LatLon> = drives.track(id)

    /** The same drive with its scores, for the dot-per-fix drawing. */
    fun points(id: String): List<WardrivePoint> = drives.points(id)

    /** One row per signal the saved drives heard, for the logged table. */
    fun signals(): List<DeskDrives.SignalRow> = drives.signals()

    /** The intel other devices shared, newest first. */
    fun sharedIntel(): List<PeerProtocol.Entity> = shared.newestFirst()

    /** Re-reads the folder, so drives that arrived by cable list beside the ones from the link. */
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
        fetchHeardAt = 0L
        inParts.clear()
        inTotals.clear()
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

        // Ask as soon as the link is up rather than waiting to be spoken to. The phone offers a
        // snapshot every five seconds while it has a subscriber, but a phone whose app has been
        // throttled in the background can sit there saying nothing, and a request is what turns a
        // silent link into either an answer or a visible write failure.
        if (subscribed) {
            delay(1_500)
            requestList()
        }

        // The binding has no disconnect callback of its own that carries the reason, so the link
        // is watched rather than waited on.
        while (peripheral.isConnected) {
            delay(1_000)
            // A drive that was asked for and then went quiet ends here instead of leaving the
            // pane saying "fetching" for the life of the link. Every slice that arrives pushes
            // this back, so a long drive is never called dead while it is still moving.
            val shown = _state.value
            if (shown.fetching.isNotBlank() &&
                PeerPace.fetchQuiet(System.currentTimeMillis(), fetchHeardAt)
            ) {
                fetchHeardAt = 0L
                _state.value = _state.value.copy(
                    fetching = "",
                    lastSave = "the phone stopped sending that drive",
                )
            }
        }
        // Switched off mid-link: the switch owns the state from here, not this loop.
        if (!currentCoroutineContext().isActive) return true
        link = null
        synchronized(assembler) { assembler.reset() }
        fetchHeardAt = 0L
        _state.value = _state.value.copy(linked = false, fetching = "", note = "link dropped · scanning")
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
        if (message.kind == PeerProtocol.KIND_LOGS) {
            takeLogs(message)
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

    /** The phone's answer to a list request, and the slices of a drive being pulled. */
    private fun takeLogs(message: PeerProtocol.Message) {
        if (message.offers || message.logs.isNotEmpty()) {
            // An empty list is the phone's answer that it has no drives, so the desk clears its
            // list instead of keeping names it can no longer fetch. A build that does not set
            // the flag is still read for the drives it carries.
            _state.value = _state.value.copy(offered = message.logs)
        }
        if (message.refuse.isNotBlank()) {
            // The phone says why the drive is not coming - a friend's library, a file that has
            // gone, one too large for the link. Without this the desk waited out its quiet clock
            // and said the phone had stopped sending, for an answer it had already been given.
            fetchHeardAt = 0L
            _state.value = _state.value.copy(
                fetching = "",
                lastSave = message.refuseWhy.ifBlank { "the phone will not send that drive" },
            )
        }
        val part = message.part ?: return
        if (part.id.isBlank() || part.data.isEmpty()) return
        // A slice is the drive still on its way, so the quiet clock starts again.
        fetchHeardAt = System.currentTimeMillis()
        if (part.total <= 0 || part.total > PeerLogs.MAX_PARTS || part.idx !in 0 until part.total) return

        val known = inTotals[part.id]
        if (known != null && known != part.total) {
            // A different slicing of the same id is a fresh transfer, not a continuation.
            inParts.remove(part.id)
        }
        inTotals[part.id] = part.total
        val slices = inParts.getOrPut(part.id) { HashMap() }
        slices[part.idx] = part.data
        _state.value = _state.value.copy(fetching = part.id, progress = slices.size, progressTotal = part.total)
        if (slices.size < part.total) return

        inParts.remove(part.id)
        inTotals.remove(part.id)
        val json = PeerLogs.unpack((0 until part.total).mapNotNull { slices[it] }) ?: run {
            _state.value = _state.value.copy(fetching = "", lastSave = "that drive did not unpack")
            return
        }
        val row = drives.save(json, _state.value.name)
        _state.value = _state.value.copy(
            fetching = "",
            progress = part.total,
            progressTotal = part.total,
            saved = drives.list(),
            lastSave = if (row == null) {
                "that drive did not parse"
            } else {
                "saved ${row.name.ifBlank { row.id }} · ${row.points} fixes · ${String.format("%.1f", row.km)} km"
            },
        )
    }
}
