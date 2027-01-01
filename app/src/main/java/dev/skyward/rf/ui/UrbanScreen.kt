package dev.skyward.rf.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.skyward.rf.Container
import dev.skyward.rf.csi.CsiEnvironment
import dev.skyward.rf.csi.CsiTracker
import dev.skyward.rf.core.Geo
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.ui.theme.Sky
import dev.skyward.rf.urban.Building
import dev.skyward.rf.urban.BuildingMesh
import dev.skyward.rf.urban.BuildingMeshBuilder
import dev.skyward.rf.urban.BuildingSource
import dev.skyward.rf.urban.Earcut
import dev.skyward.rf.urban.EvacResult
import dev.skyward.rf.urban.FloorPlan
import dev.skyward.rf.urban.FloorPlanBuilder
import dev.skyward.rf.urban.IndoorMap
import dev.skyward.rf.urban.LocalFrame
import dev.skyward.rf.urban.MultipathRay
import dev.skyward.rf.urban.RfGrid
import dev.skyward.rf.urban.RfLink
import dev.skyward.rf.urban.UrbanExport
import dev.skyward.rf.urban.UrbanSim
import dev.skyward.rf.urban.Vec2
import dev.skyward.rf.urban.Vec3
import dev.skyward.rf.urban.cross
import dev.skyward.rf.urban.dot
import dev.skyward.rf.urban.normalize
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 3D Urban Scanner: OpenStreetMap buildings around the phone, extruded to 3D.
 *
 * The screen has three pages:
 * - 3D: real building view: blue wireframe shell, and rooms, stairs and doors only when
 *   OpenStreetMap has a public indoor map for the building. One finger orbits, pinch zooms,
 *   two-finger drag moves.
 * - PLAN: a procedural interior for the selected building: corridor, rooms, doors, exits,
 *   with optional RF heat map and evacuation routes. One finger drags, pinch zooms.
 *   Exports to OBJ, GeoJSON and DXF.
 * - CSI MAP: building map around you with CSI links.
 *
 * The data is keyless: Overpass for footprints and tags, Open-Meteo for ground height.
 */
