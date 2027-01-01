package dev.skyward.rf

import android.content.Context
import dev.skyward.rf.core.FileStore
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.core.Layer
import dev.skyward.rf.core.RfKind
import dev.skyward.rf.core.RfObservation
import dev.skyward.rf.core.Watcher
import dev.skyward.rf.core.Settings
import dev.skyward.rf.core.SettingsStore
import dev.skyward.rf.core.Units
import dev.skyward.rf.core.VoiceStyles
import dev.skyward.rf.voice.WatcherVoice
import dev.skyward.rf.location.LocationTracker
import dev.skyward.rf.net.IssCrew
import dev.skyward.rf.net.WeatherFeed
import dev.skyward.rf.net.WigleApi
import dev.skyward.rf.peer.BlePeer
import dev.skyward.rf.peer.PeerIntel
import dev.skyward.rf.peer.PeerOffer
import dev.skyward.rf.peer.PeerProtocol
import dev.skyward.rf.scan.BleWatchHud
import dev.skyward.rf.scan.CellScanner
import dev.skyward.rf.scan.RfScanner
import dev.skyward.rf.scan.UsbBoards
import dev.skyward.rf.sdr.SdrLibrary
import dev.skyward.rf.sdr.SdrStream
import dev.skyward.rf.sky.AircraftSource
import dev.skyward.rf.sky.AirspaceEngine
import dev.skyward.rf.sky.CameraSource
import dev.skyward.rf.sky.KiwiSource
import dev.skyward.rf.sky.IncidentSource
import dev.skyward.rf.scan.Esp32Console
import dev.skyward.rf.scan.EspTerminal
import dev.skyward.rf.sky.Esp32Source
import dev.skyward.rf.sky.MeshSource
import dev.skyward.rf.sky.SatTracker
import dev.skyward.rf.wardrive.LoggedRegistry
import dev.skyward.rf.wardrive.SignalLog
import dev.skyward.rf.wardrive.CableInbox
import dev.skyward.rf.wardrive.CableStorage
import dev.skyward.rf.wardrive.UsbExport
import dev.skyward.rf.wardrive.WardriveEngine
import dev.skyward.rf.ui.TileStore
import dev.skyward.rf.core.CrashLog
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Single wiring point for the whole app. Everything is long-lived, so it hangs off the
 * Application rather than a ViewModel.
 */
class Container(context: Context) {

    private val appContext = context.applicationContext

    /** A failed background job is written to the crash log instead of killing the app. */
    private val crashHandler = CoroutineExceptionHandler { _, error ->
        CrashLog.recordQuiet(appContext, "coroutine", error)
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + crashHandler)

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** One tile store for every screen: tile wrappers and bitmaps stay warm across tab switches. */
    val tileStore = TileStore(appContext, http)

    /**
     * Where the intel lives: a plain folder on shared storage, not app-private space.
     *
     * A PC that mounts the phone sees it as Android/data/dev.skyward.rf/files/data, so moving to
     * another phone is a copy: the folder off, the folder back on. No account, and nothing that
     * has to be running for it to work. The private folder remains only as the fallback for a
     * phone with no shared storage mounted; on the first run after this move the old one is
     * copied across so nothing already logged is left behind.
     */
    private val rootData: File = run {
        val visible = appContext.getExternalFilesDir(null)?.let { File(it, "data") }
        val legacy = File(appContext.filesDir, "data")
        val target = visible ?: legacy
        target.mkdirs()
        if (target != legacy) adopt(legacy, target)
        target
    }

    /** The folder to copy, as the phone reports its own path. */
    val dataFolderPath: String get() = rootData.absolutePath

    val settingsStore = SettingsStore(FileStore(rootData))
    val settings get() = settingsStore.current

    val logged = LoggedRegistry(
        FileStore(File(rootData, "logged").apply { mkdirs() }),
        autoLoad = false,
    )

    /**
     * Watch hits in the order they appeared, with the moment they did.
     *
     * A timed update has to say what is new since the last one, and a WatchView carries no
     * timestamp of its own, so the sighting is stamped as it joins the list.
     */
    private val recentAlerts =
        java.util.concurrent.CopyOnWriteArrayList<Pair<Long, dev.skyward.rf.core.WatchView>>()

    /** Every signal heard with a fix, placed where it was heard and coloured by strength. */
    val signalLog = SignalLog(
        FileStore(File(rootData, "signals").apply { mkdirs() }),
        autoLoad = false,
    )
    val wardrive = WardriveEngine(
        store = FileStore(File(rootData, "wardrives").apply { mkdirs() }),
        logged = logged,
        autoLoad = false,
    )

    /**
     * The drives, mirrored where a cable can read them.
     *
     * Internal storage is invisible to MTP and to `adb pull`, so each session is copied into the
     * tree [CableStorage] picks. Collecting the list means the copy happens when a drive closes and
     * once at startup, with no export action for the user to remember.
     */
    val usbExport = UsbExport(appContext, wardrive)

    /** Drives a cable left for this phone, taken into the list beside this one. */
    val cableInbox = CableInbox(wardrive)

    /**
     * Every cable tree a drive can be left in, the one being written first.
     *
     * Handed over whole rather than only the tree in use: the grant decides which one is written and
     * can be given at any time, and a drive that arrived in the other one before it did is still
     * sitting there. [CableInbox] reads each tree it can reach and passes over the rest.
     */
    fun cableRoots(): List<File> = CableStorage.roots(appContext)

