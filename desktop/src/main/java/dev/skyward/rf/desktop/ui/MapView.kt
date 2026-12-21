package dev.skyward.rf.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.skyward.rf.core.BleKind
import dev.skyward.rf.core.BleIdentity
import dev.skyward.rf.core.SignalScale
import dev.skyward.rf.core.WifiSecurity
import dev.skyward.rf.wardrive.WardrivePoint
import androidx.compose.ui.unit.sp
import dev.skyward.rf.core.AircraftView
import dev.skyward.rf.core.CameraKind
import dev.skyward.rf.core.CameraView
import dev.skyward.rf.core.CyberAttackView
import dev.skyward.rf.core.DroneView
import dev.skyward.rf.core.IncidentKind
import dev.skyward.rf.core.IncidentView
import dev.skyward.rf.core.KiwiSdrView
import dev.skyward.rf.core.Layer
import dev.skyward.rf.core.TrafficKind
import dev.skyward.rf.peer.PeerProtocol
import dev.skyward.rf.core.Geo
import dev.skyward.rf.core.MeshNode
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.core.SatView
import dev.skyward.rf.sky.AircraftEase
import dev.skyward.rf.sky.CyberThreatSource
import dev.skyward.rf.sky.SatTracker
import dev.skyward.rf.sky.greatCirclePoint
import dev.skyward.rf.sky.SatelliteEase
import dev.skyward.rf.desktop.hardware.BoardState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Which layers are drawn. The INTEL rows switch them, exactly as the app's table does. */
data class GlobeLayers(
    val sats: Boolean = true,
    /** Live cyber attacks: on by default, matching the phone. */
    val cyber: Boolean = true,
    val aircraft: Boolean = true,
    val boards: Boolean = true,
    val wifi: Boolean = true,
    val ble: Boolean = true,
    /** The mesh feeds cost a broker connection, so they are off until asked for. */
    val mesh: Boolean = false,
    /** BLE Remote ID costs a scanner process on this machine; also off by default. */
    val drones: Boolean = false,
    /** Mapped cameras, public receivers and live dispatch feeds: fetched only when switched on. */
    val cameras: Boolean = false,
    val kiwis: Boolean = false,
    val wrecks: Boolean = false,
    val medics: Boolean = false,
    val traffic: Boolean = false,
)

object WorldLand {

    private var rings: Array<FloatArray> = emptyArray()

    /**
     * Natural Earth 110m land, the same asset the phone bundles.
     *
     * On the phone it is an Android asset; here it is a classpath resource, so the desk ships
     * the identical world outline instead of a second, differently simplified one.
     */
    fun rings(): Array<FloatArray> {
        if (rings.isNotEmpty()) return rings
        rings = runCatching {
            val stream = WorldLand::class.java.getResourceAsStream("/world_land.txt") ?: return emptyArray()
            stream.bufferedReader().useLines { lines ->
                val out = ArrayList<FloatArray>(160)
                var first = true
                for (raw in lines) {
                    if (first) { first = false; continue }
                    val parts = raw.trim().split(' ')
                    if (parts.size < 6 || parts.size % 2 != 0) continue
                    val arr = FloatArray(parts.size)
                    var ok = true
                    for (i in parts.indices) {
                        val v = parts[i].toFloatOrNull()
                        if (v == null) { ok = false; break }
                        arr[i] = v / 100f
                    }
                    if (ok) out.add(arr)
                }
                out.toTypedArray()
            }
        }.getOrDefault(emptyArray())
        return rings
    }
}

/**
 * The map: a globe at world zoom, a street map when you zoom in.
 *
 * It is one camera and one set of markers. The ball's radius is derived from the same zoom as
 * the map's scale and the two meet at [MapMath.HANDOFF], so the projection can be blended on
 * every point without anything jumping: the sphere and the plane agree on pixels per degree at
 * the centre of the screen, and only the curvature dissolves.
 */
/** One drawn signal, with where it landed, so a click can find it. */
data class MapHit(
    val x: Float,
    val y: Float,
    val kind: String,
    val name: String,
    val address: String,
    val rssi: Int,
    val channel: Int,
    val security: String,
    val companyId: Int = 0,
    val serviceUuids: List<String> = emptyList(),
)

/** How many dots a drive gets before it is sampled, matching the phone's budget. */
private const val DRIVE_DOT_BUDGET = 900


/**
 * A camera move asked for from outside, e.g. showing a drive recorded somewhere else.
 *
 * The span travels rather than a zoom, because the zoom that makes a drive fill the view depends
 * on the size of the map area, which only the drawing side knows.
 */
data class MapFocus(val lat: Double, val lon: Double, val spanDeg: Double, val token: Long)