@Composable
fun UrbanScreen(c: Container, modifier: Modifier = Modifier, initialSpot: LatLon? = null) {
    val context = LocalContext.current
    val state by c.urban.state.collectAsState()
    val observer by c.observer.collectAsState()
    val settings by c.settingsStore.state.collectAsState()
    val indoorState by c.urban.indoor.collectAsState()

    // A spot picked on the map by a long press. Null means the GPS fix.
    var customSpot by remember { mutableStateOf(initialSpot) }
    LaunchedEffect(initialSpot) { if (initialSpot != null) customSpot = initialSpot }
    val site = customSpot ?: observer
    var selectedId by remember { mutableStateOf<String?>(null) }
    val density = LocalDensity.current.density
    var page by remember { mutableStateOf(0) } // 0 3D, 1 PLAN, 2 SIM, 3 CSI MAP
    var yaw by remember { mutableStateOf(205f) }
    var pitch by remember { mutableStateOf(26f) }
    var zoom by remember { mutableStateOf(1f) }
    var panE by remember { mutableStateOf(0f) }
    var panN by remember { mutableStateOf(0f) }
    var planPanX by remember { mutableStateOf(0f) }
    var planPanY by remember { mutableStateOf(0f) }
    var planZoom by remember { mutableStateOf(1f) }

    // Runs on the app scope, keyed only on having a fix, so GPS updates do not cancel a
    // request that is still downloading. It retries while no scan has succeeded yet, and
    // reloads after a move of more than 60 m. BuildingSource throttles failed retries.
    LaunchedEffect(site?.lat, site?.lon, settings.offlineMode) {
        if (site == null || settings.offlineMode) return@LaunchedEffect
        while (true) {
            val o = customSpot ?: c.observer.value
            val s = c.urban.state.value
            if (o != null && !s.loading) {
                val c0 = s.centre
                val needs = c0 == null ||
                    Geo.distanceM(c0.lat, c0.lon, o.lat, o.lon) > 60.0
                if (needs && !s.loading) c.urban.refresh(o)
            }
            delay(5_000L)
        }
    }

    val scan: () -> Unit = {
        val o = customSpot ?: observer
        if (o != null && !settings.offlineMode) {
            c.scope.launch { c.urban.refresh(o, force = true) }
        }
    }

    val selected = state.buildings.firstOrNull { it.id == selectedId } ?: state.buildings.firstOrNull()
    val refElev = remember(state.buildings) {
        state.buildings.mapNotNull { it.baseElevM }.firstOrNull() ?: 0.0
    }
    // Load the real OpenStreetMap indoor map for the selected building once it is known.
    LaunchedEffect(selected?.id, settings.offlineMode) {
        val sel = selected
        if (sel != null && !settings.offlineMode) c.urban.loadIndoor(sel)
    }
    val focusExtent = remember(selected?.id, state.buildings) {
        val sel = selected
        if (sel == null) {
            20f
        } else {
            val frame = LocalFrame(sel.centre.lat, sel.centre.lon)
            val b = FloorPlanBuilder.boundsOf(sel.footprint.map { frame.toLocal(it) })
            max(b.width, b.height)
        }
    }
    val csiLinks by c.csi.links.collectAsState()
    val csiTop = csiLinks.firstOrNull()
    val csiEchoes = remember(csiLinks) { CsiEnvironment.echoes(csiLinks) }
    val los = remember(selected?.id, state.buildings, observer) {
        val o = observer
        if (o == null || selected == null) null
        else UrbanSim.losToBuilding(o, refElev, selected, state.buildings)
    }
    // 3D scene: frame at the selected building's centre, observer at its true offset.
    val scene = remember(selected?.id, state.buildings, observer, refElev, indoorState.map) {
        val sel = selected
        if (sel == null) return@remember null
        val frame = LocalFrame(sel.centre.lat, sel.centre.lon)
        val list = state.buildings
            .sortedBy { Geo.distanceM(sel.centre.lat, sel.centre.lon, it.centre.lat, it.centre.lon) }
        val rendered = list.map { b ->
            val poly = b.footprint.map { frame.toLocal(it.lat, it.lon) }
            val baseZ = ((b.baseElevM ?: refElev) - refElev).toFloat()
            RenderedBuilding(
                building = b,
                mesh = BuildingMeshBuilder.build(poly, b.heightM.toFloat(), b.roofShape, baseZ),
                selected = b.id == sel.id,
                indoor = if (b.id == sel.id) indoorState.map?.takeIf { it.buildingId == b.id } else null,
            )
        }
        val obsLocal = observer?.let { frame.toLocal(it.lat, it.lon) }
        val selBase = ((sel.baseElevM ?: refElev) - refElev).toFloat()
        val selPoly = Earcut.clean(sel.footprint.map { frame.toLocal(it.lat, it.lon) })
        val roofZ = selBase + sel.heightM.toFloat()
        var nearPt = Vec2(0f, 0f)
        var bestD = Float.MAX_VALUE
        for ((a, b) in FloorPlanBuilder.edgesOf(selPoly)) {
            val p = closestPoint(a, b, obsLocal ?: Vec2(0f, 0f))
            val d = p.distanceTo(obsLocal ?: Vec2(0f, 0f))
            if (d < bestD) {
                bestD = d
                nearPt = p
            }
        }
        val fromVec = obsLocal?.let { Vec3(it.x, it.y, 1.7f) }
        val toVec = Vec3(nearPt.x, nearPt.y, roofZ)
        val rings = if (fromVec != null) UrbanSim.fresnelRings(fromVec, toVec) else emptyList()
        val pathM = fromVec?.let { (toVec - it).length().toDouble() } ?: 0.0
        val midR = if (pathM > 0.5) {
            UrbanSim.fresnelRadiusM(pathM / 2.0, pathM / 2.0).toFloat()
        } else 0f
        var blocked = 0f
        val obsNow = observer
        if (obsNow != null && fromVec != null) {
            val obsFrame = LocalFrame(obsNow.lat, obsNow.lon)
            val targetLatLon = frame.toLatLon(nearPt)
            val tLocal = obsFrame.toLocal(targetLatLon.lat, targetLatLon.lon)
            val walls = UrbanSim.wallsForBuildings(state.buildings, obsFrame, refElev)
            blocked = UrbanSim.fresnelInfo(
                Vec3(0f, 0f, 1.7f), Vec3(tLocal.x, tLocal.y, roofZ), walls,
            ).blockedFraction
        }
        val renderedStreets = state.streets.map { st ->
            SceneStreet(
                name = st.name,
                points = st.points.map { frame.toLocal(it.lat, it.lon) },
                kind = st.kind,
            )
        }
        Scene3D(
            buildings = rendered,
            streets = renderedStreets,
            observer = obsLocal,
            selectedTopZ = roofZ,
            losFrom = fromVec,
            losTo = toVec,
            fresnelRings = rings,
            fresnelMidM = midR,
            fresnelBlocked = blocked,
        )
    }

    // Map tiles for the 3D ground plane, around the selected building.
    val tileFrame = remember(selected?.id) {
        selected?.let { LocalFrame(it.centre.lat, it.centre.lon) }
    }
    val tileRefs = remember(selected?.id, state.buildings, state.streets, focusExtent) {
        if (tileFrame == null) emptyList() else tileRefsFor(tileFrame, focusExtent)
    }
    var tileVersion by remember { mutableStateOf(0) }
    LaunchedEffect(page, selected?.id, tileRefs, settings.offlineMode, settings.tileSource) {
        if (page != 0 || tileRefs.isEmpty() || settings.offlineMode) return@LaunchedEffect
        val any = coroutineScope {
            tileRefs.map { t ->
                async {
                    c.tileStore.load(
                        settings.tileSource, t.z, t.x, t.y,
                        MapPalettes.NIGHT, allowDownload = true,
                    )
                }
            }.awaitAll().any { it }
        }
        if (any) tileVersion++
    }

    Box(modifier.fillMaxSize().background(Sky.bg)) {
    if (page == 0 && scene != null) {
        // Full-screen 3D viewer: the canvas covers the whole screen, controls float over it.
        val active = scene
        val pickView = rememberUpdatedState(PickView(active, yaw, pitch, zoom, panE, panN, density))
        var pickerOpen by remember { mutableStateOf(false) }
        val versionName = remember {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull().orEmpty()
        }
        Box(Modifier.fillMaxSize().background(Color(0xFF050A11))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(selected?.id) {
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val downAt = System.currentTimeMillis()
                            var moved = 0f
                            var multi = false
                            var hadTwo = false
                            do {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                if (pressed.size == 1) {
                                    val ch = pressed[0]
                                    val dx = ch.position.x - ch.previousPosition.x
                                    val dy = ch.position.y - ch.previousPosition.y
                                    moved += abs(dx) + abs(dy)
                                    ch.consume()
                                    if (moved > slop) {
                                        yaw = (yaw - dx * 0.35f) % 360f
                                        pitch = (pitch + dy * 0.25f).coerceIn(6f, 78f)
                                    }
                                    hadTwo = false
                                } else {
                                    multi = true
                                    moved = slop + 1f
                                    val a = pressed[0]
                                    val b = pressed[1]
                                    val curD = (a.position - b.position).getDistance()
                                    val prevD = (a.previousPosition - b.previousPosition).getDistance()
                                    if (!hadTwo) {
                                        hadTwo = true
                                    } else {
                                        if (prevD > 1f && curD > 1f) {
                                            zoom = (zoom * (curD / prevD)).coerceIn(0.4f, 8f)
                                        }
                                        val pan = (a.position + b.position) / 2f -
                                            (a.previousPosition + b.previousPosition) / 2f
                                        if (pan.getDistance() > 0.01f) {
                                            val rad = Math.toRadians(yaw.toDouble())
                                            val cy = cos(rad).toFloat()
                                            val sy = sin(rad).toFloat()
                                            val dist = (focusExtent * 2.2f + 18f)
                                                .coerceIn(30f, 520f) / zoom
                                            val focal = min(size.width, size.height) * 1.15f
                                            val k = dist / focal
                                            panE += (sy * pan.x - cy * pan.y) * k
                                            panN += (-cy * pan.x - sy * pan.y) * k
                                        }
                                    }
                                    a.consume()
                                    b.consume()
                                }
                            } while (true)
                            if (!multi && moved <= slop &&
                                System.currentTimeMillis() - downAt < 600L
                            ) {
                                val pv = pickView.value
                                val id = pickBuildingAt(
                                    pv.scene, pv.yaw, pv.pitch, pv.zoom,
                                    pv.panE, pv.panN, size.width.toFloat(),
                                    size.height.toFloat(), down.position.x, down.position.y,
                                    pv.density,
                                )
                                if (id != null && id != selectedId) {
                                    selectedId = id
                                    yaw = 205f
                                    pitch = 26f
                                    zoom = 1f
                                    panE = 0f
                                    panN = 0f
                                }
                            }
                        }
                    },
            ) {
                val fresnelColor = if (csiTop != null) {
                    (if (csiTop.motion) Sky.warn else Sky.cyan).copy(alpha = 0.5f)
                } else null
                HoloCanvas3D(
                    active, yaw, pitch, zoom,
                    panE, panN,
                    Modifier.fillMaxSize(),
                    fresnelColor = fresnelColor,
                    tiles = tileRefs,
                    tileStore = c.tileStore,
                    tilePalette = MapPalettes.NIGHT,
                    tileFrame = tileFrame,
                    tileVersion = tileVersion,
                )
            }
            // Top overlay: title, pages, scan and map spot.
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Sky.surface.copy(alpha = 0.88f))
                    .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("3D URBAN SCANNER", style = SkywardThemeLabel(), color = Sky.text, fontSize = 11.sp)
                    if (versionName.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Text("v$versionName", color = Sky.textDim, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                    }
                }
                Text(
                    state.status,
                    color = if (state.loading) Sky.cyan else Sky.text,
                    fontSize = 10.sp,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    UrbanChip("3D", true, enabled = true) { }
                    UrbanChip("PLAN", false, enabled = state.buildings.isNotEmpty()) { page = 1 }
                    UrbanChip("CSI MAP", false, enabled = true) { page = 3 }
                    UrbanChip(
                        if (state.loading) "SCANNING..." else "SCAN HERE",
                        active = true,
                        enabled = site != null && !state.loading && !settings.offlineMode,
                    ) { scan() }
                }
                if (customSpot != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            String.format(
                                java.util.Locale.US,
                                "MAP SPOT %.5f, %.5f", customSpot!!.lat, customSpot!!.lon,
                            ),
                            color = Sky.textDim,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        Spacer(Modifier.width(8.dp))
                        UrbanChip("USE GPS", false, enabled = observer != null) {
                            customSpot = null
                            val o = observer
                            if (o != null && !settings.offlineMode) {
                                c.scope.launch { c.urban.refresh(o, force = true) }
                            }
                        }
                    }
                }
                if (state.buildings.isNotEmpty()) {
                    Text(
                        "${state.buildings.size} buildings · ${state.streets.size} named streets · OpenStreetMap + FEMA",
                        color = Sky.textDim,
                        fontSize = 9.sp,
                    )
                }
            }
            // Bottom overlay: selected building and the building picker.
            Column(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 64.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Sky.surface.copy(alpha = 0.88f))
                    .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "Tap a building to select it · one finger orbits · pinch zooms · two-finger drag moves",
                    color = Sky.textDim,
                    fontSize = 9.sp,
                )
                if (selected != null) {
                    val selModel = active.buildings.firstOrNull { it.selected }?.indoor
                    val indoorLine = when {
                        indoorState.loading -> indoorState.status
                        indoorState.buildingId == selected.id && indoorState.status.isNotEmpty() ->
                            indoorState.status
                        selModel != null && (!selModel.isEmpty || selModel.parking.isNotEmpty()) ->
                            "${selModel.rooms.size} rooms · ${selModel.stairs.size} stairs · " +
                                "${selModel.doors.size} doors and entrances · " +
                                "${selModel.doors.count { it.exit }} exits · " +
                                "${selModel.parking.size} parking lots from OpenStreetMap"
                        else -> "Reading indoor map from OpenStreetMap..."
                    }
                    Text(
                        (selected.name.ifBlank { selected.id }) + " · " + indoorLine,
                        color = Sky.text,
                        fontSize = 10.sp,
                        maxLines = 2,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        UrbanChip(if (pickerOpen) "HIDE BUILDINGS" else "BUILDINGS", false, enabled = true) {
                            pickerOpen = !pickerOpen
                        }
                        if (csiTop != null) {
                            Text("Fresnel zone shown for CSI ${csiTop.bssid}", color = Sky.textDim, fontSize = 8.sp)
                        }
                    }
                    if (pickerOpen) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 170.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            BuildingPicker(
                                buildings = state.buildings,
                                selectedId = selected.id,
                                onPick = {
                                    selectedId = it
                                    yaw = 205f
                                    pitch = 26f
                                    zoom = 1f
                                    panE = 0f
                                    panN = 0f
                                    pickerOpen = false
                                },
                                compact = true,
                            )
                        }
                    }
                }
            }
        }
    } else {
    Column(
        modifier
            .background(Sky.bg)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ---- Header ---------------------------------------------------------------
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Sky.surface)
                .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
                .padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("3D URBAN SCANNER", style = SkywardThemeLabel(), color = Sky.text, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                val versionName = remember {
                    runCatching {
                        context.packageManager.getPackageInfo(context.packageName, 0).versionName
                    }.getOrNull().orEmpty()
                }
                if (versionName.isNotEmpty()) {
                    Text(
                        "v$versionName",
                        color = Sky.textDim,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                state.status,
                color = if (state.loading) Sky.cyan else if (state.buildings.isEmpty()) Sky.textDim else Sky.text,
                fontSize = 11.sp,
            )
            if (state.buildings.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "${state.buildings.size} footprints · OSM Overpass + FEMA USA Structures · terrain Open-Meteo",
                    color = Sky.textDim,
                    fontSize = 9.sp,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "NEAREST ${BuildingSource.NEAREST_BUILDINGS}",
                    color = Sky.textDim,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.weight(1f))
                UrbanChip(
                    if (state.loading) "SCANNING..." else "SCAN HERE",
                    active = true,
                    enabled = observer != null && !state.loading && !settings.offlineMode,
                ) { scan() }
            }
            val fix = site
            if (fix == null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Waiting for a GPS fix. The scan is centred on your position.",
                    color = Sky.warn,
                    fontSize = 10.sp,
                )
            } else {
                Spacer(Modifier.height(4.dp))
                val label = if (customSpot != null) "Map spot" else "Position"
                Text(
                    String.format(
                        java.util.Locale.US,
                        "$label %.5f, %.5f",
                        fix.lat,
                        fix.lon,
                    ),
                    color = Sky.textDim,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                )
                if (customSpot != null) {
                    UrbanChip("USE GPS", false, enabled = observer != null) {
                        customSpot = null
                        val o = observer
                        if (o != null && !settings.offlineMode) {
                            c.scope.launch { c.urban.refresh(o, force = true) }
                        }
                    }
                }
            }
            if (settings.offlineMode) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Offline mode is on. Turn it off in Setup to read building data.",
                    color = Sky.warn,
                    fontSize = 10.sp,
                )
            }
        }

        // ---- Page selector --------------------------------------------------------
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            UrbanChip("3D", page == 0, enabled = state.buildings.isNotEmpty()) { page = 0 }
            UrbanChip("PLAN", page == 1, enabled = state.buildings.isNotEmpty()) { page = 1 }
            UrbanChip("CSI MAP", page == 3, enabled = true) { page = 3 }
        }

        if (page != 3 && state.buildings.isEmpty()) {
            UrbanHint(
                "The scanner reads building footprints and tags (levels, height, roof shape, type) " +
                    "from OpenStreetMap through the Overpass API, with no key. Missing heights are " +
                    "estimated as levels x 3.2 m, or two levels when the map has neither tag. " +
                    "Ground height comes from Open-Meteo. Tap SCAN HERE to load the nearest buildings.",
            )
        } else if (page == 3) {
            CsiEnvironmentPage(
                origin = observer ?: state.centre,
                buildings = state.buildings,
                echoes = csiEchoes,
                selectedId = selected?.id,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            when (page) {
                0 -> {
                    val active = scene
                    if (active != null) {
                        val pickView = rememberUpdatedState(
                            PickView(active, yaw, pitch, zoom, panE, panN, density),
                        )
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(330.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF050A11))
                                .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
                                .pointerInput(selected?.id) {
                                    val slop = viewConfiguration.touchSlop
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val downAt = System.currentTimeMillis()
                                        var moved = 0f
                                        var multi = false
                                        var hadTwo = false
                                        do {
                                            val event = awaitPointerEvent()
                                            val pressed = event.changes.filter { it.pressed }
                                            if (pressed.isEmpty()) break
                                            if (pressed.size == 1) {
                                                val ch = pressed[0]
                                                val dx = ch.position.x - ch.previousPosition.x
                                                val dy = ch.position.y - ch.previousPosition.y
                                                moved += abs(dx) + abs(dy)
                                                ch.consume()
                                                // Small moves are a tap, not an orbit: only turn the
                                                // view once the finger has passed the tap slop.
                                                if (moved > slop) {
                                                    yaw = (yaw - dx * 0.35f) % 360f
                                                    pitch = (pitch + dy * 0.25f).coerceIn(6f, 78f)
                                                }
                                                hadTwo = false
                                            } else {
                                                multi = true
                                                moved = slop + 1f
                                                val a = pressed[0]
                                                val b = pressed[1]
                                                val curD = (a.position - b.position).getDistance()
                                                val prevD = (a.previousPosition - b.previousPosition).getDistance()
                                                if (!hadTwo) {
                                                    hadTwo = true
                                                } else {
                                                    if (prevD > 1f && curD > 1f) {
                                                        zoom = (zoom * (curD / prevD)).coerceIn(0.4f, 8f)
                                                    }
                                                    val pan = (a.position + b.position) / 2f -
                                                        (a.previousPosition + b.previousPosition) / 2f
                                                    if (pan.getDistance() > 0.01f) {
                                                        val rad = Math.toRadians(yaw.toDouble())
                                                        val cy = cos(rad).toFloat()
                                                        val sy = sin(rad).toFloat()
                                                        val dist = (focusExtent * 2.2f + 18f)
                                                            .coerceIn(30f, 520f) / zoom
                                                        val focal = min(size.width, size.height) * 1.15f
                                                        val k = dist / focal
                                                        panE += (sy * pan.x - cy * pan.y) * k
                                                        panN += (-cy * pan.x - sy * pan.y) * k
                                                    }
                                                }
                                                a.consume()
                                                b.consume()
                                            }
                                        } while (true)
                                        // A tap (no drag, no pinch) selects the building under it.
                                        if (!multi && moved <= slop &&
                                            System.currentTimeMillis() - downAt < 600L
                                        ) {
                                            val pv = pickView.value
                                            val id = pickBuildingAt(
                                                pv.scene, pv.yaw, pv.pitch, pv.zoom,
                                                pv.panE, pv.panN, size.width.toFloat(),
                                                size.height.toFloat(), down.position.x, down.position.y,
                                                pv.density,
                                            )
                                            if (id != null && id != selectedId) {
                                                selectedId = id
                                                yaw = 205f
                                                pitch = 26f
                                                zoom = 1f
                                                panE = 0f
                                                panN = 0f
                                            }
                                        }
                                    }
                                },
                        ) {
                            val fresnelColor = if (csiTop != null) {
                                (if (csiTop.motion) Sky.warn else Sky.cyan).copy(alpha = 0.5f)
                            } else null
                            HoloCanvas3D(
                                active, yaw, pitch, zoom,
                                panE, panN,
                                Modifier.fillMaxWidth().height(330.dp),
                                fresnelColor = fresnelColor,
                            )
                        }
                        Text(
                            "Tap a building to select it · one finger orbits · pinch zooms · " +
                                "two-finger drag moves · ${state.buildings.size} nearest buildings mapped · " +
                                "${state.streets.size} named streets" +
                                (if (csiTop != null) " · Fresnel zone shown for CSI ${csiTop.bssid}" else ""),
                            color = Sky.textDim,
                            fontSize = 9.sp,
                        )
                        if (selected != null) {
                            val selModel = scene?.buildings?.firstOrNull { it.selected }?.indoor
                            val indoorLine = when {
                                indoorState.loading -> indoorState.status
                                indoorState.buildingId == selected.id && indoorState.status.isNotEmpty() ->
                                    indoorState.status
                                selModel != null && (!selModel.isEmpty || selModel.parking.isNotEmpty()) ->
                                    "${selModel.rooms.size} rooms · ${selModel.stairs.size} stairs · " +
                                        "${selModel.doors.size} doors and entrances · " +
                                        "${selModel.doors.count { it.exit }} exits · " +
                                        "${selModel.parking.size} parking lots from OpenStreetMap"
                                else -> "Reading indoor map from OpenStreetMap..."
                            }
                            Text(
                                "$indoorLine. Only mapped data is drawn: footprint, height, and real " +
                                    "public indoor rooms from OpenStreetMap. Nothing is generated.",
                                color = Sky.textDim,
                                fontSize = 9.sp,
                                lineHeight = 13.sp,
                            )
                        }
                        if (selected != null) {
                            BuildingInfoCard(selected, los?.let { if (it.clear) "CLEAR" else "BLOCKED" })
                        }
                        BuildingPicker(
                            buildings = state.buildings,
                            selectedId = selected?.id,
                            onPick = {
                                selectedId = it
                                yaw = 205f
                                pitch = 26f
                                zoom = 1f
                                panE = 0f
                                panN = 0f
                            },
                        )
                    }
                }

                1 -> {
                    val sel = selected
                    if (sel != null) {
                        val map = indoorState.map?.takeIf { it.buildingId == sel.id }
                        if (map == null || (map.isEmpty && map.parking.isEmpty())) {
                            UrbanHint(
                                if (indoorState.loading) {
                                    indoorState.status
                                } else {
                                    "No public indoor map or parking lots on OpenStreetMap for " +
                                        "${sel.name.ifBlank { sel.id }}. Nothing is drawn because the " +
                                        "real room layout is not mapped."
                                },
                            )
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                UrbanChip("FIT", false, enabled = true) {
                                    planPanX = 0f
                                    planPanY = 0f
                                    planZoom = 1f
                                }
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(360.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF050A11))
                                    .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
                                    .pointerInput(sel.id) {
                                        awaitEachGesture {
                                            awaitFirstDown(requireUnconsumed = false)
                                            var hadTwo = false
                                            do {
                                                val event = awaitPointerEvent()
                                                val pressed = event.changes.filter { it.pressed }
                                                if (pressed.isEmpty()) break
                                                if (pressed.size == 1) {
                                                    val ch = pressed[0]
                                                    planPanX += ch.position.x - ch.previousPosition.x
                                                    planPanY += ch.position.y - ch.previousPosition.y
                                                    ch.consume()
                                                    hadTwo = false
                                                } else {
                                                    val a = pressed[0]
                                                    val b = pressed[1]
                                                    val curD = (a.position - b.position).getDistance()
                                                    val prevD = (a.previousPosition - b.previousPosition).getDistance()
                                                    if (!hadTwo) {
                                                        hadTwo = true
                                                    } else {
                                                        if (prevD > 1f && curD > 1f) {
                                                            planZoom = (planZoom * (curD / prevD))
                                                                .coerceIn(0.3f, 12f)
                                                        }
                                                        val pan = (a.position + b.position) / 2f -
                                                            (a.previousPosition + b.previousPosition) / 2f
                                                        planPanX += pan.x
                                                        planPanY += pan.y
                                                    }
                                                    a.consume()
                                                    b.consume()
                                                }
                                            } while (true)
                                        }
                                    },
                            ) {
                                IndoorPlanCanvas(
                                    map,
                                    planPanX,
                                    planPanY,
                                    planZoom,
                                    Modifier.fillMaxWidth().height(360.dp),
                                )
                            }
                            Text(
                                "Real data from OpenStreetMap: ${map.rooms.size} rooms, " +
                                    "${map.stairs.size} stairs, ${map.doors.size} doors and entrances, " +
                                    "${map.doors.count { it.exit }} exits, ${map.parking.size} parking lots. " +
                                    "Blue: rooms, corridors and parking lots. Yellow: doors and exits. Bright blue: stairs. " +
                                    "One finger drags · pinch zooms · FIT shows the whole plan again.",
                                color = Sky.textDim,
                                fontSize = 9.sp,
                                lineHeight = 13.sp,
                            )
                        }
                        val frameObj = remember(sel.id) { LocalFrame(sel.centre.lat, sel.centre.lon) }
                        val meshObj = remember(sel.id) {
                            BuildingMeshBuilder.build(
                                sel.footprint.map { frameObj.toLocal(it.lat, it.lon) },
                                sel.heightM.toFloat(),
                                sel.roofShape,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            UrbanChip("OBJ MESH", false, enabled = true) {
                                shareExport(
                                    context, "${safeFileName(sel.id)}.obj", "model/obj",
                                    UrbanExport.obj(sel, meshObj),
                                )
                            }
                        }
                        BuildingPicker(
                            buildings = state.buildings,
                            selectedId = selected?.id,
                            onPick = {
                                selectedId = it
                                planPanX = 0f
                                planPanY = 0f
                                planZoom = 1f
                            },
                            compact = true,
                        )
                        BuildingInfoCard(sel, null)
                    }
                }

                else -> Unit
            }
        }
        Spacer(Modifier.height(70.dp))
    }
    }
    }
}