    /**
     * The whole of taking from the cable: the trees the app owns, and every place a copy can
     * land outside them.
     *
     * One call so the startup pass and the button cannot drift apart - a drive taken at launch
     * and one taken by the button have to mean the same thing.
     */
    fun takeCable(): CableInbox.Result =
        cableInbox.import(cableRoots(), CableStorage.places(appContext))

    init {
        // The saved tables are read on the background dispatcher, not in the constructor: parsing
        // thousands of signals and entities on the main thread delayed the first frame.
        scope.launch {
            logged.load()
            signalLog.load()
        }
        // Both halves of the cable sit behind one switch. Writing the drive library into shared
        // storage is a choice, and so is taking files back out of it, so neither runs while the
        // switch is off - checked on every drive rather than once, so turning it off stops the
        // writes immediately instead of at the next launch.
        scope.launch {
            wardrive.refreshSessions()
            wardrive.sessions.collect {
                if (settingsStore.current.usbShareEnabled) usbExport.export()
            }
        }
        // A drive the cable left before this launch is taken now, not on the first visit to
        // the card: the app is starting anyway, and a file read here is not worth a press.
        scope.launch { if (settingsStore.current.usbShareEnabled) takeCable() }
    }

    val rf = RfScanner(appContext)
    val cell = CellScanner(appContext)
    val location = LocationTracker(appContext)

    val sat = SatTracker(
        store = FileStore(File(rootData, "tle").apply { mkdirs() }),
        http = http,
        autoLoad = false,
    )
    val aircraft = AircraftSource(http)

    /** Mapped Flock ALPR and CCTV cameras: positions from OpenStreetMap, keyless. */
    val cameras = CameraSource(http)

    /** Public KiwiSDR receivers: the Kiwi directory, keyless, read only when asked for. */
    val kiwi = KiwiSource(http)

    /**
     * Live dispatch calls: wrecks and medical emergencies.
     *
     * The keyless CAD feeds always run; the national provider joins them only once a key has
     * been typed into Setup, and the key is read at every poll so it starts working on the next
     * read rather than after a restart.
     */
    val incidents = IncidentSource(http) { settingsStore.current.tomtomKey }
    val mesh = MeshSource { settingsStore.current }
    /** Live cyber attacks from Check Point's public threat map feed. */
    val cyberSource = dev.skyward.rf.sky.CyberThreatSource()
    val esp32Usb = UsbBoards(appContext)
    val esp32 = Esp32Source({ settingsStore.current }, esp32Usb)

    /** Phone-to-Watch HUD link: writes live Wi-Fi, BLE and cellular counters to the Watch. */
    val watchHud = BleWatchHud(appContext)

    /** The board's console, with a keyboard: same port, human on the other end. */
    val espTerminal = EspTerminal(esp32Usb)

    /** 3D Urban Scanner: OpenStreetMap footprints and terrain height around the phone, keyless. */
    val urban = dev.skyward.rf.urban.BuildingSource(http)

    /** Channel state information from wired CSI boards: motion, Doppler and room heat. */
    val csi = dev.skyward.rf.csi.CsiTracker()

    /** Saved RTL-SDR captures: the spectrum that was on screen, kept where it was taken. */
    val sdrLibrary = SdrLibrary(FileStore(File(rootData, "sdr").apply { mkdirs() }))

    /** The dongle on the USB port, opened only while the SDR switch is on. */
    val sdr = SdrStream(appContext, sdrLibrary)

    /**
     * The second phone on the same network. It stays off until asked for: it opens a TCP port
     * and a UDP discovery port, which is not something an app should do uninvited.
     */
    val peer = BlePeer(appContext)

    /**
     * What other devices have shared, kept on disk.
     *
     * In memory alone this table was gone the moment the app closed: intel a friend's phone had
     * caught survived exactly as long as the process did, and a pair linked in the morning had
     * nothing to show in the afternoon. Kept here it is kept for good, and offered onward to
     * whatever device is linked next.
     */
    val peerIntel = PeerIntel(
        FileStore(File(rootData, "peer").apply { mkdirs() }),
        autoLoad = false,
    )

    /**
     * What the other phone has shared, merged by layer and id, as the map draws it.
     *
     * Seeded from [peerIntel], so a share outlives both the link and the app. Bounded there:
     * a friend's table can be thousands of entities, and a map does not need every one of them
     * to show that the link is carrying intel. Newest last, so the map draws the most recently
     * shared over the older ones when two land on the same place.
     */
    val peerEntities = MutableStateFlow<List<PeerProtocol.Entity>>(emptyList())

    init {
        // The TLE cache and shared intel are read off the main thread with the other tables.
        scope.launch {
            sat.load()
            peerIntel.load()
            peerEntities.value = peerIntel.all()
        }
    }

    /** Entities offered in one snapshot. The table itself is bounded by [PeerIntel]. */
    private val ENTITY_SHARE = 8

    /** Uploads, lists and searches the user's own WiGLE account. */
    val wigle = WigleApi(http)

    /** Current conditions at the fix, keyless via Open-Meteo; only asked while the clock is on. */
    val weather = WeatherFeed(http)

    /** Who is aboard the station: keyless roster, cached on disk for a day. */
    val issCrew = IssCrew(http, FileStore(File(rootData, "iss").apply { mkdirs() }))

    /** Hands-free Watcher: one wake word, the phone's own recogniser and speaker. */
    val voice = WatcherVoice(appContext)