/** The zoom at which [spanDeg] fills most of a map [minSide] pixels across. */
private fun fitZoom(spanDeg: Double, minSide: Float): Double {
    if (minSide <= 0f) return MapMath.HANDOFF
    val degrees = spanDeg.coerceAtLeast(1e-4)
    val targetPxPerDegree = 0.7 * minSide / degrees
    // Inverts the flat map's scale: worldSize(mapZoom) / 360 pixels per degree.
    val zoom = ln(targetPxPerDegree * 360.0 / 256.0) / ln(2.0) - MapMath.handoffOffset(minSide)
    return zoom.coerceIn(MapMath.MIN_ZOOM, MapMath.MAX_ZOOM)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MapView(
    modifier: Modifier,
    sats: List<SatView>,
    aircraft: List<AircraftView>,
    mesh: List<MeshNode>,
    drones: List<DroneView>,
    boards: List<BoardState>,
    observer: LatLon?,
    layers: GlobeLayers,
    onLayer: (String, Boolean) -> Unit,
    spin: Int,
    onSpin: () -> Unit,
    /** The fixes of a drive picked in Setup: one dot each, coloured by the signal at that fix. */
    track: List<WardrivePoint> = emptyList(),
    /** Where to look when a drive has just been shown; the token changes on every SHOW. */
    focus: MapFocus? = null,
    cameras: List<CameraView> = emptyList(),
    kiwis: List<KiwiSdrView> = emptyList(),
    incidents: List<IncidentView> = emptyList(),
    /** Live cyber attacks: arcs shooting from each source to its target. */
    cyberAttacks: List<CyberAttackView> = emptyList(),
    /** The other device's shared catches: fixed ones only, moving catches are skipped. */
    peerEntities: List<PeerProtocol.Entity> = emptyList(),
) {
    var camLat by remember { mutableStateOf(20.0) }
    var camLon by remember { mutableStateOf(0.0) }
    // 4.0 puts the ball at a comfortable size: the hand-off is 5.5, where it fills the viewport.
    var zoom by remember { mutableStateOf(4.0) }
    // The map's own size, which is what a fitted zoom is measured against.
    var viewW by remember { mutableStateOf(0f) }
    var viewH by remember { mutableStateOf(0f) }
    // What the last frame drew, so a click can be matched to a signal rather than to a rectangle:
    // the dots are laid out in the drawing pass, and nothing else knows where they are.
    val hits = remember { mutableListOf<MapHit>() }
    var picked by remember { mutableStateOf<MapHit?>(null) }
    val rings = remember { WorldLand.rings() }
    val scope = rememberCoroutineScope()
    val tiles = remember { TileStore(scope) }
    val generation = tiles.generation

    // A spinning ball cannot also be pinned to a fix, and a drag is the operator taking hold of
    // it: both stop the spin for as long as they last, as the phone's camera does.
    var dragging by remember { mutableStateOf(false) }
    val globeMode = MapMath.globeBlend(zoom) > 0.5f
    LaunchedEffect(spin, globeMode) {
        if (spin <= 0 || !globeMode) return@LaunchedEffect
        // Same rate as the phone: 1x and 3x of one base turn, so the two speeds read as slow and
        // fast on a sphere rather than as four settings that are nearly the same.
        val degreesPerSecond = 4.5 * spin
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L && !dragging) {
                    val dt = ((now - last) / 1_000_000_000.0).coerceIn(0.0, 0.1)
                    camLon = wrapLon(camLon + degreesPerSecond * dt)
                }
                last = now
            }
        }
    }

    // The first real fix puts the map where the board is, once. After that the camera belongs
    // to the operator: a map that recentres itself on every fix cannot be panned.
    var centred by remember { mutableStateOf(false) }
    LaunchedEffect(observer?.lat, observer?.lon) {
        val where = observer
        if (!centred && where != null) {
            camLat = where.lat
            camLon = where.lon
            centred = true
        }
    }

    // Showing a drive has to move the camera as well as draw it: a drive recorded elsewhere was
    // painted off-screen, so the click looked like it did nothing.
    LaunchedEffect(focus?.token, viewW, viewH) {
        val where = focus ?: return@LaunchedEffect
        if (viewW <= 0f || viewH <= 0f) return@LaunchedEffect
        camLat = where.lat
        camLon = where.lon
        zoom = fitZoom(where.spanDeg, minOf(viewW, viewH))
        centred = true
    }

    // Planes are carried forward from their last reported fix on every frame. The feed answers
    // every ten seconds; redrawing only then left them standing still in between, while a frame
    // clock lets them glide along their own heading and speed at the map's refresh rate.
    // Each new feed list also starts a short slide from the drawn spot to the corrected one, so
    // a turn or a late fix eases into place instead of snapping.
    val ease = remember { AircraftEase() }
    // Satellites use the same ease as the Android map: dead reckoning from the last ECEF fix
    // between ticks, and a short smooth slide onto each new tick instead of a jump.
    val satEase = remember { SatelliteEase() }
    val satKeys = remember { HashSet<String>() }
    SideEffect {
        val now = System.currentTimeMillis()
        ease.onUpdate(aircraft, now)
        satKeys.clear()
        for (sat in sats) {
            satKeys.add(sat.noradId)
            satEase.onUpdate(sat.noradId, sat.fix, sat.lat, sat.lon, now)
        }
        satEase.retain(satKeys)
    }
    var airClockMs by remember { mutableStateOf(0L) }
    val hasMoving = (layers.cyber && cyberAttacks.isNotEmpty()) ||
        (layers.aircraft && aircraft.isNotEmpty()) ||
        (layers.sats && sats.isNotEmpty())
    LaunchedEffect(hasMoving) {
        if (!hasMoving) return@LaunchedEffect
        while (true) {
            withFrameNanos { airClockMs = System.currentTimeMillis() }
        }
    }

    Box(
        modifier
            .background(Desk.bg)
            .onSizeChanged { viewW = it.width.toFloat(); viewH = it.height.toFloat() },
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                // Compose does not clip a canvas to its bounds, and a tile at a negative offset
                // was being drawn over the sensors rail and the title bar.
                .clipToBounds()
                .pointerInput(Unit) {
                    // One loop for both gestures, because they must never be confused: with
                    // detectDragGestures a wheel notch zoomed the map *and* dragged it, since a
                    // scroll can open a drag on the desktop. Scroll only zooms here, and a drag
                    // needs the primary button actually held.
                    awaitPointerEventScope {
                        // A drag is anchored to real press and release events. The wheel on this
                        // platform arrives as Move changes that claim to be pressed, which is how
                        // zooming the map kept dragging it across the world.
                        var pressedAt = 0L
                        var last = Offset.Zero
                        while (true) {
                            val event = awaitPointerEvent()
                            when (event.type) {
                                PointerEventType.Press -> {
                                    dragging = true
                                    pressedAt = System.nanoTime()
                                    last = event.changes.firstOrNull()?.position ?: Offset.Zero
                                }

                                PointerEventType.Release -> {
                                    dragging = false
                                    // A click, not a drag: the press and release share a place and
                                    // arrive together. The nearest dot within a fingertip wins, so
                                    // overlapping signals are still pickable one at a time.
                                    val where = event.changes.firstOrNull()?.position ?: last
                                    val heldMs = (System.nanoTime() - pressedAt) / 1_000_000L
                                    if (heldMs in 1..600L && (where - last).getDistance() < 24f) {
                                        val reach = 16.dp.toPx()
                                        picked = hits
                                            .filter { (Offset(it.x, it.y) - where).getDistance() <= reach }
                                            .minByOrNull { (Offset(it.x, it.y) - where).getDistance() }
                                    }
                                }

                                PointerEventType.Scroll -> {
                                    val delta = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                    // Wheel-up arrives as a negative delta in Compose on Windows,
                                    // so subtracting it means "wheel up zooms in", as on the phone.
                                    if (delta != 0f) {
                                        zoom = (zoom - delta * 0.5).coerceIn(MapMath.MIN_ZOOM, MapMath.MAX_ZOOM)
                                    }
                                }

                                PointerEventType.Move -> {
                                    val change = event.changes.firstOrNull() ?: continue
                                    val drag = change.position - last
                                    last = change.position
                                    // Windows reports a wheel notch as a press plus one large jump,
                                    // which panned the world while zooming it. A hand dragging the
                                    // map holds the button for longer than a frame and moves in
                                    // small steps, so both of those are required here.
                                    val heldMs = (System.nanoTime() - pressedAt) / 1_000_000L
                                    if (!dragging || heldMs < 120L) continue
                                    if (abs(drag.x) > 40f || abs(drag.y) > 40f) continue
                                    if (drag.x == 0f && drag.y == 0f) continue
                                    change.consume()
                                    if (MapMath.globeBlend(zoom) > 0.5f) {
                                        // On the ball a drag turns it; the rate slows as you zoom
                                        // in, so the surface moves with the cursor.
                                        val rate = 0.22 * (4.0 / zoom)
                                        camLon = wrapLon(camLon - drag.x * rate)
                                        camLat = (camLat + drag.y * rate).coerceIn(-80.0, 80.0)
                                    } else {
                                        val world = MapMath.worldSize(zoom)
                                        camLon = wrapLon(camLon - drag.x / world * 360.0)
                                        camLat = Geo.normToLat((Geo.latToNorm(camLat) - drag.y / world).coerceIn(0.0, 1.0))
                                    }
                                }

                                else -> Unit
                            }
                        }
                    }
                },
        ) {
            // The hit list is rebuilt from scratch every frame: a signal that scrolled away must
            // stop being clickable, and a stale dot would select a network no longer under the
            // pointer.
            hits.clear()
            // Reading the tile counter here is what redraws the frame in which a new tile lands.
            drawMap(
                rings = rings,
                tiles = tiles,
                generation = generation,
                airNowMs = airClockMs,
                ease = ease,
                satEase = satEase,
                camLat = camLat,
                camLon = camLon,
                zoom = zoom,
                sats = if (layers.sats) sats else emptyList(),
                aircraft = if (layers.aircraft) aircraft else emptyList(),
                mesh = if (layers.mesh) mesh else emptyList(),
                drones = if (layers.drones) drones else emptyList(),
                boards = boards,
                observer = observer,
                layers = layers,
                track = track,
                hits = hits,
                cameras = if (layers.cameras) cameras else emptyList(),
                kiwis = if (layers.kiwis) kiwis else emptyList(),
                incidents = incidents,
                cyberAttacks = if (layers.cyber) cyberAttacks else emptyList(),
                peerEntities = peerEntities,
            )
        }

        picked?.let { hit ->
            SignalCard(
                hit = hit,
                modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
                onClose = { picked = null },
            )
        }

        Text(
            "© OpenStreetMap contributors",
            color = Desk.dim.copy(alpha = 0.8f),
            fontSize = 9.sp,
            fontFamily = Desk.mono,
            modifier = Modifier.align(Alignment.BottomCenter).padding(14.dp),
        )

        Row(
            Modifier.align(Alignment.BottomEnd).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Read through getters: the spin writes the camera every frame, and a read of it
            // here recomposed the whole view - tiles, canvas node and every button - on every
            // one of those frames. Behind the getters it reaches this Text and nothing else.
            CameraReadout(zoom = { zoom }, camLat = { camLat }, camLon = { camLon })
            Spacer(Modifier.width(8.dp))
            // The ball and the plane are one zoom, so the toggle only has to land on the far side of
            // the hand-off; the camera stays where the operator left it either way.
            MapButton(if (MapMath.globeBlend(zoom) > 0.5f) "MAP" else "GLOBE") {
                zoom = if (MapMath.globeBlend(zoom) > 0.5f) MapMath.HANDOFF + 1.0 else 4.0
            }
            Spacer(Modifier.width(6.dp))
            MapButton(if (spin > 0) "SPIN ${if (spin == 2) "3X" else "1X"}" else "SPIN") { onSpin() }
            Spacer(Modifier.width(6.dp))
            MapButton("−") { zoom = (zoom - 1.0).coerceIn(MapMath.MIN_ZOOM, MapMath.MAX_ZOOM) }
            Spacer(Modifier.width(6.dp))
            MapButton("+") { zoom = (zoom + 1.0).coerceIn(MapMath.MIN_ZOOM, MapMath.MAX_ZOOM) }
            Spacer(Modifier.width(6.dp))
            MapButton("◎") {
                zoom = 4.0
                camLat = 20.0
                camLon = 0.0
            }
        }
    }
}