// ---- 3D scene ---------------------------------------------------------------------

internal data class RenderedBuilding(
    val building: Building,
    val mesh: BuildingMesh,
    val selected: Boolean,
    val indoor: IndoorMap? = null,
)

internal data class SceneStreet(
    val name: String,
    val points: List<Vec2>,
    val kind: String,
)

internal data class Scene3D(
    val buildings: List<RenderedBuilding>,
    val streets: List<SceneStreet> = emptyList(),
    val observer: Vec2?,
    val selectedTopZ: Float,
    val losFrom: Vec3?,
    val losTo: Vec3,
    val fresnelRings: List<List<Vec3>> = emptyList(),
    val fresnelMidM: Float = 0f,
    val fresnelBlocked: Float = 0f,
)

private fun kindColor(kind: String): Color = when (kind.lowercase()) {
    "residential", "apartments", "house", "detached", "semidetached_house", "terrace",
    "dormitory", "bungalow", "cabin" -> Color(0xFF3E7C9E)
    "commercial", "retail", "supermarket", "shop", "office", "hotel", "mall",
    "department_store", "kiosk" -> Color(0xFF38BDF8)
    "industrial", "warehouse", "factory", "hangar", "manufacture", "storage" -> Color(0xFF64748B)
    "garage", "garages", "parking", "carport", "shed", "roof" -> Color(0xFF475569)
    "school", "university", "hospital", "church", "civic", "government", "kindergarten" -> Color(0xFF7DD3FC)
    else -> Color(0xFF60A5FA)
}

