package dev.skyward.rf.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import dev.skyward.rf.ui.theme.Sky
import dev.skyward.rf.urban.FloorPlanBuilder
import dev.skyward.rf.urban.IndoorMap
import dev.skyward.rf.urban.PLAN_STORY_HEIGHT_M
import dev.skyward.rf.urban.planWallThicknessM
import dev.skyward.rf.urban.Vec2
import dev.skyward.rf.urban.Vec3
import dev.skyward.rf.urban.cross
import dev.skyward.rf.urban.dot
import dev.skyward.rf.urban.normalize
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 3D viewer. Draws only real data: the building shell from the mapped footprint, height and
 * levels, and rooms, stairs and doors when OpenStreetMap has indoor data for the building.
 * Blue is the building, yellow is doors and exits, bright blue is stairs. No HUD, no
 * generated rooms, no people.
 */
@Composable
internal fun HoloCanvas3D(
    scene: Scene3D,
    yawDeg: Float,
    pitchDeg: Float,
    zoom: Float,
    panE: Float,
    panN: Float,
    modifier: Modifier,
    fresnelColor: Color? = null,
) {
    Canvas(modifier) {
      try {
        val w = size.width
        val h = size.height
        val selected = scene.buildings.firstOrNull { it.selected }
        val indoor = selected?.indoor
        val mesh = selected?.mesh
        val blue = Color(0xFF38B6FF)
        val blueFaint = Color(0xFF0D3A5C)
        val yellow = Color(0xFFFFE14D)
        val brightBlue = Color(0xFF9BEFFF)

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
        // Fit the default view to every building in the scan, not only the selected one.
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
        fun line(a: Vec3, b: Vec3, col: Color, width: Float = 1.2f) {
            val pa = project(a) ?: return
            val pb = project(b) ?: return
            drawLine(col, Offset(pa.x, pa.y), Offset(pb.x, pb.y), strokeWidth = width)
        }
        fun line2(a: Vec2, b: Vec2, z: Float, col: Color, width: Float = 1.2f) =
            line(Vec3(a.x, a.y, z), Vec3(b.x, b.y, z), col, width)
        fun vline(p: Vec2, z0: Float, z1: Float, col: Color, width: Float = 1.2f) =
            line(Vec3(p.x, p.y, z0), Vec3(p.x, p.y, z1), col, width)
        fun fillPoly(poly: List<Vec2>, z: Float, col: Color) {
            if (poly.size < 3) return
            val pts = poly.map { project(Vec3(it.x, it.y, z)) }
            if (pts.any { it == null }) return
            val path = Path()
            val p0 = pts[0]!!
            path.moveTo(p0.x, p0.y)
            for (i in 1 until pts.size) {
                val p = pts[i]!!
                path.lineTo(p.x, p.y)
            }
            path.close()
            drawPath(path, col)
        }
        fun face(pts: List<Vec3>, fill: Color, outline: Color, width: Float) {
            if (pts.size < 3) return
            val proj = pts.map { project(it) ?: return }
            val path = Path()
            path.moveTo(proj[0].x, proj[0].y)
            for (i in 1 until proj.size) path.lineTo(proj[i].x, proj[i].y)
            path.close()
            drawPath(path, fill)
            drawPath(path, outline, style = Stroke(width))
        }
        fun shade(c: Color, k: Float): Color = Color(
            red = (c.red * k).coerceIn(0f, 1f),
            green = (c.green * k).coerceIn(0f, 1f),
            blue = (c.blue * k).coerceIn(0f, 1f),
            alpha = c.alpha,
        )
        fun prism(
            fp: List<Vec2>, z0: Float, z1: Float,
            wallBase: Color, roofBase: Color, edge: Color,
            width: Float, roofEdge: Color = edge,
        ) {
            if (fp.size < 3) return
            var area2 = 0.0
            for (i in fp.indices) {
                val a = fp[i]
                val b = fp[(i + 1) % fp.size]
                area2 += a.x.toDouble() * b.y - b.x.toDouble() * a.y
            }
            val ccw = area2 >= 0.0
            for (i in fp.indices) {
                val a = fp[i]
                val b = fp[(i + 1) % fp.size]
                val dx = b.x - a.x
                val dy = b.y - a.y
                if (dx * dx + dy * dy < 1e-6f) continue
                // Outward normal of this wall, so hidden walls are culled.
                val nx = if (ccw) dy else -dy
                val ny = if (ccw) -dx else dx
                val mx = (a.x + b.x) / 2f
                val my = (a.y + b.y) / 2f
                if (nx * (cam.x - mx) + ny * (cam.y - my) <= 0f) continue
                val nl = kotlin.math.sqrt(nx * nx + ny * ny).coerceAtLeast(1e-5f)
                val ux = nx / nl
                val uy = ny / nl
                val lum = (0.68f + 0.32f * (ux * -0.55f + uy * 0.83f)).coerceIn(0.45f, 1.05f)
                face(
                    listOf(
                        Vec3(a.x, a.y, z0), Vec3(b.x, b.y, z0),
                        Vec3(b.x, b.y, z1), Vec3(a.x, a.y, z1),
                    ),
                    shade(wallBase, lum), edge, width,
                )
            }
            if (cam.z > z1) {
                face(fp.map { Vec3(it.x, it.y, z1) }, shade(roofBase, 1.0f), roofEdge, width + 0.5f)
            }
        }
        val streetCol = Color(0xFF8FA3B8)
        val streetLabels = ArrayList<Pair<Vec2, String>>()

        // Ground grid, faint blue.
        val gridColor = Color(0xFF0C2338)
        val gridStep = when {
            fitR > 1_200f -> 200f
            fitR > 500f -> 100f
            fitR > 180f -> 50f
            extent > 40f -> 40f
            else -> 20f
        }
        // Cover every building, so far buildings never sit past the edge.
        val gridExtent = max(520f, fitR + 60f)
        var g = -gridExtent
        while (g <= gridExtent) {
            line2(Vec2(g, -gridExtent), Vec2(g, gridExtent), 0f, gridColor, 1f)
            line2(Vec2(-gridExtent, g), Vec2(gridExtent, g), 0f, gridColor, 1f)
            g += gridStep
        }

        // Named streets from OpenStreetMap: blue-grey lines on the ground.
        for (st in scene.streets) {
            val width = when (st.kind) {
                "motorway", "trunk", "primary",
                "motorway_link", "trunk_link", "primary_link" -> 4.4f
                "secondary", "tertiary", "secondary_link", "tertiary_link" -> 3.2f
                else -> 2.3f
            }
            var bestLen = 0f
            var mid: Vec2? = null
            for (seg in st.lines) {
                if (seg.size < 2) continue
                for (i in 0 until seg.size - 1) {
                    val a = seg[i]
                    val b = seg[i + 1]
                    line2(a, b, 0.05f, streetCol.copy(alpha = 0.88f), width)
                    val len = a.distanceTo(b)
                    if (len > bestLen) {
                        bestLen = len
                        mid = Vec2((a.x + b.x) / 2f, (a.y + b.y) / 2f)
                    }
                }
            }
            val m = mid
            if (m != null && bestLen >= 4f) streetLabels.add(m to st.name)
        }

        // Other mapped buildings: solid shaded prisms with hidden walls culled, far to near.
        val others = scene.buildings.filter { !it.selected }.sortedByDescending { rb ->
            val fp = rb.mesh.footprint
            if (fp.isEmpty()) 0f else {
                val cx = fp.sumOf { it.x.toDouble() } / fp.size
                val cy = fp.sumOf { it.y.toDouble() } / fp.size
                kotlin.math.hypot(cx - cam.x, cy - cam.y).toFloat()
            }
        }
        val wallBase = Color(0xFF0B3F5E)
        val roofBase = Color(0xFF125B82)
        for (rb in others) {
            val bm = rb.mesh
            val fp = bm.footprint
            if (fp.size < 3) continue
            prism(
                fp, bm.baseZ, bm.topZ,
                wallBase = wallBase,
                roofBase = roofBase,
                edge = blue.copy(alpha = 0.75f),
                width = 1.0f,
                roofEdge = blue.copy(alpha = 0.90f),
            )
        }

        // Selected building: green hologram wireframe, like a cutaway. Real mapped indoor
        // rooms, stairs and doors come from OpenStreetMap; nothing is simulated.
        if (mesh != null && footprintBounds != null) {
            val fp = mesh.footprint
            val topZ = selBaseZ + selHeight
            val holo = Color(0xFF35F2A0)
            val amber = Color(0xFFFFC857)
            for (i in fp.indices) {
                val a = fp[i]
                val b = fp[(i + 1) % fp.size]
                line(Vec3(a.x, a.y, selBaseZ), Vec3(b.x, b.y, selBaseZ), holo.copy(alpha = 0.70f), 1.1f)
                line(Vec3(a.x, a.y, topZ), Vec3(b.x, b.y, topZ), holo.copy(alpha = 0.95f), 1.5f)
                line(Vec3(a.x, a.y, selBaseZ), Vec3(a.x, a.y, topZ), holo.copy(alpha = 0.35f), 1f)
            }

            // Real site and indoor data from OpenStreetMap, when mapped.
            if (indoor != null && (!indoor.isEmpty || indoor.parking.isNotEmpty())) {
                for (lot in indoor.parking) {
                    fillPoly(lot, selBaseZ + 0.04f, holo.copy(alpha = 0.04f))
                    for (i in lot.indices) {
                        val a = lot[i]
                        val b = lot[(i + 1) % lot.size]
                        line2(a, b, selBaseZ + 0.05f, holo.copy(alpha = 0.45f), 1.2f)
                    }
                }
                val span = (indoor.maxLevel - indoor.minLevel + 1).coerceAtLeast(1)
                val inFh = selHeight / span
                fun lz(level: Int) = selBaseZ + (level - indoor.minLevel) * inFh

                for (r in indoor.rooms) {
                    val z = lz(r.level)
                    val poly = r.poly
                    fillPoly(poly, z, holo.copy(alpha = if (r.kind == "corridor") 0.03f else 0.07f))
                    for (i in poly.indices) {
                        line2(poly[i], poly[(i + 1) % poly.size], z, holo.copy(alpha = 0.85f), 1.2f)
                    }
                    if (r.kind != "corridor") {
                        for (p in poly) vline(p, z, z + inFh * 0.9f, holo.copy(alpha = 0.16f), 1f)
                    }
                }
                for (s in indoor.stairs) {
                    val z0 = lz(s.level)
                    val z1 = z0 + inFh
                    val poly = s.poly
                    fillPoly(poly, z0, amber.copy(alpha = 0.18f))
                    for (i in poly.indices) {
                        val a = poly[i]
                        val b = poly[(i + 1) % poly.size]
                        line2(a, b, z0, amber.copy(alpha = 0.95f), 2.0f)
                        line2(a, b, z1, amber.copy(alpha = 0.75f), 1.6f)
                    }
                    for (p in poly) vline(p, z0, z1, amber.copy(alpha = 0.55f), 1.4f)
                }
                for (d in indoor.doors) {
                    val z = lz(d.level)
                    val col = amber.copy(alpha = if (d.exit || d.exterior) 1f else 0.75f)
                    val wd = when {
                        d.exit -> 2.8f
                        d.exterior -> 2.1f
                        else -> 1.5f
                    }
                    vline(d.at, z, z + 2.1f, col, wd)
                    val base = project(Vec3(d.at.x, d.at.y, z))
                    if (base != null) {
                        val r = when {
                            d.exit -> 4.5f
                            d.exterior -> 3.2f
                            else -> 2.2f
                        }
                        drawCircle(col, r, Offset(base.x, base.y))
                    }
                }
            }

            // User-drawn plan walls from PLAN, extruded to real height. Nothing simulated.
            val sk = scene.sketch
            if (sk != null && !sk.isEmpty) {
                val cyan = Color(0xFF9BEFFF)
                val tan = Color(0xFFE8B86D)
                val grey = Color(0xFFB8C4D4)
                val ground = selBaseZ + sk.floorZ
                val halfW = planWallThicknessM(sk.wallType) * 0.5f
                val wallTop = ground + sk.stories.coerceAtLeast(1) * PLAN_STORY_HEIGHT_M
                // A solid part with real thickness: two long faces, two ends and a top.
                fun wallBox(
                    a: Vec2, b: Vec2, half: Float, z0: Float, z1: Float,
                    fill: Color, edge: Color, width: Float,
                ) {
                    val d = b - a
                    val len = d.length()
                    if (len < 1e-4f) return
                    val nx = -d.y / len * half
                    val ny = d.x / len * half
                    val p1 = Vec2(a.x + nx, a.y + ny)
                    val p2 = Vec2(b.x + nx, b.y + ny)
                    val p3 = Vec2(b.x - nx, b.y - ny)
                    val p4 = Vec2(a.x - nx, a.y - ny)
                    fun q(p: Vec2, z: Float) = Vec3(p.x, p.y, z)
                    face(listOf(q(p1, z0), q(p2, z0), q(p2, z1), q(p1, z1)), fill, edge, width)
                    face(listOf(q(p4, z0), q(p3, z0), q(p3, z1), q(p4, z1)), fill, edge, width)
                    face(listOf(q(p1, z0), q(p4, z0), q(p4, z1), q(p1, z1)), fill, edge, width)
                    face(listOf(q(p2, z0), q(p3, z0), q(p3, z1), q(p2, z1)), fill, edge, width)
                    if (cam.z > z1) {
                        face(listOf(q(p1, z1), q(p2, z1), q(p3, z1), q(p4, z1)), fill, edge, width)
                    }
                }
                // The raised floor sits on a grey foundation under each wall.
                fun foundation(a: Vec2, b: Vec2) {
                    if (ground > selBaseZ + 0.01f) {
                        wallBox(
                            a, b, halfW, selBaseZ, ground,
                            grey.copy(alpha = 0.16f), grey.copy(alpha = 0.7f), 1.2f,
                        )
                    }
                }
                for (ln in sk.lines) {
                    val a = ln.a
                    val b = ln.b
                    when (ln.kind) {
                        "door" -> {
                            val z1 = min(wallTop, ground + 2.1f)
                            face(
                                listOf(Vec3(a.x, a.y, ground), Vec3(b.x, b.y, ground), Vec3(b.x, b.y, z1), Vec3(a.x, a.y, z1)),
                                amber.copy(alpha = 0.32f), amber, 1.8f,
                            )
                        }
                        "window" -> {
                            val z0 = min(wallTop - 0.2f, ground + 0.9f)
                            val z1 = min(wallTop, z0 + 1.2f)
                            face(
                                listOf(Vec3(a.x, a.y, z0), Vec3(b.x, b.y, z0), Vec3(b.x, b.y, z1), Vec3(a.x, a.y, z1)),
                                cyan.copy(alpha = 0.30f), cyan, 1.8f,
                            )
                        }
                        "counter" -> {
                            wallBox(a, b, 0.30f, ground, ground + 0.9f, tan.copy(alpha = 0.30f), tan, 1.5f)
                        }
                        "garage" -> {
                            foundation(a, b)
                            wallBox(
                                a, b, halfW, ground, ground + 2.4f,
                                grey.copy(alpha = 0.14f), grey.copy(alpha = 0.9f), 1.4f,
                            )
                        }
                        else -> {
                            foundation(a, b)
                            wallBox(
                                a, b, halfW, ground, wallTop,
                                holo.copy(alpha = 0.13f), holo.copy(alpha = 0.9f), 1.5f,
                            )
                        }
                    }
                }
                for (m in sk.marks) {
                    val p = m.at
                    val d = 0.25f
                    val isMeter = m.kind == "meter"
                    val bot = if (isMeter) ground + 1.2f else ground
                    val top = if (isMeter) ground + 1.7f else ground + 0.85f
                    val col = if (isMeter) amber else cyan
                    face(
                        listOf(
                            Vec3(p.x - d, p.y - d, bot), Vec3(p.x + d, p.y - d, bot),
                            Vec3(p.x + d, p.y + d, bot), Vec3(p.x - d, p.y + d, bot),
                        ),
                        col.copy(alpha = 0.35f), col, 1.4f,
                    )
                    face(
                        listOf(
                            Vec3(p.x - d, p.y - d, top), Vec3(p.x + d, p.y - d, top),
                            Vec3(p.x + d, p.y + d, top), Vec3(p.x - d, p.y + d, top),
                        ),
                        col.copy(alpha = 0.35f), col, 1.4f,
                    )
                    vline(Vec2(p.x - d, p.y - d), bot, top, col, 1.1f)
                    vline(Vec2(p.x + d, p.y - d), bot, top, col, 1.1f)
                    vline(Vec2(p.x + d, p.y + d), bot, top, col, 1.1f)
                    vline(Vec2(p.x - d, p.y + d), bot, top, col, 1.1f)
                }
            }
        }

        // Street names above the buildings.
        if (streetLabels.isNotEmpty()) {
            val streetPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                textSize = 10f * density
                color = android.graphics.Color.argb(235, 180, 196, 212)
                setShadowLayer(2.5f * density, 0f, 0f, android.graphics.Color.BLACK)
            }
            for ((m, name) in streetLabels) {
                val p = project(Vec3(m.x, m.y, 0.05f)) ?: continue
                if (p.x < -80f || p.y < -20f || p.x > w + 80f || p.y > h + 20f) continue
                drawContext.canvas.nativeCanvas.drawText(name, p.x + 4f * density, p.y - 3f * density, streetPaint)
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
      } catch (t: Throwable) {
        // A bad footprint or projection costs one frame, not the whole app.
      }
    }
}

/** 2D view of the real OpenStreetMap indoor map: rooms blue, doors yellow, stairs bright blue. */
@Composable
internal fun IndoorPlanCanvas(
    map: IndoorMap,
    panX: Float,
    panY: Float,
    zoom: Float,
    modifier: Modifier,
) {
    Canvas(modifier) {
      try {
        drawRect(Color(0xFF050A11), Offset.Zero, size = size)
        val all = ArrayList<Vec2>()
        for (r in map.rooms) all.addAll(r.poly)
        for (s in map.stairs) all.addAll(s.poly)
        for (d in map.doors) all.add(d.at)
        for (lot in map.parking) all.addAll(lot)
        if (all.isEmpty()) return@Canvas
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in all) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        val bw = max(1f, maxX - minX)
        val bh = max(1f, maxY - minY)
        val pad = 16f
        val baseScale = min((size.width - pad * 2) / bw, (size.height - pad * 2) / bh)
        val ox = (size.width - bw * baseScale) / 2f - minX * baseScale
        val oy = (size.height - bh * baseScale) / 2f + maxY * baseScale
        val cx = size.width / 2f
        val cy = size.height / 2f
        fun pt(p: Vec2): Offset {
            val bx = ox + p.x * baseScale
            val by = oy - p.y * baseScale
            return Offset(
                cx + panX + (bx - cx) * zoom,
                cy + panY + (by - cy) * zoom,
            )
        }
        val blue = Color(0xFF38B6FF)
        val brightBlue = Color(0xFF9BEFFF)
        val yellow = Color(0xFFFFE14D)
        fun poly(poly: List<Vec2>, outline: Color, fill: Color, width: Float) {
            if (poly.size < 3) return
            val path = Path()
            val first = pt(poly[0])
            path.moveTo(first.x, first.y)
            for (i in 1 until poly.size) {
                val q = pt(poly[i])
                path.lineTo(q.x, q.y)
            }
            path.close()
            drawPath(path, fill)
            drawPath(path, outline, style = Stroke(width))
        }
        for (lot in map.parking) {
            poly(lot, blue.copy(alpha = 0.5f), blue.copy(alpha = 0.06f), 1.3f)
        }
        for (r in map.rooms) {
            if (r.kind == "corridor") {
                poly(r.poly, blue.copy(alpha = 0.55f), blue.copy(alpha = 0.10f), 1.4f)
            } else {
                poly(r.poly, blue.copy(alpha = 0.85f), blue.copy(alpha = 0.07f), 1.6f)
            }
        }
        for (s in map.stairs) {
            poly(s.poly, brightBlue.copy(alpha = 0.95f), brightBlue.copy(alpha = 0.20f), 2.2f)
        }
        for (d in map.doors) {
            val p = pt(d.at)
            val r = when {
                d.exit -> 6f
                d.exterior -> 5f
                else -> 3.5f
            }
            drawCircle(yellow.copy(alpha = if (d.exit || d.exterior) 1f else 0.8f), r, p)
        }
      } catch (t: Throwable) {
        // A bad map frame must not crash the app.
      }
    }
}
