package dev.skyward.rf.sky

import dev.skyward.rf.core.AircraftView
import dev.skyward.rf.core.CameraView
import dev.skyward.rf.core.CyberAttackView
import dev.skyward.rf.core.CellView
import dev.skyward.rf.core.DroneView
import dev.skyward.rf.core.Esp32Node
import dev.skyward.rf.core.FeedStatus
import dev.skyward.rf.core.KiwiSdrView
import dev.skyward.rf.core.IncidentKind
import dev.skyward.rf.core.IncidentView
import dev.skyward.rf.core.Geo
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.core.Layer
import dev.skyward.rf.core.MeshNode
import dev.skyward.rf.core.SatView
import dev.skyward.rf.core.DeviceWatch
import dev.skyward.rf.core.SettingsStore
import dev.skyward.rf.core.WatchView
import dev.skyward.rf.location.LocationTracker
import dev.skyward.rf.scan.CellScanner
import dev.skyward.rf.scan.RfScanner
import dev.skyward.rf.wardrive.LoggedCounts
import dev.skyward.rf.wardrive.LoggedRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns the live picture: satellite propagation ticks, ADS-B polling, Remote ID + mesh
 * aggregation, and the optional capture of everything seen while a drive is recording.
 */
/**
 * Satellites are logged out to a fixed 150 km of ground distance, not a user-set radius: a
 * pass is over in minutes, the point of the sky view is what is actually overhead, and a
 * larger number catches most of the catalogue rather than anything you could work. Once
 * logged, a satellite stays an entity for good.
 */
private const val SAT_RANGE_KM = 150.0

/** Aircraft the feed has not reported for this long are dropped from memory. */
private const val AIRCRAFT_STALE_MS = 60_000L