private fun unit2(v: Vec2): Vec2 {
    val l = v.length()
    return if (l < 1e-6f) Vec2(1f, 0f) else Vec2(v.x / l, v.y / l)
}

private fun closestPoint(a: Vec2, b: Vec2, p: Vec2): Vec2 {
    val ab = b - a
    val len2 = ab.x * ab.x + ab.y * ab.y
    if (len2 < 1e-9f) return a
    val t = (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / len2).coerceIn(0f, 1f)
    return a + ab * t
}

// ---- Tap picking -------------------------------------------------------------------

/** Tiles covering the ground around the selected building, for the 3D basemap. */
private fun tileRefsFor(frame: LocalFrame, extent: Float): List<TileRef> {
    val radius = max(extent * 4f, 170f).coerceAtMost(420f)
    val z = when {
        radius <= 130f -> 18
        radius <= 320f -> 17
        else -> 16
    }
    val n = 1 shl z
    val sw = frame.toLatLon(Vec2(-radius, -radius))
    val ne = frame.toLatLon(Vec2(radius, radius))
    val x0 = floor(Geo.lonToNorm(sw.lon) * n).toInt()
    val x1 = floor(Geo.lonToNorm(ne.lon) * n).toInt()
    val y0 = floor(Geo.latToNorm(ne.lat) * n).toInt()
    val y1 = floor(Geo.latToNorm(sw.lat) * n).toInt()
    val out = ArrayList<TileRef>()
    for (ty in y0..y1) {
        if (ty < 0 || ty >= n) continue
        for (tx in x0..x1) {
            out.add(TileRef(z, ((tx % n) + n) % n, ty))
            if (out.size >= 49) break
        }
        if (out.size >= 49) break
    }
    return out
}