/**
 * The zoom and the centre in the bottom corner, read through getters rather than as values.
 *
 * The ball's spin moves the camera's longitude once a frame, and this label is the one thing in
 * the view that has to follow it in composition. Taken as plain arguments the read
 * happened in the map's own body, so the whole view recomposed per frame for a corner of text.
 * The text still changes every frame - the longitude is on it - but nothing else does.
 */
@Composable
private fun CameraReadout(
    zoom: () -> Double,
    camLat: () -> Double,
    camLon: () -> Double,
) {
    val z = zoom()
    val text = (if (MapMath.globeBlend(z) > 0.5f) "GLOBE" else "MAP") +
        " ${String.format("%.1f", z)} · ${String.format("%.3f, %.3f", camLat(), camLon())}"
    Text(text, color = Desk.dim, fontSize = 10.sp, fontFamily = Desk.mono)
}

@Composable
private fun MapButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .background(Desk.panel.copy(alpha = 0.92f), RoundedCornerShape(6.dp))
            .border(1.dp, Desk.line, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(label, color = Desk.text, fontSize = 12.sp, fontFamily = Desk.mono)
    }
}


private fun wrapLon(lon: Double): Double = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

private fun DrawScope.drawMap(
    rings: Array<FloatArray>,
    tiles: TileStore,
    generation: Int,
    airNowMs: Long,
    ease: AircraftEase,
    satEase: SatelliteEase,
    camLat: Double,
    camLon: Double,
    zoom: Double,
    sats: List<SatView>,
    aircraft: List<AircraftView>,
    mesh: List<MeshNode>,
    drones: List<DroneView>,
    boards: List<BoardState>,
    observer: LatLon?,
    layers: GlobeLayers,
    track: List<WardrivePoint>,
    hits: MutableList<MapHit>,
    cameras: List<CameraView>,
    kiwis: List<KiwiSdrView>,
    incidents: List<IncidentView>,
    cyberAttacks: List<CyberAttackView>,
    peerEntities: List<PeerProtocol.Entity>,
) {
    @Suppress("UNUSED_EXPRESSION")
    generation

    val t = MapMath.globeBlend(zoom)
    val width = size.width
    val height = size.height
    // The ball and the plane are two views of one zoom: the ball's radius follows it, and the
    // map runs at the zoom whose scale matches the ball's surface at the hand-off.
    val minSide = min(width, height)
    val ball = MapMath.globeRadius(zoom, minSide)
    val flatZoom = MapMath.mapZoom(zoom, minSide)
    val world = MapMath.worldSize(flatZoom)
    val camNx = Geo.lonToNorm(camLon)
    val camNy = Geo.latToNorm(camLat)

    drawRect(Desk.bg)

    // ---- the flat map: OSM tiles, faded in as the ball turns into a plane ----
    if (t < 0.999f) {
        val view = MapMath.tileView(flatZoom, camNx, camNy, width, height)
        val sizePx = view.size.roundToInt().coerceAtLeast(1)
        val alpha = 1f - t
        for (ty in view.minY..view.maxY) {
            for (tx in view.minX..view.maxX) {
                val image = tiles.image(view.z, tx, ty) ?: continue
                drawImage(
                    image = image,
                    dstOffset = IntOffset(
                        (view.originX + tx * view.size).roundToInt(),
                        (view.originY + ty * view.size).roundToInt(),
                    ),
                    dstSize = IntSize(sizePx, sizePx),
                    alpha = alpha,
                )
            }
        }
        // A grid where tiles have not arrived yet, so an empty map reads as "not downloaded
        // yet" rather than "nothing there".
        if (alpha > 0.3f) {
            val grid = Path()
            var gx = view.originX
            while (gx < width) { grid.moveTo(gx, 0f); grid.lineTo(gx, height); gx += view.size }
            var gy = view.originY
            while (gy < height) { grid.moveTo(0f, gy); grid.lineTo(width, gy); gy += view.size }
            drawPath(grid, Desk.line.copy(alpha = 0.5f * alpha), style = Stroke(1f))
        }
    }

    if (t > 0.02f) {
        drawGlobeSphere(rings, camLat, camLon, width, height, ball, t)
    }

    // ---- one projection for every marker, blended by the same t ----
    val sinLat0 = sin(Math.toRadians(camLat))
    val cosLat0 = cos(Math.toRadians(camLat))
    val lon0 = Math.toRadians(camLon)
    val tilt = Math.toRadians(20.0)
    val cosTilt = cos(tilt)
    val sinTilt = sin(tilt)
    val radius = ball
    val center = Offset(width * 0.5f, height * 0.5f)
    val pt = FloatArray(3)

    fun place(lat: Double, lon: Double, lift: Double): Boolean {
        val la = Math.toRadians(lat.coerceIn(-89.9, 89.9))
        val dLon = Math.toRadians(lon) - lon0
        val cosLat = cos(la)
        val cosc = sinLat0 * sin(la) + cosLat0 * cosLat * cos(dLon)
        val x3 = cosLat * sin(dLon)
        val y3 = cosLat0 * sin(la) - sinLat0 * cosLat * cos(dLon)
        val front = (y3 * sinTilt + cosc * cosTilt)
        val k = radius * (1.0 + lift)
        val gx = (center.x + k * x3).toFloat()
        val gy = (center.y - k * (y3 * cosTilt - cosc * sinTilt)).toFloat()
        val fx = (width / 2.0 + (Geo.lonToNorm(lon) - camNx) * world).toFloat()
        val fy = (height / 2.0 + (Geo.latToNorm(lat.coerceIn(-85.0, 85.0)) - camNy) * world).toFloat()
        pt[0] = fx + (gx - fx) * t
        pt[1] = fy + (gy - fy) * t
        pt[2] = if (t <= 0.02f) 1f else (1f - (1f - front.coerceIn(0.0, 1.0).toFloat()) * t)
        // The whole catalogue is fifteen thousand markers; one that lands outside the canvas
        // still costs a draw call, and that is the difference between a spinning globe and a
        // slideshow. The margin keeps arrows and links that start just off the edge intact.
        if (pt[0] < -60f || pt[0] > width + 60f || pt[1] < -60f || pt[1] > height + 60f) return false
        return pt[2] > 0.02f
    }

    // ---- live cyber attacks: arcs shooting from source to target, the phone's own drawing ----
    if (cyberAttacks.isNotEmpty()) {
        val now = airNowMs
        val steps = 24
        val cyberColor = Desk.cyber
        for (a in cyberAttacks) {
            val life = (now - a.at).toFloat() / CyberThreatSource.TTL_MS.toFloat()
            if (!life.isFinite() || life < 0f || life > 1f) continue
            val fade = (1f - life).coerceIn(0f, 1f)
            // The head reaches the target in the first part of the event's life, then the trail
            // and impact ring fade out, exactly as on the phone.
            val head = (life / 0.55f).coerceIn(0f, 1f)
            val tail = (head - 0.30f).coerceAtLeast(0f)
            val screen = FloatArray(2)
            fun project(u: Double, out: FloatArray): Boolean {
                val (lat, lon) = greatCirclePoint(a.srcLat, a.srcLon, a.dstLat, a.dstLon, u)
                val altM = 900_000.0 * sin(Math.PI * u)
                val lift = (ln(1.0 + altM / 500.0) * 0.022).coerceIn(0.0, 0.30)
                if (!place(lat, lon, lift)) return false
                out[0] = pt[0]
                out[1] = pt[1]
                return true
            }
            val arc = Path()
            var started = false
            for (i in 0..steps) {
                val u = i.toDouble() / steps
                if (!project(u, screen)) {
                    started = false
                    continue
                }
                if (started) arc.lineTo(screen[0], screen[1]) else { arc.moveTo(screen[0], screen[1]); started = true }
            }
            drawPath(arc, cyberColor.copy(alpha = 0.26f * fade), style = Stroke(1.3f * density))
            val trail = Path()
            var trailStarted = false
            var hx = 0f
            var hy = 0f
            var headVisible = false
            val tSteps = 14
            for (i in 0..tSteps) {
                val u = tail + (head - tail) * i / tSteps
                if (project(u.toDouble(), screen)) {
                    if (trailStarted) trail.lineTo(screen[0], screen[1]) else { trail.moveTo(screen[0], screen[1]); trailStarted = true }
                    if (i == tSteps) { hx = screen[0]; hy = screen[1]; headVisible = true }
                } else {
                    trailStarted = false
                }
            }
            if (trailStarted) {
                drawPath(trail, cyberColor.copy(alpha = 0.9f * fade), style = Stroke(2.2f * density))
            }
            if (headVisible) {
                drawCircle(cyberColor.copy(alpha = 0.25f * fade), radius = 7f * density, center = Offset(hx, hy))
                drawCircle(cyberColor.copy(alpha = 0.95f * fade), radius = 2.6f * density, center = Offset(hx, hy))
            }
            if (head >= 1f && place(a.dstLat, a.dstLon, 0.0)) {
                val hit = Offset(pt[0], pt[1])
                drawCircle(
                    cyberColor.copy(alpha = 0.7f * fade),
                    radius = (4f + 6f * life) * density,
                    center = hit,
                    style = Stroke(1.5f * density),
                )
                drawCircle(cyberColor.copy(alpha = 0.9f * fade), radius = 2f * density, center = hit)
            }
        }
    }

    // ---- observer: the pin is the operator's own fix, so it does not belong to a layer ----
    if (observer != null && place(observer.lat, observer.lon, 0.0)) {
        val tip = Offset(pt[0], pt[1])
        val headR = 5.5.dp.toPx()
        val headY = tip.y - 11.dp.toPx()
        // A pin, not a dot: at a glance the fix has to be distinguishable from the markers around
        // it, and its point sits on the position while the head carries the hole.
        val pin = Path().apply {
            moveTo(tip.x, tip.y)
            cubicTo(tip.x - headR * 0.9f, tip.y - headR * 1.1f, tip.x - headR, headY + headR * 0.35f, tip.x - headR, headY)
            arcTo(Rect(tip.x - headR, headY - headR, tip.x + headR, headY + headR), 180f, 180f, false)
            cubicTo(tip.x + headR, headY + headR * 0.35f, tip.x + headR * 0.9f, tip.y - headR * 1.1f, tip.x, tip.y)
            close()
        }
        drawPath(pin, Desk.cyan)
        drawCircle(Desk.panel, radius = headR * 0.42f, center = Offset(tip.x, headY))
        drawCircle(
            Desk.cyan.copy(alpha = 0.3f),
            radius = 13.dp.toPx(),
            center = tip,
            style = Stroke(1.dp.toPx()),
        )
    }

    // ---- a drive from the phone, drawn the way the phone draws it ----
    // One dot per fix on the five-bin light-blue-to-dark-blue scale, weak to strong, with nothing painted
    // between them: the drive reads as the sweep it was instead of as a line drawn over the map,
    // which is what the handset has always shown. A stride samples a long drive evenly - the
    // skipped dots sit under the kept ones - and the radios heard at a fix sit in a ring around it,
    // coloured by their own strength, so a fix says what it found.
    if (track.isNotEmpty()) {
        val step = ((track.size + DRIVE_DOT_BUDGET - 1) / DRIVE_DOT_BUDGET).coerceAtLeast(1)
        for (i in track.indices step step) {
            val fix = track[i]
            if (!place(fix.lat, fix.lon, 0.0)) continue
            drawCircle(
                Color(SignalScale.colorOfScore(fix.score)),
                radius = 2.4.dp.toPx(),
                center = Offset(pt[0], pt[1]),
            )
        }
        for (i in track.indices step step) {
            val fix = track[i]
            if (fix.networks.isEmpty() || !place(fix.lat, fix.lon, 0.0)) continue
            val cx = pt[0]
            val cy = pt[1]
            fix.networks.take(6).forEachIndexed { k, heard ->
                val angle = Math.toRadians(k * 60.0 - 90.0)
                val hx = cx + (Math.cos(angle) * 6.0).toFloat() * density
                val hy = cy + (Math.sin(angle) * 6.0).toFloat() * density
                drawCircle(
                    Color(SignalScale.colorOfDbm(heard.rssi)).copy(alpha = 0.75f),
                    radius = 1.5.dp.toPx(),
                    center = Offset(hx, hy),
                )
                hits.add(
                    MapHit(
                        x = hx,
                        y = hy,
                        kind = heard.kind.name,
                        name = heard.name,
                        address = heard.id,
                        rssi = heard.rssi,
                        channel = heard.channel,
                        security = heard.security,
                        companyId = heard.companyId,
                        serviceUuids = heard.serviceUuids,
                    ),
                )
            }
        }
        // No white or green endpoint markers: the path is one blue scale from first fix to last.
    }

    // ---- the Wi-Fi and BLE the boards hear, fanned around the fix that heard them ----
    if ((layers.wifi || layers.ble) && observer != null) {
        // The dots keep their networks: a dot nobody can identify is a dot nobody can act on, and
        // the board's own sweep has the name, the address and the channel for each one.
        val spots = ArrayList<MapHit>()
        if (layers.wifi) {
            boards.forEach { b ->
                b.sweep.aps.forEach {
                    spots.add(MapHit(0f, 0f, "WIFI", it.ssid, it.bssid, it.rssi, it.channel, ""))
                }
            }
        }
        if (layers.ble) {
            boards.forEach { b ->
                b.sweep.devices.forEach {
                    spots.add(MapHit(0f, 0f, "BLE", it.name, it.address, it.rssi, 0, ""))
                }
            }
        }
        if (place(observer.lat, observer.lon, 0.0)) {
            val baseX = pt[0]
            val baseY = pt[1]
            // A board's sweep carries no position of its own, so its dots are drawn around the fix
            // that heard them - as a scatter, not as rings. The old layout put every seventh dot at
            // the same radius, measured in raw pixels: a hundred networks became a bullseye of hard
            // concentric circles, and on a high-DPI screen, where the dots grew but the spacing did
            // not, those rings closed into one solid disc - a circle of signal floating over the
            // map. A sunflower spiral has a continuous radius and the dots' own dp spacing, so the
            // cluster reads as networks, strongest nearest the pin, and each dot stays its own mark.
            val dotR = 1.6.dp.toPx()
            val gap = dotR * 2.0f
            spots.sortedByDescending { it.rssi }.forEachIndexed { index, spot ->
                val step = (index + 1).toDouble()
                val ring = (gap * Math.sqrt(step)).toFloat()
                val angle = step * 2.399963
                val x = baseX + (cos(angle) * ring).toFloat()
                val y = baseY + (sin(angle) * ring).toFloat()
                drawCircle(Color(SignalScale.colorOfDbm(spot.rssi)), radius = dotR, center = Offset(x, y))
                hits.add(spot.copy(x = x, y = y))
            }
        }
    }

    // ---- mesh nodes: one square per node, coloured by the link the way the phone colours it ----
    mesh.forEach { node ->
        val lat = node.lat ?: return@forEach
        val lon = node.lon ?: return@forEach
        if (!place(lat, lon, 0.0)) return@forEach
        val at = Offset(pt[0], pt[1])
        val color = if (node.logged) Desk.logged else Desk.mesh
        if (node.logged) {
            drawCircle(Desk.logged.copy(alpha = 0.18f), radius = 10.dp.toPx(), center = at)
            drawCircle(Desk.logged.copy(alpha = 0.9f), radius = 7.dp.toPx(), center = at, style = Stroke(1.2.dp.toPx()))
        }
        drawRect(color, topLeft = Offset(at.x - 2.5f, at.y - 2.5f), size = Size(5f, 5f))
        // A relayed node is drawn open: it is on the mesh, but not on the air this desk can hear.
        if (node.hops > 0) {
            drawCircle(color.copy(alpha = 0.45f), radius = 5.5.dp.toPx(), center = at, style = Stroke(1f))
        }
    }

    // ---- fixed catches shared by the linked device: cyan, never a moving catch ----
    peerEntities.forEach { e ->
        val layer = runCatching { Layer.valueOf(e.layer) }.getOrNull() ?: return@forEach
        if (layer == Layer.SATELLITE || layer == Layer.AIRCRAFT || layer == Layer.DRONE) return@forEach
        if (!place(e.lat, e.lon, 0.0)) return@forEach
        val at = Offset(pt[0], pt[1])
        drawCircle(Desk.cyan.copy(alpha = 0.20f), radius = 7.dp.toPx(), center = at)
        drawCircle(Desk.cyan, radius = 3.dp.toPx(), center = at)
        drawCircle(Desk.cyan.copy(alpha = 0.8f), radius = 6.dp.toPx(), center = at, style = Stroke(1.dp.toPx()))
    }

    // ---- mapped surveillance cameras ----
    cameras.forEach { cam ->
        if (!place(cam.lat, cam.lon, 0.0)) return@forEach
        val at = Offset(pt[0], pt[1])
        val color = if (cam.kind == CameraKind.FLOCK) Desk.watchFlock else Desk.cctv
        val s = 4.dp.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(at.x - s, at.y - s * 0.55f),
            size = Size(s * 2f, s * 1.1f),
            cornerRadius = CornerRadius(s * 0.3f),
            style = Stroke(1.2.dp.toPx()),
        )
        drawCircle(color, radius = s * 0.35f, center = at)
    }

    // ---- public KiwiSDR receivers: a mast with a small disc ----
    kiwis.forEach { k ->
        if (!place(k.lat, k.lon, 0.0)) return@forEach
        val at = Offset(pt[0], pt[1])
        drawLine(Desk.kiwi, at, Offset(at.x, at.y - 7.dp.toPx()), 1.2.dp.toPx())
        drawCircle(Desk.kiwi, radius = 2.4.dp.toPx(), center = Offset(at.x, at.y - 7.dp.toPx()))
    }

    // ---- live dispatch: wrecks, medical calls and the road itself ----
    incidents.forEach { i ->
        val wreck = i.kind == IncidentKind.WRECK
        val traffic = i.kind == IncidentKind.TRAFFIC
        if (traffic && !layers.traffic) return@forEach
        if (!traffic && wreck && !layers.wrecks) return@forEach
        if (!traffic && !wreck && (!i.medical || !layers.medics)) return@forEach
        if (!place(i.lat, i.lon, 0.0)) return@forEach
        val at = Offset(pt[0], pt[1])
        val r = 4.2.dp.toPx()
        val color = when {
            traffic -> when (i.trafficKind) {
                TrafficKind.ROAD_CLOSED -> Desk.warn
                TrafficKind.CONSTRUCTION -> Desk.traffic
                else -> Desk.danger
            }
            wreck -> Desk.wreck
            else -> Desk.medic
        }
        drawCircle(color.copy(alpha = 0.18f), radius = r * 2.2f, center = at)
        if (traffic) {
            val tri = Path().apply {
                moveTo(at.x, at.y - r)
                lineTo(at.x + r, at.y + r)
                lineTo(at.x - r, at.y + r)
                close()
            }
            drawPath(tri, color, style = Stroke(1.4.dp.toPx()))
            drawLine(color, Offset(at.x, at.y - r * 0.25f), Offset(at.x, at.y + r * 0.35f), 1.2.dp.toPx())
        } else if (wreck) {
            drawLine(color, Offset(at.x - r, at.y - r), Offset(at.x + r, at.y + r), 1.6.dp.toPx())
            drawLine(color, Offset(at.x - r, at.y + r), Offset(at.x + r, at.y - r), 1.6.dp.toPx())
        } else {
            drawLine(color, Offset(at.x - r, at.y), Offset(at.x + r, at.y), 1.8.dp.toPx())
            drawLine(color, Offset(at.x, at.y - r), Offset(at.x, at.y + r), 1.8.dp.toPx())
        }
    }

    // ---- drones: a triangle along its track, plus the operator it is broadcasting ----
    drones.forEach { drone ->
        val lat = drone.lat ?: return@forEach
        val lon = drone.lon ?: return@forEach
        if (!place(lat, lon, 0.0)) return@forEach
        val at = Offset(pt[0], pt[1])
        val heading = Math.toRadians(drone.headingDeg ?: 0.0)
        val nose = 6.5.dp.toPx()
        val wing = 4.0.dp.toPx()
        val tri = Path().apply {
            moveTo(at.x + cos(heading).toFloat() * nose, at.y + sin(heading).toFloat() * nose)
            lineTo(at.x + cos(heading + 2.5).toFloat() * wing, at.y + sin(heading + 2.5).toFloat() * wing)
            lineTo(at.x + cos(heading - 2.5).toFloat() * wing, at.y + sin(heading - 2.5).toFloat() * wing)
            close()
        }
        drawPath(tri, Desk.drone)
    }

    // ---- aircraft ----
    aircraft.forEach { plane ->
        val lift = (ln(1.0 + ((plane.altFt ?: 0) * 0.3048) / 500.0) * 0.022).coerceIn(0.0, 0.30)
        val at_ = ease.position(plane, airNowMs)
        if (!place(at_.lat, at_.lon, lift)) return@forEach
        val at = Offset(pt[0], pt[1])
        if (t > 0.5f && place(at_.lat, at_.lon, 0.0)) {
            drawLine(Desk.aircraft.copy(alpha = 0.18f), Offset(pt[0], pt[1]), at, 1f)
        }
        drawCircle(Desk.aircraft, radius = 1.8.dp.toPx(), center = at)
        val heading = Math.toRadians(ease.headingDeg(plane, airNowMs))
        drawLine(
            Desk.aircraft.copy(alpha = 0.8f),
            at,
            Offset(at.x + (cos(heading) * 6).toFloat(), at.y + (sin(heading) * 6).toFloat()),
            strokeWidth = 1.2.dp.toPx(),
        )
    }

    // ---- satellites, lifted by their altitude on the ball and flat on the map ----
    // Above a few thousand the catalogue is sampled rather than drawn whole, the way the phone's
    // map samples it: the count stays the true total, and the picture stays a picture. The step is
    // taken in catalogue order, so the same satellites are plotted on every tick instead of a
    // different random subset popping in and out.
    // The subset is picked by hashing each satellite's catalogue number, not by taking every nth
    // one. A constellation is evenly phased, so a stride samples it evenly and the marks line up in
    // rows - a checkered sheet laid over the globe. A hash scatters them, and because the hash is
    // fixed the same satellites are plotted on every tick instead of blinking in and out.
    // The step is quantised to a power of two. A plain size/450 moved every time the catalogue
    // changed by a single satellite, and each move re-picked the whole subset at once, so the grid
    // of marks blinked out and back. A doubling boundary is crossed once in a very long while.
    val every = if (sats.size <= 3_000) 1 else Integer.highestOneBit((sats.size / 450).coerceAtLeast(1))
    // The line down to the ground is what makes the ball read as a shell rather than a sticker,
    // but one per satellite crossed into a lattice of wires that looked like a checkered texture
    // laid over the map. A share of them carries the same sense of depth with no visible grid.
    val tetherStep = if (every > 1) 5 else 1
    val satScratch = DoubleArray(3)
    sats.forEach { sat ->
        // The station is a named object, not a sample of a shell. With the Starlink catalogues on,
        // NORAD 25544 is one index in ten thousand, so whether the stride kept it was an accident of
        // its hash: it is always plotted, and drawn larger than the shell around it.
        val station = sat.noradId == SatTracker.ISS_NORAD
        if (!station && every > 1 && Math.floorMod(sat.noradId.hashCode(), every) != 0) return@forEach
        val lift = (ln(1.0 + sat.altKm * 1000.0 / 500.0) * 0.022).coerceIn(0.0, 0.30)
        var sLat = sat.lat
        var sLon = sat.lon
        if (sat.fix != null) {
            satEase.positionInto(sat.noradId, sat.lat, sat.lon, sat.fix, airNowMs, satScratch)
            if (satScratch[0].isFinite() && satScratch[1].isFinite()) {
                sLat = satScratch[0]
                sLon = satScratch[1]
            }
        }
        if (!place(sLat, sLon, lift)) return@forEach
        val at = Offset(pt[0], pt[1])
        val face = pt[2].coerceIn(0f, 1f)
        if (station) {
            // The phone's gold station: a warm glow, a gold halo and the four-wing truss glyph.
            val stationR = 6.dp.toPx() * 0.42f * 1.9f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Desk.issGold.copy(alpha = 0.55f), Color.Transparent),
                    center = at,
                    radius = stationR * 5.5f,
                ),
                radius = stationR * 5.5f,
                center = at,
            )
            drawCircle(Desk.issGold.copy(alpha = 0.22f), radius = stationR * 1.8f, center = at)
            drawStationGlyph(at, stationR, Desk.issGold)
            return@forEach
        }
        if (t > 0.5f && Math.floorMod(sat.noradId.hashCode(), every * tetherStep) == 0 &&
            place(sLat, sLon, 0.0)
        ) {
            drawLine(Desk.satellite.copy(alpha = 0.18f), Offset(pt[0], pt[1]), at, 1f)
        }
        // A satellite reads as a satellite rather than as a dot: the layer glyph's body and two
        // wings. Fading towards the limb keeps the marks near the edge from drawing a hard ring of
        // identical squares, which is what made the sky look tiled.
        val birds = sat.noradId in SatTracker.BIRDS3_IDS
        val tint = when {
            birds && sat.logged -> Desk.birdsGold
            sat.logged -> Desk.logged
            else -> Desk.satellite
        }
        if (sat.logged && !birds) {
            drawCircle(Desk.logged.copy(alpha = 0.18f * face), radius = 6.dp.toPx() * 0.42f * 3.2f, center = at)
            drawCircle(Desk.logged.copy(alpha = 0.9f * face), radius = 6.dp.toPx() * 0.42f * 2.4f, center = at, style = Stroke(1.2.dp.toPx()))
        } else if (birds && sat.logged) {
            drawCircle(Desk.birdsGold.copy(alpha = 0.30f * face), radius = 6.dp.toPx() * 0.42f * 5.5f, center = at)
        }
        drawSatGlyph(at, 6.dp.toPx(), tint.copy(alpha = 0.45f + 0.55f * face))
    }
}