class AirspaceEngine(
    private val scope: CoroutineScope,
    private val settings: SettingsStore,
    private val sat: SatTracker,
    private val aircraftSource: AircraftSource,
    private val cameraSource: CameraSource,
    private val kiwiSource: KiwiSource,
    /** Live dispatch calls: wrecks and medical emergencies, read from public CAD feeds. */
    private val incidentSource: IncidentSource,
    /** Live cyber attacks from Check Point's public threat map feed. */
    private val cyberSource: CyberThreatSource,
    private val mesh: MeshSource,
    private val esp32: Esp32Source,
    private val rf: RfScanner,
    private val cell: CellScanner,
    private val logged: LoggedRegistry,
    private val observer: StateFlow<LatLon?>,
    private val loggingActive: () -> Boolean,
    /** The layers the map is showing: a feed nobody is looking at is not polled. */
    private val layers: StateFlow<Set<Layer>> = MutableStateFlow(emptySet()),
) {

    data class SkyState(
        val sats: List<SatView> = emptyList(),
        val aircraft: List<AircraftView> = emptyList(),
        val drones: List<DroneView> = emptyList(),
        val mesh: List<MeshNode> = emptyList(),
        val cells: List<CellView> = emptyList(),
        val esp32: List<Esp32Node> = emptyList(),
        val watch: List<WatchView> = emptyList(),
        /** Mapped Flock and CCTV cameras: read from OpenStreetMap, never logged as a catch. */
        val cameras: List<CameraView> = emptyList(),
        /** Public KiwiSDR receivers: HF stations elsewhere, read from the Kiwi directory. */
        val kiwi: List<KiwiSdrView> = emptyList(),
        /** Live dispatch calls around the fix: wrecks and medical emergencies. */
        val incidents: List<IncidentView> = emptyList(),
        /** Live cyber attacks, recent enough for their arcs to still be animating. */
        val cyber: List<CyberAttackView> = emptyList(),
        val satStatus: FeedStatus = FeedStatus(),
        val acStatus: FeedStatus = FeedStatus(),
        /** The mesh feeds as their clients report them: connection, refusals and message age. */
        val meshStatus: FeedStatus = FeedStatus(),
        val camStatus: FeedStatus = FeedStatus(),
        val kiwiStatus: FeedStatus = FeedStatus(),
        /** The dispatch feeds as they report themselves: coverage, failure and call count. */
        val incidentStatus: FeedStatus = FeedStatus(),
        val cyberStatus: FeedStatus = FeedStatus(),
        val tleCount: Int = 0,
        val tleAgeMs: Long = 0L,
        val lastTick: Long = 0L,
        val observer: LatLon? = null,
    ) {
        val loggedSats: Int get() = sats.count { it.logged }
        val loggedAircraft: Int get() = aircraft.count { it.logged }
        val loggedDrones: Int get() = drones.count { it.logged }
        val loggedMesh: Int get() = mesh.count { it.logged }
        val loggedCells: Int get() = cells.count { it.logged }
        val loggedEsp32: Int get() = esp32.count { it.logged }
        val loggedWatch: Int get() = watch.count { it.logged }

        /** Crashes on the ground right now, as the dispatch log has them. */
        val liveWrecks: Int get() = incidents.count { it.kind == IncidentKind.WRECK }

        /** Calls with an ambulance on them: the medical half, wrecks included. */
        val liveMedical: Int get() = incidents.count { it.medical }

        /** Road conditions from the same table: jams, closures, roadworks, the road itself. */
        val liveTraffic: Int get() = incidents.count { it.kind == IncidentKind.TRAFFIC }
    }

    private val _state = MutableStateFlow(SkyState())
    val state: StateFlow<SkyState> = _state

    /** Latest Wi-Fi/BLE table, surfaced to the scan screen. */
    private val _rf = MutableStateFlow(RfScanner.Snapshot(emptyList(), emptyList(), emptyMap()))
    val rfSnapshot: StateFlow<RfScanner.Snapshot> = _rf

    private val _loggedCounts = MutableStateFlow(LoggedCounts())
    val loggedCounts: StateFlow<LoggedCounts> = _loggedCounts

    /**
     * Every aircraft heard this session, keyed by ICAO hex. The feed only reports what is
     * inside the current radius right now, so without this a plane blinks out the moment it
     * leaves coverage or a poll fails - the map felt like it was losing traffic.
     */
    private val aircraftMemory = LinkedHashMap<String, AircraftView>()

    /** When each remembered aircraft was last reported by the feed, for stale pruning. */
    private val aircraftHeardAt = HashMap<String, Long>()

    private var tickJob: Job? = null
    private var aircraftJob: Job? = null
    private var cameraJob: Job? = null
    private var incidentJob: Job? = null
    private var cyberJob: Job? = null
    private var started = false

    /** Whether the satellite layer was being propagated on the previous tick. */
    private var satLayerWasOn = false

    /**
     * Whether a layer is on screen, so a feed nobody is looking at is not polled.
     *
     * The camera ring is an Overpass read per pass and the aircraft feed is a network poll, so
     * neither is asked for until the operator has switched the layer on.
     */
    private fun layerOn(layer: Layer): Boolean = layer in layers.value

    /** True once the receiver list has been read with a fix in hand, so "nearest" means it. */
    @Volatile
    private var kiwiHadFix = false

    fun start() {
        if (started) return
        started = true
        tickJob = scope.launch(Dispatchers.Default) { tickLoop() }
        aircraftJob = scope.launch(Dispatchers.IO) { aircraftLoop() }
        cameraJob = scope.launch(Dispatchers.IO) { cameraLoop() }
        incidentJob = scope.launch(Dispatchers.IO) { incidentLoop() }
        cyberJob = scope.launch(Dispatchers.IO) { cyberLoop() }
    }

    fun stop() {
        started = false
        tickJob?.cancel()
        aircraftJob?.cancel()
        cameraJob?.cancel()
        incidentJob?.cancel()
        cyberJob?.cancel()
        cyberSource.stop()
    }

    /**
     * The public KiwiSDR list, read when the layer is switched on and never on a timer.
     *
     * Every other feed here is polled because it is a live picture. This one is a directory:
     * receivers are listed for hours or days, the mirror that serves the list asks for one read
     * per human action rather than a poll, and switching the layer on or tapping refresh is that
     * action. The source keeps its own half-hour floor, so toggling it twice asks once.
     */
    fun refreshKiwi(force: Boolean = false) {
        if (settings.current.offlineMode) return
        scope.launch(Dispatchers.IO) {
            kiwiSource.refresh(observer.value, force)
            val result = kiwiSource.status.value
            kiwiHadFix = result.ok == true && observer.value != null
            // A refused read keeps the receivers already listed: the status says so, and the
            // map does not lose pins over a transient failure.
            _state.value = _state.value.copy(
                kiwi = kiwiSource.kiwis.value,
                kiwiStatus = result,
            )
        }
    }

    /**
     * Reads the dispatch calls now, for the layer switch.
     *
     * The loop below asks every half minute, which is right for a running layer and wrong for a
     * switch: a wreck layer turned on over an empty table would otherwise look like a road with
     * nothing on it for half a minute. Forces past the source's own one-minute floor.
     */
    fun refreshIncidents() {
        if (settings.current.offlineMode) return
        val obs = observer.value ?: return
        scope.launch(Dispatchers.IO) {
            incidentSource.refresh(obs, force = true)
            _state.value = _state.value.copy(
                incidents = incidentSource.incidents.value,
                incidentStatus = incidentSource.status.value,
            )
        }
    }

    /**
     * Live dispatch calls: wrecks and medical emergencies.
     *
     * Both layers read one table, so one read fills both, and neither is asked for unless one of
     * them is on screen. Offline mode clears them: a call is a street fact like any other.
     */
    /**
     * Live cyber attacks, streamed while the CYBER layer is on and the phone is online.
     *
     * Unlike the polling feeds this one is a server-sent stream. The source keeps its own
     * connection, this loop copies what arrived and prunes arcs whose short life has ended;
     * switching the layer off or going offline closes the stream and clears the layer.
     */
    private suspend fun cyberLoop() {
        cyberSource.start(scope) {
            started && !settings.current.offlineMode && layerOn(Layer.CYBER)
        }
        while (scope.isActive && started) {
            val cfg = settings.current
            val on = !cfg.offlineMode && layerOn(Layer.CYBER)
            val now = System.currentTimeMillis()
            if (on) {
                val list = cyberSource.prune(now)
                val st = cyberSource.status.value
                val old = _state.value
                if (old.cyber != list || old.cyberStatus != st) {
                    _state.value = old.copy(cyber = list, cyberStatus = st)
                }
            } else {
                val detail = if (cfg.offlineMode) "offline mode" else "cyber layer off"
                val old = _state.value
                if (old.cyber.isNotEmpty() || old.cyberStatus.ok != false ||
                    old.cyberStatus.detail != detail
                ) {
                    _state.value = old.copy(
                        cyber = emptyList(),
                        cyberStatus = FeedStatus(false, detail, now, 0),
                    )
                }
            }
            delay(250L)
        }
    }

    private suspend fun incidentLoop() {
        while (scope.isActive && started) {
            val cfg = settings.current
            val obs = observer.value
            val now = System.currentTimeMillis()
            when {
                cfg.offlineMode -> {
                    _state.value = _state.value.copy(
                        incidents = emptyList(),
                        incidentStatus = FeedStatus(false, "offline mode", now, 0),
                    )
                }
                obs != null &&
                    (layerOn(Layer.WRECK) || layerOn(Layer.MEDIC) || layerOn(Layer.TRAFFIC)) -> {
                    incidentSource.refresh(obs)
                    _state.value = _state.value.copy(
                        incidents = incidentSource.incidents.value,
                        incidentStatus = incidentSource.status.value,
                    )
                }
                else -> {
                    // Off means gone. Leaving the last table in state is what kept cleared calls
                    // on the map after their layer was switched off.
                    _state.value = _state.value.copy(
                        incidents = emptyList(),
                        incidentStatus = FeedStatus(
                            false,
                            if (obs == null) "no fix to centre on" else "dispatch layers off",
                            now,
                            0,
                        ),
                    )
                }
            }
            delay(30_000L)
        }
    }

    /**
     * Re-reads the element sets now, for the layer switch.
     *
     * The tick loop refreshes on a fifteen-minute clock, which is right for a running feed and
     * wrong for a switch: the satellite layer turned on over an empty cache would otherwise wait
     * out that clock. The tick loop publishes whatever comes back.
     */
    fun refreshSats() {
        if (settings.current.offlineMode) return
        scope.launch(Dispatchers.IO) { sat.refresh(satGroupsNow()) }
    }

    /** The element sets to hold: the operator's groups plus the station, which is never dropped. */
    private fun satGroupsNow(): List<String> = (settings.current.satGroups + "stations").distinct()

    /**
     * Re-reads the camera ring now, for the card's own retry.
     *
     * The loop asks every twenty seconds but the source answers at most every ten minutes, and a
     * refused answer backs off a further minute: without this, a rate limit looks like a button
     * that does nothing. Offline mode never asks, and neither does a phone with no fix to ask
     * around.
     */
    fun refreshCameras() {
        if (settings.current.offlineMode) return
        val obs = observer.value ?: return
        scope.launch(Dispatchers.IO) {
            cameraSource.refresh(obs, force = true)
            _state.value = _state.value.copy(
                cameras = cameraSource.cameras.value,
                camStatus = cameraSource.status.value,
            )
        }
    }

    /**
     * Mapped surveillance cameras.
     *
     * Flock plate readers and CCTV cameras are read from OpenStreetMap's Overpass API: there is
     * no vendor feed to subscribe to, and volunteer mapping is the only public record of where
     * the cameras are. The source throttles itself to one read per area per ten minutes, so
     * asking on every pass costs nothing and a drive still updates the layer as it moves.
     */
    private suspend fun cameraLoop() {
        while (scope.isActive && started) {
            val cfg = settings.current
            val obs = observer.value
            if (cfg.offlineMode) {
                // Offline draws the GPS constellation and nothing from the street, and the
                // camera layer is a street feed like any other.
                _state.value = _state.value.copy(
                    cameras = emptyList(),
                    camStatus = FeedStatus(false, "offline mode", System.currentTimeMillis(), 0),
                )
            } else if (obs != null && layerOn(Layer.CAMERA)) {
                // Only while the layer is on: the quiet start leaves it off, and a read per
                // twenty seconds for a layer nobody has switched on is a request with no reader.
                cameraSource.refresh(obs)
                _state.value = _state.value.copy(
                    cameras = cameraSource.cameras.value,
                    camStatus = cameraSource.status.value,
                )
            }
            delay(20_000L)
        }
    }

    private suspend fun tickLoop() {
        var lastSat = 0L
        var lastTleRefresh = 0L
        // When the receiver list was last re-read for a fix. A failed read must not turn this
        // into a per-tick launch: the loop runs about once a second.
        var kiwiRefixAt = 0L
        while (scope.isActive && started) {
            val now = System.currentTimeMillis()
            val cfg = settings.current
            val obs = observer.value

            // The first read happens at launch, which can be before the phone has a fix - and
            // without one there is no "nearest", only an alphabetical slice of the world. One
            // re-read when the fix arrives makes the list mean what the layer claims; the
            // source's own half-hour floor still applies, so this cannot become a poll.
            if (!kiwiHadFix && obs != null && _state.value.kiwi.isNotEmpty() &&
                now - kiwiRefixAt > 5 * 60_000L
            ) {
                kiwiRefixAt = now
                refreshKiwi(force = true)
            }

            // Element sets: refresh at most every 15 minutes; the tracker caches for 6 h.
            // Offline mode never asks: it draws whatever sets are already on the phone.
            if (!cfg.offlineMode && now - lastTleRefresh > 15 * 60_000L) {
                lastTleRefresh = now
                // Always keep the station group: the ISS is the one object everyone looks for.
                sat.refresh(satGroupsNow())
            }

            // A Starlink shell is thousands of element sets. Propagating all of them at the
            // interval meant for a few hundred objects is what would make the globe crawl,
            // so the sky tick stretches while the catalogue is that large.
            //
            // Propagate only while the SAT layer is on screen or a drive is recording: SGP4 over
            // eleven thousand element sets is the heaviest work in the app, and with the layer off
            // nobody draws the result. Turning the layer on propagates at once, not after a wait.
            val satsWanted = layerOn(Layer.SATELLITE) || loggingActive()
            if (!satsWanted) {
                satLayerWasOn = false
                lastSat = 0L
                if (_state.value.sats.isNotEmpty()) {
                    _state.value = _state.value.copy(
                        sats = emptyList(),
                        satStatus = FeedStatus(false, "satellite layer off", now, 0),
                        tleCount = sat.cachedCount(),
                        tleAgeMs = sat.cacheAgeMs(now),
                    )
                }
            } else {
                if (!satLayerWasOn) {
                    lastSat = 0L
                    satLayerWasOn = true
                }
                val satMs = if (sat.cachedCount() > 2_000) maxOf(cfg.refreshSatMs, 20_000L) else cfg.refreshSatMs
                if (now - lastSat >= satMs) {
                    lastSat = now
                    val sats = sat.positions(obs, now, gpsOnly = cfg.offlineMode).map { s ->
                        s.copy(logged = logged.contains(Layer.SATELLITE, s.noradId))
                    }
                    // Inside 150 miles is an entity from the moment it is up, whether or not a drive
                    // is recording, and nothing ever removes it: the registry keeps the sighting, so
                    // a satellite once caught stays marked after it has moved away. Only ids the
                    // registry does not hold are written: re-logging the overhead pass every tick
                    // re-copied and republished the whole registry for nothing.
                    if (obs != null) {
                        val overhead = sats.filter {
                            OrbitMath.groundDistanceKm(obs.lat, obs.lon, it.lat, it.lon) <= SAT_RANGE_KM &&
                                !logged.contains(Layer.SATELLITE, it.noradId)
                        }
                        if (overhead.isNotEmpty()) {
                            logged.logBatch(
                                System.currentTimeMillis(),
                                overhead.map { s ->
                                    LoggedRegistry.Sighting(Layer.SATELLITE, s.noradId, s.name, s.lat, s.lon)
                                },
                            )
                        }
                    }
                    val status = FeedStatus(
                        ok = sats.isNotEmpty() || sat.cachedCount() > 0,
                        detail = sat.error() ?: "${sat.cachedCount()} elements",
                        at = now,
                        count = sats.size,
                    )
                    _state.value = _state.value.copy(
                        sats = sats,
                        satStatus = status,
                        tleCount = sat.cachedCount(),
                        tleAgeMs = sat.cacheAgeMs(now),
                        lastTick = now,
                        observer = obs,
                    )
                }
            }

            updateDronesAndMesh(now)
            if (loggingActive()) capture(now)
            delay(2_000L.coerceAtMost(cfg.refreshSatMs))
        }
    }

    private suspend fun aircraftLoop() {
        while (scope.isActive && started) {
            val cfg = settings.current
            val obs = observer.value
            // Polled while the Setup switch is on, or while the map's AIR layer is: the layer
            // alone is a reason to ask, and it is why an empty AIR row now fills itself.
            if (!cfg.offlineMode && (cfg.aircraftEnabled || layerOn(Layer.AIRCRAFT)) && obs != null) {
                // One fixed ring: 30 miles, the traffic that is actually overhead.
                val result = aircraftSource.fetch(obs, cfg.aircraftEndpoint)
                val merged = mergeAircraft(result.aircraft, 400, System.currentTimeMillis())
                // Every contact heard inside the ring becomes an entity straight away, not
                // only while a drive is recording. That is what keeps it on the map, haloed
                // as logged, after it has flown back out of range.
                // Only contacts the registry does not hold yet are written: re-logging every
                // aircraft in the ring on every poll re-copied the whole registry and republished it.
                val unheard = merged.filter { it.distanceKm <= AircraftSource.RANGE_KM && !it.logged }
                if (unheard.isNotEmpty()) {
                    logged.logBatch(
                        System.currentTimeMillis(),
                        unheard.map { a ->
                            LoggedRegistry.Sighting(
                                Layer.AIRCRAFT,
                                a.hex,
                                a.callSign.ifBlank { a.reg.ifBlank { a.hex } },
                                a.lat,
                                a.lon,
                                // The type designator is what a breakdown by aircraft can read;
                                // the emitter category only stands in when the feed sent no type.
                                a.type.ifBlank { a.category },
                            )
                        },
                    )
                }
                _state.value = _state.value.copy(aircraft = merged, acStatus = result.status)
            } else {
                // Off means gone, not frozen. Leaving the last snapshot in state is what kept
                // aeroplanes on the map with the layer switched off: nothing ever removed them.
                aircraftMemory.clear()
                aircraftHeardAt.clear()
                _state.value = _state.value.copy(
                    aircraft = emptyList(),
                    acStatus = FeedStatus(
                        false,
                        if (cfg.offlineMode) "offline mode" else "aircraft off",
                        System.currentTimeMillis(),
                        0,
                    ),
                )
            }
            val interval = cfg.refreshAircraftMs.coerceAtLeast(5_000)
            delay(interval)
        }
    }

    /**
     * Fresh contacts replace their old entry in place; nothing is removed for leaving the ring.
     * Only what was heard inside 30 miles enters the table, and once an aircraft is in it, it
     * stays on the map at its last known position - a contact that crosses the boundary, or
     * that the feed misses between polls, must not blink out of the picture.
     *
     * The cap is the only thing that ever removes anything, so a long session cannot grow
     * without bound.
     */
    private fun mergeAircraft(
        fresh: List<AircraftView>,
        cap: Int,
        now: Long = System.currentTimeMillis(),
    ): List<AircraftView> {
        fresh.filter { it.distanceKm <= AircraftSource.RANGE_KM }
            .forEach {
                aircraftMemory[it.hex] = it
                aircraftHeardAt[it.hex] = now
            }
        // Drop contacts the feed stopped reporting: keeping them at their last fix is what
        // left old planes on the map long after they left the ring.
        aircraftMemory.keys.filter { h ->
            now - (aircraftHeardAt[h] ?: now) > AIRCRAFT_STALE_MS
        }.forEach { h ->
            aircraftMemory.remove(h)
            aircraftHeardAt.remove(h)
        }
        // Bound the growth on a long drive: insertion order means the oldest go first.
        if (aircraftMemory.size > cap) {
            aircraftMemory.keys.take(aircraftMemory.size - cap).forEach { h ->
                aircraftMemory.remove(h)
                aircraftHeardAt.remove(h)
            }
        }
        // Distance order matters now: the map plots only the nearest slice of an unbounded
        // worldwide feed, so the list has to be sorted here rather than in the draw loop.
        return aircraftMemory.values
            .sortedBy { it.distanceKm }
            .map { it.copy(logged = logged.contains(Layer.AIRCRAFT, it.hex)) }
    }

    private fun updateDronesAndMesh(now: Long) {
        // Offline is a picture of the sky, not of the street: only the GPS constellation reaches
        // the globe, so nothing else is published for the map to draw or count.
        if (settings.current.offlineMode) {
            val old = _state.value
            val next = old.copy(
                drones = emptyList(),
                mesh = emptyList(),
                cells = emptyList(),
                esp32 = emptyList(),
                watch = emptyList(),
                cameras = emptyList(),
                camStatus = FeedStatus(false, "offline mode", now, 0),
                kiwi = emptyList(),
                kiwiStatus = FeedStatus(false, "offline mode", now, 0),
                incidents = emptyList(),
                incidentStatus = FeedStatus(false, "offline mode", now, 0),
                meshStatus = FeedStatus(false, "offline mode", now, 0),
                observer = observer.value,
                lastTick = now,
            )
            if (changedBeyondClock(next, old)) _state.value = next
            return
        }
        val snap = rf.snapshot()
        val obs = observer.value

        // Remote ID drones: merge the per-MAC ODID frames with the latest RSSI. A board on the
        // cable hears drones too, and its level is the only one there is for a drone the handset
        // cannot hear; where both heard it, the handset's reading wins.
        val droneRssi = snap.droneRssi + snap.ble.associate { it.id to it.rssi }
        val drones = snap.drones.mapNotNull { (mac, frame) ->
            val lat = frame.lat
            val lon = frame.lon
            val rssi = droneRssi[mac] ?: -100
            val distanceKm = if (lat != null && lon != null && obs != null) {
                OrbitMath.groundDistanceKm(obs.lat, obs.lon, lat, lon)
            } else {
                null
            }
            DroneView(
                mac = mac,
                uasId = frame.uasId ?: mac,
                operatorId = if (frame.operatorLat != null && frame.operatorLon != null) {
                    String.format("%.5f, %.5f", frame.operatorLat, frame.operatorLon)
                } else {
                    ""
                },
                lat = lat,
                lon = lon,
                altM = frame.geodeticAltM ?: frame.pressureAltM,
                heightM = frame.heightM,
                speedMs = frame.speedMs,
                headingDeg = frame.headingDeg,
                rssi = rssi,
                lastSeen = now,
                distanceKm = distanceKm,
                score = Geo.rssiToScore(rssi),
                logged = logged.contains(Layer.DRONE, mac),
            )
        }.sortedByDescending { it.score }

        // Mesh: MQTT nodes plus any Meshtastic advertiser heard directly over BLE.
        for (o in snap.ble) {
            if (o.security == "MESH" || o.name.startsWith("Meshtastic", true)) {
                mesh.upsertBleNode(o.id, o.name.ifBlank { o.id }, o.rssi, o.seenAt)
            }
        }
        mesh.updateDistances(obs?.lat, obs?.lon)
        val meshNodes = mesh.nodesFlow.value.values.map { n ->
            // A node is its id, not the position it last happened to send. After a restart the
            // first packet from a node is usually a nodeinfo or an advert with no location, and
            // the place this phone already found it belongs to the same node - so a node the
            // registry holds is placed where the registry has it instead of dropping off the map
            // until it shares a position again.
            val known = if (n.lat == null || n.lon == null) logged.find(Layer.MESH, n.id) else null
            val lat = n.lat ?: known?.lat
            val lon = n.lon ?: known?.lon
            n.copy(
                lat = lat,
                lon = lon,
                distanceKm = n.distanceKm ?: if (lat != null && lon != null && obs != null) {
                    OrbitMath.groundDistanceKm(obs.lat, obs.lon, lat, lon)
                } else {
                    null
                },
                logged = logged.contains(Layer.MESH, n.id),
            )
        }.sortedByDescending { it.lastSeen }

        // A node that shares a position becomes an entity the moment it is heard, not only
        // while a drive is recording: the registry is on disk, so the node is still on the map
        // after the feed stops or the app restarts, the way a satellite or a plane already is.
        // Only ids the registry does not hold are written - putting the whole table back every
        // two seconds is the republish that made a long session get heavier.
        val unheard = meshNodes.mapNotNull { n ->
            val lat = n.lat ?: return@mapNotNull null
            val lon = n.lon ?: return@mapNotNull null
            if (logged.contains(Layer.MESH, n.id)) return@mapNotNull null
            LoggedRegistry.Sighting(Layer.MESH, n.id, n.name.ifBlank { n.id }, lat, lon)
        }
        if (unheard.isNotEmpty()) {
            logged.logBatch(now, unheard)
            // Written now, not at the next periodic flush: a repeater advertises every few
            // hours, so a session that ends inside the flush window is a node that never comes
            // back on its own. Only unseen ids reach here, so this is a rare write.
            logged.save()
        }

        // Cell towers: pinned where first heard, refreshed with live signal strength.
        val cells = cell.poll(obs, now).map { c ->
            c.copy(logged = logged.contains(Layer.CELL, c.key))
        }

        // ESP32 sensor boards: adverts heard here, JSON packets from the source's own broker
        // client. A board with a GPS module reports its own fix; one without sits at the phone.
        esp32.updateObserver(obs?.lat, obs?.lon)
        for (a in snap.esp32) esp32.ingestAdvert(a.address, a.advert, a.rssi, now)
        val boards = esp32.snapshot(now).map { b ->
            b.copy(logged = logged.contains(Layer.ESP32, b.id))
        }

        // Surveillance hardware: Flock ALPR cameras, Axon body cameras and TASERs, matched from
        // the names and manufacturer ids the radios already carry. A radio carries no bearing,
        // so a hit is pinned at this phone's fix - where it was heard from - with a small stable
        // offset so several do not stack into one dot.
        val placed = if (obs == null) {
            emptyList()
        } else {
            rf.watchHits(now).map { h ->
                val (wLat, wLon) = DeviceWatch.place(h.id, obs.lat, obs.lon)
                WatchView(
                    kind = h.kind,
                    id = h.id,
                    name = h.name.ifBlank { h.id },
                    radio = h.radio,
                    rssi = h.rssi,
                    source = h.source,
                    lat = wLat,
                    lon = wLon,
                    score = Geo.rssiToScore(h.rssi),
                    lastSeen = h.at,
                    confidence = h.confidence,
                )
            }
        }
        // A camera does not move, so it is written the first time it is heard rather than only
        // while a drive is recording. The registry write is skipped for anything already known,
        // or this would republish the whole table every two seconds.
        if (obs != null) {
            val fresh = placed.filterNot { logged.contains(Layer.WATCH, watchKey(it)) }
            if (fresh.isNotEmpty()) {
                logged.logBatch(
                    now,
                    fresh.map {
                        LoggedRegistry.Sighting(Layer.WATCH, watchKey(it), it.name, it.lat, it.lon)
                    },
                )
            }
        }
        val watch = placed.map { it.copy(logged = logged.contains(Layer.WATCH, watchKey(it))) }

        _rf.value = snap
        val old = _state.value
        val next = old.copy(
            drones = drones,
            mesh = meshNodes,
            cells = cells,
            esp32 = boards,
            watch = watch,
            meshStatus = mesh.status(now),
            observer = obs,
            lastTick = now,
        )
        if (changedBeyondClock(next, old)) _state.value = next
    }

    /**
     * True when [next] differs from [old] in more than the tick clock or the "checked at"
     * stamp on a feed status. The 2-second tick runs whether or not any feed moved; publishing
     * it anyway recomposed the map and rebuilt its markers for nothing.
     */
    private fun changedBeyondClock(next: SkyState, old: SkyState): Boolean = next.copy(
        lastTick = old.lastTick,
        satStatus = next.satStatus.copy(at = old.satStatus.at),
        acStatus = next.acStatus.copy(at = old.acStatus.at),
        meshStatus = next.meshStatus.copy(at = old.meshStatus.at),
        camStatus = next.camStatus.copy(at = old.camStatus.at),
        kiwiStatus = next.kiwiStatus.copy(at = old.kiwiStatus.at),
        incidentStatus = next.incidentStatus.copy(at = old.incidentStatus.at),
        cyberStatus = next.cyberStatus.copy(at = old.cyberStatus.at),
    ) != old

    private fun watchKey(w: WatchView): String = "${w.kind.name}:${w.id}"

    /** Marks everything currently in range as logged for this drive. */
    private fun capture(now: Long) {
        val st = _state.value
        // Collected then written in one batch. Only ids the registry does not hold yet are
        // added: putting the whole sky back every two seconds copied and republished the whole
        // registry every tick, which is what made a drive get heavier the longer it ran.
        val batch = ArrayList<LoggedRegistry.Sighting>(64)
        var sats = 0
        for (s in st.sats) {
            // The same fixed ring the engine marks overhead, so the number on screen and the
            // number in the registry cannot disagree.
            if (s.elevation < 0 || s.rangeKm > SAT_RANGE_KM) continue
            sats++
            if (!logged.contains(Layer.SATELLITE, s.noradId)) {
                batch.add(LoggedRegistry.Sighting(Layer.SATELLITE, s.noradId, s.name, s.lat, s.lon))
            }
        }
        var aircraft = 0
        for (a in st.aircraft) {
            // The same ring the map draws: only traffic inside it is captured.
            if (a.distanceKm <= AircraftSource.RANGE_KM) {
                aircraft++
                if (!logged.contains(Layer.AIRCRAFT, a.hex)) {
                    batch.add(
                        LoggedRegistry.Sighting(
                            Layer.AIRCRAFT,
                            a.hex,
                            a.callSign.ifBlank { a.reg.ifBlank { a.hex } },
                            a.lat,
                            a.lon,
                            a.type.ifBlank { a.category },
                        ),
                    )
                }
            }
        }
        val drones = st.drones.size
        st.drones.forEach { d ->
            val lat = d.lat
            val lon = d.lon
            if (lat != null && lon != null && !logged.contains(Layer.DRONE, d.mac)) {
                batch.add(LoggedRegistry.Sighting(Layer.DRONE, d.mac, d.uasId, lat, lon))
            }
        }
        val meshCount = st.mesh.size
        st.mesh.forEach { n ->
            val lat = n.lat
            val lon = n.lon
            if (lat != null && lon != null && !logged.contains(Layer.MESH, n.id)) {
                batch.add(LoggedRegistry.Sighting(Layer.MESH, n.id, n.name, lat, lon))
            }
        }
        st.cells.forEach { c ->
            if (!logged.contains(Layer.CELL, c.key)) {
                batch.add(LoggedRegistry.Sighting(Layer.CELL, c.key, "${c.radio} ${c.mcc}-${c.mnc}", c.lat, c.lon))
            }
        }
        st.esp32.forEach { b ->
            val lat = b.lat
            val lon = b.lon
            if (lat != null && lon != null && !logged.contains(Layer.ESP32, b.id)) {
                // The chip, so two boards on one cable - a dual-ESP32 board - read apart.
                batch.add(
                    LoggedRegistry.Sighting(
                        Layer.ESP32,
                        b.id,
                        b.name,
                        lat,
                        lon,
                        b.silicon.ifBlank { b.board },
                    ),
                )
            }
        }
        logged.logBatch(now, batch)
        _loggedCounts.value = LoggedCounts(sats = sats, aircraft = aircraft, drones = drones, mesh = meshCount)
    }

    /** Manual "capture the sky" action, useful outside a drive. */
    fun captureNow() {
        capture(System.currentTimeMillis())
        logged.save()
    }

    fun countsSnapshot(): LoggedCounts = _loggedCounts.value
}