internal data class PickView(
    val scene: Scene3D,
    val yaw: Float,
    val pitch: Float,
    val zoom: Float,
    val panE: Float,
    val panN: Float,
    val density: Float,
)

/** Finds the building under a tap, with the same camera as HoloCanvas3D. */
private fun pickBuildingAt(
    scene: Scene3D,
    yawDeg: Float,
    pitchDeg: Float,
    zoom: Float,
    panE: Float,
    panN: Float,
    w: Float,
    h: Float,
    tapX: Float,
    tapY: Float,
    density: Float,
): String? {
    if (w <= 0f || h <= 0f) return null
    val selected = scene.buildings.firstOrNull { it.selected }
    val mesh = selected?.mesh
    val footprintBounds = mesh?.footprint?.takeIf { it.size >= 3 }
        ?.let { FloorPlanBuilder.boundsOf(it) }
    val extent = if (footprintBounds != null) {
        max(footprintBounds.width, footprintBounds.height)
    } else 20f
    val selHeight = if (mesh != null) max(2f, mesh.topZ - mesh.baseZ) else 6f
    val selBaseZ = mesh?.baseZ ?: 0f
    val focusZ = selBaseZ + selHeight * 0.45f
    val target = Vec3(panE, panN, focusZ)
    val yaw = Math.toRadians(yawDeg.toDouble())
    val pitch = Math.toRadians(pitchDeg.toDouble())
    val dist = (extent * 2.2f + 18f).coerceIn(30f, 520f) / zoom
    val cam = Vec3(
        target.x + (cos(pitch) * cos(yaw) * dist).toFloat(),
        target.y + (cos(pitch) * sin(yaw) * dist).toFloat(),
        target.z + (sin(pitch) * dist).toFloat(),
    )
    val fwd = normalize(target - cam)
    val right = normalize(cross(fwd, Vec3(0f, 0f, 1f)))
    val up = cross(right, fwd)
    val focal = min(w, h) * 1.15f

    fun project(v: Vec3): Vec3? {
        val d = v - cam
        val dz = dot(d, fwd)
        if (dz <= 1f) return null
        val dx = dot(d, right)
        val dy = dot(d, up)
        return Vec3(w / 2f + dx / dz * focal, h / 2f - dy / dz * focal, dz)
    }

    fun inside(pts: List<Vec2>, z: Float): List<Vec2>? {
        val out = ArrayList<Vec2>(pts.size)
        for (p in pts) {
            val q = project(Vec3(p.x, p.y, z)) ?: return null
            out.add(Vec2(q.x, q.y))
        }
        return out
    }

    fun contains(poly: List<Vec2>, x: Float, y: Float): Boolean {
        var hit = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[j]
            if (((a.y > y) != (b.y > y)) &&
                (x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x)
            ) hit = !hit
            j = i
        }
        return hit
    }

    fun segDist(a: Vec2, b: Vec2, x: Float, y: Float): Float {
        val abx = b.x - a.x
        val aby = b.y - a.y
        val len2 = abx * abx + aby * aby
        val t = if (len2 < 1e-6f) 0f else (((x - a.x) * abx + (y - a.y) * aby) / len2).coerceIn(0f, 1f)
        val px = a.x + abx * t
        val py = a.y + aby * t
        return sqrt((px - x) * (px - x) + (py - y) * (py - y))
    }

    val maxDist = 26f * density
    var bestId: String? = null
    var bestScore = Float.MAX_VALUE
    for (rb in scene.buildings) {
        val fp = rb.mesh.footprint
        if (fp.size < 3) continue
        val top = inside(fp, rb.mesh.topZ) ?: continue
        val base = inside(fp, rb.mesh.baseZ) ?: top
        val hit = contains(top, tapX, tapY) || contains(base, tapX, tapY)
        var cx = 0f
        var cy = 0f
        for (p in top) {
            cx += p.x
            cy += p.y
        }
        cx /= top.size
        cy /= top.size
        val score = if (hit) {
            sqrt((cx - tapX) * (cx - tapX) + (cy - tapY) * (cy - tapY))
        } else {
            var edge = Float.MAX_VALUE
            for (i in top.indices) {
                edge = min(edge, segDist(top[i], top[(i + 1) % top.size], tapX, tapY))
                edge = min(edge, segDist(base[i], base[(i + 1) % base.size], tapX, tapY))
            }
            if (edge > maxDist) continue
            edge + 10_000f
        }
        if (score < bestScore) {
            bestScore = score
            bestId = rb.building.id
        }
    }
    return bestId
}

