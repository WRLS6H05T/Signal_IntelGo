package dev.skyward.rf.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.skyward.rf.core.Geo
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.urban.Building
import dev.skyward.rf.urban.BuildingMeshBuilder
import dev.skyward.rf.urban.BuildingSource
import dev.skyward.rf.urban.IndoorMap
import dev.skyward.rf.urban.LocalFrame
import dev.skyward.rf.urban.PlanLine
import dev.skyward.rf.urban.PlanMark
import dev.skyward.rf.urban.PlanSketch
import dev.skyward.rf.urban.Rect2
import dev.skyward.rf.urban.Vec2
import dev.skyward.rf.urban.Vec3
import dev.skyward.rf.urban.cross
import dev.skyward.rf.urban.dot
import dev.skyward.rf.urban.normalize
import dev.skyward.rf.urban.snapPlanPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The phone's 3D Urban Scanner on the desk.
 *
 * It reads the same keyless building sources through the shared [BuildingSource], draws real
 * footprints and heights as solid prisms, and draws the selected building as a green hologram
 * wireframe like a cutaway. Real indoor rooms, stairs and doors come from OpenStreetMap; nothing
 * is simulated. SOLO hides every other building and street. PLAN can draw and scale a sketch on
 * the real footprint.
 */
@Composable
internal fun UrbanPane(
    modifier: Modifier = Modifier,
    observer: LatLon?,
    urban: BuildingSource,
    limit: Int,
    onLimit: (Int) -> Unit,
) {
    val state by urban.state.collectAsState()
    val indoorState by urban.indoor.collectAsState()
    val scope = rememberCoroutineScope()
    var selectedId by remember { mutableStateOf<String?>(null) }
    var solo by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf(0) } // 0 3D, 1 CSI 3D, 2 PLAN
    var yaw by remember { mutableStateOf(205f) }
    var pitch by remember { mutableStateOf(26f) }
    var zoom by remember { mutableStateOf(1f) }
    var panE by remember { mutableStateOf(0f) }
    var panN by remember { mutableStateOf(0f) }
    var planPanX by remember { mutableStateOf(0f) }
    var planPanY by remember { mutableStateOf(0f) }
    var planZoom by remember { mutableStateOf(1f) }
    var drawPlan by remember { mutableStateOf(false) }
    var planTool by remember { mutableStateOf("wall") }
    var planAnchor by remember { mutableStateOf<Vec2?>(null) }
    var sketches by remember { mutableStateOf<Map<String, PlanSketch>>(emptyMap()) }

    val selected = state.buildings.firstOrNull { it.id == selectedId } ?: state.buildings.firstOrNull()
    LaunchedEffect(selected?.id) {
        selected?.let { urban.loadIndoor(it) }
    }
    LaunchedEffect(observer?.lat, observer?.lon, limit) {
        if (observer == null) return@LaunchedEffect
        while (true) {
            val o = observer
            val s = urban.state.value
            if (!s.loading) {
                val c0 = s.centre
                val moved = c0 == null || Geo.distanceM(c0.lat, c0.lon, o.lat, o.lon) > 60.0
                if (moved || s.limit != limit) {
                    urban.refresh(o, force = s.limit != limit, limit = limit)
                }
            }
            delay(5_000L)
        }
    }

    Column(modifier.fillMaxSize().background(Desk.bg).padding(14.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Desk.panel)
                .border(1.dp, Desk.line, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("3D URBAN SCANNER", color = Desk.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Text(state.status, color = if (state.loading) Desk.accent else Desk.dim, fontSize = 10.sp, fontFamily = Desk.mono)
            Spacer(Modifier.weight(1f))
            Text("BUILDINGS", color = Desk.dim, fontSize = 9.sp, fontFamily = Desk.mono)
            for (n in BuildingSource.NEAREST_BUILDINGS_OPTIONS) {
                UChip("$n", n == limit) { onLimit(n) }
            }
            UChip("SOLO", solo) { solo = !solo }
            UChip("3D", view == 0) { view = 0 }
            UChip("CSI 3D", view == 1) { view = 1 }
            UChip("PLAN", view == 2) { view = 2 }
            UChip("SCAN", true) {
                val o = observer
                if (o != null && !state.loading) {
                    scope.launch { urban.refresh(o, force = true, limit = limit) }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF050A11))
                        .border(1.dp, Desk.line, RoundedCornerShape(12.dp)),
                ) {
                    if (selected != null) {
                        when (view) {
                            0 -> Urban3DCanvas(
                                state = state,
                                selected = selected,
                                indoor = indoorState.map?.takeIf { it.buildingId == selected.id },
                                sketch = sketches[selected.id],
                                observer = observer,
                                csiMode = false,
                                solo = solo,
                                yaw = yaw,
                                pitch = pitch,
                                zoom = zoom,
                                panE = panE,
                                panN = panN,
                                onOrbit = { dx, dy ->
                                    yaw = (yaw - dx * 0.35f) % 360f
                                    pitch = (pitch + dy * 0.25f).coerceIn(6f, 78f)
                                },
                                onPan = { de, dn ->
                                    panE += de
                                    panN += dn
                                },
                                onPick = { id ->
                                    selectedId = id
                                    yaw = 205f
                                    pitch = 26f
                                    zoom = 1f
                                    panE = 0f
                                    panN = 0f
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                            1 -> Urban3DCanvas(
                                state = state,
                                selected = selected,
                                indoor = indoorState.map?.takeIf { it.buildingId == selected.id },
                                sketch = sketches[selected.id],
                                observer = observer,
                                csiMode = true,
                                solo = solo,
                                yaw = yaw,
                                pitch = pitch,
                                zoom = zoom,
                                panE = 0f,
                                panN = 0f,
                                onOrbit = { dx, dy ->
                                    yaw = (yaw - dx * 0.35f) % 360f
                                    pitch = (pitch + dy * 0.25f).coerceIn(6f, 78f)
                                },
                                onPan = { _, _ -> },
                                onPick = { id ->
                                    selectedId = id
                                    yaw = 205f
                                    pitch = 26f
                                    zoom = 1f
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                            else -> PlanSketchArea(
                                selected = selected,
                                indoor = indoorState.map?.takeIf { it.buildingId == selected.id },
                                sketch = sketches[selected.id] ?: PlanSketch(),
                                anchor = planAnchor,
                                tool = planTool,
                                onTap = { raw ->
                                    val pt = snapPlanPoint(raw, 0.25f)
                                    val cur = sketches[selected.id] ?: PlanSketch()
                                    if (planTool == "sink") {
                                        sketches = sketches + (selected.id to cur.copy(marks = cur.marks + PlanMark(pt, "sink")))
                                    } else {
                                        val anchor = planAnchor
                                        if (anchor == null) {
                                            planAnchor = pt
                                        } else if (anchor.distanceTo(pt) > 0.05f) {
                                            val next = cur.copy(lines = cur.lines + PlanLine(anchor, pt, planTool))
                                            sketches = sketches + (selected.id to next)
                                            planAnchor = if (planTool == "wall") pt else null
                                        }
                                    }
                                },
                                panX = planPanX,
                                panY = planPanY,
                                zoom = planZoom,
                                draw = drawPlan,
                                onPan = { dx, dy ->
                                    planPanX += dx
                                    planPanY += dy
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    } else {
                        Text(
                            if (observer == null) "Set an observer in SETUP or give a board a GPS fix."
                            else "Tap SCAN to load real buildings near the observer.",
                            color = Desk.dim,
                            fontSize = 12.sp,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    Column(
                        Modifier.align(Alignment.BottomStart).padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (view == 2 && drawPlan) {
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                for ((key, label) in listOf(
                                    "wall" to "WALL", "door" to "DOOR", "window" to "WINDOW",
                                    "counter" to "COUNTER", "sink" to "SINK",
                                )) {
                                    UChip(label, planTool == key) {
                                        planTool = key
                                        planAnchor = null
                                    }
                                }
                                UChip("END", false) { planAnchor = null }
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            when (view) {
                                2 -> {
                                    UChip("DRAW", drawPlan) {
                                        drawPlan = !drawPlan
                                        planAnchor = null
                                        planPanX = 0f
                                        planPanY = 0f
                                        planZoom = 1f
                                    }
                                    UChip("-", false) { planZoom = (planZoom / 1.3f).coerceIn(0.3f, 20f) }
                                    UChip("+", false) { planZoom = (planZoom * 1.3f).coerceIn(0.3f, 20f) }
                                    UChip("FIT", false) {
                                        planPanX = 0f
                                        planPanY = 0f
                                        planZoom = 1f
                                    }
                                    UChip("CLEAR", !(sketches[selected?.id]?.isEmpty ?: true)) {
                                        if (selected != null) {
                                            sketches = sketches + (selected.id to PlanSketch())
                                            planAnchor = null
                                        }
                                    }
                                }
                                else -> {
                                    UChip("-", false) { zoom = (zoom / 1.25f).coerceIn(0.3f, 20f) }
                                    UChip("+", false) { zoom = (zoom * 1.25f).coerceIn(0.3f, 20f) }
                                    UChip("RESET", false) {
                                        yaw = 205f
                                        pitch = 26f
                                        zoom = 1f
                                        panE = 0f
                                        panN = 0f
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when (view) {
                        2 -> if (drawPlan) "Click point to point on the real footprint. Lines snap to 0.25 m. WALL keeps going; DOOR, WINDOW and COUNTER take two clicks; SINK takes one. END finishes the wall. Lines show extruded in 3D and CSI 3D."
                        else "PLAN shows the real OSM indoor map when mapped. Click DRAW to sketch your own point-to-point plan. Nothing is generated."
                        1 -> "CSI 3D MAP: drag orbits, +/- zooms. Green wireframe is the selected building with real indoor data."
                        else -> "3D VIEW: drag orbits, +/- zooms, click a building to select it. SOLO shows only the selected building."
                    },
                    color = Desk.dim,
                    fontSize = 9.sp,
                )
            }
            Column(
                Modifier.width(290.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("NEARBY BUILDINGS · CLICK TO SELECT", color = Desk.dim, fontSize = 9.sp, fontFamily = Desk.mono)
                state.buildings.forEach { b ->
                    val sel = b.id == selected?.id
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (sel) Desk.accent.copy(alpha = 0.12f) else Desk.panel)
                            .border(1.dp, if (sel) Desk.accent.copy(alpha = 0.55f) else Desk.line, RoundedCornerShape(7.dp))
                            .clickable {
                                selectedId = b.id
                                yaw = 205f
                                pitch = 26f
                                zoom = 1f
                                panE = 0f
                                panN = 0f
                                planPanX = 0f
                                planPanY = 0f
                                planZoom = 1f
                                planAnchor = null
                            }
                            .padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                b.name.ifBlank { "Building ${b.id.substringAfter('/')}" },
                                color = if (sel) Desk.accent else Desk.text,
                                fontSize = 10.sp,
                                maxLines = 1,
                            )
                            Text(
                                "${b.kind} · ${fmtM(b.heightM)} m · ${b.heightSource}",
                                color = Desk.dim,
                                fontSize = 8.sp,
                                maxLines = 1,
                            )
                        }
                        Text("${b.distanceM.toInt()} m", color = Desk.dim, fontSize = 9.sp, fontFamily = Desk.mono)
                    }
                }
                selected?.let { b ->
                    Spacer(Modifier.height(4.dp))
                    Text("SELECTED BUILDING", color = Desk.dim, fontSize = 9.sp, fontFamily = Desk.mono)
                    Text(b.name.ifBlank { b.id }, color = Desk.text, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text("OSM ID: ${b.id}", color = Desk.dim, fontSize = 8.sp, fontFamily = Desk.mono)
                    Text("Height: ${fmtM(b.heightM)} m (${b.heightSource})", color = Desk.dim, fontSize = 9.sp)
                    Text("Levels: ${b.levels ?: "unknown"} · roof: ${b.roofShape}", color = Desk.dim, fontSize = 9.sp)
                    Text("Ground: ${b.baseElevM?.let { fmtM(it) + " m" } ?: "unknown"}", color = Desk.dim, fontSize = 9.sp)
                    Text("Indoor: ${indoorState.status.ifBlank { "No mapped indoor data" }}", color = Desk.dim, fontSize = 9.sp)
                }
            }
        }
    }
}

private fun fmtM(v: Double): String = String.format(java.util.Locale.US, "%.1f", v)

@Composable
private fun UChip(text: String, active: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (active) Desk.accent else Desk.text,
        fontSize = 9.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) Desk.accent.copy(alpha = 0.16f) else Desk.panelHi)
            .border(1.dp, if (active) Desk.accent.copy(alpha = 0.6f) else Desk.line, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 7.dp, vertical = 4.dp),
    )
}

// ---- 3D / CSI scene -----------------------------------------------------------------

private data class DeskBuilding(
    val building: Building,
    val poly: List<Vec2>,
    val height: Float,
    val selected: Boolean,
    val indoor: IndoorMap?,
    val indoorCenter: Vec2,
)

@Composable
private fun Urban3DCanvas(
    state: dev.skyward.rf.urban.UrbanState,
    selected: Building,
    indoor: IndoorMap?,
    sketch: PlanSketch? = null,
    observer: LatLon?,
    csiMode: Boolean,
    solo: Boolean,
    yaw: Float,
    pitch: Float,
    zoom: Float,
    panE: Float,
    panN: Float,
    onOrbit: (Float, Float) -> Unit,
    onPan: (Float, Float) -> Unit,
    onPick: (String) -> Unit,
    modifier: Modifier,
) {
    val frame = remember(selected.id, csiMode, observer?.lat, observer?.lon, state.centre?.lat, state.centre?.lon) {
        if (csiMode) {
            val o = observer ?: state.centre ?: selected.centre
            LocalFrame(o.lat, o.lon)
        } else {
            LocalFrame(selected.centre.lat, selected.centre.lon)
        }
    }
    val buildings = remember(state.buildings, selected.id, solo, frame, indoor) {
        val list = if (solo) listOf(selected) else state.buildings
            .sortedBy { Geo.distanceM(selected.centre.lat, selected.centre.lon, it.centre.lat, it.centre.lon) }
        list.map { b ->
            val poly = b.footprint.map { frame.toLocal(it.lat, it.lon) }
            DeskBuilding(
                building = b,
                poly = poly,
                height = b.heightM.toFloat().coerceIn(1.5f, 400f),
                selected = b.id == selected.id,
                indoor = if (b.id == selected.id) indoor?.takeIf { it.buildingId == b.id } else null,
                indoorCenter = frame.toLocal(b.centre.lat, b.centre.lon),
            )
        }
    }
    val streets = remember(state.streets, frame, solo) {
        if (solo) emptyList() else state.streets.map { st ->
            st.points.map { frame.toLocal(it.lat, it.lon) }
        }
    }
    val obsLocal = remember(observer, frame) { observer?.let { frame.toLocal(it.lat, it.lon) } }
    val yawState = rememberUpdatedState(yaw)
    val pitchState = rememberUpdatedState(pitch)
    val zoomState = rememberUpdatedState(zoom)
    val panEState = rememberUpdatedState(panE)
    val panNState = rememberUpdatedState(panN)

    Canvas(
        modifier.pointerInput(selected.id, csiMode, solo, state.buildings) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var moved = 0f
                var dragX = 0f
                var dragY = 0f
                do {
                    val event = awaitPointerEvent()
                    val ch = event.changes.firstOrNull { it.pressed } ?: break
                    val dx = ch.position.x - ch.previousPosition.x
                    val dy = ch.position.y - ch.previousPosition.y
                    moved += kotlin.math.abs(dx) + kotlin.math.abs(dy)
                    dragX += dx
                    dragY += dy
                    ch.consume()
                } while (true)
                if (moved > 4f) {
                    onOrbit(dragX, dragY)
                } else {
                    val id = pickDeskBuilding(
                        buildings, frame, selected, csiMode, solo,
                        yawState.value, pitchState.value, zoomState.value, panEState.value, panNState.value,
                        size.width.toFloat(), size.height.toFloat(), down.position.x, down.position.y,
                    )
                    if (id != null) onPick(id)
                }
            }
        },
    ) {
        val w = size.width
        val h = size.height
        drawRect(Color(0xFF050A11), Offset.Zero, size = size)
        val selB = buildings.firstOrNull { it.selected } ?: return@Canvas
        val selMesh = BuildingMeshBuilder.build(selB.poly, selB.height, selB.building.roofShape)
        val extent = selMesh.bounds().let { b ->
            max(b[2] - b[0], b[3] - b[1]).coerceAtLeast(8f)
        }
        val selHeight = selB.height
        val targetZ = if (csiMode) 6f else selHeight * 0.45f
        val target = Vec3(if (csiMode) 0f else panE, if (csiMode) 0f else panN, targetZ)
        var fitR = 0f
        for (b in buildings) for (p in b.poly) {
            fitR = max(fitR, hypot(p.x - target.x, p.y - target.y))
        }
        val baseDist = if (csiMode) 25f else (extent * 2.2f + 18f).coerceIn(30f, 520f)
        val dist = max(baseDist, fitR * 1.35f + 25f) / zoom.coerceIn(0.3f, 20f)
        val yawR = Math.toRadians(yaw.toDouble())
        val pitchR = Math.toRadians(pitch.toDouble())
        val cam = Vec3(
            target.x + (cos(pitchR) * cos(yawR) * dist).toFloat(),
            target.y + (cos(pitchR) * sin(yawR) * dist).toFloat(),
            target.z + (sin(pitchR) * dist).toFloat(),
        )
        val fwd = normalize(target - cam)
        val right = normalize(cross(fwd, Vec3(0f, 0f, 1f)))
        val up = cross(right, fwd)
        val focal = min(w, h) * 1.15f

        fun project(v: Vec3): Offset? {
            val d = v - cam
            val dz = dot(d, fwd)
            if (dz <= 1f) return null
            return Offset(
                w / 2f + dot(d, right) / dz * focal,
                h / 2f - dot(d, up) / dz * focal,
            )
        }
        fun seg(a: Vec3, b: Vec3, col: Color, width: Float = 1f) {
            val pa = project(a) ?: return
            val pb = project(b) ?: return
            drawLine(col, pa, pb, strokeWidth = width)
        }
        fun shade(c: Color, k: Float): Color = Color(
            red = (c.red * k).coerceIn(0f, 1f),
            green = (c.green * k).coerceIn(0f, 1f),
            blue = (c.blue * k).coerceIn(0f, 1f),
            alpha = c.alpha,
        )
        fun face(pts: List<Vec3>, fill: Color, edge: Color, width: Float) {
            val out = ArrayList<Offset>(pts.size)
            for (p in pts) out.add(project(p) ?: return)
            val path = Path()
            path.moveTo(out[0].x, out[0].y)
            for (i in 1 until out.size) path.lineTo(out[i].x, out[i].y)
            path.close()
            drawPath(path, fill)
            drawPath(path, edge, style = Stroke(width))
        }

        // Ground grid, extended to fit every building in the scan.
        val gridStep = when {
            fitR > 1_200f -> 200f
            fitR > 500f -> 100f
            fitR > 180f -> 50f
            extent > 40f -> 40f
            else -> 20f
        }
        val gridExtent = max(520f, fitR + 60f)
        val gridCol = Color(0xFF0C2338)
        var g = -gridExtent
        while (g <= gridExtent) {
            seg(Vec3(g, -gridExtent, 0f), Vec3(g, gridExtent, 0f), gridCol, 1f)
            seg(Vec3(-gridExtent, g, 0f), Vec3(gridExtent, g, 0f), gridCol, 1f)
            g += gridStep
        }
        // Named streets from OpenStreetMap.
        val streetCol = Color(0xFF8FA3B8)
        for (pts in streets) {
            for (i in 0 until pts.size - 1) {
                seg(Vec3(pts[i].x, pts[i].y, 0.05f), Vec3(pts[i + 1].x, pts[i + 1].y, 0.05f), streetCol.copy(alpha = 0.8f), 2f)
            }
        }
        // Other buildings: solid blue prisms with hidden walls culled.
        val ordered = buildings.filter { !it.selected }.sortedByDescending { b ->
            val cx = b.poly.sumOf { it.x.toDouble() } / max(1, b.poly.size)
            val cy = b.poly.sumOf { it.y.toDouble() } / max(1, b.poly.size)
            hypot(cx - cam.x, cy - cam.y)
        }
        val blue = Color(0xFF38B6FF)
        for (b in ordered) {
            val poly = b.poly
            if (poly.size < 3) continue
            var area2 = 0.0
            for (i in poly.indices) {
                val a = poly[i]
                val c = poly[(i + 1) % poly.size]
                area2 += a.x.toDouble() * c.y - c.x.toDouble() * a.y
            }
            val ccw = area2 >= 0.0
            for (i in poly.indices) {
                val a = poly[i]
                val c = poly[(i + 1) % poly.size]
                val dx = c.x - a.x
                val dy = c.y - a.y
                if (dx * dx + dy * dy < 1e-6f) continue
                val nx = if (ccw) dy else -dy
                val ny = if (ccw) -dx else dx
                val mx = (a.x + c.x) / 2f
                val my = (a.y + c.y) / 2f
                if (nx * (cam.x - mx) + ny * (cam.y - my) <= 0f) continue
                val nl = sqrt(nx * nx + ny * ny).coerceAtLeast(1e-5f)
                val lum = (0.68f + 0.32f * ((nx / nl) * -0.55f + (ny / nl) * 0.83f)).coerceIn(0.45f, 1.05f)
                face(
                    listOf(Vec3(a.x, a.y, 0f), Vec3(c.x, c.y, 0f), Vec3(c.x, c.y, b.height), Vec3(a.x, a.y, b.height)),
                    shade(Color(0xFF0B3F5E), lum),
                    blue.copy(alpha = 0.75f),
                    1f,
                )
            }
            if (cam.z > b.height) {
                face(poly.map { Vec3(it.x, it.y, b.height) }, Color(0xFF125B82), blue.copy(alpha = 0.9f), 1.2f)
            }
        }
        // Selected building: green wireframe cutaway with real indoor data only.
        val holo = Color(0xFF35F2A0)
        val amber = Color(0xFFFFC857)
        val sp = selB.poly
        if (sp.size >= 3) {
            for (i in sp.indices) {
                val a = sp[i]
                val b = sp[(i + 1) % sp.size]
                seg(Vec3(a.x, a.y, 0f), Vec3(b.x, b.y, 0f), holo.copy(alpha = 0.7f), 1.1f)
                seg(Vec3(a.x, a.y, selHeight), Vec3(b.x, b.y, selHeight), holo.copy(alpha = 0.95f), 1.5f)
                seg(Vec3(a.x, a.y, 0f), Vec3(a.x, a.y, selHeight), holo.copy(alpha = 0.35f), 1f)
            }
        }
        val map = selB.indoor
        if (map != null && (!map.isEmpty || map.parking.isNotEmpty())) {
            val c0 = selB.indoorCenter
            fun world(p: Vec2) = Vec2(c0.x + p.x, c0.y + p.y)
            val span = (map.maxLevel - map.minLevel + 1).coerceAtLeast(1)
            val fh = selHeight / span
            fun lz(level: Int) = (level - map.minLevel) * fh
            fun contour(points: List<Vec2>, z: Float, fill: Color, edge: Color, width: Float): List<Vec2>? {
                if (points.size < 3) return null
                val pts = ArrayList<Offset>(points.size)
                for (p in points) pts.add(project(Vec3(p.x, p.y, z)) ?: return null)
                val path = Path()
                path.moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
                path.close()
                drawPath(path, fill)
                drawPath(path, edge, style = Stroke(width))
                return points
            }
            for (lot in map.parking) {
                contour(lot.map { world(it) }, 0.04f, holo.copy(alpha = 0.04f), holo.copy(alpha = 0.45f), 1.2f)
            }
            for (r in map.rooms) {
                val pts = r.poly.map { world(it) }
                val z = lz(r.level)
                val drawn = contour(pts, z, holo.copy(alpha = if (r.kind == "corridor") 0.03f else 0.07f), holo.copy(alpha = 0.85f), 1.2f)
                if (drawn != null && r.kind != "corridor") {
                    for (p in drawn) seg(Vec3(p.x, p.y, z), Vec3(p.x, p.y, z + fh * 0.9f), holo.copy(alpha = 0.16f), 1f)
                }
            }
            for (st in map.stairs) {
                val pts = st.poly.map { world(it) }
                val z0 = lz(st.level)
                val z1 = z0 + fh
                val drawn = contour(pts, z0, amber.copy(alpha = 0.18f), amber.copy(alpha = 0.95f), 1.8f)
                if (drawn != null) {
                    for (i in drawn.indices) {
                        val a = drawn[i]
                        val c = drawn[(i + 1) % drawn.size]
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
        // User-drawn plan walls from PLAN, extruded to building height.
        if (sketch != null && !sketch.isEmpty) {
            val c0 = selB.indoorCenter
            fun sw(p: Vec2) = Vec2(c0.x + p.x, c0.y + p.y)
            val cyan = Color(0xFF9BEFFF)
            val tan = Color(0xFFE8B86D)
            fun slab(a: Vec2, c: Vec2, z0: Float, z1: Float, fill: Color, edge: Color) {
                face(
                    listOf(Vec3(a.x, a.y, z0), Vec3(c.x, c.y, z0), Vec3(c.x, c.y, z1), Vec3(a.x, a.y, z1)),
                    fill, edge, 1.5f,
                )
            }
            for (ln in sketch.lines) {
                val a = sw(ln.a)
                val c = sw(ln.b)
                when (ln.kind) {
                    "door" -> slab(a, c, 0f, min(selHeight, 2.1f), amber.copy(alpha = 0.28f), amber)
                    "window" -> {
                        val z0 = min(selHeight, selHeight * 0.35f)
                        slab(a, c, z0, min(selHeight, z0 + 1.2f), cyan.copy(alpha = 0.25f), cyan)
                    }
                    "counter" -> slab(a, c, 0f, min(selHeight, 0.9f), tan.copy(alpha = 0.30f), tan)
                    else -> slab(a, c, 0f, selHeight, holo.copy(alpha = 0.12f), holo.copy(alpha = 0.9f))
                }
            }
            for (m in sketch.marks) {
                if (m.kind == "sink") {
                    val p = sw(m.at)
                    val z1 = min(selHeight, 0.85f)
                    val d = 0.25f
                    val q = listOf(
                        Vec2(p.x - d, p.y - d), Vec2(p.x + d, p.y - d),
                        Vec2(p.x + d, p.y + d), Vec2(p.x - d, p.y + d),
                    )
                    face(q.map { Vec3(it.x, it.y, z1) }, cyan.copy(alpha = 0.35f), cyan, 1.4f)
                    for (pt in q) seg(Vec3(pt.x, pt.y, 0f), Vec3(pt.x, pt.y, z1), cyan, 1.1f)
                }
            }
        }
        if (obsLocal != null && !solo) {
            project(Vec3(obsLocal.x, obsLocal.y, 1.7f))?.let { p ->
                drawCircle(Desk.cyan.copy(alpha = 0.25f), 10f, p)
                drawCircle(Desk.cyan, 10f, p, style = Stroke(2f))
            }
        }
    }
}

private fun pickDeskBuilding(
    buildings: List<DeskBuilding>,
    frame: LocalFrame,
    selected: Building,
    csiMode: Boolean,
    solo: Boolean,
    yawDeg: Float,
    pitchDeg: Float,
    zoom: Float,
    panE: Float,
    panN: Float,
    w: Float,
    h: Float,
    tapX: Float,
    tapY: Float,
): String? {
    if (w <= 0f || h <= 0f || solo) return null
    val selB = buildings.firstOrNull { it.selected } ?: return null
    val selMesh = BuildingMeshBuilder.build(selB.poly, selB.height, selB.building.roofShape)
    val extent = selMesh.bounds().let { max(it[2] - it[0], it[3] - it[1]) }.coerceAtLeast(8f)
    val targetZ = if (csiMode) 6f else selB.height * 0.45f
    val target = Vec3(if (csiMode) 0f else panE, if (csiMode) 0f else panN, targetZ)
    var fitR = 0f
    for (b in buildings) for (p in b.poly) fitR = max(fitR, hypot(p.x - target.x, p.y - target.y))
    val baseDist = if (csiMode) 25f else (extent * 2.2f + 18f).coerceIn(30f, 520f)
    val dist = max(baseDist, fitR * 1.35f + 25f) / zoom.coerceIn(0.3f, 20f)
    val yaw = Math.toRadians(yawDeg.toDouble())
    val pitch = Math.toRadians(pitchDeg.toDouble())
    val cam = Vec3(
        target.x + (cos(pitch) * cos(yaw) * dist).toFloat(),
        target.y + (cos(pitch) * sin(yaw) * dist).toFloat(),
        target.z + (sin(pitch) * dist).toFloat(),
    )
    val fwd = normalize(target - cam)
    val right = normalize(cross(fwd, Vec3(0f, 0f, 1f)))
    val up = cross(right, fwd)
    val focal = min(w, h) * 1.15f
    fun project(v: Vec3): Offset? {
        val d = v - cam
        val dz = dot(d, fwd)
        if (dz <= 1f) return null
        return Offset(w / 2f + dot(d, right) / dz * focal, h / 2f - dot(d, up) / dz * focal)
    }
    fun contains(poly: List<Offset>, x: Float, y: Float): Boolean {
        var hit = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[j]
            if (((a.y > y) != (b.y > y)) && (x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x)) hit = !hit
            j = i
        }
        return hit
    }
    var best: String? = null
    var bestScore = Float.MAX_VALUE
    for (b in buildings) {
        if (b.poly.size < 3) continue
        val top = ArrayList<Offset>(b.poly.size)
        var visible = true
        for (p in b.poly) {
            val o = project(Vec3(p.x, p.y, b.height))
            if (o == null) { visible = false; break }
            top.add(o)
        }
        if (!visible || top.size < 3) continue
        val hit = contains(top, tapX, tapY)
        var cx = 0f
        var cy = 0f
        for (p in top) { cx += p.x; cy += p.y }
        cx /= top.size
        cy /= top.size
        val score = if (hit) hypot(cx - tapX, cy - tapY) else Float.MAX_VALUE
        if (score < bestScore) {
            bestScore = score
            best = b.building.id
        }
    }
    return best
}

// ---- PLAN sketch --------------------------------------------------------------------

private class DeskPlanView(
    private val bounds: Rect2,
    val w: Float,
    val h: Float,
    private val panX: Float,
    private val panY: Float,
    private val zoom: Float,
) {
    private val bw = max(1f, bounds.width)
    private val bh = max(1f, bounds.height)
    private val pad = 20f
    val baseScale = min((w - pad * 2) / bw, (h - pad * 2) / bh)
    private val ox = (w - bw * baseScale) / 2f - bounds.minX * baseScale
    private val oy = (h - bh * baseScale) / 2f + bounds.maxY * baseScale

    fun toScreen(p: Vec2): Offset {
        val bx = ox + p.x * baseScale
        val by = oy - p.y * baseScale
        return Offset(w / 2f + panX + (bx - w / 2f) * zoom, h / 2f + panY + (by - h / 2f) * zoom)
    }

    fun toWorld(o: Offset): Vec2 {
        val bx = (o.x - w / 2f - panX) / zoom + w / 2f
        val by = (o.y - h / 2f - panY) / zoom + h / 2f
        return Vec2((bx - ox) / baseScale, (oy - by) / baseScale)
    }
}

@Composable
private fun PlanSketchArea(
    selected: Building,
    indoor: IndoorMap?,
    sketch: PlanSketch,
    anchor: Vec2?,
    tool: String,
    onTap: (Vec2) -> Unit,
    panX: Float,
    panY: Float,
    zoom: Float,
    draw: Boolean,
    onPan: (Float, Float) -> Unit,
    modifier: Modifier,
) {
    val frame = remember(selected.id) { LocalFrame(selected.centre.lat, selected.centre.lon) }
    val footprint = remember(selected.id, selected.footprint) {
        selected.footprint.map { frame.toLocal(it.lat, it.lon) }
    }
    val bounds = remember(footprint) {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in footprint) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        Rect2(minX - 1.5f, minY - 1.5f, maxX + 1.5f, maxY + 1.5f)
    }
    val latestOnTap = rememberUpdatedState(onTap)
    val panXState = rememberUpdatedState(panX)
    val panYState = rememberUpdatedState(panY)
    val zoomState = rememberUpdatedState(zoom)

    Canvas(
        modifier.pointerInput(selected.id, draw) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var moved = 0f
                var dragX = 0f
                var dragY = 0f
                do {
                    val event = awaitPointerEvent()
                    val ch = event.changes.firstOrNull { it.pressed } ?: break
                    val dx = ch.position.x - ch.previousPosition.x
                    val dy = ch.position.y - ch.previousPosition.y
                    moved += kotlin.math.abs(dx) + kotlin.math.abs(dy)
                    dragX += dx
                    dragY += dy
                    ch.consume()
                } while (true)
                if (moved > 4f) {
                    onPan(dragX, dragY)
                } else if (draw) {
                    val view = DeskPlanView(
                        bounds, size.width.toFloat(), size.height.toFloat(),
                        panXState.value, panYState.value, zoomState.value,
                    )
                    latestOnTap.value(view.toWorld(down.position))
                }
            }
        },
    ) {
        val w = size.width
        val h = size.height
        drawRect(Color(0xFF07111B), Offset.Zero, size = size)
        val view = DeskPlanView(bounds, w, h, panX, panY, zoom)
        val gridCol = Color(0xFF0C2338)
        val step = if (max(bounds.width, bounds.height) > 60f) 5f else 1f
        var gx = kotlin.math.floor(bounds.minX / step) * step
        while (gx <= bounds.maxX) {
            drawLine(gridCol, view.toScreen(Vec2(gx, bounds.minY)), view.toScreen(Vec2(gx, bounds.maxY)), 1f)
            gx += step
        }
        var gy = kotlin.math.floor(bounds.minY / step) * step
        while (gy <= bounds.maxY) {
            drawLine(gridCol, view.toScreen(Vec2(bounds.minX, gy)), view.toScreen(Vec2(bounds.maxX, gy)), 1f)
            gy += step
        }
        fun pathOf(points: List<Vec2>): Path {
            val path = Path()
            if (points.isEmpty()) return path
            val p0 = view.toScreen(points[0])
            path.moveTo(p0.x, p0.y)
            for (i in 1 until points.size) {
                val p = view.toScreen(points[i])
                path.lineTo(p.x, p.y)
            }
            return path
        }
        if (footprint.size >= 3) {
            val path = pathOf(footprint)
            path.close()
            drawPath(path, Color(0xFF38B6FF).copy(alpha = 0.06f))
            drawPath(path, Color(0xFF38B6FF).copy(alpha = 0.8f), style = Stroke(1.8f))
        }
        // Real OpenStreetMap indoor map when mapped.
        if (indoor != null && (!indoor.isEmpty || indoor.parking.isNotEmpty())) {
            for (lot in indoor.parking) {
                val path = pathOf(lot)
                path.close()
                drawPath(path, Desk.cyan.copy(alpha = 0.06f))
                drawPath(path, Desk.cyan.copy(alpha = 0.5f), style = Stroke(1.2f))
            }
            for (r in indoor.rooms) {
                val path = pathOf(r.poly)
                path.close()
                drawPath(path, Desk.cyan.copy(alpha = if (r.kind == "corridor") 0.08f else 0.12f))
                drawPath(path, Desk.cyan.copy(alpha = 0.85f), style = Stroke(1.4f))
            }
            for (s in indoor.stairs) {
                val path = pathOf(s.poly)
                path.close()
                drawPath(path, Color(0xFF9BEFFF).copy(alpha = 0.18f))
                drawPath(path, Color(0xFF9BEFFF).copy(alpha = 0.95f), style = Stroke(2.2f))
            }
            for (d in indoor.doors) {
                val p = view.toScreen(d.at)
                val col = if (d.exit || d.exterior) Desk.warn else Color(0xFFFFE14D)
                drawLine(col, Offset(p.x, p.y - 6f), Offset(p.x, p.y + 6f), strokeWidth = 2.5f)
                drawCircle(col, 3.5f, p)
            }
        }
        // Point-to-point user plan with door, window, counter and sink marks.
        val wallCol = Color(0xFF35F2A0)
        val doorCol = Color(0xFFFFC857)
        val windowCol = Color(0xFF9BEFFF)
        val counterCol = Color(0xFFE8B86D)
        for (ln in sketch.lines) {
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
                }
                else -> {
                    drawLine(wallCol, a, b, strokeWidth = 2.2f)
                    drawCircle(wallCol, 2.8f, a)
                    drawCircle(wallCol, 2.8f, b)
                }
            }
        }
        for (m in sketch.marks) {
            if (m.kind == "sink") {
                val p = view.toScreen(m.at)
                drawCircle(Color(0xFF07111B), 8f, p)
                drawCircle(windowCol, 8f, p, style = Stroke(2f))
                drawCircle(windowCol, 3f, p)
                drawLine(windowCol, Offset(p.x - 3f, p.y - 6f), Offset(p.x + 3f, p.y - 6f), 1.6f)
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
