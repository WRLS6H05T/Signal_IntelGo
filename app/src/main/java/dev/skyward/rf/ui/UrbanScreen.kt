package dev.skyward.rf.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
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
import dev.skyward.rf.urban.InteriorBuilder
import dev.skyward.rf.urban.InteriorModel
import dev.skyward.rf.urban.LocalFrame
import dev.skyward.rf.urban.MultipathRay
import dev.skyward.rf.urban.ObbFit
import dev.skyward.rf.urban.PART_ROOF
import dev.skyward.rf.urban.RfGrid
import dev.skyward.rf.urban.RfLink
import dev.skyward.rf.urban.UrbanExport
import dev.skyward.rf.urban.UrbanSim
import dev.skyward.rf.urban.Vec2
import dev.skyward.rf.urban.Vec3
import dev.skyward.rf.urban.cross
import dev.skyward.rf.urban.dot
import dev.skyward.rf.urban.normalize
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 3D Urban Scanner: OpenStreetMap buildings around the phone, extruded to 3D.
 *
 * The screen has three pages:
 * - 3D: blue holographic interior scan of the selected building: wireframe floors,
 *   rooms, people and HUD in blue, yellow exits, brighter blue stairs. Drag to orbit, zoom
 *   buttons to move in and out.
 * - PLAN: a procedural interior for the selected building: corridor, rooms, doors, exits,
 *   with optional RF heat map and evacuation routes. Exports to OBJ, GeoJSON and DXF.
 * - SIM: line of sight, 2.4 GHz link prediction and evacuation readout.
 *
 * The data is keyless: Overpass for footprints and tags, Open-Meteo for ground height.
 */