// ---- CSI environment map ----------------------------------------------------------

@Composable
private fun CsiEnvironmentPage(
    origin: LatLon?,
    buildings: List<Building>,
    echoes: List<CsiEnvironment.Echo>,
    selectedId: String?,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(360.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF050A11))
                .border(1.dp, Sky.outline, RoundedCornerShape(14.dp)),
        ) {
            CsiEnvironmentCanvas(origin, buildings, echoes, selectedId, Modifier.fillMaxWidth().height(360.dp))
        }
        Text(
            if (origin == null) {
                "Waiting for a GPS fix. The CSI map is centred on your position."
            } else {
                "Building area around you, up = north. Blue shapes are loaded OSM buildings; " +
                    "the selected building has a white edge. Rings are CSI links with range only. " +
                    "Dots with rays use angle of arrival (needs 2+ antennas). Colour rises with " +
                    "CSI variance; yellow ring marks motion. RSSI ranges are estimates."
            },
            color = Sky.textDim,
            fontSize = 9.sp,
            lineHeight = 13.sp,
        )
        if (echoes.isEmpty()) {
            UrbanHint(
                "No CSI frames yet. Connect a SignalSensor board with CSI on. The map will then " +
                    "show each link around the building: range from time of flight or RSSI, and " +
                    "a bearing when two or more antenna feeds are present.",
            )
        } else {
            for (e in echoes.take(8)) {
                Text(
                    "${e.bssid} · CH ${e.channel} · " +
                        (if (e.fromTof) "ToF" else "RSSI est.") + " ${fmt(e.rangeM)} m · " +
                        (e.bearingDeg?.let { "AoA ${fmt(it)}°" } ?: "no AoA (range only)") +
                        " · ${if (e.motion) "MOTION" else "quiet"}",
                    color = if (e.motion) Sky.warn else Sky.text,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            if (echoes.size > 8) {
                Text(
                    "Showing 8 of ${echoes.size} CSI links",
                    color = Sky.textDim,
                    fontSize = 8.sp,
                )
            }
        }
    }
}

@Composable
private fun CsiEnvironmentCanvas(
    origin: LatLon?,
    buildings: List<Building>,
    echoes: List<CsiEnvironment.Echo>,
    selectedId: String?,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
      try {
        drawRect(Color(0xFF07111B), Offset.Zero, size = size)
        val centre = Offset(size.width / 2f, size.height / 2f)
        val mapR = minOf(size.width, size.height) / 2f - 18f
        for (i in 1..4) {
            drawCircle(Sky.cyan.copy(alpha = 0.10f), mapR * i / 4f, centre, style = Stroke(width = 1f))
        }
        drawLine(
            Sky.cyan.copy(alpha = 0.08f),
            Offset(centre.x - mapR, centre.y), Offset(centre.x + mapR, centre.y), strokeWidth = 1f,
        )
        drawLine(
            Sky.cyan.copy(alpha = 0.08f),
            Offset(centre.x, centre.y - mapR), Offset(centre.x, centre.y + mapR), strokeWidth = 1f,
        )
        if (origin == null) return@Canvas

        val frame = LocalFrame(origin.lat, origin.lon)
        val local = buildings.map { b -> b to b.footprint.map { frame.toLocal(it) } }
        var extent = 15f
        for ((_, poly) in local) {
            for (p in poly) extent = maxOf(extent, abs(p.x) * 1.15f, abs(p.y) * 1.15f)
        }
        for (e in echoes) extent = maxOf(extent, e.rangeM * 1.15f)
        val half = extent.coerceIn(20f, 160f)
        val scale = mapR / half

        fun pt(p: Vec2): Offset = Offset(centre.x + p.x * scale, centre.y - p.y * scale)

        for ((b, poly) in local) {
            if (poly.size < 3) continue
            val path = Path()
            val first = pt(poly[0])
            path.moveTo(first.x, first.y)
            for (i in 1 until poly.size) {
                val q = pt(poly[i])
                path.lineTo(q.x, q.y)
            }
            path.close()
            drawPath(path, kindColor(b.kind).copy(alpha = 0.34f))
            drawPath(
                path,
                if (b.id == selectedId) Sky.text.copy(alpha = 0.95f) else kindColor(b.kind).copy(alpha = 0.85f),
                style = Stroke(width = if (b.id == selectedId) 2.2f else 1.2f),
            )
        }

        for (e in echoes) {
            val col = heatColor(UrbanSim.csiHeat(e.variance))
            val alpha = if (e.motion) 0.95f else 0.65f
            val r = e.rangeM.coerceIn(0.5f, half)
            val bearing = e.bearingDeg
            if (bearing != null && bearing.isFinite()) {
                val rad = Math.toRadians(bearing.toDouble())
                val end = pt(Vec2(sin(rad).toFloat() * r, cos(rad).toFloat() * r))
                drawLine(col.copy(alpha = 0.55f), centre, end, strokeWidth = 1.6f)
                drawCircle(col.copy(alpha = 0.22f), 9f, end)
                drawCircle(col.copy(alpha = alpha), 4.5f, end)
                if (e.motion) {
                    drawCircle(Sky.warn.copy(alpha = 0.85f), 12f, end, style = Stroke(width = 2f))
                }
            } else {
                val ringR = r * scale
                drawCircle(col.copy(alpha = alpha * 0.75f), ringR, centre, style = Stroke(width = 1.6f))
                if (e.motion) {
                    drawCircle(Sky.warn.copy(alpha = 0.65f), ringR + 4f, centre, style = Stroke(width = 1.4f))
                }
            }
        }

        drawCircle(Sky.cyan.copy(alpha = 0.22f), 10f, centre)
        drawCircle(Sky.cyan, 10f, centre, style = Stroke(width = 2f))
        drawCircle(Sky.text, 3f, centre)
      } catch (t: Throwable) {
        // A bad map frame must not crash the app.
      }
    }
}

