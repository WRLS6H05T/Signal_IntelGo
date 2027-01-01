package dev.skyward.rf.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.desktop.alerts.DeskAlert
import dev.skyward.rf.desktop.alerts.DeskAlerts
import dev.skyward.rf.desktop.alerts.DeskWatch
import dev.skyward.rf.core.ScanPlan
import dev.skyward.rf.core.SatView
import dev.skyward.rf.core.Settings
import dev.skyward.rf.net.IssCrew
import dev.skyward.rf.sky.SatTracker
import dev.skyward.rf.core.BleKind
import dev.skyward.rf.core.BleIdentity
import dev.skyward.rf.core.SignalScale
import dev.skyward.rf.core.WifiSecurity
import dev.skyward.rf.desktop.DeskSettings
import dev.skyward.rf.desktop.hardware.Bands
import dev.skyward.rf.desktop.hardware.BoardState
import dev.skyward.rf.desktop.hardware.ConsoleLine
import dev.skyward.rf.desktop.hardware.PortInfo
import dev.skyward.rf.desktop.hardware.SensorHost
import dev.skyward.rf.desktop.peer.DeskPeer
import dev.skyward.rf.desktop.session.SessionRecorder
import dev.skyward.rf.desktop.session.SessionSummary
import dev.skyward.rf.desktop.session.Sighting
import dev.skyward.rf.desktop.sky.DeskSky
import dev.skyward.rf.desktop.wardrive.DeskDrives
import dev.skyward.rf.wardrive.WardrivePoint
import dev.skyward.rf.desktop.wardrive.UsbImport
import dev.skyward.rf.desktop.wardrive.mergeSignals
import dev.skyward.rf.peer.PeerProtocol
import dev.skyward.rf.urban.BuildingSource
import okhttp3.OkHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The app's own four surfaces, on the desk. */
enum class DeskTab(val label: String) {
    MAP("MAP"),
    BOARD("BOARD"),
    LOG("LOG"),
    URBAN("3D"),
    SETUP("SETUP"),
}

/**
 * The command centre.
 *
 * It is the app with the phone's limits removed: the globe is the same orthographic ball with
 * the same land outline and the same layers, the boards are plugged into this machine, and the
 * session is recorded here rather than on a handset that has to stay awake. The tabs are the
 * app's own - Map, Board (its Drive/scan console), Log and Setup - so nothing has to be learned
 * twice to use either end.
 */
@Composable
fun CommandCenter(
    host: SensorHost,
    recorder: SessionRecorder,
    sky: DeskSky,
    settings: DeskSettings,
    peer: DeskPeer,
    usb: UsbImport,
) {
    val boards by host.boards.collectAsState()
    val ports by host.ports.collectAsState()
    val console by host.console.collectAsState()
    val skyState by sky.state.collectAsState()
    val cfg by settings.state.collectAsState()
    val peerState by peer.state.collectAsState()
    val urban = remember { BuildingSource(OkHttpClient()) }
    val urbanLimit = cfg.urbanBuildings
        .takeIf { it in BuildingSource.NEAREST_BUILDINGS_OPTIONS }
        ?: BuildingSource.NEAREST_BUILDINGS
    // A drive picked in Setup, drawn on the map until another is picked. Its fixes carry the
    // scores and the radios heard there, which is what the phone's dots are made of.
    var peerDrive by remember { mutableStateOf<List<WardrivePoint>>(emptyList()) }
    // The cable is polled, not watched: nothing on this machine tells a JVM that a phone
    // appeared on the bus, and asking adb costs a few milliseconds.
    var usbState by remember { mutableStateOf(UsbImport.State()) }
    var usbWant by remember { mutableStateOf(0) }
    LaunchedEffect(usbWant) {
        val adb = usb.adb()
        if (adb == null) {
            usbState = UsbImport.State(note = "no adb on this machine")
            return@LaunchedEffect
        }
        while (true) {
            val seen = withContext(Dispatchers.IO) { usb.devices(adb) }
            if (seen.isEmpty()) {
                usbState = usbState.copy(adb = adb.path, devices = 0, note = "no phone attached")
                delay(4_000)
            } else {
                // A phone that stays plugged in is re-read slowly: the pull copies every drive,
                // which is cheap but not free.
                val result = withContext(Dispatchers.IO) { usb.pull(adb) }
                usbState = result.copy(adb = adb.path)
                if (result.imported > 0) peer.refreshSaved()
                delay(15_000)
            }
        }
    }

    var tab by remember { mutableStateOf(DeskTab.MAP) }
    // Which camera move the last SHOW asked for. The token makes each SHOW a fresh event, so
    // showing the same drive twice still returns the map to it.
    var mapFocus by remember { mutableStateOf<MapFocus?>(null) }
    var focusToken by remember { mutableStateOf(0L) }

    /**
     * Draws a phone drive on the map, and takes the map to it.
     *
     * The drive was recorded wherever the handset went, which is rarely where this desk is looking,
     * so the polyline alone was drawn off-screen and SHOW read as a dead button.
     */
    fun showDrive(id: String) {
        val fixes = peer.points(id)
        if (fixes.isEmpty()) return
        peerDrive = fixes
        val lats = fixes.map { it.lat }
        val lons = fixes.map { it.lon }
        val span = maxOf(lats.max() - lats.min(), lons.max() - lons.min())
        focusToken += 1
        mapFocus = MapFocus(lats.average(), lons.average(), span, focusToken)
        tab = DeskTab.MAP
    }

    var selected by remember { mutableStateOf<String?>(null) }
    var layers by remember { mutableStateOf(GlobeLayers()) }
    // Spin starts at whatever Setup was left on - the phone's 1X by default: a desk that is
    // watching a globe wants it alive, and a stationary ball is indistinguishable from a frozen
    // app. The choice is written back to the shared settings, so both ends keep the same pace.
    var spin by remember { mutableStateOf(cfg.globeSpin.coerceIn(0, 2)) }
    var report by remember { mutableStateOf<WatchReport?>(null) }

    // The Watcher's own clock. It reads the same two tables a spoken report would, at the
    // interval set in Setup; 0 minutes keeps it quiet until somebody asks.
    LaunchedEffect(cfg.intelUpdateMinutes, cfg.watcherReportStyle) {
        val minutes = cfg.intelUpdateMinutes
        if (minutes <= 0) return@LaunchedEffect
        while (true) {
            delay(minutes * 60_000L)
            report = WatchReport(
                System.currentTimeMillis(),
                buildReport(sky.state.value, recorder.count, cfg.watcherReportStyle, clockOf(System.currentTimeMillis())),
            )
        }
    }
    // The dots beside each INTEL row: what has been written down. The desk's own session and the
    // phone's drives both count - a sweep that arrived over the cable or the radio link is logged
    // data too, and on a desk with no board of its own it is the only logged data there is.
    // The phone's own signal log, as last pulled over the cable. Keyed on the size of what
    // arrived rather than on the poll: walking every saved drive to rebuild the table below is not
    // something to repeat every fifteen seconds just because a cable is still plugged in.
    val phoneKey = usbState.phone.let { "${it.signals}/${it.entities}/${it.settings}" }
    val phoneSignals = remember(phoneKey) { usb.phone.signals }
    val loggedCounts = remember(recorder.count, peerState.saved.size, phoneKey) {
        val rows = recorder.rows()
        mapOf(
            // A signal the phone logged is logged data too, exactly like one a drive carried.
            "WIFI" to rows.count { it.kind == SessionRecorder.WIFI } +
                peerState.saved.sumOf { it.wifi } +
                phoneSignals.count { it.kind == "WIFI" },
            "BLE" to rows.count { it.kind == SessionRecorder.BLE } +
                peerState.saved.sumOf { it.ble } +
                phoneSignals.count { it.kind == "BLE" },
        )
    }
    // One row per signal, from the drives and from the phone's own log, strongest hearing kept.
    // Recomputed when either source changes, not per frame: a long drive is 700 fixes to walk.
    val loggedSignals = remember(peerState.saved.size, phoneKey) {
        mergeSignals(peer.signals(), phoneSignals)
    }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var sessionName by remember { mutableStateOf("desk") }
    var startedAt by remember { mutableStateOf<Long?>(null) }
    var summary by remember { mutableStateOf<SessionSummary?>(null) }
    var rows by remember { mutableStateOf(0) }
    // Survives tab switches on purpose: an alert raised while the operator was in Setup is
    // still in the ledger when they come back to the log.
    val alerts = remember { DeskAlerts() }

    LaunchedEffect(Unit) {
        host.refresh()
        while (true) {
            delay(1_000)
            host.refresh()
            now = System.currentTimeMillis()
            rows = recorder.count
        }
    }

    val ordered = boards.values.sortedBy { it.path }
    val active = boards[selected ?: ""]
        ?: ordered.firstOrNull { it.connected }
        ?: ordered.firstOrNull()

    // Once a second, on the same tick as the clock: matching every swept name against the watcher's
    // table is cheap, but not once a frame while the globe redraws.
    LaunchedEffect(now) {
        alerts.scan(DeskWatch.hits(ordered), now)
    }

    // A board's own fix is the observer until somebody types one in Setup: the desk has no GPS
    // of its own, and borrowing the phone's position would be inventing one.
    LaunchedEffect(active?.reading?.lat, active?.reading?.lon) {
        val lat = active?.reading?.lat
        val lon = active?.reading?.lon
        if (lat != null && lon != null && sky.state.value.observer == null) sky.setObserver(LatLon(lat, lon))
    }

    Column(Modifier.fillMaxSize().background(Desk.bg)) {
        TopBar(
            ports = ports.size,
            connected = ordered.count { it.connected },
            board = active,
            tab = tab,
            onTab = { tab = it },
            since = startedAt,
            now = now,
            rows = rows,
        )
        Hairline()
        val alert = alerts.latest
        if (alert != null && alerts.bannerOpen(now)) {
            AlertStrip(alert) { alerts.dismiss() }
            Hairline()
        }
        when (tab) {
            DeskTab.MAP -> MapPane(
                modifier = Modifier.weight(1f),
                host = host,
                ports = ports,
                boards = ordered,
                activePath = active?.path,
                onSelect = { selected = it },
                skyState = skyState,
                layers = layers,
                spin = spin,
                onSpin = {
                    val next = (spin + 1) % 3
                    spin = next
                    settings.update { it.copy(globeSpin = next) }
                },
                logged = loggedCounts,
                onLayer = { key, on ->
                    layers = when (key) {
                        "sat" -> layers.copy(sats = on)
                        "cyber" -> layers.copy(cyber = on)
                        "air" -> layers.copy(aircraft = on)
                        "boards" -> layers.copy(boards = on)
                        "wifi" -> layers.copy(wifi = on)
                        "ble" -> layers.copy(ble = on)
                        "mesh" -> layers.copy(mesh = on)
                        "uav" -> layers.copy(drones = on)
                        "cam" -> layers.copy(cameras = on)
                        "kiwi" -> layers.copy(kiwis = on)
                        "wreck" -> layers.copy(wrecks = on)
                        "medic" -> layers.copy(medics = on)
                        "traffic" -> layers.copy(traffic = on)
                        else -> layers
                    }
                    // The feeds stop being fetched as well as drawn: a layer that is off should
                    // not keep spending the community feed's allowance, and the mesh brokers and
                    // the BLE scanner should not be left running behind a hidden layer either.
                    if (key == "sat") sky.setLayer("sat", on)
                    if (key == "cyber") sky.setLayer("cyber", on)
                    if (key == "air") sky.setLayer("air", on)
                    if (key == "mesh") sky.setLayer("mesh", on)
                    if (key == "uav") sky.setLayer("uav", on)
                    if (key in setOf("cam", "kiwi", "wreck", "medic", "traffic")) sky.setLayer(key, on)
                },
                active = active,
                drive = peerDrive,
                focus = mapFocus,
                peerState = peerState,
                peerIntel = remember(peerState.at, peerState.entities, peerState.linked) { peer.sharedIntel() },
                now = now,
                onOpenDrive = { tab = DeskTab.LOG },
            )

            DeskTab.BOARD -> BoardPane(
                modifier = Modifier.weight(1f),
                host = host,
                ports = ports,
                boards = ordered,
                activePath = active?.path,
                onSelect = { selected = it },
                active = active,
                console = console[active?.path].orEmpty(),
            )

            DeskTab.LOG -> LogPane(
                modifier = Modifier.weight(1f),
                recorder = recorder,
                boards = ordered,
                drives = peerState.saved,
                signals = loggedSignals,
                alerts = alerts.alerts,
                onShowDrive = { showDrive(it) },
            )

            DeskTab.URBAN -> UrbanPane(
                modifier = Modifier.weight(1f),
                observer = skyState.observer,
                urban = urban,
                limit = urbanLimit,
                onLimit = { n -> settings.update { it.copy(urbanBuildings = n) } },
            )

            DeskTab.SETUP -> SetupPane(
                modifier = Modifier.weight(1f),
                sky = sky,
                skyState = skyState,
                cfg = cfg,
                settings = settings,
                host = host,
                report = report,
                onRead = {
                    report = WatchReport(
                        System.currentTimeMillis(),
                        buildReport(sky.state.value, recorder.count, cfg.watcherReportStyle, clockOf(System.currentTimeMillis())),
                    )
                },
                boards = ordered,
                peer = peerState,
                onShowDrive = { showDrive(it) },
                usb = usbState,
                onUsbPull = { usbWant++ },
            )
        }
        // A session is a log: naming and starting a wardrive belongs with the rows it produces.
        // On the other tabs it was a strip of dead controls under a map nobody was recording.
        if (tab == DeskTab.LOG) {
            Hairline()
            SessionBar(
                name = sessionName,
                onName = { sessionName = it },
                liveSince = startedAt,
                now = now,
                rows = rows,
                summary = summary,
                recorder = recorder,
                onStart = {
                    recorder.start(sessionName.ifBlank { "desk" })
                    startedAt = System.currentTimeMillis()
                    summary = null
                },
                onStop = {
                    summary = recorder.stop()
                    startedAt = null
                    rows = recorder.count
                },
            )
        }
    }
}