    /** A watch alert is worth hearing once, then not again for a while. */
    private val alertGapMs = 8_000L
    private val alertRepeatMs = 5 * 60_000L

    /** KML pulled back from WiGLE, kept beside the rest of the data so a PC can copy it too. */
    val wigleDir = File(rootData, "wigle").apply { mkdirs() }


    init {
        // A wired board is a second radio: what it sweeps joins the handset's Wi-Fi/BLE tables,
        // so its networks reach the layer counts, the map and the drive record.
        // Which radios a board sweeps is the assignment in its own card; the poller asks for the
        // verbs that assignment names and for nothing else.
        esp32Usb.planOf = { key -> settings.scanAssign[key] }
        esp32.onSweep = { boardKey, sweep ->
            rf.ingestSweep(sweep)
            if (sweep.csi.isNotEmpty()) csi.ingest(sweep.csi)
            // A wired board is a second radio on the same dashboard: its networks are logged
            // where that board stood - its own fix when it has one, because a sensor on a
            // windowsill is not where the phone is - and at the handset's position when it has
            // none. With neither, nothing is recorded: a signal with no place cannot be drawn.
            //
            // The fix is looked up by the board that reported, not by whichever board is best:
            // a dual-ESP32 board with one GNSS module has two chips, and filing both boards'
            // findings at one of their fixes would credit a street the other never saw.
            val boardFix = esp32.fixOf(boardKey)
            val here = boardFix?.let { b ->
                val lat = b.lat
                val lon = b.lon
                if (lat != null && lon != null) LatLon(lat, lon) else null
            } ?: _observer.value ?: phoneFix
            if (here != null) {
                val now = System.currentTimeMillis()
                val boardObs = boardSweepObservations(sweep, now)
                signalLog.record(
                    observations = boardObs,
                    lat = here.lat,
                    lon = here.lon,
                    via = "board",
                    now = now,
                )
                // The board's findings are part of the drive itself, not only the signal log.
                // When the board carries the GPS fix its sweep becomes a drive point at the
                // board's position; otherwise it lands at the handset's fix.
                if (wardrive.state.value.active) {
                    wardrive.onFix(
                        lat = here.lat,
                        lon = here.lon,
                        accuracyM = 0f,
                        now = now,
                        wifi = boardObs.filter { it.kind == RfKind.WIFI },
                        ble = boardObs.filter { it.kind == RfKind.BLE },
                        droneKeys = sweep.rids.map { it.address.uppercase() }.toSet(),
                        counts = airspace.countsSnapshot(),
                    )
                }
                // Carriers have no address, so each one is keyed by its frequency and placed
                // where the board was listening: the same street corner the board is on.
                if (sweep.subGhz.isNotEmpty()) {
                    signalLog.record(
                        observations = sweep.subGhz.map {
                            RfObservation(
                                kind = RfKind.SUBGHZ,
                                id = String.format(java.util.Locale.US, "%.2f", it.freqMhz),
                                name = it.label,
                                rssi = it.rssi,
                                freqMhz = (it.freqMhz * 1000).toInt(),
                            )
                        },
                        lat = here.lat,
                        lon = here.lon,
                        via = "board",
                        now = now,
                    )
                }
            }
        }
    }

    private val _observer = MutableStateFlow<LatLon?>(null)
    val observer: StateFlow<LatLon?> = _observer

    /**
     * Which map layers the operator has switched on.
     *
     * Kept here rather than in the map screen: the map is recomposed away whenever the bottom bar
     * opens another tab, and a switch held in that screen's own state was forgotten on the way
     * back - which reads exactly like a layer that never draws.
     *
     * The feed-backed layers open switched on, except mesh. They were off at the quiet start, and
     * a layer off by default with its feed not yet asked for reads, from the map, exactly like a
     * layer with nothing in it: satellites, aircraft, cameras and receivers were all reported
     * missing while every one of those feeds worked. Mesh is the exception because it opens a
     * connection to somebody else's broker, so it follows the Setup switches; each INTEL switch
     * still turns its layer off.
     */
    val mapLayers = MutableStateFlow<Set<Layer>>(
        buildSet {
            add(Layer.SATELLITE)
            add(Layer.AIRCRAFT)
            add(Layer.CAMERA)
            add(Layer.KIWI)
            // A crash and a medical call are the two things on this map that are happening now
            // and matter before they are found by radio, so both open switched on.
            add(Layer.WRECK)
            add(Layer.MEDIC)
            // Live cyber attacks: part of the sky picture like the satellites.
            add(Layer.CYBER)
            // Traffic is the road rather than a call, and only a provider key fills it: with
            // no key there is nothing to draw there, and a country's roadworks opened over a
            // map meant for the sky is noise. With a key it opens, because the road reports
            // are what the key was typed in for. The INTEL row still counts them either way.
            // The mesh layer follows the Setup switches rather than opening on its own: the
            // broker is a subscription to somebody else's server, and a MESH card sitting on
            // the map over a feed nobody switched on is what "the mesh tab popped up even
            // though mesh is not on" looked like.
            val s = settingsStore.current
            if (s.tomtomKey.isNotBlank()) add(Layer.TRAFFIC)
            if (s.meshMqttEnabled || s.meshCoreEnabled || s.wadaLinkEnabled) add(Layer.MESH)
        },
    )