// ---- Floor plan -------------------------------------------------------------------

@Composable
private fun FloorPlanCanvas(
    plan: FloorPlan,
    overlay: Int,
    evac: EvacResult?,
    grid: RfGrid?,
    modifier: Modifier,
    csiRays: List<MultipathRay> = emptyList(),
    csiRooms: Set<Int> = emptySet(),
    csiHeat: Float = 0f,
    csiMotion: Boolean = false,
    csiActive: Boolean = false,
    planPanX: Float = 0f,
    planPanY: Float = 0f,
    planZoom: Float = 1f,
) {
    Canvas(modifier) {
        val b = plan.bounds
        val pad = 16f
        val baseScale = min((size.width - pad * 2) / b.width, (size.height - pad * 2) / b.height)
        val ox = (size.width - b.width * baseScale) / 2f - b.minX * baseScale
        val oy = (size.height - b.height * baseScale) / 2f + b.maxY * baseScale
        val scale = baseScale * planZoom
        val cx = size.width / 2f
        val cy = size.height / 2f

        fun pt(p: Vec2): Offset {
            val bx = ox + p.x * baseScale
            val by = oy - p.y * baseScale
            return Offset(
                cx + planPanX + (bx - cx) * planZoom,
                cy + planPanY + (by - cy) * planZoom,
            )
        }
        fun polyPath(poly: List<Vec2>): Path {
            val path = Path()
            if (poly.isEmpty()) return path
            val p0 = pt(poly[0])
            path.moveTo(p0.x, p0.y)
            for (i in 1 until poly.size) {
                val p = pt(poly[i])
                path.lineTo(p.x, p.y)
            }
            path.close()
            return path
        }

        // Background grid inside the building bounds.
        drawRect(Color(0xFF07111B), Offset(0f, 0f), size = size)

        if (overlay == 1 && grid != null) {
            for (r in 0 until grid.rows) {
                for (c in 0 until grid.cols) {
                    val value = grid.rssi[r * grid.cols + c]
                    val x = grid.bounds.minX + c * grid.step
                    val y = grid.bounds.minY + r * grid.step
                    val topLeft = pt(Vec2(x, y + grid.step))
                    drawRect(
                        color = rssiColor(value).copy(alpha = 0.62f),
                        topLeft = topLeft,
                        size = Size(grid.step * scale + 0.5f, grid.step * scale + 0.5f),
                    )
                }
            }
        }

        // Rooms. On the CSI page, rooms on the TX-RX line tint blue -> yellow -> red.
        for (room in plan.rooms) {
            val path = polyPath(room.poly)
            if (overlay == 3) {
                val hit = room.id in csiRooms
                val fill = when {
                    hit && csiActive -> heatColor(csiHeat).copy(alpha = if (csiMotion) 0.62f else 0.45f)
                    hit -> Sky.cyan.copy(alpha = 0.22f)
                    else -> Color(0xFF0C4A6E).copy(alpha = 0.28f)
                }
                drawPath(path, fill)
            } else {
                drawPath(path, Sky.surfaceHigh.copy(alpha = 0.78f))
            }
            drawPath(path, Sky.textDim.copy(alpha = 0.65f), style = Stroke(width = 1.4f))
        }
        // Corridor.
        if (plan.corridor.isNotEmpty()) {
            val path = polyPath(plan.corridor)
            drawPath(path, Sky.cyan.copy(alpha = 0.14f))
            drawPath(path, Sky.cyan.copy(alpha = 0.55f), style = Stroke(width = 1.2f))
        }
        // Footprint outline.
        drawPath(polyPath(plan.footprint), Sky.text.copy(alpha = 0.9f), style = Stroke(width = 2.2f))

        // Evacuation routes and bottleneck.
        if (overlay == 2 && evac != null) {
            for (route in evac.routes) {
                if (route.size < 2) continue
                for (i in 0 until route.size - 1) {
                    drawLine(
                        Sky.cyan.copy(alpha = 0.55f),
                        pt(route[i]), pt(route[i + 1]),
                        strokeWidth = 2f,
                    )
                }
            }
            evac.bottleneck?.let { bn ->
                val p = pt(bn)
                drawCircle(Sky.danger, 7f, p)
                drawCircle(Sky.danger.copy(alpha = 0.35f), 14f, p, style = Stroke(2f))
            }
        }

        // Doors: small green dots.
        for (d in plan.doors) {
            drawCircle(Color(0xFF22C55E), 4f, pt(d.at))
        }
        // Exits: green ring with a centre dot.
        for (e in plan.exits) {
            val p = pt(e)
            drawCircle(Color(0xFF22C55E).copy(alpha = 0.25f), 11f, p)
            drawCircle(Color(0xFF22C55E), 11f, p, style = Stroke(2f))
            drawCircle(Color(0xFF22C55E), 3.5f, p)
        }
        // CSI: direct ray, single-bounce wall reflections, TX and RX markers.
        if (overlay == 3 && csiRays.isNotEmpty()) {
            val baseLoss = csiRays.first().lossDb
            for (ray in csiRays) {
                val col = if (ray.direct) Sky.cyan else Color(0xFFF59E0B)
                val alpha = if (ray.direct) {
                    0.9f
                } else {
                    (0.65 - (ray.lossDb - baseLoss) / 80.0).toFloat().coerceIn(0.15f, 0.6f)
                }
                for (i in 0 until ray.points.size - 1) {
                    drawLine(
                        col.copy(alpha = alpha),
                        pt(ray.points[i]), pt(ray.points[i + 1]),
                        strokeWidth = if (ray.direct) 2.2f else 1.4f,
                    )
                }
                if (!ray.direct && ray.points.size >= 3) {
                    drawCircle(col, 3.5f, pt(ray.points[1]))
                }
            }
            val direct = csiRays.first().points
            drawCircle(Sky.warn, 5.5f, pt(direct.first()))
            drawCircle(Sky.cyan, 5f, pt(direct.last()))
        }

        // RF transmitter.
        if (overlay == 1 && grid != null) {
            val p = pt(grid.tx)
            drawCircle(Sky.warn.copy(alpha = 0.3f), 14f, p)
            drawCircle(Sky.warn, 6f, p)
            drawCircle(Color(0xFF050A11), 2.5f, p)
        }
    }
}

