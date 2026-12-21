package dev.skyward.rf.desktop.sky

import dev.skyward.rf.core.AircraftView
import dev.skyward.rf.core.CameraView
import dev.skyward.rf.core.CyberAttackView
import dev.skyward.rf.core.DroneView
import dev.skyward.rf.core.FileStore
import dev.skyward.rf.core.IncidentKind
import dev.skyward.rf.core.IncidentView
import dev.skyward.rf.core.KiwiSdrView
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.core.MeshNode
import dev.skyward.rf.core.SatView
import dev.skyward.rf.core.Settings
import dev.skyward.rf.desktop.drones.RidFeed
import dev.skyward.rf.sky.AircraftSource
import dev.skyward.rf.sky.CameraSource
import dev.skyward.rf.sky.CyberThreatSource
import dev.skyward.rf.sky.IncidentSource
import dev.skyward.rf.sky.KiwiSource
import dev.skyward.rf.sky.MeshSource
import dev.skyward.rf.net.IssCrew
import dev.skyward.rf.sky.SatTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * What is around and above the desk.
 *
 * The phone sees this through its own radios and its own network; the desk sees it through the
 * same community feeds the app uses - CelesTrak element sets propagated locally with SGP4,
 * api.adsb.lol's keyless point query, the Meshtastic and MeshCore MQTT brokers, BLE Remote ID,
 * OpenStreetMap cameras, the KiwiSDR directory and the dispatch feeds - so the map here is the
 * same sky, mesh and street picture as the one on the handset, from the same observer.
 */