// ---------------------------------------------------------------- chrome

@Composable
private fun TopBar(
    ports: Int,
    connected: Int,
    board: BoardState?,
    tab: DeskTab,
    onTab: (DeskTab) -> Unit,
    since: Long?,
    now: Long,
    rows: Int,
) {
    Row(
        Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("SIGNAL INTELGO", color = Desk.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
        Spacer(Modifier.width(10.dp))
        Text("COMMAND CENTER", color = Desk.accent, fontSize = 11.sp, letterSpacing = 2.sp, fontFamily = Desk.mono)
        Spacer(Modifier.width(24.dp))
        DeskTab.entries.forEach { entry ->
            TabButton(entry, tab == entry) { onTab(entry) }
            Spacer(Modifier.width(4.dp))
        }
        Spacer(Modifier.weight(1f))
        Badge("$connected/$ports BOARDS", if (connected > 0) Desk.accent else Desk.dim)
        Spacer(Modifier.width(8.dp))
        Badge(board?.chip?.ifBlank { "no board" } ?: "no board", Desk.violet)
        if (since != null) {
            Spacer(Modifier.width(8.dp))
            Badge("SESSION ${clock(now - since)} · $rows", Desk.warn, filled = true)
        }
    }
}

@Composable
private fun TabButton(tab: DeskTab, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .background(if (on) Desk.panelHi else Color.Transparent, RoundedCornerShape(6.dp))
            .border(1.dp, if (on) Desk.line else Color.Transparent, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LayerIcon(
                when (tab.label) {
                    "MAP" -> Glyph.MAP
                    "BOARD" -> Glyph.BOARD
                    "LOG" -> Glyph.LOG
                    "3D" -> Glyph.MAP
                    else -> Glyph.SETUP
                },
                if (on) Desk.accent else Desk.dim,
                12.dp,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                tab.label,
                color = if (on) Desk.accent else Desk.dim,
                fontSize = 11.sp,
                letterSpacing = 1.sp,
                fontFamily = Desk.mono,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
            )
        }
    }
}

// ---------------------------------------------------------------- map