/**
 * The satellite mark, copied from the phone's marker: a flat body with two solar wings and one
 * notch. Square-on, no shading - a few hundred of these are on the ball at once.
 */
private fun Color.dim(f: Float): Color = Color(red * f, green * f, blue * f, alpha)

/**
 * The station: the phone's four-wing truss glyph, so the ISS is identifiable at a glance
 * instead of hiding as one more generic satellite.
 */
private fun DrawScope.drawStationGlyph(at: Offset, r: Float, tint: Color) {
    val trussW = r * 2.5f
    val trussH = r * 0.22f
    val panelW = r * 0.82f
    val panelH = r * 0.54f
    val gap = r * 0.12f
    for (side in -1..1 step 2) {
        for (vertical in -1..1 step 2) {
            val cx = at.x + side * trussW * 0.29f
            val cy = at.y + vertical * (trussH / 2f + gap + panelH / 2f)
            drawRect(
                color = tint.dim(0.9f),
                topLeft = Offset(cx - panelW / 2f, cy - panelH / 2f),
                size = Size(panelW, panelH),
            )
            drawLine(
                color = tint.dim(0.45f),
                start = Offset(cx, cy - panelH / 2f),
                end = Offset(cx, cy + panelH / 2f),
                strokeWidth = r * 0.09f,
            )
        }
    }
    drawLine(
        color = tint,
        start = Offset(at.x - trussW / 2f, at.y),
        end = Offset(at.x + trussW / 2f, at.y),
        strokeWidth = trussH,
    )
    drawRoundRect(
        color = tint,
        topLeft = Offset(at.x - r * 0.27f, at.y - r * 0.86f),
        size = Size(r * 0.54f, r * 1.72f),
        cornerRadius = CornerRadius(r * 0.2f),
    )
    drawRect(
        color = tint.dim(0.35f),
        topLeft = Offset(at.x - r * 0.27f, at.y - r * 0.13f),
        size = Size(r * 0.54f, r * 0.26f),
    )
}