@Composable
fun UrbanScreen(c: Container, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by c.urban.state.collectAsState()
    val observer by c.observer.collectAsState()
    val settings by c.settingsStore.state.collectAsState()

    var selectedId by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf(0) } // 0 3D, 1 PLAN, 2 SIM, 3 CSI MAP
    var overlay by remember { mutableStateOf(0) } // 0 WALLS, 1 RF, 2 EVAC
    var yaw by remember { mutableStateOf(205f) }
    var pitch by remember { mutableStateOf(26f) }
    var zoom by remember { mutableStateOf(1f) }

    // Runs on the app scope, keyed only on having a fix, so GPS updates do not cancel a
    // request that is still downloading. It retries while no scan has succeeded yet, and
    // reloads after a move of more than 60 m. BuildingSource throttles failed retries.
    LaunchedEffect(observer != null, settings.offlineMode) {
        if (observer == null || settings.offlineMode) return@LaunchedEffect
        while (true) {
            val o = c.observer.value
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
        val o = observer
        if (o != null && !settings.offlineMode) {
            c.scope.launch { c.urban.refresh(o, force = true) }
        }
    }

    val selected = state.buildings.firstOrNull { it.id == selectedId } ?: state.buildings.firstOrNull()
    val refElev = remember(state.buildings) {
        state.buildings.mapNotNull { it.baseElevM }.firstOrNull() ?: 0.0
    }
    val plan = remember(selected?.id) { selected?.let { FloorPlanBuilder.build(it) } }
    val evac = remember(plan) { plan?.let { UrbanSim.simulateEvacuation(it) } }
    val tx = remember(plan) { plan?.let { p -> p.rooms.firstOrNull()?.centroid ?: p.bounds.centre } }
    val rfGrid = remember(plan, overlay) {
        if (plan != null && overlay == 1 && tx != null) UrbanSim.rfHeatmap(plan, tx) else null
    }
    val csiLinks by c.csi.links.collectAsState()
    val csiTop = csiLinks.firstOrNull()
    val csiHeat = if (csiTop != null) UrbanSim.csiHeat(csiTop.variance) else 0f
    val csiEchoes = remember(csiLinks) { CsiEnvironment.echoes(csiLinks) }
    val los = remember(selected?.id, state.buildings, observer) {
        val o = observer
        if (o == null || selected == null) null
        else UrbanSim.losToBuilding(o, refElev, selected, state.buildings)
    }
    val rfObserver = remember(plan, observer, selected?.id) {
        val o = observer
        if (o == null || selected == null || plan == null) null
        else {
            val f = LocalFrame(selected.centre.lat, selected.centre.lon)
            val target = plan.rooms.firstOrNull()?.centroid ?: plan.bounds.centre
            UrbanSim.rfFromObserver(plan, f.toLocal(o.lat, o.lon), target)
        }
    }

    // 3D scene: frame at the selected building's centre, observer at its true offset.
    val scene = remember(selected?.id, state.buildings, observer, refElev) {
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
                interior = if (b.id == sel.id) InteriorBuilder.build(b) else null,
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
        Scene3D(
            buildings = rendered,
            observer = obsLocal,
            selectedTopZ = roofZ,
            losFrom = fromVec,
            losTo = toVec,
            fresnelRings = rings,
            fresnelMidM = midR,
            fresnelBlocked = blocked,
        )
    }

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
            Text("3D URBAN SCANNER", style = SkywardThemeLabel(), color = Sky.text, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                state.status,
                color = if (state.loading) Sky.cyan else if (state.buildings.isEmpty()) Sky.textDim else Sky.text,
                fontSize = 11.sp,
            )
            if (state.buildings.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "${state.buildings.size} footprints · OpenStreetMap Overpass · terrain Open-Meteo",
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
            val fix = observer
            if (fix == null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Waiting for a GPS fix. The scan is centred on your position.",
                    color = Sky.warn,
                    fontSize = 10.sp,
                )
            } else {
                Spacer(Modifier.height(4.dp))
                Text(
                    String.format(
                        java.util.Locale.US,
                        "Position %.5f, %.5f",
                        fix.lat,
                        fix.lon,
                    ),
                    color = Sky.textDim,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                )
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
            UrbanChip("SIM", page == 2, enabled = state.buildings.isNotEmpty()) { page = 2 }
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
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(330.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF050A11))
                                .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
                                .pointerInput(Unit) {
                                    detectDragGestures { change, drag ->
                                        change.consume()
                                        yaw = (yaw - drag.x * 0.35f) % 360f
                                        pitch = (pitch + drag.y * 0.25f).coerceIn(6f, 78f)
                                    }
                                },
                        ) {
                            val fresnelColor = if (csiTop != null) {
                                (if (csiTop.motion) Sky.warn else Sky.cyan).copy(alpha = 0.5f)
                            } else null
                            Canvas3D(
                                active, yaw, pitch, zoom, Modifier.fillMaxWidth().height(330.dp),
                                fresnelColor = fresnelColor,
                            )
                            Column(
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                UrbanChip("+", active = false, enabled = true) {
                                    zoom = (zoom * 1.25f).coerceIn(0.5f, 8f)
                                }
                                UrbanChip("-", active = false, enabled = true) {
                                    zoom = (zoom / 1.25f).coerceIn(0.5f, 8f)
                                }
                            }
                        }
                        Text(
                            "Drag to orbit · +/- to zoom · ${state.buildings.size} nearest buildings mapped" +
                                (if (csiTop != null) " · Fresnel zone shown for CSI ${csiTop.bssid}" else ""),
                            color = Sky.textDim,
                            fontSize = 9.sp,
                        )
                        val scanModel = scene?.buildings?.firstOrNull { it.selected }?.interior
                        if (scanModel != null) {
                            Text(
                                "Blue wireframe: ${scanModel.levels} level(s), " +
                                    "${scanModel.plan.rooms.size} rooms, " +
                                    "${scanModel.plan.doors.size + scanModel.plan.exits.size} doors and exits, " +
                                    "${scanModel.people.size} people, stairs and fence. " +
                                    "Yellow are doors and exits. Procedural from the footprint; not a surveyed plan.",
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
                            onPick = { selectedId = it; yaw = 205f; pitch = 26f; zoom = 1f },
                        )
                    }
                }

                1 -> {
                    val p = plan
                    val sel = selected
                    if (p != null && sel != null) {
                        val frame = remember(sel.id) { LocalFrame(sel.centre.lat, sel.centre.lon) }
                        val planRx = remember(sel.id, observer, p) {
                            val o = observer
                            if (o != null) frame.toLocal(o.lat, o.lon)
                            else p.rooms.firstOrNull()?.centroid ?: p.bounds.centre
                        }
                        val planTx = tx ?: p.bounds.centre
                        val csiRays = remember(p, planTx, planRx) {
                            UrbanSim.multipath(p, planTx, planRx, maxRays = 6)
                        }
                        val csiRooms = remember(p, planTx, planRx) {
                            UrbanSim.roomsOnLink(p, planTx, planRx).toSet()
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            UrbanChip("WALLS", overlay == 0, enabled = true) { overlay = 0 }
                            UrbanChip("RF MAP", overlay == 1, enabled = true) { overlay = 1 }
                            UrbanChip("EVAC", overlay == 2, enabled = true) { overlay = 2 }
                            UrbanChip("CSI", overlay == 3, enabled = true) { overlay = 3 }
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(360.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF050A11))
                                .border(1.dp, Sky.outline, RoundedCornerShape(14.dp)),
                        ) {
                            FloorPlanCanvas(
                                p, overlay, evac, rfGrid, Modifier.fillMaxWidth().height(360.dp),
                                csiRays = csiRays,
                                csiRooms = csiRooms,
                                csiHeat = csiHeat,
                                csiMotion = csiTop?.motion == true,
                                csiActive = csiTop != null,
                            )
                        }
                        Text(
                            when (overlay) {
                                1 -> "RF heat map at 2.4 GHz, 20 dBm TX inside the building. " +
                                    "Cyan is strong, dark blue is weak. Walls: exterior " +
                                    "${FloorPlanBuilder.exteriorLoss(p.kind).roundToInt()} dB, " +
                                    "interior ${FloorPlanBuilder.INTERIOR_LOSS_DB} dB per crossing."
                                2 -> "Evacuation routes from every room to the nearest exit. " +
                                    "Red ring is the worst bottleneck."
                                3 -> if (csiTop == null) {
                                    "CSI: no frames yet. Rooms on the TX-RX line would tint blue to yellow " +
                                        "to red as CSI variance rises. Direct ray is cyan; yellow rays are " +
                                        "wall reflections (multipath)."
                                } else {
                                    "CSI ${csiTop.bssid} · variance ${fmt(csiTop.variance)} · " +
                                        "Doppler ${fmt(csiTop.dopplerHz)} Hz · " +
                                        (if (csiTop.motion) "MOTION" else "quiet") +
                                        ". Rooms on the TX-RX line tint blue to yellow to red. " +
                                        "Cyan: direct ray. Amber: wall reflections."
                                }
                                else -> "Procedural floor plan: cyan corridor, rooms, green doors, " +
                                    "green rings are exits. Generated from the footprint only; not a surveyed plan."
                            },
                            color = Sky.textDim,
                            fontSize = 9.sp,
                            lineHeight = 13.sp,
                        )
                        PlanStats(p, evac)
                        // Exports
                        val mesh = remember(sel.id) {
                            BuildingMeshBuilder.build(
                                sel.footprint.map { frame.toLocal(it.lat, it.lon) },
                                sel.heightM.toFloat(),
                                sel.roofShape,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            UrbanChip("OBJ MESH", false, enabled = true) {
                                shareExport(
                                    context, "${safeFileName(sel.id)}.obj", "model/obj",
                                    UrbanExport.obj(sel, mesh),
                                )
                            }
                            UrbanChip("GEOJSON", false, enabled = true) {
                                shareExport(
                                    context, "${safeFileName(sel.id)}.geojson", "application/geo+json",
                                    UrbanExport.geoJson(listOf(sel), p, sel),
                                )
                            }
                            UrbanChip("DXF", false, enabled = true) {
                                shareExport(
                                    context, "${safeFileName(sel.id)}.dxf", "application/dxf",
                                    UrbanExport.dxf(p, sel.name.ifBlank { sel.id }),
                                )
                            }
                        }
                        BuildingPicker(
                            buildings = state.buildings,
                            selectedId = selected?.id,
                            onPick = { selectedId = it },
                            compact = true,
                        )
                    }
                }

                else -> {
                    val sel = selected
                    if (sel != null && plan != null) {
                        SimCard(
                            "LINE OF SIGHT",
                            if (observer == null) "Waiting for a GPS fix to place the observer."
                            else if (los == null) "—"
                            else if (los.clear) "CLEAR to the nearest roof edge at 1.7 m eye height."
                            else "BLOCKED at ${((los.atFraction ?: 0f) * 100f).roundToInt()}% of the ray " +
                                "by ${los.blockerId?.let { id -> state.buildings.firstOrNull { it.id == id }?.let { b -> b.name.ifBlank { id } } ?: id } ?: "a building"}.",
                        )
                        SimCard(
                            "RF LINK (2.4 GHz)",
                            if (rfObserver == null) "Waiting for a GPS fix."
                            else "Observer to building: ${fmt(rfObserver.distanceM)} m, " +
                                "${rfObserver.walls} wall(s) crossed, free space ${fmt1(rfObserver.freeSpaceDb)} dB, " +
                                "wall loss ${fmt1(rfObserver.wallLossDb)} dB, predicted " +
                                "${rfObserver.rssiDbm.roundToInt()} dBm at 20 dBm TX.",
                        )
                        val e = evac
                        SimCard(
                            "EVACUATION",
                            if (e == null) "—"
                            else "${e.occupants} people in ${plan.rooms.size} rooms, " +
                                "${plan.doors.size} doors, ${plan.exits.size} exits. " +
                                "Clearance ${e.totalTimeS} s, peak queue ${e.peakQueue}, " +
                                (if (e.unreachableRooms > 0) "${e.unreachableRooms} room(s) unreachable." else "all rooms reachable."),
                        )
                        val csiInfo = scene
                        SimCard(
                            "CSI · 2.4 GHz CHANNEL STATE",
                            if (csiLinks.isEmpty()) {
                                "No CSI frames yet. Plug in a SignalSensor board with CSI enabled: " +
                                    "it streams CSI <bssid> <ch> <rssi> <variance> <doppler_hz> " +
                                    "<subcarrier_b64> on the console. CSI MAP draws links around you; " +
                                    "Plan -> CSI maps a link onto the rooms."
                            } else {
                                buildString {
                                    val top = csiLinks.first()
                                    append("${csiLinks.size} link(s). Top: ${top.bssid} CH ${top.channel} ")
                                    append("${top.rssi} dBm, variance ${fmt(top.variance)}, ")
                                    append("Doppler ${fmt(top.dopplerHz)} Hz, ")
                                    append(if (top.motion) "MOTION detected" else "quiet")
                                    append(". Presence ${(top.presence * 100f).roundToInt()}%.")
                                    val tof = top.tofMeters
                                    if (tof != null) {
                                        append(" ToF path ${fmt(tof)} m.")
                                    }
                                    val aoa = top.aoaDeg
                                    if (aoa != null) {
                                        append(" AoA ${fmt(aoa)} deg.")
                                    } else {
                                        append(" AoA needs 2+ antennas or two boards.")
                                    }
                                    if (csiInfo != null) {
                                        append(" Fresnel midpoint ${fmt(csiInfo.fresnelMidM)} m, ")
                                        append("${(csiInfo.fresnelBlocked * 100f).roundToInt()}% of wall ")
                                        append("crossings cut the zone.")
                                    }
                                    append(" CSI MAP draws links around you; PLAN -> CSI tints the rooms on the TX-RX line.")
                                }
                            },
                        )
                        SimCard(
                            "PLAN GRAPH",
                            "${plan.nodes.size} nodes, ${plan.edges.size} edges. " +
                                "Corridor ${fmt(plan.corridorWidth)} m wide, " +
                                "rooms ${plan.rooms.size}. " +
                                "Exterior walls ${FloorPlanBuilder.exteriorLoss(plan.kind).roundToInt()} dB at 2.4 GHz.",
                        )
                        BuildingInfoCard(sel, null)
                    }
                }
            }
        }
        Spacer(Modifier.height(70.dp))
    }
}