    /**
     * Switches a layer on or off, and starts the feed that fills it when it goes on.
     *
     * The quiet start leaves every feed off, and an INTEL switch only gates what is drawn: a
     * layer switched on over an empty feed drew nothing at all. One layer at a time, so asking
     * for the sky does not also start the street.
     *
     * Nothing here writes Settings: a map tap is a view of a feed, not a preference. The Setup
     * switches stay the record of what the rig is configured to run, and a feed started only
     * because its layer is on is stopped again when the layer goes off.
     */
    fun setLayer(layer: Layer, on: Boolean) {
        mapLayers.value = if (on) mapLayers.value + layer else mapLayers.value - layer
        if (on) {
            when (layer) {
                Layer.SATELLITE -> airspace.refreshSats()
                Layer.CAMERA -> airspace.refreshCameras()
                Layer.KIWI -> airspace.refreshKiwi()
                // All three dispatch layers read one table, so any switch asks for it.
                Layer.WRECK, Layer.MEDIC, Layer.TRAFFIC -> airspace.refreshIncidents()
                // The layer is on screen, so the nodes it is waiting for have a reader even
                // though the Setup switch for the broker still says off.
                Layer.MESH -> mesh.start(forceMeshtastic = true)
                // Aircraft is polled by the engine, which watches mapLayers itself.
                else -> Unit
            }
        } else if (layer == Layer.MESH &&
            !settingsStore.state.value.meshMqttEnabled &&
            !settingsStore.state.value.meshCoreEnabled &&
            !settingsStore.state.value.wadaLinkEnabled
        ) {
            // The layer was the only thing holding the broker open. A feed the Setup switch
            // owns keeps running: it was on before this tap and it is on after it.
            mesh.stop()
        }
    }

    val airspace = AirspaceEngine(
        scope = scope,
        settings = settingsStore,
        sat = sat,
        aircraftSource = aircraft,
        cameraSource = cameras,
        kiwiSource = kiwi,
        incidentSource = incidents,
        cyberSource = cyberSource,
        mesh = mesh,
        esp32 = esp32,
        rf = rf,
        cell = cell,
        logged = logged,
        observer = observer,
        loggingActive = { wardrive.state.value.active },
        // The engine reads the same set the map's INTEL switches write, so a feed nobody is
        // showing is not polled and an aircraft layer switched on is polled without touching
        // the Setup switch.
        layers = mapLayers,
    )

    init {
        // The two layers that follow a Setup switch rather than opening with the map.
        //
        // MESH is owned by the Meshtastic and MeshCore switches and TRAFFIC by the TomTom
        // key, because those are what start their feeds. The map read that state once, at
        // construction: turning either on afterwards started the feed and drew nothing, with
        // the MESH row sitting over a live table and the layer still off. Following the
        // switch here is what puts the nodes and the road reports on the map; clearing the
        // key or both mesh switches takes the layer back off with the feed.
        scope.launch {
            var previous = settingsStore.state.value
            settingsStore.state.collect { cfg ->
                val before = previous
                previous = cfg
                mapLayers.value = layersAfterSettingsChange(mapLayers.value, before, cfg)
            }
        }
    }

    @Volatile
    private var running = false

    /** The last real handset fix, so board GPS is only ever a stand-in for it. */
    @Volatile
    private var phoneFix: LatLon? = null