class DeskSky(
    private val scope: CoroutineScope,
    home: File,
    private val apiKey: () -> String = { "" },
) {

    data class State(
        val observer: LatLon? = null,
        val sats: List<SatView> = emptyList(),
        val aircraft: List<AircraftView> = emptyList(),
        val mesh: List<MeshNode> = emptyList(),
        val drones: List<DroneView> = emptyList(),
        val cameras: List<CameraView> = emptyList(),
        val kiwis: List<KiwiSdrView> = emptyList(),
        val incidents: List<IncidentView> = emptyList(),
        /** Live cyber attacks from Check Point's public threat map feed. */
        val cyber: List<CyberAttackView> = emptyList(),
        val satNote: String = "loading element sets…",
        val airNote: String = "no observer yet",
        val meshNote: String = "feed off",
        val droneNote: String = "scanner off",
        val camNote: String = "feed off",
        val kiwiNote: String = "feed off",
        val incidentNote: String = "feed off",
        val cyberNote: String = "connecting…",
        val groups: Set<String> = emptySet(),
        val satsLive: Boolean = true,
        val airLive: Boolean = true,
        val meshLive: Boolean = false,
        val droneLive: Boolean = false,
        val camLive: Boolean = false,
        val kiwiLive: Boolean = false,
        val wreckLive: Boolean = false,
        val medicLive: Boolean = false,
        val trafficLive: Boolean = false,
        /** On by default, as on the phone: the same live arcs above the desk globe. */
        val cyberLive: Boolean = true,
        /** Who is aboard the station, from the same roster feed the phone reads. */
        val crew: IssCrew.Crew? = null,
        val lastTick: Long = 0,
    ) {
        val liveWrecks: Int get() = incidents.count { it.kind == IncidentKind.WRECK }
        val liveMedical: Int get() = incidents.count { it.medical }
        val liveTraffic: Int get() = incidents.count { it.kind == IncidentKind.TRAFFIC }
    }

    private val store = FileStore(home)
    private val http = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
    private val tracker = SatTracker(store, http)
    private val issCrew = IssCrew(http, store)
    private val aircraft = AircraftSource(http)
    private val cameras = CameraSource(http)
    private val kiwis = KiwiSource(http)
    private val incidents = IncidentSource(http, apiKey)
    private val cyber = CyberThreatSource(http)

    /**
     * The mesh feed is the app's own source, moved into `:shared`, reading the same public brokers
     * the phone reads. Both meshes are one switch on the desk: an operator watching the map wants
     * "is there a mesh", and the two feeds are merged into one node table anyway.
     */
    private val meshFeed = MeshSource {
        Settings(meshMqttEnabled = meshWanted, meshCoreEnabled = meshWanted)
    }

    private val rid = RidFeed(scope, home)

    @Volatile
    private var meshWanted = false

    private val defaultGroups = setOf(
        "stations", "visual", "weather", "gps-ops", "science", "amateur", "starlink", "cubesat",
    )

    private val _state = MutableStateFlow(State(groups = defaultGroups))
    val state: StateFlow<State> = _state

    @Volatile
    private var observer: LatLon? = null

    private fun incidentWanted(): Boolean {
        val s = _state.value
        return s.wreckLive || s.medicLive || s.trafficLive
    }

    fun setObserver(where: LatLon?) {
        val moved = observer != where
        observer = where
        _state.update {
            it.copy(
                observer = where,
                aircraft = if (moved) emptyList() else it.aircraft,
                airNote = if (where == null) "no observer yet" else "asking…",
            )
        }
        if (moved && where != null) {
            if (_state.value.camLive) {
                scope.launch(Dispatchers.IO) {
                    runCatching { cameras.refresh(where, force = true) }
                    _state.update {
                        it.copy(
                            cameras = cameras.cameras.value,
                            camNote = cameras.status.value.detail.ifBlank { "no answer yet" },
                        )
                    }
                }
            }
            if (_state.value.kiwiLive) refreshKiwis(where)
            if (incidentWanted()) {
                scope.launch(Dispatchers.IO) {
                    runCatching { incidents.refresh(where, force = true) }
                    _state.update {
                        it.copy(
                            incidents = incidents.incidents.value,
                            incidentNote = incidents.status.value.detail.ifBlank { "no answer yet" },
                        )
                    }
                }
            }
        }
    }

    private fun refreshKiwis(where: LatLon?) {
        scope.launch(Dispatchers.IO) {
            runCatching { kiwis.refresh(where, force = true) }
            _state.update {
                it.copy(
                    kiwis = kiwis.kiwis.value,
                    kiwiNote = kiwis.status.value.detail.ifBlank { "no answer yet" },
                )
            }
        }
    }

    fun setLayer(layer: String, on: Boolean) {
        _state.update {
            when (layer) {
                "sat" -> it.copy(satsLive = on)
                "air" -> it.copy(airLive = on)
                "mesh" -> it.copy(meshLive = on)
                "uav" -> it.copy(droneLive = on)
                "cam" -> it.copy(camLive = on, camNote = if (on) "asking…" else "feed off")
                "kiwi" -> it.copy(kiwiLive = on, kiwiNote = if (on) "asking…" else "feed off")
                "wreck" -> it.copy(wreckLive = on, incidentNote = if (on) "asking…" else "feed off")
                "medic" -> it.copy(medicLive = on, incidentNote = if (on) "asking…" else "feed off")
                "traffic" -> it.copy(trafficLive = on, incidentNote = if (on) "asking…" else "feed off")
                "cyber" -> it.copy(
                    cyberLive = on,
                    cyberNote = if (on) "connecting…" else "feed off",
                    cyber = if (on) it.cyber else emptyList(),
                )
                else -> it
            }
        }
        when (layer) {
            "mesh" -> {
                meshWanted = on
                if (on) meshFeed.start() else meshFeed.stop()
                _state.update { it.copy(meshNote = if (on) "connecting…" else "feed off", mesh = if (on) it.mesh else emptyList()) }
            }
            "uav" -> if (on) rid.start() else rid.stop()
            "cyber" -> if (on) cyber.start(scope) { _state.value.cyberLive }
            "kiwi" -> if (on) refreshKiwis(observer) else _state.update { it.copy(kiwis = emptyList()) }
            "cam" -> if (on) {
                val where = observer
                if (where != null) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { cameras.refresh(where) }
                        _state.update {
                            it.copy(
                                cameras = cameras.cameras.value,
                                camNote = cameras.status.value.detail.ifBlank { "no answer yet" },
                            )
                        }
                    }
                }
            } else {
                _state.update { it.copy(cameras = emptyList()) }
            }
            else -> Unit
        }
    }

    fun toggleGroup(group: String) {
        val next = _state.value.groups.toMutableSet()
        if (!next.add(group)) next.remove(group)
        _state.update { it.copy(groups = next) }
        reload()
    }

    fun start() {
        reload()
        // The cyber stream is the phone's own source, moved into `:shared`: one feed, one parser,
        // the same arcs on both screens. It runs while the CYBER layer is on and stops when off.
        cyber.start(scope) { _state.value.cyberLive }
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                val live = _state.value.cyberLive
                val now = System.currentTimeMillis()
                if (live) {
                    val list = cyber.prune(now)
                    val st = cyber.status.value
                    val note = if (st.ok == true) {
                        st.detail.ifBlank { "Check Point live feed" }
                    } else {
                        st.detail.takeUnless { it.contains("off") } ?: _state.value.cyberNote
                    }
                    val cur = _state.value
                    if (cur.cyber != list || cur.cyberNote != note) {
                        _state.update { it.copy(cyber = list, cyberNote = note) }
                    }
                } else if (_state.value.cyber.isNotEmpty() || _state.value.cyberNote != "feed off") {
                    _state.update { it.copy(cyber = emptyList(), cyberNote = "feed off") }
                }
                delay(250L)
            }
        }
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                val positions = runCatching { tracker.positions(observer) }.getOrDefault(emptyList())
                _state.update { it.copy(sats = positions, lastTick = System.currentTimeMillis()) }
                delay(if (positions.size > 5_000) 8_000 else 4_000)
            }
        }
        scope.launch(Dispatchers.IO) {
            var lastKey: String? = null
            var lastFetch = 0L
            var lastCrew = 0L
            while (isActive) {
                val now = System.currentTimeMillis()
                val where = observer
                if (!_state.value.airLive) {
                    if (_state.value.airNote != "feed off" || _state.value.aircraft.isNotEmpty()) {
                        _state.update { it.copy(aircraft = emptyList(), airNote = "feed off") }
                    }
                    lastKey = null
                    delay(1_000)
                    continue
                }
                if (where == null) {
                    if (_state.value.airNote != "no observer yet" || _state.value.aircraft.isNotEmpty()) {
                        _state.update { it.copy(aircraft = emptyList(), airNote = "no observer yet") }
                    }
                    lastKey = null
                    delay(1_000)
                    continue
                }
                val key = "${where.lat},${where.lon}"
                if (key != lastKey || now - lastFetch >= AIR_POLL_MS) {
                    val result = runCatching { aircraft.fetch(where) }.getOrNull()
                    lastFetch = System.currentTimeMillis()
                    lastKey = key
                    _state.update {
                        if (result == null) {
                            it.copy(airNote = "network error")
                        } else {
                            it.copy(
                                aircraft = result.aircraft,
                                airNote = if (result.aircraft.isEmpty()) "nothing in the ring" else "${result.aircraft.size} in the ring",
                            )
                        }
                    }
                }
                if (now - lastCrew >= CREW_POLL_MS) {
                    runCatching { issCrew.refreshIfStale() }
                    _state.update { it.copy(crew = issCrew.state.value) }
                    lastCrew = System.currentTimeMillis()
                }
                delay(1_000)
            }
        }
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                if (meshWanted) {
                    meshFeed.updateDistances(observer?.lat, observer?.lon)
                    val nodes = meshFeed.nodesFlow.value.values.toList()
                    val running = meshFeed.isRunning()
                    _state.update {
                        it.copy(
                            mesh = nodes.sortedByDescending { node -> node.lastSeen },
                            meshNote = when {
                                nodes.isEmpty() && running -> "connected · no nodes heard"
                                nodes.isEmpty() -> "connecting…"
                                else -> "${nodes.size} nodes"
                            },
                        )
                    }
                }
                delay(2_000)
            }
        }
        // Mapped cameras are read only while the layer is on; the source throttles itself.
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                val where = observer
                if (_state.value.camLive && where != null) {
                    runCatching { cameras.refresh(where) }
                    _state.update {
                        it.copy(
                            cameras = cameras.cameras.value,
                            camNote = cameras.status.value.detail.ifBlank { "no answer yet" },
                        )
                    }
                }
                delay(20_000)
            }
        }
        // Dispatch and traffic feeds share one source and one table.
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                val where = observer
                if (incidentWanted() && where != null) {
                    runCatching { incidents.refresh(where) }
                    _state.update {
                        it.copy(
                            incidents = incidents.incidents.value,
                            incidentNote = incidents.status.value.detail.ifBlank { "no answer yet" },
                        )
                    }
                } else if (!incidentWanted()) {
                    _state.update { it.copy(incidents = emptyList(), incidentNote = "feed off") }
                }
                delay(5_000)
            }
        }
        rid.observe { observer }
        scope.launch(Dispatchers.Default) {
            rid.state.collect { drones ->
                _state.update { it.copy(drones = drones.drones, droneNote = drones.note, droneLive = drones.live) }
            }
        }
    }

    private companion object {
        const val AIR_POLL_MS = 10_000L
        const val CREW_POLL_MS = 60_000L
    }

    fun reload() {
        scope.launch(Dispatchers.IO) {
            val result = tracker.refresh(_state.value.groups.toList(), force = false)
            _state.update {
                it.copy(
                    satNote = if (result.ok) "${result.count} element sets · ${result.detail}" else "offline · ${result.detail}",
                )
            }
        }
    }
}