private fun DrawScope.drawSatGlyph(at: Offset, size: Float, color: Color) {
    val r = size * 0.42f
    val wingW = r * 1.5f
    val wingH = r * 0.66f
    val bodyW = r * 0.9f
    val bodyH = r * 1.1f
    drawRect(color, Offset(at.x - bodyW / 2f - wingW, at.y - wingH / 2f), Size(wingW, wingH))
    drawRect(color, Offset(at.x + bodyW / 2f, at.y - wingH / 2f), Size(wingW, wingH))
    drawRoundRect(
        color = color,
        topLeft = Offset(at.x - bodyW / 2f, at.y - bodyH / 2f),
        size = Size(bodyW, bodyH),
        cornerRadius = CornerRadius(r * 0.16f),
    )
    drawRect(
        color = color.copy(alpha = color.alpha * 0.45f),
        topLeft = Offset(at.x - bodyW * 0.22f, at.y - bodyH * 0.16f),
        size = Size(bodyW * 0.44f, bodyH * 0.32f),
    )
}

/** The sphere only: ocean, graticule, continents, rim. Markers are drawn by the caller. */
private fun DrawScope.drawGlobeSphere(
    rings: Array<FloatArray>,
    camLat: Double,
    camLon: Double,
    width: Float,
    height: Float,
    radius: Float,
    alpha: Float,
) {
    // The phone's renderer itself, not a copy of its look: one sphere implementation, so the desk
    // and the handset cannot drift apart again. The scratch geometry is kept between frames
    // because this runs while the globe spins.
    drawGlobeWorld(
        rings = rings,
        alpha = alpha,
        centerLat = camLat,
        centerLon = camLon,
        center = Offset(width * 0.5f, height * 0.5f),
        radius = radius,
        tiltDeg = 20.0,
        ink = globeInk,
    )
}

