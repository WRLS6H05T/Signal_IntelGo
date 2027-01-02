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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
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
import dev.skyward.rf.urban.PlanLine
import dev.skyward.rf.urban.PlanMark
import dev.skyward.rf.urban.PLAN_FLOOR_MAX_M
import dev.skyward.rf.urban.PLAN_FLOOR_STEP_M
import dev.skyward.rf.urban.PLAN_FOOT_M
import dev.skyward.rf.urban.PLAN_PORCH_DEPTH_M
import dev.skyward.rf.urban.PLAN_ROOF_MAX_DEG
import dev.skyward.rf.urban.PLAN_STEP_COUNT
import dev.skyward.rf.urban.PLAN_STEP_TREAD_M
import dev.skyward.rf.urban.PlanSketch
import dev.skyward.rf.urban.PlanStore
import dev.skyward.rf.urban.Rect2
import dev.skyward.rf.urban.RfGrid
import dev.skyward.rf.urban.RfLink
import dev.skyward.rf.urban.Street
import dev.skyward.rf.urban.UrbanExport
import dev.skyward.rf.urban.UrbanSim
import dev.skyward.rf.urban.Vec2
import dev.skyward.rf.urban.Vec3
import dev.skyward.rf.urban.closestOnPlanSegment
import dev.skyward.rf.urban.cross
import dev.skyward.rf.urban.cutPlanWallSection
import dev.skyward.rf.urban.dot
import dev.skyward.rf.urban.fixPlanSketch
import dev.skyward.rf.urban.normalize
import dev.skyward.rf.urban.planExteriorNear
import dev.skyward.rf.urban.planExteriorOutside
import dev.skyward.rf.urban.planFurnitureSizeM
import dev.skyward.rf.urban.planLineNear
import dev.skyward.rf.urban.planMarkRotatable
import dev.skyward.rf.urban.planMarkTouches
import dev.skyward.rf.urban.planStraightFootprint
import dev.skyward.rf.urban.planOutward
import dev.skyward.rf.urban.planWallNear
import dev.skyward.rf.urban.projectOntoPlanWall
import dev.skyward.rf.urban.rebuildWallWithOpenings
import dev.skyward.rf.urban.snapPlanOntoWall
import dev.skyward.rf.urban.snapPlanParallel
import dev.skyward.rf.urban.snapPlanPoint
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
    // SOLO hides every other building, street and marker in both 3D views.
    var soloSelected by remember { mutableStateOf(false) }
    // Hand-drawn point-to-point plan per building, in building local metres. Saved plans load
    // from disk at start, so they show again in the 3D viewer after a restart.
    val planStore = remember(context) { PlanStore(java.io.File(context.filesDir, "plans")) }
    var sketches by remember {
        mutableStateOf(
            planStore.loadAll().mapValues { fixPlanSketch(it.value) },
        )
    }
    var drawPlan by remember { mutableStateOf(false) }
    var planTool by remember { mutableStateOf("wall") }
    var planAnchor by remember { mutableStateOf<Vec2?>(null) }
    // Wall the pending door or window sits on, so both points stay on that wall line.
    var planAnchorWall by remember { mutableStateOf<PlanLine?>(null) }
    // Plan view rotation in degrees: ROTATE adds 90 each tap.
    var planRot by remember { mutableStateOf(0f) }
    // Keeps new walls, counters and garages parallel to the nearest exterior wall.
    var planParallel by remember { mutableStateOf(true) }
    var planMsg by remember { mutableStateOf("") }
    // Index of the plan line picked with the EDIT tool, or null.
    var planSelIdx by remember { mutableStateOf<Int?>(null) }
    // Index of the plan mark (sink or meter) picked with EDIT, or null.
    var planSelMark by remember { mutableStateOf<Int?>(null) }
    // Per-building undo and redo stacks of plan sketches, newest at the end.
    var planUndo by remember { mutableStateOf<Map<String, List<PlanSketch>>>(emptyMap()) }
    var planRedo by remember { mutableStateOf<Map<String, List<PlanSketch>>>(emptyMap()) }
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
    val limit = settings.urbanBuildings
        .takeIf { it in BuildingSource.NEAREST_BUILDINGS_OPTIONS }
        ?: BuildingSource.NEAREST_BUILDINGS
    LaunchedEffect(site?.lat, site?.lon, settings.offlineMode, limit) {
        if (site == null || settings.offlineMode) return@LaunchedEffect
        while (true) {
            val o = customSpot ?: c.observer.value
            val s = c.urban.state.value
            if (o != null && !s.loading) {
                val c0 = s.centre
                val moved = c0 == null ||
                    Geo.distanceM(c0.lat, c0.lon, o.lat, o.lon) > 60.0
                val countChanged = s.limit != limit
                if ((moved || countChanged) && !s.loading) {
                    c.urban.refresh(o, force = countChanged, limit = limit)
                }
            }
            delay(5_000L)
        }
    }

    val scan: () -> Unit = {
        val o = customSpot ?: observer
        if (o != null && !settings.offlineMode) {
            c.scope.launch { c.urban.refresh(o, force = true, limit = limit) }
        }
    }
    val chooseLimit: (Int) -> Unit = { n ->
        c.settingsStore.update { it.copy(urbanBuildings = n) }
        val o = customSpot ?: observer
        if (o != null && !settings.offlineMode) {
            c.scope.launch { c.urban.refresh(o, force = true, limit = n) }
        }
    }

    val selected = state.buildings.firstOrNull { it.id == selectedId } ?: state.buildings.firstOrNull()
    val refElev = remember(selected?.id, state.buildings) {
        selected?.baseElevM ?: state.buildings.mapNotNull { it.baseElevM }.firstOrNull() ?: 0.0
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
    val selectedSketch = sketches[selected?.id]
    // 3D scene: frame at the selected building's centre, observer at its true offset.
    val scene = remember(selected?.id, state.buildings, observer, refElev, indoorState.map, soloSelected, selectedSketch) {
        val sel = selected
        if (sel == null) return@remember null
        val frame = LocalFrame(sel.centre.lat, sel.centre.lon)
        // Draw every building in the scan, or only the selected one when SOLO is on.
        val list = if (soloSelected) {
            listOf(sel)
        } else {
            state.buildings
                .sortedBy { Geo.distanceM(sel.centre.lat, sel.centre.lon, it.centre.lat, it.centre.lon) }
        }
        val rendered = list.map { b ->
            val poly = b.footprint.map { frame.toLocal(it.lat, it.lon) }
            // All buildings sit on the same flat ground grid. Terrain height is shown on
            // the card, but is not used here because the viewer has no terrain surface.
            val baseZ = 0f
            RenderedBuilding(
                building = b,
                mesh = BuildingMeshBuilder.build(poly, b.heightM.toFloat(), b.roofShape, baseZ),
                selected = b.id == sel.id,
                indoor = if (b.id == sel.id) indoorState.map?.takeIf { it.buildingId == b.id } else null,
            )
        }
        val obsLocal = observer?.let { frame.toLocal(it.lat, it.lon) }
        val selBase = 0f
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
        // Only the street pieces near this building, clipped cleanly at the circle edge.
        val streetRadius = max(focusExtent * 4.0f, 260f).coerceAtMost(480f)
        val renderedStreets = ArrayList<SceneStreet>()
        for (st in state.streets) {
            val pts = st.points.map { frame.toLocal(it.lat, it.lon) }
            val lines = ArrayList<List<Vec2>>()
            var current: ArrayList<Vec2>? = null
            for (i in 0 until pts.size - 1) {
                val clipped = clipSegmentToCircle(pts[i], pts[i + 1], streetRadius)
                if (clipped == null) {
                    current = null
                    continue
                }
                val (ca, cb) = clipped
                val last = current
                if (last != null && last.last().distanceTo(ca) < 0.5f) {
                    last.add(cb)
                } else {
                    val line = arrayListOf(ca, cb)
                    lines.add(line)
                    current = line
                }
            }
            if (lines.isNotEmpty() && !soloSelected) {
                renderedStreets.add(SceneStreet(st.name, lines, st.kind))
            }
        }
        Scene3D(
            buildings = rendered,
            streets = renderedStreets,
            observer = if (soloSelected) null else obsLocal,
            selectedTopZ = roofZ,
            losFrom = if (soloSelected) null else fromVec,
            losTo = toVec,
            fresnelRings = if (soloSelected) emptyList() else rings,
            fresnelMidM = midR,
            fresnelBlocked = blocked,
            sketch = selectedSketch,
        )
    }

    Box(modifier.fillMaxSize().background(Sky.bg)) {
    if (page == 3) {
        // Full-screen 3D CSI map: buildings are real prisms, echoes sit on the ground.
        val origin = observer ?: state.centre
        var csiYaw by remember { mutableStateOf(35f) }
        var csiPitch by remember { mutableStateOf(32f) }
        var csiZoom by remember { mutableStateOf(1f) }
        Box(Modifier.fillMaxSize().background(Color(0xFF050A11))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(origin?.lat, origin?.lon) {
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var moved = 0f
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
                                        csiYaw = (csiYaw - dx * 0.35f) % 360f
                                        csiPitch = (csiPitch + dy * 0.25f).coerceIn(8f, 78f)
                                    }
                                    hadTwo = false
                                } else {
                                    moved = slop + 1f
                                    val a = pressed[0]
                                    val b = pressed[1]
                                    val curD = (a.position - b.position).getDistance()
                                    val prevD = (a.previousPosition - b.previousPosition).getDistance()
                                    if (!hadTwo) {
                                        hadTwo = true
                                    } else if (prevD > 1f && curD > 1f) {
                                        csiZoom = (csiZoom * (curD / prevD)).coerceIn(0.4f, 8f)
                                    }
                                    a.consume()
                                    b.consume()
                                }
                            } while (true)
                        }
                    },
            ) {
                CsiEnvironmentCanvas(
                    origin,
                    if (soloSelected) listOfNotNull(selected) else state.buildings,
                    if (soloSelected) emptyList() else csiEchoes, selected?.id,
                    csiYaw, csiPitch, csiZoom,
                    Modifier.fillMaxSize(),
                    if (soloSelected) emptyList() else state.streets,
                    indoorState.map?.takeIf { it.buildingId == selected?.id },
                    selectedSketch,
                )
            }
            // Rounded header card, same shape as the other tabs.
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, top = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Sky.surface.copy(alpha = 0.94f))
                    .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("CSI 3D MAP", style = SkywardThemeLabel(), color = Sky.text, fontSize = 10.sp)
                    Text(
                        if (origin == null) "Waiting for GPS"
                        else String.format(java.util.Locale.US, "%.5f, %.5f", origin.lat, origin.lon),
                        color = if (origin == null) Sky.warn else Sky.textDim,
                        fontSize = 8.sp,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    UrbanChip("3D", false, enabled = state.buildings.isNotEmpty()) { page = 0 }
                    UrbanChip("PLAN", false, enabled = state.buildings.isNotEmpty()) { page = 1 }
                    UrbanChip("CSI MAP", true, enabled = true) { page = 3 }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    BuildingLimitChips(limit, chooseLimit)
                    UrbanChip("SOLO", soloSelected, enabled = selected != null) {
                        soloSelected = !soloSelected
                    }
                }
            }
            // Bottom-left info.
            Column(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 10.dp, end = 150.dp, bottom = 10.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Sky.surface.copy(alpha = 0.86f))
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    "${csiEchoes.size} CSI links · ${state.buildings.size} buildings · drag orbits · pinch zooms",
                    color = Sky.text,
                    fontSize = 9.sp,
                    maxLines = 2,
                )
                if (csiEchoes.isNotEmpty()) {
                    val e = csiEchoes.first()
                    Text(
                        "${e.bssid} · CH ${e.channel} · " +
                            (if (e.fromTof) "ToF" else "RSSI est.") + " ${fmt(e.rangeM)} m" +
                            (e.bearingDeg?.let { " · AoA ${fmt(it)}°" } ?: " · range only"),
                        color = if (e.motion) Sky.warn else Sky.textDim,
                        fontSize = 8.sp,
                        maxLines = 1,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            // Zoom buttons, right beside the slide-out tab.
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 64.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Sky.surface.copy(alpha = 0.95f))
                        .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
                        .clickable { csiZoom = (csiZoom / 1.3f).coerceIn(0.4f, 8f) },
                    contentAlignment = Alignment.Center,
                ) { Text("-", color = Sky.cyan, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Sky.surface.copy(alpha = 0.95f))
                        .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
                        .clickable { csiZoom = (csiZoom * 1.3f).coerceIn(0.4f, 8f) },
                    contentAlignment = Alignment.Center,
                ) { Text("+", color = Sky.cyan, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            }
        }
    } else if (page == 1 && selected != null) {
        // Full-screen floor plan editor: the plan fills the screen, the header floats on top.
        val sel = selected
        val frameObj = remember(sel.id) { LocalFrame(sel.centre.lat, sel.centre.lon) }
        // The real footprint is squared up to the plan grid so walls, doors and windows line up.
        val localFp = remember(sel.id, sel.footprint) {
            planStraightFootprint(sel.footprint.map { frameObj.toLocal(it.lat, it.lon) })
        }
        val fpBounds = remember(sel.id, localFp) { FloorPlanBuilder.boundsOf(localFp) }
        val sketchBounds = remember(fpBounds) {
            Rect2(fpBounds.minX - 1.5f, fpBounds.minY - 1.5f, fpBounds.maxX + 1.5f, fpBounds.maxY + 1.5f)
        }
        val sketch = sketches[sel.id] ?: PlanSketch()
        val lastLine = sketch.lines.lastOrNull {
            it.kind == "wall" || it.kind == "counter" || it.kind == "garage"
        }
        val undoStack = planUndo[sel.id].orEmpty()
        val redoStack = planRedo[sel.id].orEmpty()
        // Saves a new sketch and keeps the old one on the undo stack for this building. It also
        // fixes gaps and overhangs, and writes the plan to disk.
        fun commitSketch(next: PlanSketch) {
            val cur = sketches[sel.id] ?: PlanSketch()
            val fixed = fixPlanSketch(next)
            if (fixed == cur) return
            planUndo = planUndo + (sel.id to (planUndo[sel.id].orEmpty() + cur).takeLast(60))
            if (planRedo[sel.id] != null) planRedo = planRedo - sel.id
            sketches = sketches + (sel.id to fixed)
            planStore.save(sel.id, fixed)
        }
        val updateSketch: (PlanSketch) -> Unit = { next -> commitSketch(next) }
        val doUndo: () -> Unit = {
            val st = planUndo[sel.id].orEmpty()
            if (st.isNotEmpty()) {
                val cur = sketches[sel.id] ?: PlanSketch()
                planUndo = planUndo + (sel.id to st.dropLast(1))
                planRedo = planRedo + (sel.id to (planRedo[sel.id].orEmpty() + cur).takeLast(60))
                sketches = sketches + (sel.id to st.last())
                planStore.save(sel.id, st.last())
                planAnchor = null
                planAnchorWall = null
                planSelIdx = null
                planSelMark = null
                planMsg = ""
            }
        }
        val doRedo: () -> Unit = {
            val st = planRedo[sel.id].orEmpty()
            if (st.isNotEmpty()) {
                val cur = sketches[sel.id] ?: PlanSketch()
                planRedo = planRedo + (sel.id to st.dropLast(1))
                planUndo = planUndo + (sel.id to (planUndo[sel.id].orEmpty() + cur).takeLast(60))
                sketches = sketches + (sel.id to st.last())
                planStore.save(sel.id, st.last())
                planAnchor = null
                planAnchorWall = null
                planSelIdx = null
                planSelMark = null
                planMsg = ""
            }
        }
        // Lengthens or shortens the last wall, counter or garage by 0.25 m steps.
        val adjustLast: (Float) -> Unit = { delta ->
            val cur = sketches[sel.id] ?: PlanSketch()
            val idx = cur.lines.indexOfLast {
                it.kind == "wall" || it.kind == "counter" || it.kind == "garage"
            }
            if (idx >= 0) {
                val ln = cur.lines[idx]
                val d = ln.b - ln.a
                val len = d.length()
                if (len > 1e-4f) {
                    val newLen = max(0.25f, ((len + delta) * 4f).roundToInt() / 4f)
                    val nb = Vec2(ln.a.x + d.x / len * newLen, ln.a.y + d.y / len * newLen)
                    val nextLines = cur.lines.toMutableList().also { it[idx] = ln.copy(b = nb) }
                    commitSketch(cur.copy(lines = nextLines))
                    val anchorNow = planAnchor
                    if (anchorNow != null && anchorNow.distanceTo(ln.b) < 0.01f) planAnchor = nb
                }
            }
        }
        Box(Modifier.fillMaxSize().background(Color(0xFF050A11))) {
            val latestSketch = rememberUpdatedState(sketch)
            val latestTool = rememberUpdatedState(planTool)
            val latestAnchor = rememberUpdatedState(planAnchor)
            val latestAnchorWall = rememberUpdatedState(planAnchorWall)
            val latestParallel = rememberUpdatedState(planParallel)
            val latestRot = rememberUpdatedState(planRot)
            val latestFp = rememberUpdatedState(localFp)
            val latestDraw = rememberUpdatedState(drawPlan)
            val latestOnSketch = rememberUpdatedState<(PlanSketch) -> Unit> { next ->
                commitSketch(next)
            }
            val latestOnAnchor = rememberUpdatedState<(Vec2?) -> Unit> { next -> planAnchor = next }
            val latestOnWall = rememberUpdatedState<(PlanLine?) -> Unit> { next -> planAnchorWall = next }
            val latestOnMsg = rememberUpdatedState<(String) -> Unit> { next -> planMsg = next }
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(sel.id, drawPlan) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var moved = 0f
                            var multi = false
                            var hadTwo = false
                            val viewAtDown = SketchView(
                                sketchBounds, size.width.toFloat(), size.height.toFloat(),
                                planPanX, planPanY, planZoom, planRot,
                            )
                            val downWorld = snapPlanPoint(viewAtDown.toWorld(down.position), 0.25f)
                            // EDIT drag target: 1 = start point, 2 = end point, 3 = whole line, 4 = mark.
                            var editDrag = 0
                            var editIdx = -1
                            var editOrig: PlanLine? = null
                            var editOrigMark: PlanMark? = null
                            var editStart: PlanSketch? = null
                            var editLast: PlanSketch? = null
                            if (latestDraw.value && latestTool.value == "edit") {
                                val grab = 26f * density
                                val markIdx = planSelMark
                                val pickedMark = markIdx?.let { latestSketch.value.marks.getOrNull(it) }
                                val lineIdx = planSelIdx
                                val picked = lineIdx?.let { latestSketch.value.lines.getOrNull(it) }
                                if (markIdx != null && pickedMark != null) {
                                    val mS = viewAtDown.toScreen(pickedMark.at)
                                    val (mw, md) = planFurnitureSizeM(pickedMark.kind)
                                    val mGrab = max(
                                        grab, max(mw, md) * 0.5f * viewAtDown.pxPerM + 10f,
                                    )
                                    if ((down.position - mS).getDistance() <= mGrab) {
                                        editDrag = 4; editIdx = markIdx; editOrigMark = pickedMark
                                        editStart = latestSketch.value
                                    }
                                } else if (lineIdx != null && picked != null) {
                                    val aS = viewAtDown.toScreen(picked.a)
                                    val bS = viewAtDown.toScreen(picked.b)
                                    val body = closestOnPlanSegment(picked.a, picked.b, downWorld)
                                    if ((down.position - aS).getDistance() <= grab) {
                                        editDrag = 1; editIdx = lineIdx; editOrig = picked
                                        editStart = latestSketch.value
                                    } else if ((down.position - bS).getDistance() <= grab) {
                                        editDrag = 2; editIdx = lineIdx; editOrig = picked
                                        editStart = latestSketch.value
                                    } else if (body.distanceTo(downWorld) < 0.35f) {
                                        editDrag = 3; editIdx = lineIdx; editOrig = picked
                                        editStart = latestSketch.value
                                    }
                                }
                            }
                            do {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                if (pressed.size == 1) {
                                    val ch = pressed[0]
                                    val dx = ch.position.x - ch.previousPosition.x
                                    val dy = ch.position.y - ch.previousPosition.y
                                    moved += abs(dx) + abs(dy)
                                    if (moved > viewConfiguration.touchSlop) {
                                        val orig = editOrig
                                        val origMark = editOrigMark
                                        if (editDrag == 4 && origMark != null) {
                                            val viewE = SketchView(
                                                sketchBounds, size.width.toFloat(),
                                                size.height.toFloat(),
                                                planPanX, planPanY, planZoom, planRot,
                                            )
                                            val sn = snapPlanPoint(viewE.toWorld(ch.position), 0.25f)
                                            val pos = if (origMark.kind == "meter") {
                                                planExteriorOutside(
                                                    latestFp.value, sn, 0.3f, 1.0f,
                                                ) ?: origMark.at
                                            } else {
                                                sn
                                            }
                                            val curS = latestSketch.value
                                            if (editIdx in curS.marks.indices) {
                                                val list = curS.marks.toMutableList()
                                                list[editIdx] = origMark.copy(at = pos)
                                                val updated = curS.copy(marks = list)
                                                sketches = sketches + (sel.id to updated)
                                                editLast = updated
                                            }
                                        } else if (editDrag != 0 && orig != null) {
                                            val viewE = SketchView(
                                                sketchBounds, size.width.toFloat(),
                                                size.height.toFloat(),
                                                planPanX, planPanY, planZoom, planRot,
                                            )
                                            val sn = snapPlanPoint(viewE.toWorld(ch.position), 0.25f)
                                            val next = when (editDrag) {
                                                1 -> orig.copy(a = sn)
                                                2 -> orig.copy(b = sn)
                                                else -> {
                                                    val delta = sn - downWorld
                                                    orig.copy(a = orig.a + delta, b = orig.b + delta)
                                                }
                                            }
                                            val curS = latestSketch.value
                                            val baseLines = editStart?.lines ?: curS.lines
                                            if (editIdx in curS.lines.indices) {
                                                val updated = if (orig.kind == "wall") {
                                                    curS.copy(
                                                        lines = rebuildWallWithOpenings(
                                                            baseLines, editIdx, next,
                                                        ),
                                                    )
                                                } else {
                                                    val list = baseLines.toMutableList()
                                                    list[editIdx] = next
                                                    curS.copy(lines = list)
                                                }
                                                sketches = sketches + (sel.id to updated)
                                                editLast = updated
                                            }
                                        } else {
                                            planPanX += dx
                                            planPanY += dy
                                        }
                                    }
                                    ch.consume()
                                    hadTwo = false
                                } else {
                                    multi = true
                                    val a = pressed[0]
                                    val b = pressed[1]
                                    val curD = (a.position - b.position).getDistance()
                                    val prevD = (a.previousPosition - b.previousPosition).getDistance()
                                    if (!hadTwo) {
                                        hadTwo = true
                                    } else {
                                        if (prevD > 1f && curD > 1f) {
                                            planZoom = (planZoom * (curD / prevD)).coerceIn(0.3f, 20f)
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
                            // An edit drag is one undo step, not one step per touch move.
                            val dragStart = editStart
                            val dragLast = editLast
                            if (editDrag != 0 && dragStart != null && dragLast != null &&
                                dragLast != dragStart
                            ) {
                                val fixedLast = fixPlanSketch(dragLast)
                                sketches = sketches + (sel.id to fixedLast)
                                val u = (planUndo[sel.id].orEmpty() + dragStart).takeLast(60)
                                planUndo = planUndo + (sel.id to u)
                                if (planRedo[sel.id] != null) planRedo = planRedo - sel.id
                                planStore.save(sel.id, fixedLast)
                            }
                            // A tap places a point or picks a line with EDIT. Drags move the view.
                            if (!multi && moved <= viewConfiguration.touchSlop && latestDraw.value) {
                                val view = SketchView(
                                    sketchBounds, size.width.toFloat(), size.height.toFloat(),
                                    planPanX, planPanY, planZoom, latestRot.value,
                                )
                                val raw = view.toWorld(down.position)
                                val pt = snapPlanPoint(raw, 0.25f)
                                val cur = latestSketch.value
                                val tool = latestTool.value
                                when (tool) {
                                    "edit" -> {
                                        var lineIdx = planLineNear(cur.lines, pt, 0.4f)
                                        var markIdx: Int? = null
                                        for ((i, m) in cur.marks.withIndex()) {
                                            if (planMarkTouches(m, pt, 0.2f)) {
                                                markIdx = i
                                                break
                                            }
                                        }
                                        if (lineIdx != null && markIdx != null) {
                                            val ln = cur.lines[lineIdx]
                                            val ld = closestOnPlanSegment(ln.a, ln.b, pt)
                                                .distanceTo(pt)
                                            val md = cur.marks[markIdx].at.distanceTo(pt)
                                            if (md < ld) lineIdx = null else markIdx = null
                                        }
                                        planSelIdx = lineIdx
                                        planSelMark = markIdx
                                        planMsg = when {
                                            lineIdx != null ->
                                                "Drag an end to reshape it, or drag the line to move it. DEL removes it."
                                            markIdx != null &&
                                                planMarkRotatable(cur.marks[markIdx].kind) ->
                                                "Drag to move it. TURN turns it 90 degrees. DEL removes it."
                                            markIdx != null ->
                                                "Drag the sink, furniture or meter to move it. DEL removes it."
                                            else ->
                                                "EDIT: tap a wall, door, window, counter, garage, sink, furniture or meter to pick it."
                                        }
                                    }
                                    "sink", "fridge", "couch", "table", "toilet", "bathtub", "bed" ->
                                        latestOnSketch.value(
                                            cur.copy(marks = cur.marks + PlanMark(pt, tool)),
                                        )
                                    "meter" -> {
                                        val outside = planExteriorOutside(
                                            latestFp.value, pt, 0.3f, 0.9f,
                                        )
                                        if (outside != null) {
                                            latestOnSketch.value(
                                                cur.copy(marks = cur.marks + PlanMark(outside, "meter")),
                                            )
                                            latestOnMsg.value("")
                                        } else {
                                            latestOnMsg.value(
                                                "No outside wall near that point. The electric meter snaps to the outer wall of the building.",
                                            )
                                        }
                                    }
                                    "door", "window", "porch", "steps" -> {
                                        val anchor = latestAnchor.value
                                        val wall = latestAnchorWall.value
                                        if (anchor == null) {
                                            val drawn = planWallNear(cur.lines, pt, 0.75f)
                                            val ext = planExteriorNear(latestFp.value, pt, 0.75f)
                                            val hit = when {
                                                drawn != null && ext != null -> {
                                                    val dd = closestOnPlanSegment(drawn.a, drawn.b, pt)
                                                        .distanceTo(pt)
                                                    val de = closestOnPlanSegment(ext.a, ext.b, pt)
                                                        .distanceTo(pt)
                                                    if (dd <= de) drawn else ext
                                                }
                                                drawn != null -> drawn
                                                else -> ext
                                            }
                                            if (hit != null) {
                                                latestOnAnchor.value(
                                                    closestOnPlanSegment(hit.a, hit.b, pt),
                                                )
                                                latestOnWall.value(hit)
                                                latestOnMsg.value("")
                                            } else {
                                                latestOnMsg.value(
                                                    if (tool == "door" || tool == "window") {
                                                        "DOOR and WINDOW snap to a drawn wall or the exterior wall line. Tap two points on it."
                                                    } else {
                                                        "${tool.uppercase()} snaps to a drawn wall or the exterior wall line. Tap two points on it."
                                                    },
                                                )
                                            }
                                        } else if (wall != null) {
                                            val end = projectOntoPlanWall(wall, raw)
                                            if (anchor.distanceTo(end) > 0.1f) {
                                                latestOnSketch.value(
                                                    cur.copy(lines = cur.lines + PlanLine(anchor, end, tool)),
                                                )
                                                latestOnAnchor.value(null)
                                                latestOnWall.value(null)
                                                latestOnMsg.value("")
                                            }
                                        }
                                    }
                                    "cut" -> {
                                        val anchor = latestAnchor.value
                                        val wall = latestAnchorWall.value
                                        if (anchor == null) {
                                            val hit = planWallNear(cur.lines, pt, 0.75f)
                                            if (hit != null) {
                                                latestOnAnchor.value(
                                                    closestOnPlanSegment(hit.a, hit.b, pt),
                                                )
                                                latestOnWall.value(hit)
                                                latestOnMsg.value(
                                                    "CUT: tap the other end of the section to remove.",
                                                )
                                            } else {
                                                latestOnMsg.value(
                                                    "CUT: tap a drawn wall first, then tap the other end of the section to remove.",
                                                )
                                            }
                                        } else if (wall != null) {
                                            val idx = cur.lines.indexOf(wall)
                                            val end = projectOntoPlanWall(wall, raw)
                                            if (anchor.distanceTo(end) > 0.1f) {
                                                val nextLines = cutPlanWallSection(
                                                    cur.lines, idx, anchor, end,
                                                )
                                                latestOnSketch.value(cur.copy(lines = nextLines))
                                                latestOnAnchor.value(null)
                                                latestOnWall.value(null)
                                                latestOnMsg.value(
                                                    "Wall section removed. UNDO restores it.",
                                                )
                                            }
                                        }
                                    }
                                    else -> {
                                        val anchor = latestAnchor.value
                                        if (anchor == null) {
                                            latestOnAnchor.value(pt)
                                            latestOnWall.value(null)
                                        } else {
                                            val target = if (latestParallel.value) {
                                                snapPlanParallel(anchor, pt, latestFp.value, 0.25f)
                                            } else {
                                                pt
                                            }
                                            if (anchor.distanceTo(target) > 0.05f) {
                                                latestOnSketch.value(
                                                    cur.copy(lines = cur.lines + PlanLine(anchor, target, tool)),
                                                )
                                                // A wall of two points starts a new wall from its end.
                                                latestOnAnchor.value(if (tool == "wall") target else null)
                                                latestOnMsg.value("")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
            ) {
                PlanSketchCanvas(
                    sketchBounds, localFp, sketch,
                    planAnchor, planPanX, planPanY, planZoom, planRot,
                    Modifier.fillMaxSize(), planSelIdx, planSelMark,
                )
            }
            // Small rounded header card for the plan tools, same shape as the other tabs.
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, top = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Sky.surface.copy(alpha = 0.94f))
                    .border(1.dp, Sky.outline, RoundedCornerShape(10.dp))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("PLAN", style = SkywardThemeLabel(), color = Sky.text, fontSize = 9.sp)
                    Text(
                        sel.name.ifBlank { sel.id },
                        color = Sky.textDim,
                        fontSize = 7.sp,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    PlanChip("3D", false, enabled = true) { page = 0 }
                    PlanChip("PLAN", true, enabled = true) { }
                    PlanChip("CSI MAP", false, enabled = true) { page = 3 }
                    PlanChip("ROTATE", false, enabled = true) { planRot = (planRot + 90f) % 360f }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlanChip("FIT", false, enabled = true) {
                        planPanX = 0f
                        planPanY = 0f
                        planZoom = 1f
                    }
                    PlanChip("DRAW", drawPlan, enabled = true) {
                        drawPlan = !drawPlan
                        planAnchor = null
                        planAnchorWall = null
                        planSelIdx = null
                        planSelMark = null
                        planMsg = ""
                        planPanX = 0f
                        planPanY = 0f
                        planZoom = 1f
                    }
                    PlanChip("-", false, enabled = true) {
                        planZoom = (planZoom / 1.3f).coerceIn(0.3f, 20f)
                    }
                    PlanChip("+", false, enabled = true) {
                        planZoom = (planZoom * 1.3f).coerceIn(0.3f, 20f)
                    }
                    PlanChip("UNDO", false, enabled = undoStack.isNotEmpty()) { doUndo() }
                    PlanChip("REDO", false, enabled = redoStack.isNotEmpty()) { doRedo() }
                    PlanChip("SAVE", false, enabled = true) {
                        if (planStore.save(sel.id, sketch)) {
                            planMsg = if (sketch.isEmpty) {
                                "Saved plan removed."
                            } else {
                                "Plan saved. Open 3D to see it over the building."
                            }
                        } else {
                            planMsg = "Could not save the plan. Check the free space and try again."
                        }
                    }
                    if (drawPlan) {
                        PlanChip("CLEAR", false, enabled = !sketch.isEmpty) {
                            updateSketch(PlanSketch())
                            planStore.save(sel.id, PlanSketch())
                            planAnchor = null
                            planAnchorWall = null
                            planSelIdx = null
                            planSelMark = null
                            planMsg = ""
                        }
                        PlanChip("PARALLEL", planParallel, enabled = true) {
                            planParallel = !planParallel
                        }
                    }
                }
                if (drawPlan) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for ((key, label) in listOf(
                            "wall" to "WALL", "door" to "DOOR", "window" to "WINDOW",
                            "counter" to "COUNTER", "sink" to "SINK", "fridge" to "FRIDGE",
                            "couch" to "COUCH", "table" to "TABLE", "toilet" to "TOILET",
                            "bathtub" to "BATHTUB", "bed" to "BED", "garage" to "GARAGE",
                            "porch" to "PORCH", "steps" to "STEPS", "truss" to "TRUSS",
                            "cut" to "CUT", "meter" to "METER", "edit" to "EDIT",
                        )) {
                            PlanChip(label, planTool == key, enabled = true) {
                                planTool = key
                                planAnchor = null
                                planAnchorWall = null
                                planSelIdx = null
                                planSelMark = null
                                planMsg = ""
                            }
                        }
                        PlanChip("END", false, enabled = planAnchor != null) {
                            planAnchor = null
                            planAnchorWall = null
                        }
                        val selMark = planSelMark?.let { sketch.marks.getOrNull(it) }
                        PlanChip(
                            "TURN",
                            false,
                            enabled = selMark != null && planMarkRotatable(selMark.kind),
                        ) {
                            val mi = planSelMark
                            val m = mi?.let { sketch.marks.getOrNull(it) }
                            if (mi != null && m != null) {
                                val list = sketch.marks.toMutableList()
                                list[mi] = m.copy(rotDeg = (m.rotDeg + 90f) % 360f)
                                updateSketch(sketch.copy(marks = list))
                                planMsg = "Turned 90 degrees. TURN again for more. SAVE keeps the plan."
                            }
                        }
                        PlanChip(
                            "DEL",
                            false,
                            enabled = planSelIdx != null || planSelMark != null,
                        ) {
                            val li = planSelIdx
                            val mi = planSelMark
                            if (li != null && li in sketch.lines.indices) {
                                updateSketch(
                                    sketch.copy(
                                        lines = sketch.lines.filterIndexed { i, _ -> i != li },
                                    ),
                                )
                            } else if (mi != null && mi in sketch.marks.indices) {
                                updateSketch(
                                    sketch.copy(
                                        marks = sketch.marks.filterIndexed { i, _ -> i != mi },
                                    ),
                                )
                            }
                            planSelIdx = null
                            planSelMark = null
                            planMsg = ""
                        }
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val labelCol = Sky.textDim
                        val valueCol = Sky.text
                        val maxFloorSteps = (PLAN_FLOOR_MAX_M / PLAN_FLOOR_STEP_M).roundToInt()
                        val floorSteps = (sketch.floorZ / PLAN_FLOOR_STEP_M).roundToInt()
                        Text("FLOOR", color = labelCol, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace)
                        PlanChip("-", false, enabled = floorSteps > 0) {
                            val next = max(0, floorSteps - 1) * PLAN_FLOOR_STEP_M
                            updateSketch(sketch.copy(floorZ = next))
                        }
                        Text(
                            String.format(java.util.Locale.US, "%.2f ft", sketch.floorZ / PLAN_FOOT_M),
                            color = valueCol,
                            fontSize = 8.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        PlanChip("+", false, enabled = floorSteps < maxFloorSteps) {
                            val next = min(maxFloorSteps, floorSteps + 1) * PLAN_FLOOR_STEP_M
                            updateSketch(sketch.copy(floorZ = next))
                        }
                        Text("  FRAME", color = labelCol, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace)
                        for ((key, label) in listOf(
                            "wood" to "WOOD", "brick" to "BRICK", "trailer" to "TRAILER",
                        )) {
                            PlanChip(label, sketch.wallType == key, enabled = true) {
                                updateSketch(sketch.copy(wallType = key))
                            }
                        }
                        PlanChip("1 STORY", sketch.stories <= 1, enabled = true) {
                            updateSketch(sketch.copy(stories = 1))
                        }
                        PlanChip("2 STORY", sketch.stories >= 2, enabled = true) {
                            updateSketch(sketch.copy(stories = 2))
                        }
                        Text("  ROOF", color = labelCol, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace)
                        val roofPitch = sketch.roofPitchDeg
                        PlanChip("-", false, enabled = roofPitch > 0.5f) {
                            updateSketch(sketch.copy(roofPitchDeg = max(0f, roofPitch - 5f)))
                        }
                        Text(
                            if (roofPitch < 0.5f) "FLAT" else String.format(
                                java.util.Locale.US, "%.0f\u00b0", roofPitch,
                            ),
                            color = valueCol,
                            fontSize = 8.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        PlanChip("+", false, enabled = roofPitch < PLAN_ROOF_MAX_DEG - 0.5f) {
                            updateSketch(
                                sketch.copy(roofPitchDeg = min(PLAN_ROOF_MAX_DEG, roofPitch + 5f)),
                            )
                        }
                        if (lastLine != null) {
                            Text(
                                String.format(
                                    java.util.Locale.US, "  LEN %.2f m",
                                    lastLine.a.distanceTo(lastLine.b),
                                ),
                                color = valueCol,
                                fontSize = 8.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                            PlanChip("- 0.25", false, enabled = true) { adjustLast(-0.25f) }
                            PlanChip("+ 0.25", false, enabled = true) { adjustLast(0.25f) }
                        }
                    }
                }
            }
            // Bottom hint card over the plan.
            Text(
                planMsg.ifBlank {
                    if (drawPlan) {
                        "The exterior is squared to the grid, so walls, doors and windows line up " +
                            "and stick to the walls. WALL starts a new wall from the last point; END " +
                            "stops it. CUT takes two taps on a wall and removes that section. TRUSS " +
                            "draws a roof truss; pick it with EDIT and tap DEL to remove it. FRIDGE, " +
                            "COUCH, TABLE, TOILET, BATHTUB and BED place furniture. Pick the COUCH, " +
                            "BATHTUB or BED with EDIT, then tap TURN to turn it 90 degrees. The " +
                            "electric METER snaps to the outside of the building. PORCH and STEPS " +
                            "snap to a wall or the exterior line. SAVE writes the plan to disk and 3D " +
                            "shows it. UNDO and REDO step through changes."
                    } else {
                        "FIT resets the view. DRAW starts the tools. SAVE keeps the plan and 3D " +
                            "shows it. ROTATE turns the plan 90 degrees. Drag moves the view, pinch zooms."
                    }
                },
                color = if (planMsg.isNotBlank()) Sky.warn else Sky.textDim,
                fontSize = 8.sp,
                lineHeight = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Sky.surface.copy(alpha = 0.88f))
                    .border(1.dp, Sky.outline, RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
    } else if (page == 0 && scene != null) {
        // Full-screen 3D viewer: the canvas covers the whole screen, controls float over it.
        val active = scene
        val pickView = rememberUpdatedState(PickView(active, yaw, pitch, zoom, panE, panN, density))
        var pickerOpen by remember { mutableStateOf(false) }
        var tileBusy by remember { mutableStateOf(false) }
        var tileMsg by remember { mutableStateOf<String?>(null) }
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
                )
            }
            // Rounded header card, same shape as the other tabs.
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, top = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Sky.surface.copy(alpha = 0.94f))
                    .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("3D URBAN SCANNER", style = SkywardThemeLabel(), color = Sky.text, fontSize = 10.sp)
                if (versionName.isNotEmpty()) {
                    Text("v$versionName", color = Sky.textDim, fontSize = 8.sp, fontFamily = FontFamily.Monospace)
                }
                val barStatus = when {
                    tileBusy -> tileMsg ?: "Saving tiles..."
                    tileMsg != null -> tileMsg!!
                    customSpot != null -> "MAP SPOT · " + state.status
                    else -> state.status
                }
                Text(
                    barStatus,
                    color = if (state.loading || tileBusy) Sky.cyan else Sky.textDim,
                    fontSize = 8.sp,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                UrbanChip("3D", true, enabled = true) { }
                UrbanChip("PLAN", false, enabled = state.buildings.isNotEmpty()) { page = 1 }
                UrbanChip("CSI MAP", false, enabled = true) { page = 3 }
                UrbanChip(
                    if (state.loading) "..." else "SCAN",
                    active = true,
                    enabled = site != null && !state.loading && !settings.offlineMode,
                ) { scan() }
                UrbanChip(
                    if (tileBusy) "..." else "TILES",
                    false,
                    enabled = !tileBusy && !settings.offlineMode && site != null,
                ) {
                    val spot = selected?.centre ?: site
                    if (spot != null) {
                        tileBusy = true
                        tileMsg = "Saving tiles 0/0"
                        c.scope.launch {
                            val saved = c.tileStore.downloadArea(
                                settings.tileSource,
                                spot.lat,
                                spot.lon,
                                maxZoom = 18,
                                radiusKm = 0.5,
                                cap = 120,
                            ) { done, total ->
                                tileMsg = "Saving tiles $done/$total"
                            }
                            tileMsg = "Tiles saved: $saved"
                            tileBusy = false
                        }
                    }
                }
                if (customSpot != null) {
                    UrbanChip("GPS", false, enabled = observer != null) {
                        customSpot = null
                        val o = observer
                        if (o != null && !settings.offlineMode) {
                            c.scope.launch { c.urban.refresh(o, force = true, limit = limit) }
                        }
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BuildingLimitChips(limit, chooseLimit)
                UrbanChip("SOLO", soloSelected, enabled = selected != null) {
                    soloSelected = !soloSelected
                }
            }
            }
            // Compact selected-building line at the bottom left.
            if (selected != null) {
                val selModel = active.buildings.firstOrNull { it.selected }?.indoor
                val indoorLine = when {
                    indoorState.loading -> indoorState.status
                    indoorState.buildingId == selected.id && indoorState.status.isNotEmpty() ->
                        indoorState.status
                    selModel != null && (!selModel.isEmpty || selModel.parking.isNotEmpty()) ->
                        "${selModel.rooms.size} rooms · ${selModel.stairs.size} stairs · " +
                            "${selModel.doors.size} doors · ${selModel.doors.count { it.exit }} exits"
                    else -> "No mapped indoor data"
                }
                Text(
                    (selected.name.ifBlank { selected.id }) + " · " + indoorLine,
                    color = Sky.text,
                    fontSize = 9.sp,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 10.dp, bottom = 10.dp, end = 150.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Sky.surface.copy(alpha = 0.86f))
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                )
            }
            // BUILDINGS button, right beside the slide-out tab.
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 64.dp, bottom = 10.dp)
                    .height(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Sky.surface.copy(alpha = 0.95f))
                    .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
                    .clickable { pickerOpen = !pickerOpen }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (pickerOpen) "HIDE" else "BUILDINGS",
                    style = SkywardThemeLabel(),
                    color = Sky.cyan,
                    fontSize = 9.sp,
                )
            }
            if (pickerOpen && selected != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 62.dp)
                        .heightIn(max = 200.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Sky.surface.copy(alpha = 0.94f))
                        .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(8.dp),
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
                BuildingLimitChips(limit, chooseLimit)
                UrbanChip("SOLO", soloSelected, enabled = selected != null) {
                    soloSelected = !soloSelected
                }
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
                            c.scope.launch { c.urban.refresh(o, force = true, limit = limit) }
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
    val lines: List<List<Vec2>>,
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
    val sketch: PlanSketch? = null,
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

private fun clipSegmentToCircle(a: Vec2, b: Vec2, r: Float): Pair<Vec2, Vec2>? {
    val ab = b - a
    val qa = ab.x * ab.x + ab.y * ab.y
    val c = a.x * a.x + a.y * a.y - r * r
    if (qa < 1e-6f) return if (c <= 0f) a to b else null
    val qb = 2f * (a.x * ab.x + a.y * ab.y)
    val disc = qb * qb - 4f * qa * c
    if (disc < 0f) return null
    val sq = sqrt(disc)
    val t0 = ((-qb - sq) / (2f * qa)).coerceIn(0f, 1f)
    val t1 = ((-qb + sq) / (2f * qa)).coerceIn(0f, 1f)
    if (t0 >= t1) return null
    return Vec2(a.x + ab.x * t0, a.y + ab.y * t0) to Vec2(a.x + ab.x * t1, a.y + ab.y * t1)
}

private fun closestPoint(a: Vec2, b: Vec2, p: Vec2): Vec2 {
    val ab = b - a
    val len2 = ab.x * ab.x + ab.y * ab.y
    if (len2 < 1e-9f) return a
    val t = (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / len2).coerceIn(0f, 1f)
    return a + ab * t
}

// ---- Tap picking -------------------------------------------------------------------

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
    var fitR = 0f
    for (rb in scene.buildings) {
        for (p in rb.mesh.footprint) {
            fitR = max(fitR, kotlin.math.hypot(p.x - panE, p.y - panN))
        }
    }
    val baseDist = (extent * 2.2f + 18f).coerceIn(30f, 520f)
    val dist = max(baseDist, fitR * 1.35f + 25f) / zoom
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
            CsiEnvironmentCanvas(
                origin, buildings, echoes, selectedId,
                modifier = Modifier.fillMaxWidth().height(360.dp),
            )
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
    yawDeg: Float = 35f,
    pitchDeg: Float = 32f,
    zoom: Float = 1f,
    modifier: Modifier = Modifier,
    streets: List<Street> = emptyList(),
    indoor: IndoorMap? = null,
    sketch: PlanSketch? = null,
) {
    Canvas(modifier) {
      try {
        val w = size.width
        val h = size.height
        drawRect(Color(0xFF07111B), Offset.Zero, size = size)
        if (origin == null) {
            drawCircle(Sky.cyan.copy(alpha = 0.10f), min(w, h) / 3f, Offset(w / 2f, h / 2f), style = Stroke(width = 1f))
            return@Canvas
        }

        val frame = LocalFrame(origin.lat, origin.lon)
        val local = buildings.map { b ->
            Triple(
                b,
                b.footprint.map { frame.toLocal(it) },
                b.heightM.toFloat().coerceIn(3f, 220f),
            )
        }
        var extent = 15f
        for ((_, poly, _) in local) {
            for (p in poly) extent = maxOf(extent, abs(p.x) * 1.15f, abs(p.y) * 1.15f)
        }
        for (e in echoes) extent = maxOf(extent, e.rangeM * 1.15f)
        val half = extent.coerceIn(30f, 320f)

        // Simple perspective camera that orbits the origin.
        val yaw = Math.toRadians(yawDeg.toDouble())
        val pitch = Math.toRadians(pitchDeg.toDouble())
        val d = (half * 1.8f + 25f) / zoom.coerceIn(0.3f, 8f)
        val targetZ = 6f
        val target = Vec3(0f, 0f, targetZ)
        val cam = Vec3(
            (cos(pitch) * cos(yaw) * d).toFloat(),
            (cos(pitch) * sin(yaw) * d).toFloat(),
            targetZ + (sin(pitch) * d).toFloat(),
        )
        val fwd = normalize(target - cam)
        val right = normalize(cross(fwd, Vec3(0f, 0f, 1f)))
        val up = cross(right, fwd)
        val focal = min(w, h) * 1.15f

        fun project(v: Vec3): Offset? {
            val rel = v - cam
            val dz = dot(rel, fwd)
            if (dz <= 1f) return null
            return Offset(
                w / 2f + dot(rel, right) / dz * focal,
                h / 2f - dot(rel, up) / dz * focal,
            )
        }
        fun seg(a: Vec3, b: Vec3, col: Color, width: Float = 1f) {
            val pa = project(a) ?: return
            val pb = project(b) ?: return
            drawLine(col, pa, pb, strokeWidth = width)
        }
        fun groundCircle(radius: Float, col: Color, width: Float = 1f, z: Float = 0f) {
            val n = 48
            var prev = Vec3(radius, 0f, z)
            for (i in 1..n) {
                val a = Math.PI * 2.0 * i / n
                val cur = Vec3((cos(a) * radius).toFloat(), (sin(a) * radius).toFloat(), z)
                seg(prev, cur, col, width)
                prev = cur
            }
        }

        fun shade(c: Color, k: Float): Color = Color(
            red = (c.red * k).coerceIn(0f, 1f),
            green = (c.green * k).coerceIn(0f, 1f),
            blue = (c.blue * k).coerceIn(0f, 1f),
            alpha = c.alpha,
        )
        fun facePath(pts: List<Vec3>): List<Offset>? {
            val out = ArrayList<Offset>(pts.size)
            for (v in pts) out.add(project(v) ?: return null)
            return out
        }
        fun fillFace(pts: List<Vec3>, fill: Color, edge: Color, width: Float) {
            val p = facePath(pts) ?: return
            if (p.size < 3) return
            val path = Path()
            path.moveTo(p[0].x, p[0].y)
            for (i in 1 until p.size) path.lineTo(p[i].x, p[i].y)
            path.close()
            drawPath(path, fill)
            drawPath(path, edge, style = Stroke(width))
        }

        // Ground grid and range circles around the observer.
        val step = if (half > 100f) 40f else 12f
        val gridR = half * 1.5f
        var g = -gridR
        while (g <= gridR) {
            seg(Vec3(g, -gridR, 0f), Vec3(g, gridR, 0f), Color(0xFF0C2338), 1f)
            seg(Vec3(-gridR, g, 0f), Vec3(gridR, g, 0f), Color(0xFF0C2338), 1f)
            g += step
        }
        for (i in 1..4) {
            groundCircle(half * i / 4f, Sky.cyan.copy(alpha = 0.14f), 1f, 0.03f)
        }

        // Named streets on the ground, clipped to the map circle.
        val streetCol = Color(0xFF8FA3B8)
        val streetLabels = ArrayList<Pair<Vec2, String>>()
        for (st in streets) {
            val width = when (st.kind) {
                "motorway", "trunk", "primary",
                "motorway_link", "trunk_link", "primary_link" -> 4.4f
                "secondary", "tertiary", "secondary_link", "tertiary_link" -> 3.2f
                else -> 2.3f
            }
            val pts = st.points.map { frame.toLocal(it.lat, it.lon) }
            var bestLen = 0f
            var mid: Vec2? = null
            for (i in 0 until pts.size - 1) {
                val clipped = clipSegmentToCircle(pts[i], pts[i + 1], half) ?: continue
                val (a, b) = clipped
                seg(Vec3(a.x, a.y, 0.04f), Vec3(b.x, b.y, 0.04f), streetCol.copy(alpha = 0.85f), width)
                val len = a.distanceTo(b)
                if (len > bestLen) {
                    bestLen = len
                    mid = Vec2((a.x + b.x) / 2f, (a.y + b.y) / 2f)
                }
            }
            val m = mid
            if (m != null && bestLen >= 4f) streetLabels.add(m to st.name)
        }

        // Buildings as solid shaded prisms with hidden walls culled, far to near.
        val ordered = local.filter { it.first.id == selectedId } +
            local.filter { it.first.id != selectedId }.sortedByDescending { bld ->
                val n0 = max(1, bld.second.size)
                val cx = bld.second.sumOf { it.x.toDouble() } / n0
                val cy = bld.second.sumOf { it.y.toDouble() } / n0
                kotlin.math.hypot(cx - cam.x, cy - cam.y)
            }
        for ((b, poly, height) in ordered) {
            if (poly.size < 3) continue
            // Flat ground plane: the viewer draws no terrain surface, so no vertical offset.
            val baseZ = 0f
            val topZ = baseZ + height
            val selected = b.id == selectedId
            if (selected) {
                // Selected building: green hologram wireframe, like a cutaway. Real mapped
                // indoor rooms, stairs and doors come from OpenStreetMap; nothing is simulated.
                val holo = Color(0xFF35F2A0)
                val amber = Color(0xFFFFC857)
                val n = poly.size
                for (i in 0 until n) {
                    val a = poly[i]
                    val c = poly[(i + 1) % n]
                    seg(Vec3(a.x, a.y, baseZ), Vec3(c.x, c.y, baseZ), holo.copy(alpha = 0.7f), 1.1f)
                    seg(Vec3(a.x, a.y, topZ), Vec3(c.x, c.y, topZ), holo.copy(alpha = 0.95f), 1.5f)
                    seg(Vec3(a.x, a.y, baseZ), Vec3(a.x, a.y, topZ), holo.copy(alpha = 0.35f), 1f)
                }
                val map = indoor?.takeIf { it.buildingId == b.id }
                if (map != null && (!map.isEmpty || map.parking.isNotEmpty())) {
                    val c0 = frame.toLocal(b.centre.lat, b.centre.lon)
                    fun world(p: Vec2) = Vec2(c0.x + p.x, c0.y + p.y)
                    val span = (map.maxLevel - map.minLevel + 1).coerceAtLeast(1)
                    val fh = height / span
                    fun lz(level: Int) = baseZ + (level - map.minLevel) * fh
                    fun contour(points: List<Vec2>, z: Float, fill: Color, edge: Color, width: Float): List<Vec2>? {
                        if (points.size < 3) return null
                        val pts = ArrayList<Offset>(points.size)
                        for (p in points) {
                            val o = project(Vec3(p.x, p.y, z)) ?: return null
                            pts.add(o)
                        }
                        val path = Path()
                        path.moveTo(pts[0].x, pts[0].y)
                        for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
                        path.close()
                        drawPath(path, fill)
                        drawPath(path, edge, style = Stroke(width))
                        return points
                    }
                    for (lot in map.parking) {
                        contour(lot.map { world(it) }, baseZ + 0.04f, holo.copy(alpha = 0.04f), holo.copy(alpha = 0.45f), 1.2f)
                    }
                    for (r in map.rooms) {
                        val pts = r.poly.map { world(it) }
                        val z = lz(r.level)
                        val drawn = contour(
                            pts, z,
                            holo.copy(alpha = if (r.kind == "corridor") 0.03f else 0.07f),
                            holo.copy(alpha = 0.85f), 1.2f,
                        )
                        if (drawn != null) {
                            for (p in drawn) {
                                seg(Vec3(p.x, p.y, z), Vec3(p.x, p.y, z + fh * 0.9f), holo.copy(alpha = 0.16f), 1f)
                            }
                        }
                    }
                    for (st in map.stairs) {
                        val pts = st.poly.map { world(it) }
                        val z0 = lz(st.level)
                        val z1 = z0 + fh
                        val drawn = contour(pts, z0, amber.copy(alpha = 0.18f), amber.copy(alpha = 0.95f), 1.8f)
                        if (drawn != null) {
                            val m = drawn.size
                            for (i in 0 until m) {
                                val a = drawn[i]
                                val c = drawn[(i + 1) % m]
                                seg(Vec3(a.x, a.y, z1), Vec3(c.x, c.y, z1), amber.copy(alpha = 0.75f), 1.4f)
                                seg(Vec3(a.x, a.y, z0), Vec3(a.x, a.y, z1), amber.copy(alpha = 0.55f), 1.4f)
                            }
                        }
                    }
                    for (d in map.doors) {
                        val p = world(d.at)
                        val z = lz(d.level)
                        val col = if (d.exit || d.exterior) amber else holo
                        seg(Vec3(p.x, p.y, z), Vec3(p.x, p.y, z + 2.1f), col, 1.8f)
                        project(Vec3(p.x, p.y, z))?.let { drawCircle(col, 3f, it) }
                    }
                }
                // User-drawn plan sketch, extruded in the selected building frame.
                if (sketch != null && !sketch.isEmpty) {
                    val c0 = frame.toLocal(b.centre.lat, b.centre.lon)
                    fun world(p: Vec2) = Vec2(c0.x + p.x, c0.y + p.y)
                    val cyan = Color(0xFF9BEFFF)
                    val tan = Color(0xFFE8B86D)
                    fun slab(a: Vec2, c: Vec2, z0: Float, z1: Float, fill: Color, edge: Color) {
                        fillFace(
                            listOf(Vec3(a.x, a.y, z0), Vec3(c.x, c.y, z0), Vec3(c.x, c.y, z1), Vec3(a.x, a.y, z1)),
                            fill, edge, 1.5f,
                        )
                    }
                    for (ln in sketch.lines) {
                        val a = world(ln.a)
                        val c = world(ln.b)
                        when (ln.kind) {
                            "door" -> slab(a, c, baseZ, min(topZ, baseZ + 2.1f), amber.copy(alpha = 0.28f), amber)
                            "window" -> {
                                val z0 = min(topZ, baseZ + height * 0.35f)
                                slab(a, c, z0, min(topZ, z0 + 1.2f), cyan.copy(alpha = 0.25f), cyan)
                            }
                            "counter" -> slab(a, c, baseZ, min(topZ, baseZ + 0.9f), tan.copy(alpha = 0.30f), tan)
                            else -> slab(a, c, baseZ, topZ, holo.copy(alpha = 0.12f), holo.copy(alpha = 0.9f))
                        }
                    }
                    for (m in sketch.marks) {
                        if (m.kind == "sink") {
                            val p = world(m.at)
                            val z1 = min(topZ, baseZ + 0.85f)
                            val d = 0.25f
                            val q = listOf(
                                Vec2(p.x - d, p.y - d), Vec2(p.x + d, p.y - d),
                                Vec2(p.x + d, p.y + d), Vec2(p.x - d, p.y + d),
                            )
                            fillFace(q.map { Vec3(it.x, it.y, z1) }, cyan.copy(alpha = 0.35f), cyan, 1.4f)
                            for (pt in q) seg(Vec3(pt.x, pt.y, baseZ), Vec3(pt.x, pt.y, z1), cyan, 1.1f)
                        }
                    }
                }
                continue
            }
            val baseCol = kindColor(b.kind)
            val n = poly.size
            var area2 = 0.0
            for (i in 0 until n) {
                val a = poly[i]
                val c = poly[(i + 1) % n]
                area2 += a.x.toDouble() * c.y - c.x.toDouble() * a.y
            }
            val ccw = area2 >= 0.0
            for (i in 0 until n) {
                val a = poly[i]
                val c = poly[(i + 1) % n]
                val dx = c.x - a.x
                val dy = c.y - a.y
                if (dx * dx + dy * dy < 1e-6f) continue
                val nx = if (ccw) dy else -dy
                val ny = if (ccw) -dx else dx
                val mx = (a.x + c.x) / 2f
                val my = (a.y + c.y) / 2f
                if (nx * (cam.x - mx) + ny * (cam.y - my) <= 0f) continue
                val nl = kotlin.math.sqrt(nx * nx + ny * ny).coerceAtLeast(1e-5f)
                val ux = nx / nl
                val uy = ny / nl
                val lum = (0.68f + 0.32f * (ux * -0.55f + uy * 0.83f)).coerceIn(0.45f, 1.05f)
                val fill = shade(baseCol, if (selected) lum * 1.12f else lum)
                fillFace(
                    listOf(
                        Vec3(a.x, a.y, baseZ), Vec3(c.x, c.y, baseZ),
                        Vec3(c.x, c.y, topZ), Vec3(a.x, a.y, topZ),
                    ),
                    fill,
                    if (selected) Sky.text else shade(baseCol, 1.25f).copy(alpha = 0.9f),
                    if (selected) 1.8f else 1.1f,
                )
            }
            if (cam.z > topZ) {
                fillFace(
                    poly.map { Vec3(it.x, it.y, topZ) },
                    shade(baseCol, if (selected) 1.25f else 1.05f),
                    if (selected) Sky.text else shade(baseCol, 1.35f),
                    if (selected) 2.4f else 1.3f,
                )
            }
        }

        // Street names above the buildings.
        if (streetLabels.isNotEmpty()) {
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                textSize = 10f * density
                color = android.graphics.Color.argb(235, 180, 196, 212)
                setShadowLayer(2.5f * density, 0f, 0f, android.graphics.Color.BLACK)
            }
            for ((m, name) in streetLabels) {
                val p = project(Vec3(m.x, m.y, 0.05f)) ?: continue
                if (p.x < -80f || p.y < -20f || p.x > w + 80f || p.y > h + 20f) continue
                drawContext.canvas.nativeCanvas.drawText(name, p.x + 4f * density, p.y - 3f * density, paint)
            }
        }

        // CSI links drawn on the 3D ground plane.
        for (e in echoes) {
            val col = heatColor(UrbanSim.csiHeat(e.variance))
            val alpha = if (e.motion) 0.95f else 0.70f
            val r = e.rangeM.coerceIn(0.5f, half)
            val bearing = e.bearingDeg
            if (bearing != null && bearing.isFinite()) {
                val rad = Math.toRadians(bearing.toDouble())
                val ex = (sin(rad) * r).toFloat()
                val ey = (cos(rad) * r).toFloat()
                seg(Vec3(0f, 0f, 1.7f), Vec3(ex, ey, 0f), col.copy(alpha = 0.75f), 1.8f)
                seg(Vec3(ex, ey, 0f), Vec3(ex, ey, 4f), col.copy(alpha = alpha), 2f)
                project(Vec3(ex, ey, 4f))?.let { p ->
                    drawCircle(col.copy(alpha = 0.25f), 10f, p)
                    drawCircle(col.copy(alpha = alpha), 4.5f, p)
                    if (e.motion) {
                        drawCircle(Sky.warn.copy(alpha = 0.9f), 13f, p, style = Stroke(width = 2f))
                    }
                }
            } else {
                groundCircle(r, col.copy(alpha = alpha * 0.85f), 1.8f, 0.05f)
                if (e.motion) groundCircle(r * 1.03f, Sky.warn.copy(alpha = 0.8f), 1.6f, 0.06f)
            }
        }

        // Observer marker.
        project(Vec3(0f, 0f, 2f))?.let { p ->
            drawCircle(Sky.cyan.copy(alpha = 0.22f), 11f, p)
            drawCircle(Sky.cyan, 11f, p, style = Stroke(width = 2f))
            drawCircle(Sky.text, 3f, p)
        }
      } catch (t: Throwable) {
        // A bad map frame must not crash the app.
      }
    }
}

// ---- Floor plan -------------------------------------------------------------------

/** Screen and metre mapping for the plan sketch, with pan, zoom and view rotation. */
private class SketchView(
    private val bounds: Rect2,
    val w: Float,
    val h: Float,
    private val panX: Float,
    private val panY: Float,
    private val zoom: Float,
    private val rotDeg: Float = 0f,
) {
    private val bw = max(1f, bounds.width)
    private val bh = max(1f, bounds.height)
    private val pad = 20f
    val baseScale = min((w - pad * 2) / bw, (h - pad * 2) / bh)
    private val ox = (w - bw * baseScale) / 2f - bounds.minX * baseScale
    private val oy = (h - bh * baseScale) / 2f + bounds.maxY * baseScale
    private val cosR = cos(Math.toRadians(rotDeg.toDouble())).toFloat()
    private val sinR = sin(Math.toRadians(rotDeg.toDouble())).toFloat()
    val pxPerM: Float get() = baseScale * zoom

    fun toScreen(p: Vec2): Offset {
        val bx = ox + p.x * baseScale
        val by = oy - p.y * baseScale
        val x = (bx - w / 2f) * zoom
        val y = (by - h / 2f) * zoom
        return Offset(
            w / 2f + panX + x * cosR - y * sinR,
            h / 2f + panY + x * sinR + y * cosR,
        )
    }

    fun toWorld(o: Offset): Vec2 {
        val x = o.x - w / 2f - panX
        val y = o.y - h / 2f - panY
        val rx = x * cosR + y * sinR
        val ry = -x * sinR + y * cosR
        val bx = rx / zoom + w / 2f
        val by = ry / zoom + h / 2f
        return Vec2((bx - ox) / baseScale, (oy - by) / baseScale)
    }
}

/** Point-to-point floor plan over the real footprint, on a 0.25 m snap grid. */
@Composable
private fun PlanSketchCanvas(
    bounds: Rect2,
    footprint: List<Vec2>,
    sketch: PlanSketch,
    anchor: Vec2?,
    panX: Float,
    panY: Float,
    zoom: Float,
    rotation: Float,
    modifier: Modifier,
    selectedIdx: Int? = null,
    selectedMarkIdx: Int? = null,
) {
    val density = LocalDensity.current.density
    Canvas(modifier) {
        drawRect(Color(0xFF07111B), Offset.Zero, size = size)
        val view = SketchView(bounds, size.width, size.height, panX, panY, zoom, rotation)
        val labelPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(235, 226, 236, 246)
            textSize = 9f * density
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setShadowLayer(2.5f * density, 0f, 0f, android.graphics.Color.BLACK)
        }
        val tagPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(235, 255, 225, 120)
            textSize = 8.5f * density
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setShadowLayer(2f * density, 0f, 0f, android.graphics.Color.BLACK)
        }
        val gridCol = Color(0xFF0C2338)
        val step = if (max(bounds.width, bounds.height) > 60f) 5f else 1f
        var gx = floor(bounds.minX / step) * step
        while (gx <= bounds.maxX) {
            drawLine(gridCol, view.toScreen(Vec2(gx, bounds.minY)), view.toScreen(Vec2(gx, bounds.maxY)), 1f)
            gx += step
        }
        var gy = floor(bounds.minY / step) * step
        while (gy <= bounds.maxY) {
            drawLine(gridCol, view.toScreen(Vec2(bounds.minX, gy)), view.toScreen(Vec2(bounds.maxX, gy)), 1f)
            gy += step
        }
        if (footprint.size >= 3) {
            val path = Path()
            val p0 = view.toScreen(footprint[0])
            path.moveTo(p0.x, p0.y)
            for (i in 1 until footprint.size) {
                val p = view.toScreen(footprint[i])
                path.lineTo(p.x, p.y)
            }
            path.close()
            drawPath(path, Color(0xFF38B6FF).copy(alpha = 0.20f))
            drawPath(path, Color(0xFF38B6FF).copy(alpha = 0.80f), style = Stroke(1.8f))
        }
        val wallCol = Color(0xFF35F2A0)
        val garageCol = Color(0xFFB8C4D4)
        val doorCol = Color(0xFFFFC857)
        val windowCol = Color(0xFF9BEFFF)
        val counterCol = Color(0xFFE8B86D)
        val trussCol = Color(0xFFD98C5F)
        // Brick walls are the thickest, trailer walls the thinnest.
        val wallW = when (sketch.wallType) {
            "brick" -> 4.4f
            "trailer" -> 2f
            else -> 3f
        }
        fun lengthLabel(ln: PlanLine, a: Offset, b: Offset) {
            val dx = b.x - a.x
            val dy = b.y - a.y
            val sl = sqrt(dx * dx + dy * dy)
            if (sl < 46f || sl < 1f) return
            val mx = (a.x + b.x) / 2f
            val my = (a.y + b.y) / 2f
            val nx = -dy / sl * 11f
            val ny = dx / sl * 11f
            drawContext.canvas.nativeCanvas.drawText(
                String.format(java.util.Locale.US, "%.2f m", ln.a.distanceTo(ln.b)),
                mx + nx - 11f, my + ny - 2f, labelPaint,
            )
        }
        for ((idx, ln) in sketch.lines.withIndex()) {
            val a = view.toScreen(ln.a)
            val b = view.toScreen(ln.b)
            when (ln.kind) {
                "door" -> {
                    drawLine(doorCol, a, b, strokeWidth = 3.2f)
                    drawCircle(doorCol, 3.5f, a)
                    drawCircle(doorCol, 3.5f, b)
                }
                "window" -> {
                    drawLine(windowCol, a, b, strokeWidth = 3.6f)
                    drawLine(Color(0xFF07111B), a, b, strokeWidth = 1.2f)
                }
                "counter" -> {
                    drawLine(counterCol, a, b, strokeWidth = 6f)
                    drawLine(Color(0xFF07111B), a, b, strokeWidth = 1.6f)
                    lengthLabel(ln, a, b)
                }
                "garage" -> {
                    drawLine(garageCol, a, b, strokeWidth = wallW + 1f)
                    drawRect(garageCol, topLeft = Offset(a.x - 3f, a.y - 3f), size = Size(6f, 6f))
                    drawRect(garageCol, topLeft = Offset(b.x - 3f, b.y - 3f), size = Size(6f, 6f))
                    lengthLabel(ln, a, b)
                }
                "truss" -> {
                    drawLine(trussCol, a, b, strokeWidth = 5f)
                    drawLine(Color(0xFF07111B), a, b, strokeWidth = 1.4f)
                    drawCircle(trussCol, 3f, a)
                    drawCircle(trussCol, 3f, b)
                    lengthLabel(ln, a, b)
                }
                "porch" -> {
                    val d = ln.b - ln.a
                    val len = d.length()
                    if (len > 0.01f) {
                        val mid = Vec2((ln.a.x + ln.b.x) * 0.5f, (ln.a.y + ln.b.y) * 0.5f)
                        val out = planOutward(mid, footprint)
                        val p3 = Vec2(
                            ln.b.x + out.x * PLAN_PORCH_DEPTH_M,
                            ln.b.y + out.y * PLAN_PORCH_DEPTH_M,
                        )
                        val p4 = Vec2(
                            ln.a.x + out.x * PLAN_PORCH_DEPTH_M,
                            ln.a.y + out.y * PLAN_PORCH_DEPTH_M,
                        )
                        val s3 = view.toScreen(p3)
                        val s4 = view.toScreen(p4)
                        val path = Path()
                        path.moveTo(a.x, a.y)
                        path.lineTo(b.x, b.y)
                        path.lineTo(s3.x, s3.y)
                        path.lineTo(s4.x, s4.y)
                        path.close()
                        drawPath(path, counterCol.copy(alpha = 0.16f))
                        drawPath(path, counterCol.copy(alpha = 0.85f), style = Stroke(1.8f))
                        for (i in 1..PLAN_STEP_COUNT) {
                            val off = PLAN_PORCH_DEPTH_M + i * PLAN_STEP_TREAD_M
                            drawLine(
                                counterCol.copy(alpha = 0.75f),
                                view.toScreen(Vec2(ln.a.x + out.x * off, ln.a.y + out.y * off)),
                                view.toScreen(Vec2(ln.b.x + out.x * off, ln.b.y + out.y * off)),
                                1.4f,
                            )
                        }
                        drawCircle(wallCol, 2.8f, a)
                        drawCircle(wallCol, 2.8f, b)
                        lengthLabel(ln, a, b)
                    }
                }
                "steps" -> {
                    val d = ln.b - ln.a
                    val len = d.length()
                    if (len > 0.01f) {
                        val mid = Vec2((ln.a.x + ln.b.x) * 0.5f, (ln.a.y + ln.b.y) * 0.5f)
                        val out = planOutward(mid, footprint)
                        drawLine(garageCol, a, b, strokeWidth = 3f)
                        for (i in 1..PLAN_STEP_COUNT) {
                            val off = i * PLAN_STEP_TREAD_M
                            drawLine(
                                garageCol,
                                view.toScreen(Vec2(ln.a.x + out.x * off, ln.a.y + out.y * off)),
                                view.toScreen(Vec2(ln.b.x + out.x * off, ln.b.y + out.y * off)),
                                1.6f,
                            )
                        }
                        drawCircle(garageCol, 2.8f, a)
                        drawCircle(garageCol, 2.8f, b)
                        lengthLabel(ln, a, b)
                    }
                }
                else -> {
                    drawLine(wallCol, a, b, strokeWidth = wallW)
                    drawCircle(wallCol, 2.8f, a)
                    drawCircle(wallCol, 2.8f, b)
                    lengthLabel(ln, a, b)
                }
            }
            if (idx == selectedIdx) {
                drawLine(doorCol, a, b, strokeWidth = 2.2f)
                drawCircle(doorCol, 6f, a)
                drawCircle(doorCol, 6f, b)
                drawCircle(Color(0xFF07111B), 3f, a)
                drawCircle(Color(0xFF07111B), 3f, b)
            }
        }
        for ((mIdx, m) in sketch.marks.withIndex()) {
            val p = view.toScreen(m.at)
            when (m.kind) {
                "sink" -> {
                    drawCircle(Color(0xFF07111B), 8f, p)
                    drawCircle(windowCol, 8f, p, style = Stroke(2f))
                    drawCircle(windowCol, 3f, p)
                    drawLine(windowCol, Offset(p.x - 3f, p.y - 6f), Offset(p.x + 3f, p.y - 6f), 1.6f)
                }
                "meter" -> {
                    drawRect(doorCol, topLeft = Offset(p.x - 4.5f, p.y - 7f), size = Size(9f, 14f))
                    drawRect(
                        Color(0xFF07111B),
                        topLeft = Offset(p.x - 4.5f, p.y - 7f),
                        size = Size(9f, 14f),
                        style = Stroke(1.2f),
                    )
                    drawContext.canvas.nativeCanvas.drawText(
                        "M", p.x - 3.2f * density, p.y + 2f * density, tagPaint,
                    )
                }
                "fridge", "couch", "table", "toilet", "bathtub", "bed" -> {
                    val (wM, dM) = planFurnitureSizeM(m.kind)
                    val w = max(6f, wM * view.pxPerM)
                    val d = max(6f, dM * view.pxPerM)
                    val col = when (m.kind) {
                        "fridge" -> Color(0xFFD7E3EE)
                        "couch" -> Color(0xFFC98A5A)
                        "table" -> counterCol
                        "toilet" -> Color(0xFFF0F6FC)
                        "bathtub" -> Color(0xFF9BEFFF)
                        else -> Color(0xFF8DB4D9)
                    }
                    rotate(degrees = m.rotDeg, pivot = p) {
                        val tl = Offset(p.x - w / 2f, p.y - d / 2f)
                        val sz = Size(w, d)
                        drawRect(Color(0xFF07111B), topLeft = tl, size = sz)
                        drawRect(col.copy(alpha = 0.40f), topLeft = tl, size = sz)
                        drawRect(col, topLeft = tl, size = sz, style = Stroke(1.8f))
                        when (m.kind) {
                            "couch" -> drawLine(
                                col, Offset(tl.x + w * 0.15f, tl.y + d * 0.3f),
                                Offset(tl.x + w * 0.85f, tl.y + d * 0.3f), 1.2f,
                            )
                            "bed" -> drawLine(
                                col, Offset(tl.x + 2f, tl.y + d * 0.25f),
                                Offset(tl.x + w - 2f, tl.y + d * 0.25f), 1.4f,
                            )
                            "fridge" -> drawLine(
                                col, Offset(tl.x + 2f, tl.y + d * 0.45f),
                                Offset(tl.x + w - 2f, tl.y + d * 0.45f), 1.2f,
                            )
                            "table" -> {
                                val inset = min(w, d) * 0.18f
                                drawRect(
                                    col, topLeft = Offset(tl.x + inset, tl.y + inset),
                                    size = Size(w - inset * 2f, d - inset * 2f),
                                    style = Stroke(1.1f),
                                )
                            }
                            "bathtub" -> {
                                val inset = min(w, d) * 0.16f
                                drawRect(
                                    col, topLeft = Offset(tl.x + inset, tl.y + inset),
                                    size = Size(w - inset * 2f, d - inset * 2f),
                                    style = Stroke(1.1f),
                                )
                            }
                            "toilet" -> drawCircle(
                                col, min(w, d) * 0.28f,
                                Offset(tl.x + w / 2f, tl.y + d * 0.62f),
                            )
                        }
                    }
                }
            }
            if (mIdx == selectedMarkIdx) {
                drawCircle(doorCol, 11f, p, style = Stroke(2f))
            }
        }
        if (anchor != null) {
            val p = view.toScreen(anchor)
            drawCircle(doorCol.copy(alpha = 0.25f), 10f, p)
            drawCircle(doorCol, 10f, p, style = Stroke(1.8f))
            drawCircle(doorCol, 3f, p)
        }
    }
}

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
private fun BuildingLimitChips(limit: Int, onPick: (Int) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "BUILDINGS",
            color = Sky.textDim,
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
        )
        for (n in BuildingSource.NEAREST_BUILDINGS_OPTIONS) {
            UrbanChip("$n", n == limit, enabled = true) { onPick(n) }
        }
    }
}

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
private fun PlanChip(text: String, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text,
        style = SkywardThemeLabel(),
        fontSize = 8.5.sp,
        color = when {
            !enabled -> Sky.textDim.copy(alpha = 0.5f)
            active -> Sky.cyan
            else -> Sky.text
        },
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(
                if (active) Sky.cyan.copy(alpha = 0.16f) else Sky.surfaceHigh.copy(alpha = 0.8f),
            )
            .border(
                1.dp,
                if (active) Sky.cyan.copy(alpha = 0.6f) else Sky.outline,
                RoundedCornerShape(6.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 3.dp),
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
