package dev.skyward.rf.urban

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Minimum-area oriented rectangle that encloses a set of points. */
data class Obb(
    val centre: Vec2,
    val u: Vec2,
    val v: Vec2,
    val hu: Float,
    val hv: Float,
) {
    fun toLocal(o: Vec2): Vec2 = Vec2(
        centre.x + u.x * o.x + v.x * o.y,
        centre.y + u.y * o.x + v.y * o.y,
    )
    fun toObb(p: Vec2): Vec2 {
        val d = p - centre
        return Vec2(d.x * u.x + d.y * u.y, d.x * v.x + d.y * v.y)
    }
}

object ObbFit {
    fun fit(poly: List<Vec2>): Obb {
        val hull = Earcut.convexHull(poly)
        if (hull.size < 3) {
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (p in poly) {
                minX = min(minX, p.x); minY = min(minY, p.y)
                maxX = max(maxX, p.x); maxY = max(maxY, p.y)
            }
            return Obb(
                Vec2((minX + maxX) / 2f, (minY + maxY) / 2f),
                Vec2(1f, 0f), Vec2(0f, 1f),
                (maxX - minX) / 2f, (maxY - minY) / 2f,
            )
        }
        var bestArea = Float.MAX_VALUE
        var best: Obb? = null
        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            var ex = b.x - a.x
            var ey = b.y - a.y
            val len = kotlin.math.sqrt(ex * ex + ey * ey)
            if (len < 1e-4f) continue
            ex /= len; ey /= len
            val ux = ex; val uy = ey
            val vx = -ey; val vy = ex
            var minU = Float.MAX_VALUE; var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE; var maxV = -Float.MAX_VALUE
            for (p in hull) {
                val pu = p.x * ux + p.y * uy
                val pv = p.x * vx + p.y * vy
                if (pu < minU) minU = pu
                if (pu > maxU) maxU = pu
                if (pv < minV) minV = pv
                if (pv > maxV) maxV = pv
            }
            val area = (maxU - minU) * (maxV - minV)
            if (area < bestArea) {
                bestArea = area
                val cu = (minU + maxU) / 2f
                val cv = (minV + maxV) / 2f
                best = Obb(
                    Vec2(ux * cu + vx * cv, uy * cu + vy * cv),
                    Vec2(ux, uy), Vec2(vx, vy),
                    (maxU - minU) / 2f, (maxV - minV) / 2f,
                )
            }
        }
        var o = best ?: Obb(Vec2(0f, 0f), Vec2(1f, 0f), Vec2(0f, 1f), 1f, 1f)
        // Put the long side on u, so the corridor and the ridge always run along x.
        if (o.hu < o.hv) {
            o = Obb(o.centre, o.v, Vec2(-o.u.x, -o.u.y), o.hv, o.hu)
        }
        return o
    }
}

/**
 * Turns a footprint and a height into a 3D mesh.
 *
 * Walls are quads above every footprint edge. Roofs: flat roofs are the triangulated
 * footprint; gabled, hipped and pyramidal roofs are built over the convex hull, with the
 * ridge along the long axis. The rise is a simple proportion of the short side, because OSM
 * almost never carries `roof:height`.
 */
object BuildingMeshBuilder {

    fun build(
        footprintIn: List<Vec2>,
        heightM: Float,
        roofShape: String,
        baseZ: Float = 0f,
    ): BuildingMesh {
        val poly = Earcut.clean(footprintIn)
        if (poly.size < 3) return BuildingMesh(emptyList(), emptyList(), emptyList(), baseZ, baseZ)
        val h = max(1.5f, heightM)
        val top = baseZ + h
        val verts = ArrayList<Vec3>()
        val tris = ArrayList<Tri>()

        // Walls.
        for (i in poly.indices) {
            val p = poly[i]
            val q = poly[(i + 1) % poly.size]
            val i0 = verts.size
            verts.add(Vec3(p.x, p.y, baseZ))
            verts.add(Vec3(q.x, q.y, baseZ))
            verts.add(Vec3(q.x, q.y, top))
            verts.add(Vec3(p.x, p.y, top))
            tris.add(Tri(i0, i0 + 1, i0 + 2, PART_WALL))
            tris.add(Tri(i0, i0 + 2, i0 + 3, PART_WALL))
        }

        // Roof.
        val shape = roofShape.lowercase()
        if (shape == "gabled" || shape == "hipped" || shape == "pyramidal" || shape == "half-hipped") {
            roofPitched(poly, top, shape, verts, tris)
        } else {
            val idx0 = verts.size
            for (p in poly) verts.add(Vec3(p.x, p.y, top))
            for (t in Earcut.triangulate(poly)) {
                tris.add(Tri(idx0 + t.first, idx0 + t.second, idx0 + t.third, PART_ROOF))
            }
        }
        return BuildingMesh(verts, tris, poly, baseZ, top)
    }