private val globeInk = GlobeInk()

/**
 * What the clicked dot is.
 *
 * A network's security is only as good as what the radio wrote down: a drive's observations carry
 * the advertisement's own field, so WPA2 and OPEN are facts there, while a board sweep has no
 * security field at all and says so rather than implying the network is open.
 */
@Composable
private fun SignalCard(hit: MapHit, modifier: Modifier = Modifier, onClose: () -> Unit) {
    Column(
        modifier
            .width(250.dp)
            .background(Desk.panel.copy(alpha = 0.97f), RoundedCornerShape(10.dp))
            .border(1.dp, Desk.line, RoundedCornerShape(10.dp))
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                hit.kind,
                color = if (hit.kind == "WIFI") Desk.warn else Desk.violet,
                fontSize = 9.sp,
                letterSpacing = 1.sp,
                fontFamily = Desk.mono,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "CLOSE",
                color = Desk.dim,
                fontSize = 9.sp,
                letterSpacing = 1.sp,
                fontFamily = Desk.mono,
                modifier = Modifier.clickable { onClose() },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(hit.name.ifBlank { "(no name)" }, color = Desk.text, fontSize = 13.sp)
        Text(hit.address, color = Desk.dim, fontSize = 9.sp, fontFamily = Desk.mono)
        Spacer(Modifier.height(6.dp))
        Text(
            "${hit.rssi} dBm" + if (hit.channel > 0) " · ch ${hit.channel}" else "",
            color = Color(SignalScale.colorOfDbm(hit.rssi)),
            fontSize = 11.sp,
            fontFamily = Desk.mono,
        )
        Spacer(Modifier.height(4.dp))
        if (hit.kind == "WIFI") {
            val security = WifiSecurity.label(hit.security)
            Text(
                when {
                    security == WifiSecurity.UNKNOWN -> "security not reported by this radio"
                    WifiSecurity.isOpen(hit.security) -> "$security · no key, anyone can join"
                    else -> security
                },
                color = when {
                    security == WifiSecurity.UNKNOWN -> Desk.dim
                    WifiSecurity.isOpen(hit.security) -> Desk.warn
                    else -> Desk.accent
                },
                fontSize = 11.sp,
                fontFamily = Desk.mono,
            )
        } else {
            Text(
                "device · " + BleIdentity.label(hit.name, hit.address, hit.companyId, hit.serviceUuids),
                color = Desk.accent,
                fontSize = 11.sp,
                fontFamily = Desk.mono,
            )
        }
    }
}
