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
import dev.skyward.rf.urban.PLAN_JOIST_DEPTH_M
import dev.skyward.rf.urban.PLAN_JOIST_SPACING_M
import dev.skyward.rf.urban.PLAN_PORCH_DEPTH_M
import dev.skyward.rf.urban.PLAN_STEP_COUNT
import dev.skyward.rf.urban.PLAN_STEP_TREAD_M
import dev.skyward.rf.urban.PLAN_STORY_HEIGHT_M
import dev.skyward.rf.urban.PLAN_STUD_SPACING_M
import dev.skyward.rf.urban.PLAN_WALL_BRICK
import dev.skyward.rf.urban.PLAN_WALL_TRAILER
import dev.skyward.rf.urban.PLAN_WALL_WOOD
import dev.skyward.rf.urban.planFurnitureHeightM
import dev.skyward.rf.urban.planFurnitureSizeM
import dev.skyward.rf.urban.planOutward
import dev.skyward.rf.urban.planStraightFootprint
import dev.skyward.rf.urban.planWallThicknessM
import dev.skyward.rf.urban.Vec2
import dev.skyward.rf.urban.Vec3
import dev.skyward.rf.urban.cross
import dev.skyward.rf.urban.dot
import dev.skyward.rf.urban.normalize
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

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

        // Selected building: blue see-through wireframe, like a cutaway. Every part uses a
        // shade of blue. Real mapped indoor rooms, stairs and doors come from OpenStreetMap;
        // nothing is simulated.
        if (mesh != null && footprintBounds != null) {
            val fp = mesh.footprint
            val topZ = selBaseZ + selHeight
            val holo = Color(0xFF3FB8FF)
            val amber = Color(0xFF9BEFFF)
            // With a drawn plan the cutaway box follows the squared footprint on the grid.
            val skNow = scene.sketch
            val boxFp = if (skNow != null && !skNow.isEmpty) {
                planStraightFootprint(fp)
            } else {
                fp
            }
            for (i in boxFp.indices) {
                val a = boxFp[i]
                val b = boxFp[(i + 1) % boxFp.size]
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
                // All plan parts use shades of blue, with low fills so the inside stays visible.
                val cyan = Color(0xFFB8E8FF)
                val tan = Color(0xFF4E9FD8)
                val grey = Color(0xFF5E93BE)
                val wood = Color(0xFF7CC4F2)
                val brickCol = Color(0xFF1F5F8F)
                // Same squared footprint as the plan, so the exterior lines up with the grid.
                val sfp = planStraightFootprint(fp)
                val ground = selBaseZ + sk.floorZ
                val halfW = planWallThicknessM(sk.wallType) * 0.5f
                val wallTop = ground + sk.stories.coerceAtLeast(1) * PLAN_STORY_HEIGHT_M
                val isWood = sk.wallType == PLAN_WALL_WOOD
                val isBrick = sk.wallType == PLAN_WALL_BRICK
                val isTrailer = sk.wallType == PLAN_WALL_TRAILER
                val wallFill = when {
                    isBrick -> brickCol.copy(alpha = 0.08f)
                    isTrailer -> grey.copy(alpha = 0.05f)
                    else -> holo.copy(alpha = 0.05f)
                }
                val wallEdge = when {
                    isBrick -> Color(0xFF8FD6FF).copy(alpha = 0.95f)
                    isTrailer -> grey.copy(alpha = 0.85f)
                    else -> holo.copy(alpha = 0.9f)
                }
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
                            grey.copy(alpha = 0.06f), grey.copy(alpha = 0.7f), 1.2f,
                        )
                    }
                }
                // Door and window openings on the line a-b: start, end and top height.
                fun openingsOn(a: Vec2, b: Vec2): List<Triple<Float, Float, Float>> {
                    val d = b - a
                    val len = d.length()
                    if (len < 0.05f) return emptyList()
                    val ux = d.x / len
                    val uy = d.y / len
                    val out = ArrayList<Triple<Float, Float, Float>>()
                    for (op in sk.lines) {
                        val top = when (op.kind) {
                            "door" -> min(wallTop, ground + 2.1f)
                            "window" -> min(wallTop, ground + 0.9f + 1.2f)
                            else -> continue
                        }
                        val pa = op.a - a
                        val pb = op.b - a
                        if (abs(pa.x * -uy + pa.y * ux) > 0.12f) continue
                        if (abs(pb.x * -uy + pb.y * ux) > 0.12f) continue
                        val s0 = pa.x * ux + pa.y * uy
                        val s1 = pb.x * ux + pb.y * uy
                        if (max(s0, s1) < 0.01f || min(s0, s1) > len - 0.01f) continue
                        out.add(Triple(max(0f, min(s0, s1)), min(len, max(s0, s1)), top))
                    }
                    return out
                }
                // Wood framing: studs 16 in on centre, plates, and headers over openings.
                fun woodFrame(a: Vec2, b: Vec2, half: Float) {
                    val d = b - a
                    val len = d.length()
                    if (len < 0.05f) return
                    val ux = d.x / len
                    val uy = d.y / len
                    val nx = -uy
                    val ny = ux
                    fun fpnt(s: Float, side: Float, z: Float): Vec3 = Vec3(
                        a.x + ux * s + nx * half * side,
                        a.y + uy * s + ny * half * side,
                        z,
                    )
                    fun vstud(s: Float, z0: Float, z1: Float, col: Color, w: Float) {
                        for (side in listOf(-1f, 1f)) {
                            line(fpnt(s, side, z0), fpnt(s, side, z1), col, w)
                        }
                    }
                    fun hline(s0: Float, s1: Float, z: Float, col: Color, w: Float) {
                        for (side in listOf(-1f, 1f)) {
                            line(fpnt(s0, side, z), fpnt(s1, side, z), col, w)
                        }
                    }
                    val studCol = wood.copy(alpha = 0.7f)
                    val headCol = wood.copy(alpha = 0.95f)
                    val openings = openingsOn(a, b)
                    // Bottom plate and double top plate.
                    hline(0f, len, ground + 0.05f, studCol, 0.9f)
                    hline(0f, len, wallTop - 0.09f, headCol, 0.9f)
                    hline(0f, len, wallTop - 0.18f, headCol, 0.9f)
                    var s = 0f
                    while (s <= len + 1e-3f) {
                        val ss = min(s, len)
                        val hole = openings.firstOrNull { ss > it.first + 0.04f && ss < it.second - 0.04f }
                        if (hole != null) {
                            val head = min(wallTop, hole.third + 0.25f)
                            if (head < wallTop - 0.02f) vstud(ss, head, wallTop, studCol, 0.8f)
                        } else {
                            vstud(ss, ground, wallTop, studCol, 0.8f)
                        }
                        s += PLAN_STUD_SPACING_M
                    }
                    for (op in openings) {
                        val hz0 = min(wallTop, op.third)
                        val hz1 = min(wallTop, op.third + 0.25f)
                        val hs0 = max(0f, op.first - 0.15f)
                        val hs1 = min(len, op.second + 0.15f)
                        hline(hs0, hs1, hz0, headCol, 1.0f)
                        hline(hs0, hs1, hz1, headCol, 1.0f)
                        vstud(hs0, ground, wallTop, headCol, 0.9f)
                        vstud(hs1, ground, wallTop, headCol, 0.9f)
                        vstud(op.first, ground, wallTop, headCol, 0.9f)
                        vstud(op.second, ground, wallTop, headCol, 0.9f)
                    }
                }
                // Brick look: mortar courses with staggered joints on both faces.
                fun brickTexture(a: Vec2, b: Vec2, half: Float) {
                    val d = b - a
                    val len = d.length()
                    if (len < 0.05f) return
                    val ux = d.x / len
                    val uy = d.y / len
                    val nx = -uy
                    val ny = ux
                    val course = 0.2f
                    val brickLen = 0.4f
                    val mortar = Color(0xFFB8E2FF).copy(alpha = 0.55f)
                    fun bp(s: Float, side: Float, z: Float): Vec3 = Vec3(
                        a.x + ux * s + nx * half * side,
                        a.y + uy * s + ny * half * side,
                        z,
                    )
                    var row = 0
                    var z = ground + course
                    while (z < wallTop - 0.01f) {
                        for (side in listOf(-1f, 1f)) {
                            line(bp(0f, side, z), bp(len, side, z), mortar, 0.7f)
                        }
                        val off = if (row % 2 == 0) brickLen * 0.5f else 0f
                        var s = off
                        while (s < len - 0.01f) {
                            for (side in listOf(-1f, 1f)) {
                                line(bp(s, side, z - course), bp(s, side, z), mortar, 0.7f)
                            }
                            s += brickLen
                        }
                        row++
                        z += course
                    }
                }
                // Horizontal deck or step slab from offsets s0..s1 out from a wall line.
                fun deck(
                    a: Vec2, ux: Float, uy: Float, ox: Float, oy: Float,
                    w: Float, s0: Float, s1: Float, z0: Float, z1: Float,
                    fill: Color, edge: Color, width: Float,
                ) {
                    fun q(s: Float, t: Float, z: Float): Vec3 = Vec3(
                        a.x + ux * s + ox * t, a.y + uy * s + oy * t, z,
                    )
                    face(listOf(q(0f, s0, z0), q(w, s0, z0), q(w, s0, z1), q(0f, s0, z1)), fill, edge, width)
                    face(listOf(q(0f, s1, z0), q(w, s1, z0), q(w, s1, z1), q(0f, s1, z1)), fill, edge, width)
                    face(listOf(q(0f, s0, z0), q(0f, s1, z0), q(0f, s1, z1), q(0f, s0, z1)), fill, edge, width)
                    face(listOf(q(w, s0, z0), q(w, s1, z0), q(w, s1, z1), q(w, s0, z1)), fill, edge, width)
                    if (cam.z > z1) {
                        face(listOf(q(0f, s0, z1), q(w, s0, z1), q(w, s1, z1), q(0f, s1, z1)), fill, edge, width)
                    }
                }
                // Steps climb from the ground to the floor height.
                fun stepsAt(
                    a: Vec2, ux: Float, uy: Float, ox: Float, oy: Float,
                    w: Float, baseS: Float,
                ) {
                    val total = ground - selBaseZ
                    if (total < 0.06f) return
                    val rise = total / PLAN_STEP_COUNT
                    val stepFill = tan.copy(alpha = 0.10f)
                    for (i in 0 until PLAN_STEP_COUNT) {
                        val stepZ = selBaseZ + rise * (i + 1)
                        val s0 = baseS + (PLAN_STEP_COUNT - 1 - i) * PLAN_STEP_TREAD_M
                        deck(
                            a, ux, uy, ox, oy, w, s0, s0 + PLAN_STEP_TREAD_M,
                            selBaseZ, stepZ, stepFill, tan, 1.2f,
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
                                amber.copy(alpha = 0.10f), amber, 1.8f,
                            )
                        }
                        "window" -> {
                            val z0 = min(wallTop - 0.2f, ground + 0.9f)
                            val z1 = min(wallTop, z0 + 1.2f)
                            face(
                                listOf(Vec3(a.x, a.y, z0), Vec3(b.x, b.y, z0), Vec3(b.x, b.y, z1), Vec3(a.x, a.y, z1)),
                                cyan.copy(alpha = 0.10f), cyan, 1.8f,
                            )
                        }
                        "porch" -> {
                            val d = b - a
                            val len = d.length()
                            if (len > 0.05f) {
                                val ux = d.x / len
                                val uy = d.y / len
                                val mid = Vec2((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                                val out = planOutward(mid, sfp)
                                deck(
                                    a, ux, uy, out.x, out.y, len,
                                    0f, PLAN_PORCH_DEPTH_M, selBaseZ, ground,
                                    tan.copy(alpha = 0.10f), tan, 1.5f,
                                )
                                stepsAt(a, ux, uy, out.x, out.y, len, PLAN_PORCH_DEPTH_M)
                            }
                        }
                        "steps" -> {
                            val d = b - a
                            val len = d.length()
                            if (len > 0.05f) {
                                val ux = d.x / len
                                val uy = d.y / len
                                val mid = Vec2((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                                val out = planOutward(mid, sfp)
                                stepsAt(a, ux, uy, out.x, out.y, len, 0f)
                            }
                        }
                        "counter" -> {
                            wallBox(a, b, 0.30f, ground, ground + 0.9f, tan.copy(alpha = 0.10f), tan, 1.5f)
                        }
                        "garage" -> {
                            foundation(a, b)
                            wallBox(
                                a, b, halfW, ground, ground + 2.4f,
                                grey.copy(alpha = 0.06f), grey.copy(alpha = 0.9f), 1.4f,
                            )
                        }
                        "truss" -> {
                            // A roof truss sits on the wall top: bottom chord, two top chords,
                            // a king post and two web struts. EDIT then DEL in PLAN removes it.
                            val d = b - a
                            val len = d.length()
                            if (len > 0.05f) {
                                val mx = (a.x + b.x) * 0.5f
                                val my = (a.y + b.y) * 0.5f
                                val rise = if (sk.roofPitchDeg > 0.5f) {
                                    (len * 0.5f) * tan(
                                        Math.toRadians(sk.roofPitchDeg.toDouble()),
                                    ).toFloat()
                                } else {
                                    0.4f
                                }
                                val tCol = wood.copy(alpha = 0.95f)
                                val tA = Vec3(a.x, a.y, wallTop)
                                val tB = Vec3(b.x, b.y, wallTop)
                                val apex = Vec3(mx, my, wallTop + rise)
                                line(tA, tB, tCol, 1.4f)
                                line(tA, apex, tCol, 1.4f)
                                line(tB, apex, tCol, 1.4f)
                                line(Vec3(mx, my, wallTop), apex, tCol, 1.2f)
                                val lx = (a.x + mx) * 0.5f
                                val ly = (a.y + my) * 0.5f
                                val rx = (mx + b.x) * 0.5f
                                val ry = (my + b.y) * 0.5f
                                line(Vec3(lx, ly, wallTop), Vec3(lx, ly, wallTop + rise * 0.5f), tCol, 1.1f)
                                line(Vec3(rx, ry, wallTop), Vec3(rx, ry, wallTop + rise * 0.5f), tCol, 1.1f)
                            }
                        }
                        else -> {
                            foundation(a, b)
                            wallBox(
                                a, b, halfW, ground, wallTop,
                                wallFill, wallEdge, 1.5f,
                            )
                            if (isWood) woodFrame(a, b, halfW)
                            if (isBrick) brickTexture(a, b, halfW)
                        }
                    }
                }
                // Real exterior walls: wood stud framing follows the building footprint edges.
                if (isWood && sfp.size >= 3) {
                    for (i in sfp.indices) {
                        woodFrame(sfp[i], sfp[(i + 1) % sfp.size], halfW)
                    }
                }
                // Floor joists under the floor, 16 in on centre, with rim joists on all sides.
                if (isWood) {
                    val jSrc = ArrayList<Vec2>()
                    for (ln in sk.lines) if (ln.kind == "wall") {
                        jSrc.add(ln.a)
                        jSrc.add(ln.b)
                    }
                    if (jSrc.isEmpty()) jSrc.addAll(fp)
                    if (jSrc.size >= 2) {
                        var jMinX = Float.MAX_VALUE
                        var jMinY = Float.MAX_VALUE
                        var jMaxX = -Float.MAX_VALUE
                        var jMaxY = -Float.MAX_VALUE
                        for (q in jSrc) {
                            jMinX = min(jMinX, q.x)
                            jMaxX = max(jMaxX, q.x)
                            jMinY = min(jMinY, q.y)
                            jMaxY = max(jMaxY, q.y)
                        }
                        if (jMaxX - jMinX > 0.5f && jMaxY - jMinY > 0.5f) {
                            val jTop = ground
                            val jBot = ground - PLAN_JOIST_DEPTH_M
                            val jFill = wood.copy(alpha = 0.06f)
                            val jEdge = wood.copy(alpha = 0.85f)
                            wallBox(Vec2(jMinX, jMinY), Vec2(jMaxX, jMinY), 0.024f, jBot, jTop, jFill, jEdge, 1.0f)
                            wallBox(Vec2(jMaxX, jMinY), Vec2(jMaxX, jMaxY), 0.024f, jBot, jTop, jFill, jEdge, 1.0f)
                            wallBox(Vec2(jMaxX, jMaxY), Vec2(jMinX, jMaxY), 0.024f, jBot, jTop, jFill, jEdge, 1.0f)
                            wallBox(Vec2(jMinX, jMaxY), Vec2(jMinX, jMinY), 0.024f, jBot, jTop, jFill, jEdge, 1.0f)
                            if (jMaxX - jMinX >= jMaxY - jMinY) {
                                var x = jMinX + PLAN_JOIST_SPACING_M
                                while (x < jMaxX - 0.03f) {
                                    wallBox(Vec2(x, jMinY), Vec2(x, jMaxY), 0.024f, jBot, jTop, jFill, jEdge, 0.9f)
                                    x += PLAN_JOIST_SPACING_M
                                }
                            } else {
                                var y = jMinY + PLAN_JOIST_SPACING_M
                                while (y < jMaxY - 0.03f) {
                                    wallBox(Vec2(jMinX, y), Vec2(jMaxX, y), 0.024f, jBot, jTop, jFill, jEdge, 0.9f)
                                    y += PLAN_JOIST_SPACING_M
                                }
                            }
                        }
                    }
                }
                for (m in sk.marks) {
                    val p = m.at
                    val furnH = planFurnitureHeightM(m.kind)
                    if (furnH > 0f) {
                        // Furniture sits on the floor as a simple solid box.
                        val (wM, dM) = planFurnitureSizeM(m.kind)
                        val col = when (m.kind) {
                            "fridge" -> Color(0xFFBFE6FF)
                            "couch" -> Color(0xFF3E8FD0)
                            "table" -> Color(0xFF6FB6E8)
                            "toilet" -> Color(0xFFEAF7FF)
                            "bathtub" -> Color(0xFF9BEFFF)
                            else -> Color(0xFF5A9BC9)
                        }
                        val fill = col.copy(alpha = 0.10f)
                        val rRad = Math.toRadians(m.rotDeg.toDouble())
                        val rCos = cos(rRad).toFloat()
                        val rSin = sin(rRad).toFloat()
                        fun fc(lx: Float, ly: Float): Vec2 = Vec2(
                            p.x + lx * rCos - ly * rSin,
                            p.y + lx * rSin + ly * rCos,
                        )
                        val c0 = fc(-wM * 0.5f, -dM * 0.5f)
                        val c1 = fc(wM * 0.5f, -dM * 0.5f)
                        val c2 = fc(wM * 0.5f, dM * 0.5f)
                        val c3 = fc(-wM * 0.5f, dM * 0.5f)
                        val z0 = ground
                        val z1 = ground + furnH
                        fun side(a: Vec2, b: Vec2) {
                            face(
                                listOf(
                                    Vec3(a.x, a.y, z0), Vec3(b.x, b.y, z0),
                                    Vec3(b.x, b.y, z1), Vec3(a.x, a.y, z1),
                                ),
                                fill, col, 1.3f,
                            )
                        }
                        side(c0, c1)
                        side(c1, c2)
                        side(c2, c3)
                        side(c3, c0)
                        if (cam.z > z1) {
                            face(
                                listOf(
                                    Vec3(c0.x, c0.y, z1), Vec3(c1.x, c1.y, z1),
                                    Vec3(c2.x, c2.y, z1), Vec3(c3.x, c3.y, z1),
                                ),
                                fill, col, 1.3f,
                            )
                        }
                        continue
                    }
                    val d = 0.25f
                    val isMeter = m.kind == "meter"
                    val bot = if (isMeter) ground + 1.2f else ground
                    val top = if (isMeter) ground + 1.7f else ground + 0.85f
                    val col = if (isMeter) Color(0xFFD6F2FF) else cyan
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
                // Roof over the drawn walls: flat at 0 degrees, sloped gable with pitch.
                val roofSrc = ArrayList<Vec2>()
                for (ln in sk.lines) if (ln.kind == "wall") {
                    roofSrc.add(ln.a)
                    roofSrc.add(ln.b)
                }
                if (roofSrc.isEmpty()) roofSrc.addAll(sfp)
                if (roofSrc.size >= 3) {
                    var rMinX = Float.MAX_VALUE
                    var rMinY = Float.MAX_VALUE
                    var rMaxX = -Float.MAX_VALUE
                    var rMaxY = -Float.MAX_VALUE
                    for (q in roofSrc) {
                        rMinX = min(rMinX, q.x)
                        rMaxX = max(rMaxX, q.x)
                        rMinY = min(rMinY, q.y)
                        rMaxY = max(rMaxY, q.y)
                    }
                    if (rMaxX - rMinX > 1f && rMaxY - rMinY > 1f) {
                        val roofEdge = Color(0xFF6FB8E8)
                        val roofFill = Color(0xFF1F6FA8).copy(alpha = 0.08f)
                        val pitchRad = Math.toRadians(sk.roofPitchDeg.toDouble())
                        val pitchT = tan(pitchRad).toFloat()
                        val c1 = Vec2(rMinX, rMinY)
                        val c2 = Vec2(rMaxX, rMinY)
                        val c3 = Vec2(rMaxX, rMaxY)
                        val c4 = Vec2(rMinX, rMaxY)
                        if (sk.roofPitchDeg > 0.5f && pitchT > 0.01f) {
                            if (rMaxX - rMinX >= rMaxY - rMinY) {
                                val my = (rMinY + rMaxY) / 2f
                                val rise = (rMaxY - rMinY) / 2f * pitchT
                                val r1 = Vec3(rMinX, my, wallTop + rise)
                                val r2 = Vec3(rMaxX, my, wallTop + rise)
                                face(
                                    listOf(Vec3(c1.x, c1.y, wallTop), Vec3(c2.x, c2.y, wallTop), r2, r1),
                                    roofFill, roofEdge, 1.4f,
                                )
                                face(
                                    listOf(Vec3(c4.x, c4.y, wallTop), Vec3(c3.x, c3.y, wallTop), r2, r1),
                                    roofFill, roofEdge, 1.4f,
                                )
                                face(
                                    listOf(Vec3(c1.x, c1.y, wallTop), Vec3(c4.x, c4.y, wallTop), r1),
                                    roofFill, roofEdge, 1.2f,
                                )
                                face(
                                    listOf(Vec3(c2.x, c2.y, wallTop), Vec3(c3.x, c3.y, wallTop), r2),
                                    roofFill, roofEdge, 1.2f,
                                )
                            } else {
                                val mx = (rMinX + rMaxX) / 2f
                                val rise = (rMaxX - rMinX) / 2f * pitchT
                                val r1 = Vec3(mx, rMinY, wallTop + rise)
                                val r2 = Vec3(mx, rMaxY, wallTop + rise)
                                face(
                                    listOf(Vec3(c1.x, c1.y, wallTop), Vec3(c4.x, c4.y, wallTop), r2, r1),
                                    roofFill, roofEdge, 1.4f,
                                )
                                face(
                                    listOf(Vec3(c2.x, c2.y, wallTop), Vec3(c3.x, c3.y, wallTop), r2, r1),
                                    roofFill, roofEdge, 1.4f,
                                )
                                face(
                                    listOf(Vec3(c1.x, c1.y, wallTop), Vec3(c2.x, c2.y, wallTop), r1),
                                    roofFill, roofEdge, 1.2f,
                                )
                                face(
                                    listOf(Vec3(c4.x, c4.y, wallTop), Vec3(c3.x, c3.y, wallTop), r2),
                                    roofFill, roofEdge, 1.2f,
                                )
                            }
                        } else {
                            face(
                                listOf(
                                    Vec3(c1.x, c1.y, wallTop), Vec3(c2.x, c2.y, wallTop),
                                    Vec3(c3.x, c3.y, wallTop), Vec3(c4.x, c4.y, wallTop),
                                ),
                                roofFill.copy(alpha = 0.05f), roofEdge, 1.2f,
                            )
                        }
                    }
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