@Composable
private fun MapPane(
    modifier: Modifier,
    host: SensorHost,
    ports: List<PortInfo>,
    boards: List<BoardState>,
    activePath: String?,
    onSelect: (String) -> Unit,
    skyState: DeskSky.State,
    layers: GlobeLayers,
    onLayer: (String, Boolean) -> Unit,
    active: BoardState?,
    spin: Int,
    onSpin: () -> Unit,
    logged: Map<String, Int>,
    drive: List<WardrivePoint>,
    focus: MapFocus?,
    peerState: DeskPeer.State,
    peerIntel: List<PeerProtocol.Entity>,
    now: Long,
    onOpenDrive: () -> Unit,
) {
    // The tablet's map layout: the map fills the pane and the cards float over it - status
    // cards down the top-left, INTEL at the bottom-left, the clock at the top-right and the
    // map's own controls at the bottom-right.
    Box(modifier.fillMaxSize()) {
        MapView(
            modifier = Modifier.fillMaxSize(),
            sats = skyState.sats,
            aircraft = skyState.aircraft,
            mesh = skyState.mesh,
            drones = skyState.drones,
            boards = boards.filter { it.connected },
            observer = skyState.observer,
            layers = layers,
            onLayer = onLayer,
            spin = spin,
            onSpin = onSpin,
            track = drive,
            focus = focus,
            cameras = skyState.cameras,
            kiwis = skyState.kiwis,
            incidents = skyState.incidents,
            cyberAttacks = if (layers.cyber) skyState.cyber else emptyList(),
            peerEntities = peerIntel,
        )

        var espOpen by remember { mutableStateOf(false) }
        var peerOpen by remember { mutableStateOf(false) }
        var meshOpen by remember { mutableStateOf(false) }
        Column(
            Modifier.align(Alignment.TopStart).padding(10.dp).width(280.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (boards.isNotEmpty() || ports.isNotEmpty()) {
                DeskStatusCard(
                    title = "ESP32",
                    accent = Desk.accent,
                    trailing = "${boards.count { it.connected }}/${boards.size}",
                    open = espOpen,
                    onToggle = { espOpen = !espOpen },
                ) {
                    if (boards.isEmpty()) {
                        Text("No boards. Plug one in, or bring a Signal IntelGo board within BLE range.", color = Desk.dim, fontSize = 10.sp)
                    }
                    boards.forEach { board ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(6.dp).background(if (board.connected) Desk.accent else Desk.dim, RoundedCornerShape(3.dp)))
                            Spacer(Modifier.width(7.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    board.path + " · " + (board.identity?.name ?: board.chip.ifBlank { "unknown" }),
                                    color = Desk.text,
                                    fontSize = 11.sp,
                                    fontFamily = Desk.mono,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (espOpen) {
                                    Text(
                                        board.planLabel + " · ap " + board.aps + " · ble " + board.bles +
                                            " · 5g " + board.ghz5 +
                                            (board.reading.lat?.let { " · " + String.format("%.4f, %.4f", it, board.reading.lon ?: 0.0) } ?: ""),
                                        color = Desk.dim,
                                        fontSize = 9.sp,
                                        fontFamily = Desk.mono,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            TextButton(
                                onClick = { if (board.connected) host.disconnect(board.path) else host.connect(board.path) },
                                contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                            ) {
                                Text(
                                    if (board.connected) "STOP" else "LINK",
                                    color = if (board.connected) Desk.warn else Desk.accent,
                                    fontSize = 9.sp,
                                    fontFamily = Desk.mono,
                                )
                            }
                        }
                    }
                    if (espOpen && active != null && active.connected) {
                        val sweepPlan = active.plan
                        Button(
                            onClick = {
                                if (ScanPlan.hasWifi(sweepPlan)) host.send(active.path, "scanap")
                                if (ScanPlan.hasBle(sweepPlan)) host.send(active.path, "blescan")
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Desk.accent, contentColor = Desk.bg),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("SWEEP NOW", fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }
            if (peerState.enabled) {
                DeskStatusCard(
                    title = "PEER",
                    accent = Desk.cyan,
                    trailing = if (peerState.linked) "linked" else "searching",
                    open = peerOpen,
                    onToggle = { peerOpen = !peerOpen },
                ) {
                    Text(
                        (peerState.name.ifBlank { "BLE peer" }) + " · " + peerState.note,
                        color = Desk.text,
                        fontSize = 10.sp,
                        fontFamily = Desk.mono,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "wifi " + peerState.wifi + " · ble " + peerState.ble + " · sats " + peerState.sats,
                        color = Desk.dim,
                        fontSize = 9.sp,
                        fontFamily = Desk.mono,
                    )
                    Text(
                        "intel " + peerState.entityTotal + " entities · " + peerState.entities + " kept",
                        color = Desk.cyan,
                        fontSize = 9.sp,
                        fontFamily = Desk.mono,
                    )
                    if (peerOpen) {
                        peerState.fix?.let {
                            Text(
                                "fix " + String.format("%.4f, %.4f", it.lat, it.lon),
                                color = Desk.dim,
                                fontSize = 9.sp,
                                fontFamily = Desk.mono,
                            )
                        }
                        Text(
                            "drives kept " + peerState.saved.size + " · frames " + peerState.frames,
                            color = Desk.dim,
                            fontSize = 9.sp,
                            fontFamily = Desk.mono,
                        )
                        if (peerState.fileNote.isNotBlank()) {
                            Text(
                                peerState.fileNote,
                                color = Desk.accent,
                                fontSize = 9.sp,
                                fontFamily = Desk.mono,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (skyState.meshLive || skyState.mesh.isNotEmpty()) {
                val meshBle = skyState.mesh.count { it.source.equals("ble", ignoreCase = true) }
                val meshMqtt = skyState.mesh.count { it.source.equals("mqtt", ignoreCase = true) }
                DeskStatusCard(
                    title = "MESH",
                    accent = Desk.mesh,
                    trailing = skyState.mesh.size.toString(),
                    open = meshOpen,
                    onToggle = { meshOpen = !meshOpen },
                ) {
                    Text(
                        skyState.meshNote + " · ble " + meshBle + " · mqtt " + meshMqtt,
                        color = Desk.dim,
                        fontSize = 9.sp,
                        fontFamily = Desk.mono,
                        maxLines = 1,
                    )
                    skyState.mesh.take(if (meshOpen) 6 else 2).forEach { n ->
                        Text(
                            n.name.ifBlank { n.id }.take(18) + " · " + String.format("%.1f dB", n.snr) +
                                " · " + n.hops + "hp",
                            color = Desk.text,
                            fontSize = 10.sp,
                            maxLines = 1,
                        )
                    }
                    if (!meshOpen && skyState.mesh.size > 2) {
                        Text("+" + (skyState.mesh.size - 2) + " more", color = Desk.dim, fontSize = 9.sp)
                    }
                }
            }
        }

        var intelOpen by remember { mutableStateOf(false) }
        Box(Modifier.align(Alignment.BottomStart).padding(10.dp).width(250.dp)) {
            IntelDropdown(
                open = intelOpen,
                onOpen = { intelOpen = it },
                layers = layers,
                onLayer = onLayer,
                counts = mapOf(
                    "SAT" to skyState.sats.size,
                    "CYBER" to skyState.cyber.size,
                    "AIR" to skyState.aircraft.size,
                    "UAV" to skyState.drones.size,
                    "MESH" to skyState.mesh.size,
                    "CAM" to skyState.cameras.size,
                    "KIWI" to skyState.kiwis.size,
                    "WRECK" to skyState.liveWrecks,
                    "MEDIC" to skyState.liveMedical,
                    "TRAFFIC" to skyState.liveTraffic,
                    "ESP" to boards.count { it.connected },
                    "WIFI" to boards.sumOf { it.aps },
                    "BLE" to boards.sumOf { it.bles },
                ),
                logged = logged,
                notes = mapOf(
                    "sat" to skyState.satNote,
                    "cyber" to skyState.cyberNote,
                    "air" to skyState.airNote,
                    "mesh" to skyState.meshNote,
                    "uav" to skyState.droneNote,
                    "cam" to skyState.camNote,
                    "kiwi" to skyState.kiwiNote,
                    "wreck" to skyState.incidentNote,
                ),
                onDrive = onOpenDrive,
            )
        }

        Column(
            Modifier.align(Alignment.TopEnd).padding(10.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Column(
                Modifier
                    .background(Desk.panel.copy(alpha = 0.93f), RoundedCornerShape(10.dp))
                    .border(1.dp, Desk.line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text(
                    SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(now)),
                    color = Desk.text,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = Desk.mono,
                )
                Text(
                    SimpleDateFormat("EEE d MMM", Locale.US).format(Date(now)),
                    color = Desk.dim,
                    fontSize = 10.sp,
                    fontFamily = Desk.mono,
                )
                skyState.observer?.let {
                    Text(
                        String.format("%.4f, %.4f", it.lat, it.lon),
                        color = Desk.cyan,
                        fontSize = 9.sp,
                        fontFamily = Desk.mono,
                    )
                }
            }
        }
    }
}

/** One collapsible card in the map's top-left status stack, built like the tablet's cards. */
@Composable
private fun DeskStatusCard(
    title: String,
    accent: Color,
    trailing: String,
    open: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Desk.panel.copy(alpha = 0.94f), RoundedCornerShape(10.dp))
            .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .clickable { onToggle() }
            .padding(horizontal = 9.dp, vertical = 7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, fontFamily = Desk.mono)
            Spacer(Modifier.weight(1f))
            Text(trailing, color = Desk.dim, fontSize = 9.sp, fontFamily = Desk.mono)
            Spacer(Modifier.width(5.dp))
            Text(if (open) "▲" else "▼", color = Desk.dim, fontSize = 9.sp)
        }
        Spacer(Modifier.height(2.dp))
        content()
    }
}

// ---------------------------------------------------------------- board

@Composable
private fun BoardPane(
    modifier: Modifier,
    host: SensorHost,
    ports: List<PortInfo>,
    boards: List<BoardState>,
    activePath: String?,
    onSelect: (String) -> Unit,
    active: BoardState?,
    console: List<ConsoleLine>,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
    val railWidth = 310.dp
    val panelWidth = if (maxWidth >= 940.dp) 340.dp else 270.dp
    val mapWidth = maxWidth - railWidth - panelWidth - 2.dp
    Row(Modifier.fillMaxSize()) {
        SensorsRail(
            modifier = Modifier.width(railWidth).fillMaxHeight(),
            ports = ports,
            boards = boards,
            activePath = activePath,
            onSelect = onSelect,
            host = host,
        )
        VerticalHairline()
        ConsolePane(
            modifier = Modifier.width(mapWidth).fillMaxHeight(),
            board = active,
            lines = console,
            host = host,
        )
        VerticalHairline()
        Telemetry(modifier = Modifier.width(panelWidth).fillMaxHeight(), board = active)
    }
    }
}

@Composable
private fun SensorsRail(
    modifier: Modifier,
    ports: List<PortInfo>,
    boards: List<BoardState>,
    activePath: String?,
    onSelect: (String) -> Unit,
    host: SensorHost,
) {
    Column(modifier.background(Desk.panel).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("SENSORS")
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { host.refresh() }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LayerIcon(Glyph.SPIN, Desk.accent, 10.dp)
                    Spacer(Modifier.width(5.dp))
                    Text("REFRESH", color = Desk.accent, fontSize = 11.sp, fontFamily = Desk.mono)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (boards.isEmpty()) {
            Text("No boards. Plug one in, or bring a Signal IntelGo board within BLE range.", color = Desk.dim, fontSize = 12.sp)
        }
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(boards, key = { it.path }) { board ->
                PortRow(board, board.path == activePath, onClick = { onSelect(board.path) }, host = host)
            }
        }
        Spacer(Modifier.height(10.dp))
        Hairline()
        Spacer(Modifier.height(10.dp))
        ActiveBoardCard(boards.firstOrNull { it.path == activePath }, host)
    }
}

@Composable
private fun PortRow(board: BoardState, selected: Boolean, onClick: () -> Unit, host: SensorHost) {
    val dot = when {
        board.connected -> Desk.accent
        board.note == "port did not open" -> Desk.bad
        else -> Desk.dim
    }
    Box(
        Modifier.fillMaxWidth()
            .padding(bottom = 6.dp)
            .background(if (selected) Desk.panelHi else Color.Transparent, RoundedCornerShape(8.dp))
            .border(1.dp, if (selected) Desk.line else Color.Transparent, RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(dot, RoundedCornerShape(4.dp)))
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(board.path, color = Desk.text, fontSize = 13.sp, fontFamily = Desk.mono, fontWeight = FontWeight.Bold)
                Text(
                    board.identity?.let { "${it.name} · ${it.firmware ?: "fw ?"}" } ?: board.detail.ifBlank { "serial" },
                    color = Desk.dim,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = { if (board.connected) host.disconnect(board.path) else host.connect(board.path) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LayerIcon(Glyph.LINK, if (board.connected) Desk.warn else Desk.accent, 11.dp)
                    Spacer(Modifier.width(5.dp))
                    Text(if (board.connected) "STOP" else "LINK", color = if (board.connected) Desk.warn else Desk.accent, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun ActiveBoardCard(board: BoardState?, host: SensorHost) {
    if (board == null) {
        Text("Select a port to see what it can sweep.", color = Desk.dim, fontSize = 12.sp)
        return
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(board.path)
            Spacer(Modifier.weight(1f))
            Badge(if (board.connected) "LINKED" else "OFFLINE", if (board.connected) Desk.accent else Desk.dim)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            board.identity?.banner ?: "Console has not named this board yet.",
            color = if (board.identity == null) Desk.dim else Desk.text,
            fontSize = 11.sp,
            fontFamily = Desk.mono,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))
        SectionLabel("SCAN")
        Spacer(Modifier.height(6.dp))
        // The menu is the plan model's own: whatever a board's silicon can be given, and nothing
        // it cannot. A C3 is never offered 2.4+5 because its radio is not there to be asked.
        board.options.forEach { option ->
            val on = board.plan == option
            Box(
                Modifier.fillMaxWidth()
                    .padding(bottom = 4.dp)
                    .background(if (on) Desk.accent.copy(alpha = 0.16f) else Color.Transparent, RoundedCornerShape(6.dp))
                    .border(1.dp, if (on) Desk.accent.copy(alpha = 0.7f) else Desk.line, RoundedCornerShape(6.dp))
                    .clickable { host.setPlan(board.path, option) }
                    .padding(horizontal = 9.dp, vertical = 6.dp),
            ) {
                Text(ScanPlan.label(option), color = if (on) Desk.accent else Desk.dim, fontSize = 11.sp, fontFamily = Desk.mono)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("GPS POLL", color = Desk.dim, fontSize = 11.sp, fontFamily = Desk.mono)
            Spacer(Modifier.weight(1f))
            Switch(
                checked = board.gps,
                onCheckedChange = { host.setGps(board.path, it) },
                modifier = Modifier.size(width = 42.dp, height = 24.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                // A combined plan (BLE beside a band) asks for both sweeps, not only Wi-Fi.
                if (ScanPlan.hasWifi(board.plan)) host.send(board.path, "scanap")
                if (ScanPlan.hasBle(board.plan)) host.send(board.path, "blescan")
            },
            enabled = board.connected,
            colors = ButtonDefaults.buttonColors(containerColor = Desk.accent, contentColor = Desk.bg),
            shape = RoundedCornerShape(6.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LayerIcon(Glyph.SWEEP, Desk.bg, 12.dp)
                Spacer(Modifier.width(6.dp))
                Text("SWEEP NOW", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (board.lastLine.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(board.lastLine, color = Desk.dim, fontSize = 10.sp, fontFamily = Desk.mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------------------------------------------------------------- console

@Composable
private fun ConsolePane(modifier: Modifier, board: BoardState?, lines: List<ConsoleLine>, host: SensorHost) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    Column(modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("CONSOLE")
            Spacer(Modifier.width(8.dp))
            Text(board?.path ?: " — ", color = Desk.text, fontSize = 12.sp, fontFamily = Desk.mono)
            Spacer(Modifier.weight(1f))
            Text("${board?.polls ?: 0} polls", color = Desk.dim, fontSize = 11.sp, fontFamily = Desk.mono)
            Spacer(Modifier.width(8.dp))
            Badge(board?.planLabel ?: "NO PLAN", Desk.violet)
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .background(Desk.panel, RoundedCornerShape(10.dp))
                .border(1.dp, Desk.line, RoundedCornerShape(10.dp)),
        ) {
            if (lines.isEmpty()) {
                Text(
                    "The transcript of the selected board. Connect a port and it is asked who it is.",
                    color = Desk.dim,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(14.dp),
                )
            } else {
                LazyColumn(state = listState, contentPadding = PaddingValues(12.dp)) {
                    items(lines) { line -> ConsoleRow(line) }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row {
            listOf("help", "status", "scanap", "blescan", "gps", "reboot").forEach { verb ->
                TextButton(
                    onClick = { board?.let { host.send(it.path, verb) } },
                    enabled = board?.connected == true,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(verb, color = Desk.accent, fontSize = 11.sp, fontFamily = Desk.mono)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                singleLine = true,
                textStyle = TextStyle(fontFamily = Desk.mono, fontSize = 12.sp, color = Desk.text),
                placeholder = { Text("verb…", color = Desk.dim, fontSize = 12.sp, fontFamily = Desk.mono) },
                modifier = Modifier.weight(1f).onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Enter) {
                        board?.let { host.send(it.path, input) }
                        input = ""
                        true
                    } else {
                        false
                    }
                },
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    board?.let { host.send(it.path, input) }
                    input = ""
                },
                enabled = board?.connected == true && input.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Desk.accent, contentColor = Desk.bg),
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("SEND", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ConsoleRow(line: ConsoleLine) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(line.stamp, color = Desk.dim.copy(alpha = 0.7f), fontSize = 10.sp, fontFamily = Desk.mono)
        Spacer(Modifier.width(8.dp))
        Text(
            (if (line.outbound) "› " else "  ") + line.text,
            color = if (line.outbound) Desk.accent else Desk.text.copy(alpha = 0.9f),
            fontSize = 11.sp,
            fontFamily = Desk.mono,
        )
    }
}

// ---------------------------------------------------------------- telemetry

@Composable
private fun Telemetry(
    modifier: Modifier,
    board: BoardState?,
    iss: SatView? = null,
    crew: IssCrew.Crew? = null,
    hasObserver: Boolean = true,
) {
    var tab by remember { mutableStateOf(0) }
    val reading = board?.reading
    val sweep = board?.sweep

    Column(modifier.background(Desk.panel).padding(14.dp)) {
        SectionLabel("TELEMETRY")
        Spacer(Modifier.height(8.dp))
        Row {
            StatCell("FIX", when (reading?.fix) { true -> "3D"; false -> "NO"; null -> "—" }, if (reading?.fix == true) Desk.accent else Desk.dim)
            StatCell("SATS", reading?.sats?.toString() ?: "—", Desk.text)
            StatCell("HDOP", reading?.hdop?.let { String.format("%.1f", it) } ?: "—", Desk.text)
            StatCell("ALT", reading?.altM?.let { "${it.toInt()} m" } ?: "—", Desk.text)
        }
        Spacer(Modifier.height(4.dp))
        Row {
            StatCell("LAT", reading?.lat?.let { String.format("%.5f", it) } ?: "—", Desk.text)
            StatCell("LON", reading?.lon?.let { String.format("%.5f", it) } ?: "—", Desk.text)
            StatCell("POLLS", board?.polls?.toString() ?: "0", Desk.dim)
            StatCell("LAST", board?.note?.uppercase() ?: "—", if (board?.note == "ok") Desk.accent else Desk.dim)
        }
        Spacer(Modifier.height(12.dp))
        Hairline()
        Spacer(Modifier.height(12.dp))
        Row {
            BigNumber("AP", board?.aps ?: 0, Desk.text)
            BigNumber("BLE", board?.bles ?: 0, Desk.text)
            BigNumber("5 GHZ", board?.ghz5 ?: 0, if ((board?.ghz5 ?: 0) > 0) Desk.accent else Desk.dim)
        }
        // The wire between the two chips, on the same panel as the numbers it explains: a C3
        // lists the C5's networks, and a `lost` link is what makes a frozen count read as a
        // broken cable rather than a quiet band.
        board?.peerLink?.let { state ->
            Spacer(Modifier.height(8.dp))
            Text(
                "C5 LINK  " + state + (reading?.peerAps?.let { "  \u00b7  $it aps" } ?: ""),
                color = if (state == "ok") Desk.accent else Desk.dim,
                fontSize = 10.sp,
                fontFamily = Desk.mono,
            )
        }
        if (iss != null) {
            Spacer(Modifier.height(12.dp))
            Hairline()
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("ISS")
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        // Without a fix the tracker answers every satellite at 90 degrees and a
                        // range equal to its altitude. Reporting that as a pass would be inventing
                        // an observer, so the desk says what it does know: where the station is.
                        !hasObserver -> "no observer yet"
                        iss.elevation > 0 -> "above the horizon"
                        else -> "below the horizon"
                    },
                    color = when {
                        !hasObserver -> Desk.dim
                        iss.elevation > 0 -> Desk.accent
                        else -> Desk.dim
                    },
                    fontSize = 9.sp,
                    fontFamily = Desk.mono,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row {
                if (hasObserver) {
                    StatCell(
                        "ELEV",
                        String.format("%.0f°", iss.elevation),
                        if (iss.elevation > 0) Desk.accent else Desk.text,
                    )
                    StatCell("RANGE", String.format("%,.0f km", iss.rangeKm), Desk.text)
                } else {
                    StatCell("LAT", String.format("%.1f", iss.lat), Desk.text)
                    StatCell("LON", String.format("%.1f", iss.lon), Desk.text)
                }
                StatCell("ALT", String.format("%.0f km", iss.altKm), Desk.text)
                StatCell("CREW", crew?.aboard?.toString() ?: "—", Desk.text)
            }
            Spacer(Modifier.height(4.dp))
            // A dash until the roster answers, never a zero: "nobody aboard" is a claim.
            Text(
                when {
                    crew == null -> "crew roster not read yet"
                    crew.error != null -> "crew roster: ${crew.error}"
                    crew.names.isNotEmpty() -> crew.label + "  ·  " + crew.names.joinToString(", ")
                    else -> crew.label
                },
                color = Desk.dim,
                fontSize = 9.sp,
                fontFamily = Desk.mono,
                maxLines = 2,
            )
            Spacer(Modifier.height(10.dp))
            Hairline()
        }
        Spacer(Modifier.height(14.dp))
        Row {
            TabLabel("ACCESS POINTS", tab == 0) { tab = 0 }
            Spacer(Modifier.width(14.dp))
            TabLabel("BLE DEVICES", tab == 1) { tab = 1 }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tab == 0) {
                val aps = sweep?.aps.orEmpty().sortedByDescending { it.rssi }
                if (aps.isEmpty()) EmptyRow("No access points reported yet.")
                else LazyColumn {
                    items(aps, key = { it.bssid }) { ap ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            RssiBar(ap.rssi)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(ap.ssid.ifBlank { "(hidden)" }, color = Desk.text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(ap.bssid, color = Desk.dim, fontSize = 10.sp, fontFamily = Desk.mono)
                            }
                            Text("${ap.rssi}", color = rssiColor(ap.rssi), fontSize = 11.sp, fontFamily = Desk.mono)
                            Spacer(Modifier.width(10.dp))
                            Text("${ap.channel}", color = Desk.dim, fontSize = 11.sp, fontFamily = Desk.mono, modifier = Modifier.width(30.dp))
                            Badge(Bands.of(ap.channel), if (Bands.of(ap.channel) == Bands.W5) Desk.accent else Desk.dim)
                        }
                    }
                }
            } else {
                val devices = sweep?.devices.orEmpty().sortedByDescending { it.rssi }
                if (devices.isEmpty()) EmptyRow("No BLE advertisers reported yet.")
                else LazyColumn {
                    items(devices, key = { it.address }) { device ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            RssiBar(device.rssi)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(device.name.ifBlank { "(unnamed)" }, color = Desk.text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(device.address, color = Desk.dim, fontSize = 10.sp, fontFamily = Desk.mono)
                            }
                            Text("${device.rssi}", color = rssiColor(device.rssi), fontSize = 11.sp, fontFamily = Desk.mono)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.StatCell(label: String, value: String, color: Color) {
    // Each cell takes its share of the panel, so a long value shortens rather than pushing the
    // row past the edge of the window.
    Column(Modifier.weight(1f).padding(end = 10.dp)) {
        Text(label, color = Desk.dim, fontSize = 9.sp, letterSpacing = 1.sp, fontFamily = Desk.mono, maxLines = 1)
        Text(
            value,
            color = color,
            fontSize = 13.sp,
            fontFamily = Desk.mono,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RowScope.BigNumber(label: String, value: Int, color: Color) {
    Column(Modifier.weight(1f).padding(end = 8.dp)) {
        Text(value.toString(), color = color, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = Desk.mono)
        Text(label, color = Desk.dim, fontSize = 10.sp, letterSpacing = 1.sp, fontFamily = Desk.mono)
    }
}

@Composable
private fun TabLabel(text: String, on: Boolean, onClick: () -> Unit) {
    Column(Modifier.clickable { onClick() }) {
        Text(text, color = if (on) Desk.accent else Desk.dim, fontSize = 10.sp, letterSpacing = 1.sp, fontFamily = Desk.mono)
        Spacer(Modifier.height(3.dp))
        Box(Modifier.height(2.dp).width(if (on) 90.dp else 0.dp).background(if (on) Desk.accent else Color.Transparent))
    }
}

@Composable
private fun RssiBar(rssi: Int) {
    val fraction = ((rssi + 95).coerceIn(0, 55)) / 55f
    Box(Modifier.width(34.dp).height(4.dp).background(Desk.line, RoundedCornerShape(2.dp))) {
        Box(Modifier.fillMaxHeight().width(34.dp * fraction).background(rssiColor(rssi), RoundedCornerShape(2.dp)))
    }
}

@Composable
private fun EmptyRow(text: String) {
    Text(text, color = Desk.dim, fontSize = 12.sp)
}

// ---------------------------------------------------------------- log

/**
 * Every signal the fetched drives heard, on two tabs.
 *
 * Wi-Fi and BLE answer different questions: a network has a key or it does not, and an advertiser
 * has a kind. Keeping them in one list meant the security column said `not reported` for half the
 * rows and the kind column said `unknown` for the other half, so each gets its own table and its
 * own counts - `OPEN` against `WPA` on the Wi-Fi tab, named against unnamed on the BLE one.
 */
/** A chip, not an underline: the active tab has to be readable at a glance on a dark pane. */
@Composable
private fun SignalTab(text: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .background(if (on) Desk.panelHi else Color.Transparent, RoundedCornerShape(6.dp))
            .border(1.dp, if (on) Desk.accent.copy(alpha = 0.5f) else Color.Transparent, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Text(
            text,
            color = if (on) Desk.accent else Desk.dim,
            fontSize = 10.sp,
            letterSpacing = 1.sp,
            fontFamily = Desk.mono,
        )
    }
}

@Composable
private fun LoggedSignals(signals: List<DeskDrives.SignalRow>) {
    val wifi = signals.filter { it.kind == "WIFI" }
    val ble = signals.filter { it.kind != "WIFI" }
    var tab by remember { mutableStateOf(0) }
    val rows = if (tab == 0) wifi else ble

    val open = wifi.count { WifiSecurity.isOpen(it.security) }
    val wpa = wifi.count {
        !WifiSecurity.isOpen(it.security) && WifiSecurity.label(it.security) != WifiSecurity.UNKNOWN
    }
    val quiet = wifi.count { WifiSecurity.label(it.security) == WifiSecurity.UNKNOWN }
    val unnamed = ble.count {
        BleIdentity.label(it.name, it.address, it.companyId, it.serviceUuids) == BleKind.UNKNOWN.label
    }

    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("LOGGED SIGNALS · ${signals.size}")
            Spacer(Modifier.weight(1f))
            if (tab == 0) {
                if (open > 0) {
                    Badge("$open OPEN", Desk.warn)
                    Spacer(Modifier.width(6.dp))
                }
                if (wpa > 0) {
                    Badge("$wpa WPA", Desk.accent)
                    Spacer(Modifier.width(6.dp))
                }
                if (quiet > 0) Badge("$quiet NO AUTH FIELD", Desk.dim)
            } else {
                Badge("${ble.size - unnamed} NAMED", Desk.accent)
                if (unnamed > 0) {
                    Spacer(Modifier.width(6.dp))
                    Badge("$unnamed UNNAMED", Desk.dim)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            SignalTab("WIFI ${wifi.size}", tab == 0) { tab = 0 }
            Spacer(Modifier.width(8.dp))
            SignalTab("BLE ${ble.size}", tab == 1) { tab = 1 }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            LogCell("NAME", 170.dp, Desk.dim)
            LogCell("ADDRESS", 150.dp, Desk.dim)
            LogCell("RSSI", 52.dp, Desk.dim)
            LogCell(if (tab == 0) "CH" else "GAP", 40.dp, Desk.dim)
            LogCell(if (tab == 0) "SECURITY" else "MAKER \u00B7 TYPE", 190.dp, Desk.dim)
        }
        Hairline()
        if (rows.isEmpty()) {
            Text(
                if (tab == 0) "No Wi-Fi in the fetched drives." else "No BLE advertisers in the fetched drives.",
                color = Desk.dim,
                fontSize = 11.sp,
                fontFamily = Desk.mono,
            )
        }
        rows.take(14).forEach { row ->
            val isWifi = row.kind == "WIFI"
            val security = WifiSecurity.label(row.security)
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                LogCell(row.name.ifBlank { "—" }, 170.dp, Desk.text)
                LogCell(row.address, 150.dp, Desk.text)
                LogCell(row.rssi.toString(), 52.dp, rssiColor(row.rssi))
                LogCell(if (row.channel > 0) row.channel.toString() else "—", 40.dp, Desk.dim)
                LogCell(
                    if (isWifi) security else BleIdentity.label(row.name, row.address, row.companyId, row.serviceUuids),
                    190.dp,
                    if (isWifi && WifiSecurity.isOpen(row.security)) Desk.warn
                    else if (isWifi && security == WifiSecurity.UNKNOWN) Desk.dim
                    else Desk.accent,
                )
            }
        }
        if (rows.size > 14) {
            Text("+${rows.size - 14} more, strongest first", color = Desk.dim, fontSize = 10.sp, fontFamily = Desk.mono)
        }
    }
}

/** The handset's drives, where a log is read: the desk's own rows and the phone's trips together. */
@Composable
private fun PhoneDrives(drives: List<DeskDrives.Row>, onShow: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Desk.bg.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .padding(12.dp),
    ) {
        Text(
            "DRIVES FROM THE PHONE · ${drives.size}",
            color = Desk.dim,
            fontSize = 10.sp,
        )
        Spacer(Modifier.height(6.dp))
        drives.forEach { drive ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(drive.name.ifBlank { drive.id }, color = Desk.text, fontSize = 12.sp)
                    Text(
                        (if (drive.from.isBlank()) "" else drive.from + " · ") +
                            clockOf(drive.startedAt) + " · ${drive.points} fixes · " +
                            String.format("%.1f", drive.km) + " km",
                        color = Desk.dim,
                        fontSize = 10.sp,
                        fontFamily = Desk.mono,
                    )
                }
                TextButton(onClick = { onShow(drive.id) }) {
                    Text("SHOW ON MAP", color = Desk.cyan, fontSize = 10.sp, fontFamily = Desk.mono)
                }
            }
        }
    }
}

@Composable
private fun LogPane(
    modifier: Modifier,
    recorder: SessionRecorder,
    boards: List<BoardState>,
    drives: List<DeskDrives.Row>,
    signals: List<DeskDrives.SignalRow>,
    alerts: List<DeskAlert>,
    onShowDrive: (String) -> Unit,
) {
    val rows = remember(recorder.count) { recorder.rows() }
    val wifi = rows.count { it.kind == SessionRecorder.WIFI }
    val ble = rows.count { it.kind == SessionRecorder.BLE }
    val ghz5 = rows.count { it.kind == SessionRecorder.WIFI && it.band == Bands.W5 }

    Column(modifier.padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("LOG")
            Spacer(Modifier.weight(1f))
            Text("${rows.size} rows", color = Desk.dim, fontSize = 11.sp, fontFamily = Desk.mono)
            Spacer(Modifier.width(10.dp))
            Badge("$wifi AP", Desk.warn)
            Spacer(Modifier.width(6.dp))
            Badge("$ble BLE", Desk.violet)
            Spacer(Modifier.width(6.dp))
            Badge("$ghz5 ON 5 GHZ", Desk.accent)
        }
        if (alerts.isNotEmpty()) {
            AlertsBlock(alerts)
            Spacer(Modifier.height(12.dp))
        }
        Spacer(Modifier.height(12.dp))
        // The phone's drives and their signals scroll in their own region: a desk with no board has
        // hundreds of them and nothing else in the pane, and a plain column ran the table past the
        // bottom of the window, where nothing could reach it.
        if (drives.isNotEmpty() || signals.isNotEmpty() || rows.isEmpty()) {
            Column(
                Modifier
                    .weight(if (rows.isEmpty()) 1f else 0.5f)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (drives.isNotEmpty()) {
                    PhoneDrives(drives, onShowDrive)
                    Spacer(Modifier.height(12.dp))
                }
                if (signals.isNotEmpty()) LoggedSignals(signals)
                if (rows.isEmpty()) {
                    if (drives.isEmpty() && signals.isEmpty()) Spacer(Modifier.height(12.dp))
                    Text(
                        "Nothing recorded yet. START a session, link a board, and every network and advertiser it sweeps is filed here with the board's own fix.",
                        color = Desk.dim,
                        fontSize = 12.sp,
                    )
                }
            }
        }
        if (rows.isEmpty()) return@Column
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            LogCell("TIME", 80.dp, Desk.dim)
            LogCell("BOARD", 90.dp, Desk.dim)
            LogCell("KIND", 50.dp, Desk.dim)
            LogCell("ADDRESS", 150.dp, Desk.dim)
            LogCell("NAME", 180.dp, Desk.dim)
            LogCell("RSSI", 60.dp, Desk.dim)
            LogCell("CH", 40.dp, Desk.dim)
            LogCell("BAND", 60.dp, Desk.dim)
        }
        Hairline()
        LazyColumn(Modifier.weight(1f)) {
            items(rows.asReversed().take(500), key = { it.atMillis.toString() + it.address }) { row ->
                LogRow(row)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row {
            Button(
                onClick = { save("signal-intelgo-session.csv", recorder.csv()) },
                colors = ButtonDefaults.buttonColors(containerColor = Desk.accent, contentColor = Desk.bg),
                shape = RoundedCornerShape(6.dp),
            ) { Text("EXPORT CSV", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { save("signal-intelgo-session.json", recorder.json()) },
                colors = ButtonDefaults.buttonColors(containerColor = Desk.panelHi, contentColor = Desk.text),
                shape = RoundedCornerShape(6.dp),
            ) { Text("EXPORT JSON", fontSize = 11.sp) }
            Spacer(Modifier.width(14.dp))
            Text(
                "Boards linked: ${boards.count { it.connected }} · the desk records what it hears, not what it was told",
                color = Desk.dim,
                fontSize = 11.sp,
                fontFamily = Desk.mono,
            )
        }
    }
}

@Composable
private fun LogRow(row: Sighting) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        LogCell(clock(row.atMillis % 86_400_000).let { it }, 80.dp, Desk.dim)
        LogCell(row.board, 90.dp, Desk.dim)
        LogCell(row.kind, 50.dp, if (row.kind == SessionRecorder.WIFI) Desk.warn else Desk.violet)
        LogCell(row.address, 150.dp, Desk.text)
        LogCell(row.name.ifBlank { "—" }, 180.dp, Desk.text)
        LogCell(row.rssi.toString(), 60.dp, rssiColor(row.rssi))
        LogCell(if (row.channel > 0) row.channel.toString() else "—", 40.dp, Desk.dim)
        LogCell(row.band.ifBlank { "—" }, 60.dp, if (row.band == Bands.W5) Desk.accent else Desk.dim)
    }
}

@Composable
private fun LogCell(text: String, width: androidx.compose.ui.unit.Dp, color: Color) {
    Text(
        text,
        color = color,
        fontSize = 11.sp,
        fontFamily = Desk.mono,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.width(width),
    )
}

// ---------------------------------------------------------------- setup

@Composable
private fun SetupPane(
    modifier: Modifier,
    sky: DeskSky,
    skyState: DeskSky.State,
    cfg: Settings,
    settings: DeskSettings,
    host: SensorHost,
    report: WatchReport?,
    onRead: () -> Unit,
    boards: List<BoardState>,
    peer: DeskPeer.State,
    onShowDrive: (String) -> Unit,
    usb: UsbImport.State,
    onUsbPull: () -> Unit,
) {
    var latText by remember { mutableStateOf(skyState.observer?.let { String.format("%.5f", it.lat) } ?: "") }
    var lonText by remember { mutableStateOf(skyState.observer?.let { String.format("%.5f", it.lon) } ?: "") }
    var tomtomText by remember(cfg.tomtomKey) { mutableStateOf(cfg.tomtomKey) }

    Column(modifier.verticalScroll(rememberScrollState()).padding(18.dp)) {
        SectionLabel("OBSERVER")
        Spacer(Modifier.height(8.dp))
        Text(
            "The globe and the aircraft ring are centred on an observer. A board with a GPS module is the observer when it has a fix; otherwise set one here - the desk has no receiver of its own.",
            color = Desk.dim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = latText,
                onValueChange = { latText = it },
                singleLine = true,
                label = { Text("LAT", fontSize = 10.sp) },
                textStyle = TextStyle(fontFamily = Desk.mono, fontSize = 12.sp, color = Desk.text),
                modifier = Modifier.width(150.dp),
            )
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = lonText,
                onValueChange = { lonText = it },
                singleLine = true,
                label = { Text("LON", fontSize = 10.sp) },
                textStyle = TextStyle(fontFamily = Desk.mono, fontSize = 12.sp, color = Desk.text),
                modifier = Modifier.width(150.dp),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    val lat = latText.trim().toDoubleOrNull()
                    val lon = lonText.trim().toDoubleOrNull()
                    if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                        sky.setObserver(LatLon(lat, lon))
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Desk.accent, contentColor = Desk.bg),
                shape = RoundedCornerShape(6.dp),
            ) { Text("SET", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(14.dp))
            Text(
                skyState.observer?.let { "at ${String.format("%.5f, %.5f", it.lat, it.lon)}" } ?: "no observer",
                color = Desk.dim,
                fontSize = 11.sp,
                fontFamily = Desk.mono,
            )
        }
        Spacer(Modifier.height(20.dp))
        Hairline()
        Spacer(Modifier.height(16.dp))
        SectionLabel("SATELLITE GROUPS")
        Spacer(Modifier.height(8.dp))
        Row {
            // The app's whole list, including the two constellations that carry it past eleven
            // thousand objects, plus CelesTrak's full catalogue as one switch.
            listOf("stations", "visual", "weather", "gps-ops", "science", "amateur", "starlink", "cubesat", "active").forEach { group ->
                val on = group in skyState.groups
                Box(
                    Modifier
                        .padding(end = 6.dp)
                        .background(if (on) Desk.cyan.copy(alpha = 0.16f) else Color.Transparent, RoundedCornerShape(6.dp))
                        .border(1.dp, if (on) Desk.cyan.copy(alpha = 0.6f) else Desk.line, RoundedCornerShape(6.dp))
                        .clickable { sky.toggleGroup(group) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        if (group == "active") "ALL" else group,
                        color = if (on) Desk.cyan else Desk.dim,
                        fontSize = 11.sp,
                        fontFamily = Desk.mono,
                    )
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Hairline()
        Spacer(Modifier.height(16.dp))
        SectionLabel("FEEDS")
        Spacer(Modifier.height(8.dp))
        Text("CelesTrak · ${skyState.satNote}", color = Desk.text, fontSize = 11.sp, fontFamily = Desk.mono)
        Text("api.adsb.lol · ${skyState.airNote} (30 mi ring)", color = Desk.text, fontSize = 11.sp, fontFamily = Desk.mono)
        Text("Meshtastic + MeshCore · ${skyState.meshNote} · ${skyState.mesh.size} nodes", color = Desk.text, fontSize = 11.sp, fontFamily = Desk.mono)
        Text("BLE Remote ID · ${skyState.droneNote} · ${skyState.drones.size} broadcasting", color = Desk.text, fontSize = 11.sp, fontFamily = Desk.mono)
        Text("OpenStreetMap cameras · ${skyState.camNote} · ${skyState.cameras.size} mapped", color = Desk.text, fontSize = 11.sp, fontFamily = Desk.mono)
        Text("KiwiSDR directory · ${skyState.kiwiNote} · ${skyState.kiwis.size} receivers", color = Desk.text, fontSize = 11.sp, fontFamily = Desk.mono)
        Text("Dispatch + road · ${skyState.incidentNote} · ${skyState.incidents.size} calls", color = Desk.text, fontSize = 11.sp, fontFamily = Desk.mono)
        Text("${skyState.sats.size} satellites propagated · ${skyState.aircraft.size} aircraft in the ring", color = Desk.dim, fontSize = 11.sp, fontFamily = Desk.mono)
        Text(
            "Mesh, Remote ID, cameras, KiwiSDR and the dispatch layers are switched on from the " +
                "INTEL panel on the map, so a feed only runs while its layer is being looked at.",
            color = Desk.dim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(10.dp))
        Text("TOMTOM API KEY", color = Desk.dim, fontSize = 10.sp, letterSpacing = 1.2.sp, fontFamily = Desk.mono)
        Spacer(Modifier.height(2.dp))
        Text(
            "Paste your TomTom key here for national traffic, wrecks and road closures. Without a key, the free city and CHP feeds still work.",
            color = Desk.dim,
            fontSize = 10.sp,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = tomtomText,
                onValueChange = { tomtomText = it },
                singleLine = true,
                placeholder = { Text("optional · keyless city and CHP feeds still work", color = Desk.dim, fontSize = 10.sp) },
                textStyle = TextStyle(fontFamily = Desk.mono, fontSize = 12.sp, color = Desk.text),
                modifier = Modifier.width(420.dp),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { settings.update { it.copy(tomtomKey = tomtomText.trim()) } },
                colors = ButtonDefaults.buttonColors(containerColor = Desk.accent, contentColor = Desk.bg),
                shape = RoundedCornerShape(6.dp),
            ) { Text("SAVE KEY", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            if (cfg.tomtomKey.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = {
                    tomtomText = ""
                    settings.update { it.copy(tomtomKey = "") }
                }) { Text("CLEAR", color = Desk.warn, fontSize = 10.sp, fontFamily = Desk.mono) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row {
            Button(
                onClick = { sky.reload() },
                colors = ButtonDefaults.buttonColors(containerColor = Desk.panelHi, contentColor = Desk.text),
                shape = RoundedCornerShape(6.dp),
            ) { Text("RELOAD ELEMENT SETS", fontSize = 11.sp) }
            Spacer(Modifier.width(10.dp))
            Text(
                "A set younger than six hours is reused without a fetch, exactly as on the phone.",
                color = Desk.dim,
                fontSize = 11.sp,
            )
        }
        Spacer(Modifier.height(20.dp))
        Hairline()
        Spacer(Modifier.height(16.dp))
        SectionLabel("BOARDS")
        Spacer(Modifier.height(8.dp))
        val bleNote by host.bleNote.collectAsState()
        Text("BLE: $bleNote", color = Desk.dim, fontSize = 10.sp, fontFamily = Desk.mono)
        Spacer(Modifier.height(4.dp))
        if (boards.isEmpty()) {
            Text("No boards seen. Plug a board into a cable, or bring a Signal IntelGo Watch, CYD or Attaky within BLE range.", color = Desk.dim, fontSize = 11.sp)
        } else {
            // Each board is switched on and off from here as well as from the rail, and its plan is
            // cycled rather than picked from a list: a board offers only the bands its silicon has,
            // so the next plan is the honest choice on a firmware that does not answer queries.
            boards.forEach { board ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${board.path} · ${board.identity?.name ?: "unknown"}",
                            color = Desk.text,
                            fontSize = 11.sp,
                            fontFamily = Desk.mono,
                        )
                        Text(
                            "${board.chip.ifBlank { "chip not named" }} · ${board.planLabel}",
                            color = Desk.dim,
                            fontSize = 10.sp,
                            fontFamily = Desk.mono,
                        )
                    }
                    TextButton(onClick = { if (board.connected) host.disconnect(board.path) else host.connect(board.path) }) {
                        Text(
                            if (board.connected) "DISCONNECT" else "CONNECT",
                            color = if (board.connected) Desk.warn else Desk.accent,
                            fontSize = 10.sp,
                            fontFamily = Desk.mono,
                        )
                    }
                    TextButton(onClick = {
                        val options = board.options
                        val at = options.indexOf(board.plan)
                        host.setPlan(board.path, options[(at + 1).mod(options.size)])
                    }) { Text("PLAN", color = Desk.cyan, fontSize = 10.sp, fontFamily = Desk.mono) }
                }
            }
        }
        Text(
            "A board is polled only while it is connected: disconnecting leaves the port free for " +
                "another tool instead of holding it open behind a hidden window.",
            color = Desk.dim,
            fontSize = 11.sp,
        )

        Spacer(Modifier.height(20.dp))
        Hairline()
        Spacer(Modifier.height(16.dp))
        SectionLabel("MAP")
        Spacer(Modifier.height(8.dp))
        Text("AUTO-SPIN", color = Desk.dim, fontSize = 10.sp, letterSpacing = 1.2.sp, fontFamily = Desk.mono)
        Spacer(Modifier.height(6.dp))
        ChoiceChips(listOf("OFF", "1X", "3X"), cfg.globeSpin.coerceIn(0, 2)) { pick ->
            settings.update { it.copy(globeSpin = pick) }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "The globe's own pace, shared with the phone: the same number is read by both maps.",
            color = Desk.dim,
            fontSize = 11.sp,
        )

        Spacer(Modifier.height(20.dp))
        Hairline()
        Spacer(Modifier.height(16.dp))
        SectionLabel("WATCHER")
        Spacer(Modifier.height(8.dp))
        Text(
            "The desk has no microphone, so the Watcher here is its written half: it reads the live " +
                "tables and the session log, and a report is exactly what a spoken one would have said.",
            color = Desk.dim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(8.dp))
        SettingSwitch(
            label = "Timed intel update",
            note = if (cfg.intelUpdateMinutes == 0) "off - reads only when asked" else "every ${cfg.intelUpdateMinutes} minutes",
            on = cfg.intelUpdateMinutes > 0,
        ) { on ->
            settings.update { it.copy(intelUpdateMinutes = if (on) 5 else 0) }
        }
        if (cfg.intelUpdateMinutes > 0) {
            val minuteChoices = listOf(3, 5, 7, 10, 30)
            ChoiceChips(minuteChoices.map { "$it MIN" }, minuteChoices.indexOf(cfg.intelUpdateMinutes).coerceAtLeast(0)) { pick ->
                settings.update { it.copy(intelUpdateMinutes = minuteChoices[pick]) }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("WATCHER READS", color = Desk.dim, fontSize = 10.sp, letterSpacing = 1.2.sp, fontFamily = Desk.mono)
        Spacer(Modifier.height(6.dp))
        val styles = listOf("intel", "entities", "both")
        ChoiceChips(listOf("INTEL", "ENTITIES", "BOTH"), styles.indexOf(cfg.watcherReportStyle).coerceAtLeast(0)) { pick ->
            settings.update { it.copy(watcherReportStyle = styles[pick]) }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onRead,
                colors = ButtonDefaults.buttonColors(containerColor = Desk.accent, contentColor = Desk.bg),
                shape = RoundedCornerShape(6.dp),
            ) { Text("READ NOW", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(12.dp))
            Text(
                report?.let { "last read ${clockOf(it.at)}" } ?: "nothing read yet",
                color = Desk.dim,
                fontSize = 11.sp,
                fontFamily = Desk.mono,
            )
        }
        report?.let {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.fillMaxWidth()
                    .background(Desk.panelHi, RoundedCornerShape(8.dp))
                    .border(1.dp, Desk.line, RoundedCornerShape(8.dp))
                    .padding(12.dp),
            ) {
                Text(it.text, color = Desk.text, fontSize = 11.sp, fontFamily = Desk.mono)
            }
        }

        Spacer(Modifier.height(20.dp))
        Hairline()
        Spacer(Modifier.height(16.dp))
        SectionLabel("PEER · THE PHONE")
        Spacer(Modifier.height(8.dp))
        Text(
            "The handset advertises the peer service and notifies what its own radios hear. This " +
                "end scans for that service, subscribes, and holds what arrives: the phone's fix, " +
                "its wifi and BLE totals and the entities it has logged.",
            color = Desk.dim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(4.dp))
        SettingSwitch("Link to the phone", "scan for its BLE service and subscribe", cfg.peerEnabled) { on ->
            settings.update { it.copy(peerEnabled = on) }
        }
        Text(
            // The note already says "linked" when it is: repeating it read as two links.
            (if (peer.linked) peer.note else "not linked · " + peer.note) +
                if (peer.name.isBlank()) "" else " · ${peer.name}",
            color = if (peer.linked) Desk.accent else Desk.dim,
            fontSize = 11.sp,
            fontFamily = Desk.mono,
        )
        Spacer(Modifier.height(4.dp))
        val peerFix = peer.fix
        Text(
            "sats ${peer.sats} · wifi ${peer.wifi} · ble ${peer.ble} · " +
                "entities ${peer.entities} kept of ${peer.entityTotal}" +
                if (peerFix == null) "" else " · ${String.format("%.4f, %.4f", peerFix.lat, peerFix.lon)}",
            color = Desk.dim,
            fontSize = 11.sp,
            fontFamily = Desk.mono,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "A drive comes over the cable, not the radio link: plug the handset in and PULL NOW " +
                "takes its files. Every drive this desk holds is also pushed back into each " +
                "handset's own cable folder, so a phone plugged in beside another one ends up " +
                "with that one's drives without the link at all.",
            color = Desk.dim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "KEPT ON THIS DESK",
            color = Desk.dim,
            fontSize = 10.sp,
            letterSpacing = 1.2.sp,
            fontFamily = Desk.mono,
        )
        Spacer(Modifier.height(4.dp))
        if (peer.saved.isEmpty()) {
            Text("Nothing from the phone yet.", color = Desk.dim, fontSize = 11.sp)
        } else {
            peer.saved.forEach { drive ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            drive.name.ifBlank { drive.id },
                            color = Desk.text,
                            fontSize = 11.sp,
                            fontFamily = Desk.mono,
                        )
                        Text(
                            clockOf(drive.startedAt) + " · ${drive.points} fixes · " +
                                String.format("%.1f", drive.km) + " km" +
                                if (drive.from.isBlank()) "" else " · from ${drive.from}",
                            color = Desk.dim,
                            fontSize = 10.sp,
                            fontFamily = Desk.mono,
                        )
                    }
                    TextButton(onClick = { onShowDrive(drive.id) }) {
                        Text("SHOW", color = Desk.cyan, fontSize = 10.sp, fontFamily = Desk.mono)
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        SectionLabel("USB FILE SHARING")
        Spacer(Modifier.height(8.dp))
        Text(
            "On a cable the drives come off the handset's own files instead of the radio link: the " +
                "phone writes each session to a folder the cable can read and this side copies it " +
                "in. Both routes end in the same store, so a drive is listed once however it " +
                "arrived. The pull takes the rest of what the phone keeps from the same tree - " +
                "its signal log, the intel it has logged and its settings - so the networks it " +
                "heard are listed here beside the ones a drive carried.",
            color = Desk.dim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onUsbPull) {
                Text("PULL NOW", color = Desk.cyan, fontSize = 10.sp, fontFamily = Desk.mono)
            }
            Text(
                (if (usb.devices > 0) "${usb.devices} phone · " else "") + usb.note,
                color = if (usb.imported > 0) Desk.accent else Desk.dim,
                fontSize = 10.sp,
                fontFamily = Desk.mono,
            )
        }
        if (usb.adb.isBlank()) {
            Text(
                "adb was not found. Install platform-tools or set ANDROID_HOME; a phone's card " +
                    "copied by hand still works by dropping its session files into " +
                    "~/.signal-intelgo/wardrive.",
                color = Desk.dim,
                fontSize = 10.sp,
            )
        }
        Spacer(Modifier.height(6.dp))
        SectionLabel("SHARED WITH THE PHONE")
        Spacer(Modifier.height(8.dp))
        Text(
            "The handset's own settings, kept in the same file the desk now writes: a choice made " +
                "here is the choice the phone starts with. The desk stores them; the phone acts on them.",
            color = Desk.dim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(8.dp))
        SettingSwitch("Hands-free voice", "the phone listens for the wake word", cfg.voiceEnabled) { on ->
            settings.update { it.copy(voiceEnabled = on) }
        }
        SettingSwitch("Spoken replies", "watch alerts use the glitched voice", cfg.voiceAudio) { on ->
            settings.update { it.copy(voiceAudio = on) }
        }
        SettingSwitch("Offline mode", "element sets and tiles already downloaded", cfg.offlineMode) { on ->
            settings.update { it.copy(offlineMode = on) }
        }
        SettingSwitch("Hide weak dots", "only plot entities above the light blue bin", cfg.dropWeakDots) { on ->
            settings.update { it.copy(dropWeakDots = on) }
        }
        Spacer(Modifier.height(10.dp))
        Text("DISTANCE", color = Desk.dim, fontSize = 10.sp, letterSpacing = 1.2.sp, fontFamily = Desk.mono)
        Spacer(Modifier.height(6.dp))
        val units = listOf("km", "mi")
        ChoiceChips(listOf("KM", "MI"), units.indexOf(cfg.distanceUnit).coerceAtLeast(0)) { pick ->
            settings.update { it.copy(distanceUnit = units[pick]) }
        }
        Spacer(Modifier.height(10.dp))
        Text("TEMPERATURE", color = Desk.dim, fontSize = 10.sp, letterSpacing = 1.2.sp, fontFamily = Desk.mono)
        Spacer(Modifier.height(6.dp))
        val temps = listOf("c", "f")
        ChoiceChips(listOf("C", "F"), temps.indexOf(cfg.tempUnit).coerceAtLeast(0)) { pick ->
            settings.update { it.copy(tempUnit = temps[pick]) }
        }
    }
}

// ---------------------------------------------------------------- alerts

/**
 * The hit that just fired, across the top.
 *
 * This is the desk's stand-in for the phone speaking a hit: the same fact, in the same place in the
 * operator's attention, and gone again after [DeskAlerts.BANNER_MS] so a quiet desk looks quiet.
 */
@Composable
private fun AlertStrip(alert: DeskAlert, onDismiss: () -> Unit) {
    val accent = if (alert.strong) Desk.warn else Desk.violet
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .background(accent.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
            .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "ALERT",
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.5.sp,
            fontFamily = Desk.mono,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            alert.kind.detail + if (alert.name.isBlank()) "" else "  \u00B7  ${alert.name}",
            color = Desk.text,
            fontSize = 12.sp,
            fontFamily = Desk.mono,
        )
        Spacer(Modifier.weight(1f))
        Text(
            "${alert.rssi} dBm  \u00B7  ${alert.confidence}  \u00B7  ${clockOf(alert.at)}",
            color = Desk.dim,
            fontSize = 10.sp,
            fontFamily = Desk.mono,
        )
        Spacer(Modifier.width(14.dp))
        Text(
            "DISMISS",
            color = Desk.dim,
            fontSize = 9.sp,
            letterSpacing = 1.sp,
            fontFamily = Desk.mono,
            modifier = Modifier.clickable { onDismiss() },
        )
    }
}

/** Everything this session flagged, newest first: the phone's sightings ledger, on screen. */
@Composable
private fun AlertsBlock(alerts: List<DeskAlert>) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("ALERTS \u00B7 ${alerts.size}")
            Spacer(Modifier.weight(1f))
            Text("newest first \u00B7 last hour", color = Desk.dim, fontSize = 9.sp, fontFamily = Desk.mono)
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().padding(bottom = 3.dp)) {
            LogCell("TIME", 66.dp, Desk.dim)
            LogCell("KIND", 74.dp, Desk.dim)
            LogCell("WHAT", 200.dp, Desk.dim)
            LogCell("NAME", 160.dp, Desk.dim)
            LogCell("RSSI", 50.dp, Desk.dim)
            LogCell("CONFIDENCE", 170.dp, Desk.dim)
        }
        Hairline()
        alerts.take(6).forEach { alert ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                LogCell(clockOf(alert.at), 66.dp, Desk.dim)
                LogCell(alert.kind.label, 74.dp, if (alert.strong) Desk.warn else Desk.violet)
                LogCell(alert.kind.detail, 200.dp, Desk.text)
                LogCell(alert.name.ifBlank { "\u2014" }, 160.dp, Desk.text)
                LogCell(alert.rssi.toString(), 50.dp, rssiColor(alert.rssi))
                LogCell(alert.confidence, 170.dp, Desk.dim)
            }
        }
        if (alerts.size > 6) {
            Text("+${alerts.size - 6} more this hour", color = Desk.dim, fontSize = 10.sp, fontFamily = Desk.mono)
        }
    }
}

// ---------------------------------------------------------------- session

@Composable
private fun SessionBar(
    name: String,
    onName: (String) -> Unit,
    liveSince: Long?,
    now: Long,
    rows: Int,
    summary: SessionSummary?,
    recorder: SessionRecorder,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionLabel("SESSION")
        Spacer(Modifier.width(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = onName,
            singleLine = true,
            enabled = liveSince == null,
            textStyle = TextStyle(fontFamily = Desk.mono, fontSize = 12.sp, color = Desk.text),
            modifier = Modifier.width(180.dp),
        )
        Spacer(Modifier.width(10.dp))
        Button(
            onClick = { if (liveSince == null) onStart() else onStop() },
            colors = ButtonDefaults.buttonColors(
                containerColor = if (liveSince == null) Desk.accent else Desk.bad,
                contentColor = if (liveSince == null) Desk.bg else Color.White,
            ),
            shape = RoundedCornerShape(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LayerIcon(Glyph.RECORD, if (liveSince == null) Desk.bg else Color.White, 10.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (liveSince == null) "START" else "STOP", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.width(14.dp))
        Text(
            if (liveSince == null) "not recording" else "recording ${clock(now - liveSince)} · $rows rows",
            color = if (liveSince == null) Desk.dim else Desk.warn,
            fontSize = 11.sp,
            fontFamily = Desk.mono,
        )
        Spacer(Modifier.width(14.dp))
        summary?.let {
            Text(
                "${it.name}: ${it.aps} AP · ${it.ble} BLE · ${it.ghz5} on 5 GHz · ${clock(it.durationMs)}",
                color = Desk.dim,
                fontSize = 11.sp,
                fontFamily = Desk.mono,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { save("signal-intelgo-session.csv", recorder.csv()) }) {
            Text("EXPORT CSV", color = Desk.accent, fontSize = 11.sp, fontFamily = Desk.mono)
        }
        TextButton(onClick = { save("signal-intelgo-session.json", recorder.json()) }) {
            Text("EXPORT JSON", color = Desk.accent, fontSize = 11.sp, fontFamily = Desk.mono)
        }
    }
}

// ---------------------------------------------------------------- bits

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = Desk.dim, fontSize = 10.sp, letterSpacing = 1.5.sp, fontFamily = Desk.mono, fontWeight = FontWeight.Bold)
}

@Composable
private fun Badge(text: String, color: Color, filled: Boolean = false) {
    Box(
        Modifier
            .background(if (filled) color.copy(alpha = 0.14f) else Color.Transparent, RoundedCornerShape(5.dp))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(5.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(text, color = color, fontSize = 10.sp, fontFamily = Desk.mono, maxLines = 1)
    }
}

@Composable
private fun Hairline() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Desk.line))
}

@Composable
private fun VerticalHairline() {
    Box(Modifier.width(1.dp).fillMaxHeight().background(Desk.line))
}

private fun rssiColor(rssi: Int): Color = Color(SignalScale.colorOfDbm(rssi))

private fun clock(millis: Long): String {
    val total = (millis / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}

/** A native save dialog: the desk writes the file where the operator says, not to a fixed place. */
private fun save(suggested: String, content: String) {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Export session", java.awt.FileDialog.SAVE)
    dialog.file = suggested
    dialog.isVisible = true
    val directory = dialog.directory ?: return
    val chosen = dialog.file ?: return
    runCatching { File(directory, chosen).writeText(content) }
}

/** A row of equal choices with the picked one lit: the phone's segmented control, on the desk. */
@Composable
private fun ChoiceChips(options: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row {
        options.forEachIndexed { index, label ->
            val on = index == selected
            Box(
                Modifier
                    .padding(end = 6.dp)
                    .background(if (on) Desk.cyan.copy(alpha = 0.16f) else Color.Transparent, RoundedCornerShape(6.dp))
                    .border(1.dp, if (on) Desk.cyan.copy(alpha = 0.6f) else Desk.line, RoundedCornerShape(6.dp))
                    .clickable { onPick(index) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(label, color = if (on) Desk.cyan else Desk.dim, fontSize = 11.sp, fontFamily = Desk.mono)
            }
        }
    }
}

/** A labelled switch with the line that says what it does, as the app's settings rows read. */
@Composable
private fun SettingSwitch(label: String, note: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Desk.text, fontSize = 12.sp)
            if (note.isNotBlank()) Text(note, color = Desk.dim, fontSize = 10.sp)
        }
        Switch(checked = on, onCheckedChange = onChange)
    }
}

/** Wall-clock time for a report stamp: the desk reads local time, not the session's stopwatch. */
private fun clockOf(millis: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
        .format(java.time.LocalTime.ofSecondOfDay((millis / 1000) % 86_400))