    init {
        // Two devices on one network share what each of them can see: the other phone's sweeps
        // join this one's RF tables, and its fix stands in while this handset has none of its
        // own. A board on the dash travels with its phone, so when the board is the one holding
        // a lock its fix is what gets sent.
        peer.snapshotProvider = {
            val snap = rf.snapshot(limit = 80)
            val totals = rf.totals()
            val boards = rf.boardIntel()
            // Each side sends only what its own radios heard. Both ends keep the same merged
            // table, so echoing back the rows a phone received would bounce the same devices
            // around the link for ever and count them twice on both.
            val wifiRows = snap.wifi.filter { it.source == "local" }
            val bleRows = snap.ble.filter { it.source == "local" }
            BlePeer.Snapshot(
                fix = phoneFix ?: _observer.value,
                sats = 0,
                wifi = wifiRows.map { PeerProtocol.Ap(it.id, it.name, it.rssi, it.channel) },
                ble = bleRows.map { PeerProtocol.Device(it.id, it.name, it.rssi) },
                // Sent alongside the sample so both phones can show the same totals.
                wifiTotal = totals.wifi,
                bleTotal = totals.ble,
                // What the other phone is actually using, so its card can say so plainly.
                gpsUsed = (phoneFix ?: _observer.value) != null,
                // Cellular counts as in use once towers are actually being heard.
                cellUsed = cell.count() > 0,
                // This phone's own boards, always: the cable is the one radio the other phone
                // cannot hear for itself.
                boardWifi = boards.wifi.map { PeerProtocol.Ap(it.id, it.name, it.rssi, it.channel) },
                boardBle = boards.ble.map { PeerProtocol.Device(it.id, it.name, it.rssi) },
                boardWifiTotal = boards.wifiTotal,
                boardBleTotal = boards.bleTotal,
            )
        }
        // The choice is announced with everything this phone sends, so a device on the other end
        // can tell whose phone it is holding before either side offers its entity table.
        peer.shareProvider = { settingsStore.current.peerShareMode }

        // The intel itself, not just the live sweep: what this phone has caught goes over the
        // link, so a friend's drive fills in a sky this one could not hear. Newest first, and
        // only what has a real position - an entity with no fix is not intel.
        peer.entityProvider = {
            val own = logged.all()
                .sortedByDescending { it.lastSeen }
                .mapNotNull { e ->
                    if (!e.lat.isFinite() || !e.lon.isFinite() || e.name.isBlank()) {
                        null
                    } else {
                        PeerProtocol.Entity(
                            layer = e.layer.name,
                            id = e.key.substringAfter(':'),
                            name = e.name,
                            lat = e.lat,
                            lon = e.lon,
                        )
                    }
                }
            // Then what other devices shared, newest first, so intel goes on to the next device
            // instead of stopping at the first one that hears about it. Keyed by layer and id:
            // an entity arriving back down the link is a row already held, not a second row.
            // Sampled across both, not own-first: a tablet with a table of its own used to spend
            // every slot on it, so the phone's intel never reached the desk behind it.
            PeerOffer.sample(own, peerIntel.newestFirst(), ENTITY_SHARE)
        }
        peer.onPeerEntities = { incoming ->
            peerEntities.value = peerIntel.merge(incoming, from = peer.state.value.peerName)
        }
        // Kept, not merely held: written from a coroutine on a slow clock rather than on the
        // link's callback thread, where a file write would stall the sweeps it is carrying.
        scope.launch {
            while (true) {
                delay(15_000)
                peerIntel.saveIfDirty()
            }
        }
        // Reported so the other phone's card can say a drive is running there. This side never
        // acts on it: recording stays a decision each phone makes for itself.
        peer.recordingProvider = {
            val st = wardrive.state.value
            if (sharingWithFriend()) false to "" else st.active to st.name
        }

        // The other phone's board intel lands on this phone as the other phone's: it reaches
        // the counts, the map and the watch list, but it is not offered back as this phone's
        // own sweep, and the record of it stays with the host that heard it.
        peer.onPeerBoard = { wifi, ble ->
            rf.ingestRemote(
                wifi = wifi.map { RfScanner.RemoteObs(it.id, it.name, it.rssi, it.ch) },
                ble = ble.map { RfScanner.RemoteObs(it.id, it.name, it.rssi) },
                via = "peer",
            )
        }

        peer.onRemote = { wifi, ble, fix ->
            rf.ingestRemote(
                wifi = wifi.map { RfScanner.RemoteObs(it.id, it.name, it.rssi, it.ch) },
                ble = ble.map { RfScanner.RemoteObs(it.id, it.name, it.rssi) },
            )
            if (fix != null && phoneFix == null) _observer.value = fix
            if (fix != null) {
                // Logged at the peer's fix, not this phone's: the colour belongs where the
                // other radio actually heard the network.
                val now = System.currentTimeMillis()
                signalLog.record(
                    observations = wifi.map {
                        RfObservation(RfKind.WIFI, it.id, it.name, it.rssi, it.ch, "", 0, now)
                    } + ble.map {
                        RfObservation(RfKind.BLE, it.id, it.name, it.rssi, 0, "", 2400, now)
                    },
                    lat = fix.lat,
                    lon = fix.lon,
                    via = "peer",
                    now = now,
                )
            }
        }
    }

    init {
        voice.onCommand = { cmd -> runCatching { handleVoice(cmd) } }

        // The two switches are the whole lifecycle: voice on opens the microphone, voice off
        // closes it, and the audio switch only silences the replies.
        scope.launch {
            settingsStore.state.collect { cfg ->
                voice.audible = cfg.voiceAudio
                voice.style = VoiceStyles.of(cfg.voiceGender)
                if (cfg.voiceEnabled) voice.start() else voice.stop()
            }
        }

        // GPS is a switch, not a mute: off stops the receiver instead of ignoring its fixes, so
        // a session at a desk does not spend the battery on a chip nothing is reading.
        scope.launch {
            settingsStore.state.collect { cfg ->
                if (!running) return@collect
                if (cfg.gpsEnabled) location.start() else location.stop()
            }
        }

        // Offline is a promise about the network, not only about what is drawn: the feeds that
        // poll are stopped when it goes on and started again when it goes off. The radios and
        // the receiver are local, so they carry on regardless.
        scope.launch {
            settingsStore.state.collect { cfg ->
                if (!running) return@collect
                if (cfg.offlineMode) {
                    mesh.stop()
                    if (peer.isRunning()) peer.stop()
                } else {
                    // start() checks each feed's own switch. Gating it on the Meshtastic one left
                    // the observer bridge down for good after a trip through offline mode.
                    mesh.start()
                    if (cfg.peerEnabled && !peer.isRunning()) peer.start()
                }
            }
        }

        // The dongle and the sub-GHz receive are switches like the feeds: off means the hardware
        // is left alone, not that its output is merely hidden.
        scope.launch {
            settingsStore.state.collect { cfg ->
                if (!running) return@collect
                watchHud.setEnabled(cfg.watchHudEnabled)
                esp32Usb.subGhzCommand = cfg.subGhzCommand.trim()
                    .takeIf { cfg.subGhzEnabled && it.isNotBlank() }
                if (cfg.sdrEnabled) {
                    sdr.setCentre(cfg.sdrCenterMhz)
                    sdr.start()
                    esp32Usb.yieldToSdr()
                } else {
                    sdr.stop()
                }
            }
        }

        // HUD counters: the phone's own radios plus any ESP32 board on USB or BLE feed the
        // same RF tables, and the cellular scan keeps its towers in the sky state. Send the
        // latest totals to the Watch every couple of seconds while the link is enabled.
        scope.launch {
            while (true) {
                if (running && settingsStore.current.watchHudEnabled) {
                    val t = rf.totals()
                    watchHud.update(t.wifi, t.ble, airspace.state.value.cells.size)
                }
                delay(2_000L)
            }
        }

        // Watch alerts in the glitched voice: every family alike - Flock, Axon, TASER, patrol-car
        // routers, radio access points and trackers - one per device per five minutes and never
        // two inside eight seconds, so a busy street does not turn the drive into a monologue.
        scope.launch {
            val announced = HashMap<String, Long>()
            var lastAlert = 0L
            airspace.state.collect { sky ->
                val cfg = settingsStore.current
                if (!cfg.voiceEnabled || !cfg.voiceAudio) return@collect
                // Each phone speaks for itself: the link shares the hits, not the job of
                // announcing them, so a pair standing together can say one hit twice. That is
                // the price of a link that cannot make the other phone do anything.
                val now = System.currentTimeMillis()
                if (now - lastAlert < alertGapMs) return@collect
                val hit = sky.watch.firstOrNull { w ->
                    now - (announced["${w.kind.name}:${w.id}"] ?: 0L) > alertRepeatMs
                } ?: return@collect
                announced["${hit.kind.name}:${hit.id}"] = now
                lastAlert = now
                voice.speak(Watcher.alert(hit), glitch = true)
            }
        }
    }