private fun heatColor(heat: Float): Color {
    val h = heat.coerceIn(0f, 1f)
    return when {
        h < 0.5f -> lerpColor(Color(0xFF38BDF8), Color(0xFFF59E0B), h * 2f)
        else -> lerpColor(Color(0xFFF59E0B), Color(0xFFEF4444), (h - 0.5f) * 2f)
    }
}

private fun lerpColor(a: Color, b: Color, t: Float): Color {
    val k = t.coerceIn(0f, 1f)
    return Color(
        a.red + (b.red - a.red) * k,
        a.green + (b.green - a.green) * k,
        a.blue + (b.blue - a.blue) * k,
        1f,
    )
}

private fun rssiColor(rssi: Float): Color = when {
    rssi >= -50f -> Color(0xFF7DD3FC)
    rssi >= -60f -> Color(0xFF38BDF8)
    rssi >= -70f -> Color(0xFF0EA5E9)
    rssi >= -80f -> Color(0xFF0369A1)
    rssi >= -90f -> Color(0xFF0C4A6E)
    else -> Color(0xFF172554)
}

// ---- Small parts ------------------------------------------------------------------

@Composable
private fun UrbanChip(text: String, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text,
        style = SkywardThemeLabel(),
        fontSize = 10.sp,
        color = when {
            !enabled -> Sky.textDim.copy(alpha = 0.5f)
            active -> Sky.cyan
            else -> Sky.text
        },
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (active) Sky.cyan.copy(alpha = 0.16f) else Sky.surfaceHigh.copy(alpha = 0.8f),
            )
            .border(
                1.dp,
                if (active) Sky.cyan.copy(alpha = 0.6f) else Sky.outline,
                RoundedCornerShape(8.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
    )
}

@Composable
private fun UrbanHint(text: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Sky.surface.copy(alpha = 0.9f))
            .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Text(text, color = Sky.textDim, fontSize = 11.sp, lineHeight = 15.sp)
    }
}

@Composable
private fun BuildingInfoCard(b: Building, losLabel: String?) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Sky.surface)
            .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
            .padding(12.dp),
    ) {
        Text(
            b.name.ifBlank { "Building ${b.id}" },
            color = Sky.text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        KeyValueRow("TYPE", b.kind)
        KeyValueRow(
            "HEIGHT",
            "${fmt(b.heightM)} m · ${b.levels?.let { "L$it" } ?: "levels unknown"} · ${b.heightSource}",
        )
        KeyValueRow("ROOF", b.roofShape)
        KeyValueRow("AREA", "${fmt(b.areaM2.toFloat())} m² · ${fmt((b.distanceM / 1000.0).toFloat() * 1000f)} m away")
        KeyValueRow(
            "GROUND",
            b.baseElevM?.let { "${fmt1(it)} m (Open-Meteo)" } ?: "unknown",
        )
        KeyValueRow("OSM ID", b.id)
        if (losLabel != null) {
            KeyValueRow("LOS", losLabel, if (losLabel == "CLEAR") Sky.mesh else Sky.warn)
        }
    }
}

@Composable
private fun BuildingPicker(
    buildings: List<Building>,
    selectedId: String?,
    onPick: (String) -> Unit,
    compact: Boolean = false,
) {
    val limit = if (compact) 10 else 16
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Sky.surface)
            .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
            .padding(10.dp),
    ) {
        Text(
            "NEARBY BUILDINGS · TAP TO SELECT",
            style = SkywardThemeLabel(),
            color = Sky.textDim,
            fontSize = 10.sp,
        )
        Spacer(Modifier.height(6.dp))
        buildings.take(limit).forEach { b ->
            val sel = b.id == selectedId
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (sel) Sky.cyan.copy(alpha = 0.12f) else Color.Transparent)
                    .border(
                        1.dp,
                        if (sel) Sky.cyan.copy(alpha = 0.45f) else Color.Transparent,
                        RoundedCornerShape(8.dp),
                    )
                    .clickable { onPick(b.id) }
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        b.name.ifBlank { "Building ${b.id.substringAfter('/')}" },
                        color = if (sel) Sky.cyan else Sky.text,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                    Text(
                        "${b.kind} · ${fmt(b.heightM)} m · ${b.heightSource}",
                        color = Sky.textDim,
                        fontSize = 9.sp,
                        maxLines = 1,
                    )
                }
                Text(
                    "${b.distanceM.roundToInt()} m",
                    color = Sky.textDim,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        if (buildings.size > limit) {
            Spacer(Modifier.height(3.dp))
            Text(
                "Showing nearest $limit of ${buildings.size}",
                color = Sky.textDim,
                fontSize = 8.sp,
            )
        }
    }
}

@Composable
private fun PlanStats(plan: FloorPlan, evac: EvacResult?) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Sky.surface)
            .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
            .padding(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StatCell("Rooms", "${plan.rooms.size}")
            StatCell("Doors", "${plan.doors.size}")
            StatCell("Exits", "${plan.exits.size}")
            StatCell("Evac", evac?.let { "${it.totalTimeS}s" } ?: "—")
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Corridor ${fmt(plan.corridorWidth)} m · ${plan.nodes.size} nodes · ${plan.edges.size} edges · " +
                "peak queue ${evac?.peakQueue ?: 0}",
            color = Sky.textDim,
            fontSize = 9.sp,
        )
    }
}

@Composable
private fun SimCard(title: String, body: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Sky.surface)
            .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
            .padding(12.dp),
    ) {
        Text(title, style = SkywardThemeLabel(), color = Sky.cyan, fontSize = 11.sp)
        Spacer(Modifier.height(4.dp))
        Text(body, color = Sky.text, fontSize = 11.sp, lineHeight = 15.sp)
    }
}

private fun fmt(v: Double): String = String.format(java.util.Locale.US, "%.1f", v)
private fun fmt1(v: Double): String = String.format(java.util.Locale.US, "%.1f", v)
private fun fmt(v: Float): String = String.format(java.util.Locale.US, "%.1f", v.toDouble())
private fun safeFileName(id: String): String =
    id.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("")
