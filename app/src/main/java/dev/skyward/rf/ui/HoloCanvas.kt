package dev.skyward.rf.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import dev.skyward.rf.ui.theme.Sky
import dev.skyward.rf.urban.FloorPlanBuilder
import dev.skyward.rf.urban.Vec2
import dev.skyward.rf.urban.Vec3
import dev.skyward.rf.urban.cross
import dev.skyward.rf.urban.dot
import dev.skyward.rf.urban.normalize
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
        val levels = (selected?.building?.levels ?: (selHeight / 3.2f).roundToInt().coerceAtLeast(1))
            .coerceIn(1, 8)
        val fh = selHeight / levels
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
            val bm = rb.mesh
            val seen = HashSet<Long>()
            for (t in bm.triangles) {
                val pairs = arrayOf(t.a to t.b, t.b to t.c, t.c to t.a)
                for ((i, j) in pairs) {
                    val lo = min(i, j)
                    val hi = max(i, j)
                    val key = (lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL)
                    if (!seen.add(key)) continue
                    line(bm.vertices[lo], bm.vertices[hi], blueFaint.copy(alpha = 0.7f), 1f)
                }
            }
        }

        // Selected building: real shell from footprint, height and levels.
        if (mesh != null && footprintBounds != null) {
            val fp = mesh.footprint
            for (f in 0 until levels) {
                val z0 = selBaseZ + f * fh
                fillPoly(fp, z0, blue.copy(alpha = 0.04f))
                val top = f == levels - 1
                for (i in fp.indices) {
                    val a = fp[i]
                    val b = fp[(i + 1) % fp.size]
                    line2(
                        a, b, z0,
                        blue.copy(alpha = if (top) 0.92f else 0.55f),
                        if (top) 1.7f else 1.2f,
                    )
                }
            }
            val topZ = selBaseZ + selHeight
            for (i in fp.indices) {
                val a = fp[i]
                val b = fp[(i + 1) % fp.size]
                line2(a, b, topZ, blue.copy(alpha = 0.9f), 1.5f)
            }
            for (p in fp) vline(p, selBaseZ, topZ, blue.copy(alpha = 0.2f), 1f)

            // Real indoor map from OpenStreetMap, if the building has one.
            if (indoor != null && !indoor.isEmpty) {
                val span = (indoor.maxLevel - indoor.minLevel + 1).coerceAtLeast(1)
                val inFh = selHeight / span
                fun lz(level: Int) = selBaseZ + (level - indoor.minLevel) * inFh

                for (r in indoor.rooms) {
                    val z = lz(r.level)
                    val poly = r.poly
                    fillPoly(poly, z, blue.copy(alpha = if (r.kind == "corridor") 0.05f else 0.09f))
                    for (i in poly.indices) {
                        line2(poly[i], poly[(i + 1) % poly.size], z, blue.copy(alpha = 0.8f), 1.3f)
                    }
                    if (r.kind != "corridor") {
                        for (p in poly) vline(p, z, z + inFh * 0.95f, blue.copy(alpha = 0.16f), 1f)
                    }
                }
                for (s in indoor.stairs) {
                    val z0 = lz(s.level)
                    val z1 = z0 + inFh
                    val poly = s.poly
                    fillPoly(poly, z0, brightBlue.copy(alpha = 0.16f))
                    for (i in poly.indices) {
                        val a = poly[i]
                        val b = poly[(i + 1) % poly.size]
                        line2(a, b, z0, brightBlue.copy(alpha = 0.95f), 2.2f)
                        line2(a, b, z1, brightBlue.copy(alpha = 0.8f), 1.8f)
                    }
                    for (p in poly) vline(p, z0, z1, brightBlue.copy(alpha = 0.6f), 1.8f)
                }
                for (d in indoor.doors) {
                    val z = lz(d.level)
                    val col = yellow.copy(alpha = if (d.exterior) 1f else 0.75f)
                    vline(d.at, z, z + 2.1f, col, if (d.exterior) 2.4f else 1.5f)
                    val base = project(Vec3(d.at.x, d.at.y, z))
                    if (base != null) {
                        drawCircle(col, if (d.exterior) 3.5f else 2.2f, Offset(base.x, base.y))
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
    }
}