    /**
     * Whether the phone on the other end is a friend rather than a second device of yours.
     *
     * A friend's phone shares the radio picture and the entity table with another phone on the
     * same setting; whether a drive is recording stays private. Drives themselves always go over
     * the USB cable, never this link.
     */
    fun sharingWithFriend(): Boolean =
        settingsStore.current.peerShareMode == PeerProtocol.SHARE_FRIEND

    /**
     * What a spoken command does. Screens are not changed here - the request goes into
     * [WatcherVoice.nav] and the scaffold acts on it - but everything stateful is: logging,
     * units and the audio switch.
     *
     * Nothing here travels: a command changes only the phone that heard it, because the link
     * carries data and a command is not data.
     */
    private fun handleVoice(cmd: Watcher.Command) {
        when (cmd) {
            // Keyed up like an alert and signed off like one, but in the plain voice: it was
            // asked for, so it is not the glitched delivery reserved for watch hits.
            Watcher.Command.REPORT -> voice.speak(voiceReport(), report = true)
            Watcher.Command.HELP -> voice.speak(Watcher.help())
            Watcher.Command.MAP -> voice.nav.value = Watcher.Nav.Go(Watcher.Tab.MAP)
            Watcher.Command.DRIVE -> voice.nav.value = Watcher.Nav.Go(Watcher.Tab.DRIVE)
            Watcher.Command.LOG -> voice.nav.value = Watcher.Nav.Go(Watcher.Tab.LOG)
            Watcher.Command.SETUP -> voice.nav.value = Watcher.Nav.Go(Watcher.Tab.SETUP)
            Watcher.Command.OPEN_MENU -> voice.nav.value = Watcher.Nav.OpenMenu
            Watcher.Command.CLOSE_MENU -> voice.nav.value = Watcher.Nav.CloseMenu
            Watcher.Command.START ->
                voice.speak(if (wardrive.start()) "Recording." else "Already recording.")
            Watcher.Command.STOP -> {
                val ended = wardrive.stop()
                voice.speak(if (ended == null) "Not recording." else "Stopped.")
            }
            Watcher.Command.MILES -> {
                settingsStore.update { it.copy(distanceUnit = Units.MILES) }
                voice.speak("Miles.")
            }
            Watcher.Command.KILOMETRES -> {
                settingsStore.update { it.copy(distanceUnit = Units.KM) }
                voice.speak("Kilometres.")
            }
            Watcher.Command.CELSIUS -> {
                settingsStore.update { it.copy(tempUnit = Units.CELSIUS) }
                voice.speak("Celsius.")
            }
            Watcher.Command.FAHRENHEIT -> {
                settingsStore.update { it.copy(tempUnit = Units.FAHRENHEIT) }
                voice.speak("Fahrenheit.")
            }
            Watcher.Command.MUTE -> {
                // Said before the switch is thrown, or the confirmation is the first thing
                // muted.
                voice.speak("Muting.")
                settingsStore.update { it.copy(voiceAudio = false) }
            }
            Watcher.Command.UNMUTE -> {
                settingsStore.update { it.copy(voiceAudio = true) }
                voice.audible = true
                voice.speak("Audio on.")
            }
            // The recogniser already treats "sleep" as the end of the session; this only
            // matters if the command is ever routed from elsewhere.
            Watcher.Command.SLEEP -> voice.speak("Standing down.")
        }
    }

    /** The intel report, read from the live picture at the moment it is asked for. */
    fun voiceReport(): String {
        val sky = airspace.state.value
        val totals = rf.totals()
        val drive = wardrive.state.value
        return Watcher.intelReport(
            Watcher.ReportInput(
                watches = sky.watch,
                wifi = totals.wifi,
                ble = totals.ble,
                cells = sky.cells.size,
                mesh = sky.mesh.size,
                sats = sky.sats.size,
                aircraft = sky.aircraft.size,
                drones = sky.drones.size,
                gps = observer.value != null,
                logging = drive.active,
                km = drive.km,
                unit = settingsStore.current.distanceUnit,
                logged = loggedCounts(),
            ),
            // The choice is read when it speaks, so a change in Setup is heard on the next one.
            settingsStore.current.watcherReportStyle,
        )
    }