    private fun roofPitched(
        poly: List<Vec2>,
        top: Float,
        shape: String,
        verts: MutableList<Vec3>,
        tris: MutableList<Tri>,
    ) {
        val hull = Earcut.convexHull(poly)
        if (hull.size < 3) return
        val obb = ObbFit.fit(hull)
        val halfW = obb.hv
        val rise = (halfW * 0.35f).coerceIn(0.8f, 5.0f)
        val apexZ = top + rise
        val ridgeHalf = when (shape) {
            "gabled" -> obb.hu
            "hipped", "half-hipped" -> max(0.1f, obb.hu - halfW)
            else -> 0f // pyramidal: one apex
        }
        val r1 = Vec3(obb.centre.x - obb.u.x * ridgeHalf, obb.centre.y - obb.u.y * ridgeHalf, apexZ)
        val r2 = Vec3(obb.centre.x + obb.u.x * ridgeHalf, obb.centre.y + obb.u.y * ridgeHalf, apexZ)

        fun closestOnRidge(p: Vec2): Float {
            if (ridgeHalf <= 0.01f) return 0f
            val d = p - obb.centre
            val t = (d.x * obb.u.x + d.y * obb.u.y).coerceIn(-ridgeHalf, ridgeHalf)
            return t
        }
        fun ridgePoint(t: Float): Vec3 = if (ridgeHalf <= 0.01f) r1 else Vec3(
            obb.centre.x + obb.u.x * t,
            obb.centre.y + obb.u.y * t,
            apexZ,
        )

        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            val ta = closestOnRidge(a)
            val tb = closestOnRidge(b)
            val i0 = verts.size
            verts.add(Vec3(a.x, a.y, top))
            verts.add(Vec3(b.x, b.y, top))
            if (ridgeHalf <= 0.01f) {
                verts.add(r1)
                tris.add(Tri(i0, i0 + 1, i0 + 2, PART_ROOF))
            } else if (abs(ta - tb) < 0.01f) {
                verts.add(ridgePoint((ta + tb) / 2f))
                tris.add(Tri(i0, i0 + 1, i0 + 2, PART_ROOF))
            } else {
                val ra = ridgePoint(ta)
                val rb = ridgePoint(tb)
                verts.add(ra)
                verts.add(rb)
                tris.add(Tri(i0, i0 + 1, i0 + 3, PART_ROOF))
                tris.add(Tri(i0, i0 + 3, i0 + 2, PART_ROOF))
            }
        }
    }
}

/** Clips a polygon to a rectangle with the Sutherland-Hodgman method. */
object PolyClip {
    fun toRect(poly: List<Vec2>, minX: Float, minY: Float, maxX: Float, maxY: Float): List<Vec2> {
        var out = poly
        out = clipEdge(out) { p -> p.x >= minX }
        out = clipEdge(out) { p -> p.x <= maxX }
        out = clipEdge(out) { p -> p.y >= minY }
        out = clipEdge(out) { p -> p.y <= maxY }
        return out
    }

    private fun clipEdge(poly: List<Vec2>, inside: (Vec2) -> Boolean): List<Vec2> {
        if (poly.isEmpty()) return poly
        val out = ArrayList<Vec2>(poly.size + 2)
        var prev = poly.last()
        var prevIn = inside(prev)
        for (cur in poly) {
            val curIn = inside(cur)
            if (curIn) {
                if (!prevIn) out.add(intersect(prev, cur, inside))
                out.add(cur)
            } else if (prevIn) {
                out.add(intersect(prev, cur, inside))
            }
            prev = cur
            prevIn = curIn
        }
        return out
    }

    private fun intersect(a: Vec2, b: Vec2, inside: (Vec2) -> Boolean): Vec2 {
        // Binary search on the segment for the boundary crossing: works for any half-plane,
        // which keeps this routine independent of which edge is being clipped.
        var lo = 0f
        var hi = 1f
        var loIn = inside(a)
        repeat(24) {
            val mid = (lo + hi) / 2f
            val p = Vec2(a.x + (b.x - a.x) * mid, a.y + (b.y - a.y) * mid)
            if (inside(p) == loIn) lo = mid else hi = mid
        }
        val t = (lo + hi) / 2f
        return Vec2(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
    }
}