// ---- 3D scene ---------------------------------------------------------------------

private data class RenderedBuilding(
    val building: Building,
    val mesh: BuildingMesh,
    val selected: Boolean,
    val interior: InteriorModel? = null,
)

private data class Scene3D(
    val buildings: List<RenderedBuilding>,
    val observer: Vec2?,
    val selectedTopZ: Float,
    val losFrom: Vec3?,
    val losTo: Vec3,
    val fresnelRings: List<List<Vec3>> = emptyList(),
    val fresnelMidM: Float = 0f,
    val fresnelBlocked: Float = 0f,
)

@Composable
private fun Canvas3D(
    scene: Scene3D,
    yawDeg: Float,
    pitchDeg: Float,
    zoom: Float,
    modifier: Modifier,
    fresnelColor: Color? = null,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val selected = scene.buildings.firstOrNull { it.selected }
        val interior = selected?.interior
        val blue = Color(0xFF38B6FF)
        val blueDim = Color(0xFF1E7FC2)
        val blueFaint = Color(0xFF0D3A5C)
        val yellow = Color(0xFFFFE14D)
        val brightBlue = Color(0xFF9BEFFF)

        val footprintBounds = interior?.let { FloorPlanBuilder.boundsOf(it.footprint) }
        val extent = if (footprintBounds != null) {
            max(footprintBounds.width, footprintBounds.height)
        } else 20f
        val focusZ = if (interior != null) interior.heightM * 0.45f else 5f
        val target = Vec3(0f, 0f, focusZ)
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
        fun line(a: Vec3, b: Vec3, col: Color, width: Float = 1.2f) {
            val pa = project(a) ?: return
            val pb = project(b) ?: return
            drawLine(col, Offset(pa.x, pa.y), Offset(pb.x, pb.y), strokeWidth = width)
        }
        fun line2(a: Vec2, b: Vec2, z: Float, col: Color, width: Float = 1.2f) =
            line(Vec3(a.x, a.y, z), Vec3(b.x, b.y, z), col, width)
        fun vline(p: Vec2, z0: Float, z1: Float, col: Color, width: Float = 1.2f) =
            line(Vec3(p.x, p.y, z0), Vec3(p.x, p.y, z1), col, width)

        // Ground grid, faint blue.
        val gridColor = Color(0xFF0C2338)
        val gridStep = if (extent > 40f) 40f else 12f
        val gridExtent = if (extent > 40f) 400f else 120f
        var g = -gridExtent
        while (g <= gridExtent) {
            line2(Vec2(g, -gridExtent), Vec2(g, gridExtent), 0f, gridColor, 1f)
            line2(Vec2(-gridExtent, g), Vec2(gridExtent, g), 0f, gridColor, 1f)
            g += gridStep
        }

        // Other mapped buildings: dim wireframe shells.
        for (rb in scene.buildings) {
            if (rb.selected) continue
            val mesh = rb.mesh
            val seen = HashSet<Long>()
            for (t in mesh.triangles) {
                val pairs = arrayOf(t.a to t.b, t.b to t.c, t.c to t.a)
                for ((i, j) in pairs) {
                    val lo = min(i, j)
                    val hi = max(i, j)
                    val key = (lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL)
                    if (!seen.add(key)) continue
                    line(mesh.vertices[lo], mesh.vertices[hi], blueFaint.copy(alpha = 0.7f), 1f)
                }
            }
        }

        if (interior != null) {
            val plan = interior.plan
            val fh = interior.floorHeightM

            // Yard fence: rails, posts and top wire.
            val fence = interior.fence
            if (fence.size >= 3) {
                val fenceCol = blueDim.copy(alpha = 0.55f)
                val topCol = blueFaint.copy(alpha = 0.6f)
                val zRail = 0.9f
                val zTop = 1.5f
                for (i in fence.indices) {
                    val a = fence[i]
                    val b = fence[(i + 1) % fence.size]
                    line2(a, b, 0.05f, fenceCol, 1.1f)
                    line2(a, b, zRail, fenceCol, 1f)
                    line2(a, b, zTop, topCol, 1f)
                    vline(a, 0.05f, zTop, fenceCol, 1.1f)
                    val len = a.distanceTo(b)
                    val posts = (len / 4f).roundToInt().coerceIn(1, 8)
                    val dir = unit2(b - a)
                    for (k in 1 until posts) {
                        val p = a + dir * (len * k / posts)
                        vline(p, 0.05f, zTop, fenceCol, 1f)
                    }
                }
            }
            // Crosswalk stripes from the exit to the fence.
            for ((p, q) in interior.walkway) {
                line2(p, q, 0.06f, yellow.copy(alpha = 0.85f), 2.2f)
            }

            // Floor slabs and outer walls.
            for (f in 0 until interior.levels) {
                val z0 = f * fh
                val z1 = z0 + fh
                val pts = interior.footprint.map { project(Vec3(it.x, it.y, z0)) }
                if (pts.all { it != null }) {
                    val path = Path()
                    val p0 = pts[0]!!
                    path.moveTo(p0.x, p0.y)
                    for (i in 1 until pts.size) {
                        val p = pts[i]!!
                        path.lineTo(p.x, p.y)
                    }
                    path.close()
                    drawPath(path, blue.copy(alpha = 0.05f))
                }
                val top = f == interior.levels - 1
                for (i in interior.footprint.indices) {
                    val a = interior.footprint[i]
                    val b = interior.footprint[(i + 1) % interior.footprint.size]
                    line2(
                        a, b, z0,
                        blue.copy(alpha = if (top) 0.95f else 0.62f),
                        if (top) 1.8f else 1.3f,
                    )
                }
                val wallCol = blue.copy(alpha = 0.32f)
                for (p in interior.footprint) vline(p, z0, z1, wallCol, 1f)
            }
            // Open top floor: show the roof outline at full height.
            val topZ = interior.levels * fh
            for (i in interior.footprint.indices) {
                val a = interior.footprint[i]
                val b = interior.footprint[(i + 1) % interior.footprint.size]
                line2(a, b, topZ, blue.copy(alpha = 0.9f), 1.6f)
            }

            // Interior partition walls as glass-like quads.
            val interiorWalls = plan.walls.filter {
                it.lossDb <= FloorPlanBuilder.INTERIOR_LOSS_DB + 0.01
            }
            for (f in 0 until interior.levels) {
                val z0 = f * fh
                val z1 = z0 + fh
                for (s in interiorWalls) {
                    val a0 = project(Vec3(s.a.x, s.a.y, z0)) ?: continue
                    val b0 = project(Vec3(s.b.x, s.b.y, z0)) ?: continue
                    val b1 = project(Vec3(s.b.x, s.b.y, z1)) ?: continue
                    val a1 = project(Vec3(s.a.x, s.a.y, z1)) ?: continue
                    val path = Path()
                    path.moveTo(a0.x, a0.y)
                    path.lineTo(b0.x, b0.y)
                    path.lineTo(b1.x, b1.y)
                    path.lineTo(a1.x, a1.y)
                    path.close()
                    drawPath(path, blue.copy(alpha = 0.055f))
                    drawLine(blue.copy(alpha = 0.42f), Offset(a0.x, a0.y), Offset(b0.x, b0.y), 1.1f)
                    drawLine(blue.copy(alpha = 0.32f), Offset(a1.x, a1.y), Offset(b1.x, b1.y), 1.1f)
                    drawLine(blue.copy(alpha = 0.28f), Offset(a0.x, a0.y), Offset(a1.x, a1.y), 1f)
                    drawLine(blue.copy(alpha = 0.28f), Offset(b0.x, b0.y), Offset(b1.x, b1.y), 1f)
                }
            }

            // Stairs.
            for (st in interior.stairs) {
                var prevL: Vec3? = null
                var prevR: Vec3? = null
                val col = brightBlue.copy(alpha = 0.95f)
                for (k in 0..st.steps) {
                    val t = k.toFloat() / st.steps
                    val z = st.bottomZ + (st.topZ - st.bottomZ) * t
                    val l2 = st.bottomLeft + (st.topLeft - st.bottomLeft) * t
                    val r2 = st.bottomRight + (st.topRight - st.bottomRight) * t
                    val l = Vec3(l2.x, l2.y, z)
                    val r = Vec3(r2.x, r2.y, z)
                    line(l, r, col, 1.5f)
                    val pl = prevL
                    val pr = prevR
                    if (pl != null) line(pl, l, col, 1.6f)
                    if (pr != null) line(pr, r, col, 1.6f)
                    prevL = l
                    prevR = r
                }
            }

            // Doors and exits in yellow.
            val sp = plan.spine
            val along = if (sp.size >= 2 && sp[0].distanceTo(sp[1]) > 0.1f) unit2(sp[1] - sp[0]) else Vec2(1f, 0f)
            val across = Vec2(-along.y, along.x)
            fun portal(p: Vec2, half: Vec2, w: Float, hgt: Float, z0: Float, col: Color) {
                val a = p + half
                val b = p - half
                vline(a, z0, z0 + hgt, col, w)
                vline(b, z0, z0 + hgt, col, w)
                line(Vec3(a.x, a.y, z0 + hgt), Vec3(b.x, b.y, z0 + hgt), col, w)
            }
            for (f in 0 until interior.levels) {
                val z0 = f * fh
                for (d in plan.doors) {
                    if (d.exterior) {
                        val c = Earcut.centroid(plan.footprint)
                        val away = d.at - c
                        val dir = if (away.length() > 0.1f) unit2(away) else across
                        val n = Vec2(-dir.y, dir.x)
                        portal(d.at, n * (d.width / 2f), 1.8f, 2.15f, z0, yellow.copy(alpha = 0.95f))
                        portal(d.at, dir * (d.width / 2f), 2.2f, 2.15f, z0, yellow.copy(alpha = 0.95f))
                    } else {
                        portal(d.at, along * (d.width / 2f), 1.4f, 2.05f, z0, yellow.copy(alpha = 0.6f))
                    }
                }
                for (e in plan.exits) {
                    portal(e, across * (0.95f / 2f), 2.4f, 2.25f, z0, yellow)
                }
            }

            // People silhouettes.
            val personCol = blue.copy(alpha = 0.82f)
            for (p in interior.people) {
                val zFeet = p.floor * fh
                val feet = project(Vec3(p.at.x, p.at.y, zFeet)) ?: continue
                val head = project(Vec3(p.at.x, p.at.y, zFeet + p.heightM)) ?: continue
                val hpx = feet.y - head.y
                if (hpx < 4f) continue
                val u = hpx / 1.72f
                val cx = (feet.x + head.x) / 2f
                val headR = 0.11f * u
                drawCircle(personCol, headR.coerceAtLeast(1.2f), Offset(cx, head.y + headR))
                val neck = Offset(cx, head.y + headR * 2f)
                val hip = Offset(cx, feet.y - 0.78f * u)
                val wLine = (0.11f * u).coerceAtLeast(1.1f)
                drawLine(personCol, neck, hip, wLine)
                val shoulder = Offset(cx, head.y + 0.32f * u)
                drawLine(personCol, shoulder, Offset(cx - 0.20f * u, hip.y - 0.08f * u), wLine * 0.8f)
                drawLine(personCol, shoulder, Offset(cx + 0.20f * u, hip.y - 0.08f * u), wLine * 0.8f)
                drawLine(personCol, hip, Offset(cx - 0.13f * u, feet.y), wLine)
                drawLine(personCol, hip, Offset(cx + 0.13f * u, feet.y), wLine)
            }

            // Amber scan reticle near the building centre.
            val c2 = footprintBounds?.centre
            if (c2 != null) {
                val rp = project(Vec3(c2.x, c2.y, fh * 0.9f))
                if (rp != null) {
                    val rc = Offset(rp.x, rp.y)
                    drawCircle(yellow.copy(alpha = 0.20f), 22f, rc)
                    drawCircle(yellow.copy(alpha = 0.9f), 22f, rc, style = Stroke(2f))
                    drawCircle(yellow, 4f, rc)
                    val ticks = listOf(22f to 0f, -22f to 0f, 0f to 22f, 0f to -22f)
                    for ((dx, dy) in ticks) {
                        drawLine(
                            yellow.copy(alpha = 0.7f),
                            Offset(rc.x + dx, rc.y + dy),
                            Offset(rc.x + dx * 1.35f, rc.y + dy * 1.35f),
                            1.5f,
                        )
                    }
                }
            }
        }

        // First Fresnel ellipsoid between the observer and the selected roof edge.
        if (fresnelColor != null && scene.fresnelRings.isNotEmpty()) {
            for (ring in scene.fresnelRings) {
                var prev: Offset? = null
                var first: Offset? = null
                for (v in ring) {
                    val p = project(v) ?: continue
                    val off = Offset(p.x, p.y)
                    if (first == null) first = off
                    val q = prev
                    if (q != null) drawLine(fresnelColor, q, off, strokeWidth = 1.3f)
                    prev = off
                }
                val q = prev
                val f0 = first
                if (q != null && f0 != null) drawLine(fresnelColor, q, f0, strokeWidth = 1.3f)
            }
        }

        // Observer marker and line of sight.
        val from = scene.losFrom
        if (from != null) {
            val pf = project(from)
            if (pf != null) {
                val po = project(Vec3(from.x, from.y, 0f))
                if (po != null) drawLine(Sky.cyan.copy(alpha = 0.5f), Offset(po.x, po.y), Offset(pf.x, pf.y), 2f)
                drawCircle(Sky.cyan, 5f, Offset(pf.x, pf.y))
                drawCircle(Sky.cyan.copy(alpha = 0.35f), 11f, Offset(pf.x, pf.y), style = Stroke(1.5f))
            }
            val pt = project(scene.losTo)
            if (pt != null && pf != null) {
                drawLine(Sky.cyan.copy(alpha = 0.45f), Offset(pf.x, pf.y), Offset(pt.x, pt.y), 1.2f)
            }
            if (pt != null) drawCircle(Sky.warn, 4f, Offset(pt.x, pt.y))
        }

        // ---- HUD ----------------------------------------------------------------
        val hud = blue.copy(alpha = 0.55f)
        val hm = 10f
        val hl = 18f
        drawLine(hud, Offset(hm, hm), Offset(hm + hl, hm), 1.4f)
        drawLine(hud, Offset(hm, hm), Offset(hm, hm + hl), 1.4f)
        drawLine(hud, Offset(w - hm, hm), Offset(w - hm - hl, hm), 1.4f)
        drawLine(hud, Offset(w - hm, hm), Offset(w - hm, hm + hl), 1.4f)
        drawLine(hud, Offset(hm, h - hm), Offset(hm + hl, h - hm), 1.4f)
        drawLine(hud, Offset(hm, h - hm), Offset(hm, h - hm - hl), 1.4f)
        drawLine(hud, Offset(w - hm, h - hm), Offset(w - hm - hl, h - hm), 1.4f)
        drawLine(hud, Offset(w - hm, h - hm), Offset(w - hm, h - hm - hl), 1.4f)

        // Radar sweep, top right.
        val rc = Offset(w - 44f, 44f)
        val rr = 26f
        drawCircle(hud, rr, rc, style = Stroke(1.3f))
        drawCircle(blueFaint.copy(alpha = 0.5f), rr * 0.55f, rc, style = Stroke(1f))
        val sweepRad = Math.toRadians(((yawDeg * 2f) % 360f).toDouble())
        val wedge = Path()
        wedge.moveTo(rc.x, rc.y)
        wedge.lineTo(
            (rc.x + cos(sweepRad).toFloat() * rr).toFloat(),
            (rc.y + sin(sweepRad).toFloat() * rr).toFloat(),
        )
        wedge.lineTo(
            (rc.x + cos(sweepRad + 0.6).toFloat() * rr).toFloat(),
            (rc.y + sin(sweepRad + 0.6).toFloat() * rr).toFloat(),
        )
        wedge.close()
        drawPath(wedge, blue.copy(alpha = 0.22f))
        drawLine(
            hud, rc,
            Offset(
                (rc.x + cos(sweepRad).toFloat() * rr).toFloat(),
                (rc.y + sin(sweepRad).toFloat() * rr).toFloat(),
            ),
            1.4f,
        )
        drawCircle(yellow, 3f, Offset(rc.x - rr * 0.4f, rc.y - rr * 0.3f))

        // Left icon tiles.
        val tile = 30f
        val gap = 8f
        for (i in 0 until 4) {
            val x = 10f
            val y = 30f + i * (tile + gap)
            drawRoundRect(
                color = hud,
                topLeft = Offset(x, y),
                size = Size(tile, tile),
                cornerRadius = CornerRadius(6f, 6f),
                style = Stroke(1.2f),
            )
            val cx = x + tile / 2f
            val cy = y + tile / 2f
            when (i) {
                0 -> { // cube
                    val r = 7f
                    drawRect(hud, Offset(cx - r, cy - r * 0.6f), Size(r * 2f, r * 1.7f), style = Stroke(1.2f))
                    drawLine(hud, Offset(cx - r, cy - r * 0.6f), Offset(cx - r * 0.4f, cy - r * 1.2f), 1.1f)
                    drawLine(hud, Offset(cx + r, cy - r * 0.6f), Offset(cx + r * 0.4f, cy - r * 1.2f), 1.1f)
                    drawLine(hud, Offset(cx - r * 0.4f, cy - r * 1.2f), Offset(cx + r * 0.4f, cy - r * 1.2f), 1.1f)
                }
                1 -> { // dot grid
                    for (a in -1..1) {
                        for (b in -1..1) drawCircle(hud, 1.6f, Offset(cx + a * 7f, cy + b * 7f))
                    }
                }
                2 -> { // person
                    drawCircle(hud, 3f, Offset(cx, cy - 6f), style = Stroke(1.2f))
                    drawLine(hud, Offset(cx, cy - 2f), Offset(cx, cy + 5f), 1.4f)
                    drawLine(hud, Offset(cx, cy - 1f), Offset(cx - 5f, cy + 3f), 1.2f)
                    drawLine(hud, Offset(cx, cy - 1f), Offset(cx + 5f, cy + 3f), 1.2f)
                }
                else -> { // crosshair
                    drawCircle(hud, 6f, Offset(cx, cy), style = Stroke(1.2f))
                    drawLine(hud, Offset(cx - 9f, cy), Offset(cx + 9f, cy), 1.1f)
                    drawLine(hud, Offset(cx, cy - 9f), Offset(cx, cy + 9f), 1.1f)
                }
            }
        }
    }
}

private fun kindColor(kind: String): Color = when (kind.lowercase()) {
    "residential", "apartments", "house", "detached", "semidetached_house", "terrace",
    "dormitory", "bungalow", "cabin" -> Color(0xFF3E7C9E)
    "commercial", "retail", "supermarket", "office", "hotel", "mall",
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
) {
    Canvas(modifier) {
        val b = plan.bounds
        val pad = 16f
        val scale = min((size.width - pad * 2) / b.width, (size.height - pad * 2) / b.height)
        val ox = (size.width - b.width * scale) / 2f - b.minX * scale
        val oy = (size.height + b.height * scale) / 2f + b.maxY * scale

        fun pt(p: Vec2): Offset = Offset(ox + p.x * scale, oy - p.y * scale)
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