    /**
     * The Log tab's table as counts: the recorded entities per layer, plus every Wi-Fi network
     * and Bluetooth device, which the signal table holds separately because each one is stored
     * at the fix where it was heard.
     */
    private fun loggedCounts(): Watcher.Logged {
        val signals = signalLog.snapshot()
        return Watcher.Logged(
            sats = logged.count(Layer.SATELLITE),
            aircraft = logged.count(Layer.AIRCRAFT),
            drones = logged.count(Layer.DRONE),
            mesh = logged.count(Layer.MESH),
            cells = logged.count(Layer.CELL),
            esp32 = logged.count(Layer.ESP32),
            watch = logged.count(Layer.WATCH),
            wifi = signals.count { it.kind == RfKind.WIFI },
            ble = signals.count { it.kind == RfKind.BLE },
            subGhz = signals.count { it.kind == RfKind.SUBGHZ },
        )
    }

    /**
     * The timed intel update, read from the same picture the spoken report uses.
     *
     * The sightings are the watch list as it appeared during the last [minutes], stamped by the
     * collector in [start], so the update can say what is new rather than re-reading the table.
     */
    fun intelUpdate(minutes: Int): String {
        val sky = airspace.state.value
        val totals = rf.totals()
        val drive = wardrive.state.value
        val since = System.currentTimeMillis() - minutes * 60_000L
        return Watcher.intelUpdate(
            Watcher.ReportInput(
                watches = sky.watch,
                wifi = totals.wifi,
                ble = totals.ble,
                cells = sky.cells.size,
                mesh = sky.mesh.size,
                sats = sky.sats.size,
                aircraft = sky.aircraft.size,
                drones = sky.drones.size,
                gps = observer.value != null,
                logging = drive.active,
                km = drive.km,
                unit = settingsStore.current.distanceUnit,
                // Both tables are handed over; the style below decides which is spoken.
                logged = loggedCounts(),
            ),
            minutes,
            sightings = recentAlerts.filter { it.first >= since }.map { it.second },
            style = settingsStore.current.watcherReportStyle,
        )
    }

    fun start() {
        if (running) return
        running = true

        if (settingsStore.current.gpsEnabled) location.start()
        rf.startAll()
        if (!settingsStore.current.offlineMode) mesh.start()
        // The persisted rate has to be on the port before the first probe opens it.
        esp32Usb.setBaud(settingsStore.current.esp32Baud)
        // Same reason: the poller reads this every cycle, so it is set before the board is idled.
        esp32Usb.subGhzCommand = settingsStore.current.subGhzCommand.trim()
            .takeIf { settingsStore.current.subGhzEnabled && it.isNotBlank() }
        watchHud.setEnabled(settingsStore.current.watchHudEnabled)
        esp32.start()
        sdr.fixProvider = { _observer.value }
        if (settingsStore.current.sdrEnabled) {
            sdr.setCentre(settingsStore.current.sdrCenterMhz)
            sdr.start()
            esp32Usb.yieldToSdr()
        }
        if (settingsStore.current.peerEnabled && !settingsStore.current.offlineMode) peer.start()
        airspace.start()
        // The layers the map opens with are on, so their feeds start with it: a layer that is on
        // must never be left sitting over an empty feed. Satellites come from the tick loop and
        // aircraft from the engine, which both follow mapLayers themselves.
        if (!settingsStore.current.offlineMode) {
            if (Layer.CAMERA in mapLayers.value) airspace.refreshCameras()
            if (Layer.KIWI in mapLayers.value) airspace.refreshKiwi()
            if (Layer.WRECK in mapLayers.value || Layer.MEDIC in mapLayers.value ||
                Layer.TRAFFIC in mapLayers.value
            ) {
                airspace.refreshIncidents()
            }
            if (Layer.MESH in mapLayers.value) mesh.start(forceMeshtastic = true)
        }

        // One roster read at launch when the cached answer is a day old; the station card also
        // asks on tap. Offline means offline: the cache answers, the network is not touched.
        if (!settingsStore.current.offlineMode) {
            scope.launch { runCatching { issCrew.refreshIfStale() } }
        }

        // Stamps every watch hit as it appears, so the timed update can report what is new. The
        // list is trimmed to an hour: nothing older than the longest interval is ever asked for.
        scope.launch {
            airspace.state.collect { sky ->
                val now = System.currentTimeMillis()
                val known = recentAlerts.mapTo(HashSet()) { it.second.kind to it.second.id }
                for (w in sky.watch) {
                    if ((w.kind to w.id) !in known) recentAlerts.add(now to w)
                }
                recentAlerts.removeAll { now - it.first > 60 * 60_000L }
            }
        }

        // The timed intel update. The gap is read fresh each round, so a change in Setup takes
        // effect at the end of the current wait rather than needing a restart.
        scope.launch {
            while (true) {
                val minutes = settingsStore.current.intelUpdateMinutes
                if (minutes <= 0 || !settingsStore.current.voiceEnabled) {
                    kotlinx.coroutines.delay(20_000L)
                    continue
                }
                kotlinx.coroutines.delay(minutes * 60_000L)
                // Moved while waiting: that is a new schedule, not this one.
                if (settingsStore.current.intelUpdateMinutes != minutes) continue
                if (!settingsStore.current.voiceEnabled) continue
                voice.speak(intelUpdate(minutes), intel = true)
            }
        }

        // Feed fixes to the observer and, when recording, to the wardrive engine.
        scope.launch {
            location.fix.collect { fix ->
                if (fix == null) return@collect
                phoneFix = LatLon(fix.lat, fix.lon)
                _observer.value = LatLon(fix.lat, fix.lon)
                signalLog.record(
                    // Only this handset's own findings: a peer's or a board's networks are
                    // logged at *their* fix, and re-logging them here at this one would move
                    // a signal to a street it was never heard on.
                    observations = rf.snapshot(limit = Int.MAX_VALUE).let { it.wifi + it.ble }
                        .filter { it.source == "local" },
                    lat = fix.lat,
                    lon = fix.lon,
                    via = "local",
                    now = fix.at,
                )
                // The clock's drop-down reads this. The feed throttles itself to one read per
                // ten minutes and one per two kilometres, so a fix per second is harmless.
                if (settingsStore.current.showLiveTime && !settingsStore.current.offlineMode) {
                    launch { runCatching { weather.refresh(fix.lat, fix.lon) } }
                }
                if (wardrive.state.value.active) {
                    val snap = rf.snapshot(limit = Int.MAX_VALUE)
                    // A board's sweep is recorded by its own onSweep path, at the board's fix
                    // when it has one, so the handset's fix adds only the radios heard here.
                    wardrive.onFix(
                        lat = fix.lat,
                        lon = fix.lon,
                        accuracyM = fix.accuracyM,
                        now = fix.at,
                        wifi = snap.wifi.filter { it.source != "board" },
                        ble = snap.ble.filter { it.source != "board" },
                        droneKeys = snap.drones.keys,
                        counts = airspace.countsSnapshot(),
                    )
                }
            }
        }

        // A board on the dashboard often locks before the handset does, so while the phone has
        // no fix of its own a GPS-equipped ESP32 stands in for it. The moment a real fix
        // arrives it wins, and turning the setting off hands control straight back.
        scope.launch {
            esp32.state.collect { boards ->
                if (phoneFix != null) return@collect
                if (!settingsStore.current.esp32GpsFallback) return@collect
                val best = boards.firstOrNull { it.lat != null && it.lon != null && it.sats >= 4 } ?: return@collect
                _observer.value = LatLon(best.lat!!, best.lon!!)
            }
        }

        // Persist the logged registry periodically while the app runs.
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(30_000)
                logged.save()
                signalLog.save()
            }
        }
    }

    /** Writes a downloaded WiGLE file into the data folder and reports where it landed. */
    fun saveWigleFile(fileName: String, text: String): String {
        val safe = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "wigle.kml" }
        val file = File(wigleDir, safe)
        runCatching { file.writeText(text) }
        return file.absolutePath
    }

    fun stopScanning() {
        rf.stopAll()
    }

    /**
     * One-time move of the old private folder into the visible one. It never overwrites: a
     * folder that already holds files is the one in use.
     */
    private fun adopt(from: File, to: File) {
        if (!from.isDirectory) return
        if (to.listFiles()?.isNotEmpty() == true) return
        runCatching { from.copyRecursively(to, overwrite = false) }
    }

    fun shutdown() {
        logged.save()
        signalLog.save()
        airspace.stop()
        mesh.stop()
        watchHud.stop()
        esp32.stop()
        sdr.stop()
        peer.stop()
        voice.stop()
        rf.stopAll()
        location.stop()
        running = false
    }
}

/**
 * One board sweep as radio observations, marked with the radio that heard them.
 *
 * The drive and the signal log both read a board's sweep through this, so its networks and
 * advertisers carry the same ids, levels and source on both paths.
 */
internal fun boardSweepObservations(
    sweep: Esp32Console.Sweep,
    now: Long,
): List<RfObservation> =
    sweep.aps.map {
        RfObservation(
            kind = RfKind.WIFI,
            id = it.bssid,
            name = it.ssid,
            rssi = it.rssi,
            channel = it.channel,
            security = "",
            freqMhz = 0,
            seenAt = now,
            source = "board",
        )
    } + sweep.devices.map {
        RfObservation(
            kind = RfKind.BLE,
            id = it.address,
            name = it.name,
            rssi = it.rssi,
            channel = 0,
            security = "",
            freqMhz = 2400,
            seenAt = now,
            source = "board",
        )
    }

/**
 * The map's layer set after Setup has changed.
 *
 * Two layers are owned by something outside the map: MESH by the Meshtastic and MeshCore
 * switches, TRAFFIC by the national provider key. Each opens with the feed that fills it and
 * closes when that feed is gone. The map used to read both once, at construction, so a feed
 * switched on later ran with its layer still off and drew nothing at all - which is exactly
 * what "the mesh does not show" and "TomTom does not show" looked like from the map.
 *
 * Only a change in those two facts is acted on. An unrelated Settings write - a unit, a colour,
 * a tile source - must not switch back on a layer the operator tapped off in the INTEL table,
 * so this compares before and after rather than reading the current value.
 */
internal fun layersAfterSettingsChange(
    layers: Set<Layer>,
    before: Settings,
    after: Settings,
): Set<Layer> {
    var out = layers
    val meshWas = before.meshMqttEnabled || before.meshCoreEnabled || before.wadaLinkEnabled
    val meshNow = after.meshMqttEnabled || after.meshCoreEnabled || after.wadaLinkEnabled
    if (meshWas != meshNow) out = if (meshNow) out + Layer.MESH else out - Layer.MESH
    val keyWas = before.tomtomKey.isNotBlank()
    val keyNow = after.tomtomKey.isNotBlank()
    if (keyWas != keyNow) out = if (keyNow) out + Layer.TRAFFIC else out - Layer.TRAFFIC
    return out
}
