package dev.skyward.rf.urban

/**
 * Polygon triangulation by ear clipping.
 *
 * A building footprint is a simple polygon (with holes dropped: OSM multipolygons keep the
 * largest outer ring). Ear clipping turns it into triangles in O(n^2), which is fast enough
 * for a few hundred footprints of a handful of corners each.
 */
object Earcut {

    fun triangulate(points: List<Vec2>): List<Triple<Int, Int, Int>> {
        if (points.size < 3) return emptyList()
        val n = points.size
        val idx = MutableList(n) { it }
        // Work on a counter-clockwise polygon.
        if (signedArea(points) < 0f) idx.reverse()
        val out = ArrayList<Triple<Int, Int, Int>>(n - 2)
        var guard = 0
        while (idx.size > 3 && guard < n * n) {
            guard++
            var clipped = false
            for (i in idx.indices) {
                val i0 = idx[(i + idx.size - 1) % idx.size]
                val i1 = idx[i]
                val i2 = idx[(i + 1) % idx.size]
                val a = points[i0]
                val b = points[i1]
                val c = points[i2]
                // Convex corner?
                if (cross2(a, b, c) <= 0f) continue
                // No other vertex inside this ear?
                var inside = false
                for (j in idx) {
                    if (j == i0 || j == i1 || j == i2) continue
                    if (pointInTriangle(points[j], a, b, c)) {
                        inside = true
                        break
                    }
                }
                if (inside) continue
                out.add(Triple(i0, i1, i2))
                idx.removeAt(i)
                clipped = true
                break
            }
            if (!clipped) {
                // Degenerate or self-touching ring: fall back to a fan from the first vertex.
                for (i in 1 until idx.size - 1) out.add(Triple(idx[0], idx[i], idx[i + 1]))
                return out
            }
        }
        if (idx.size == 3) out.add(Triple(idx[0], idx[1], idx[2]))
        return out
    }

    fun signedArea(points: List<Vec2>): Float {
        var sum = 0f
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.x * b.y - b.x * a.y
        }
        return sum / 2f
    }

    fun area(points: List<Vec2>): Float = kotlin.math.abs(signedArea(points))

    fun cross2(a: Vec2, b: Vec2, c: Vec2): Float =
        (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)

    private fun pointInTriangle(p: Vec2, a: Vec2, b: Vec2, c: Vec2): Boolean {
        val d1 = cross2(a, b, p)
        val d2 = cross2(b, c, p)
        val d3 = cross2(c, a, p)
        val hasNeg = d1 < 0f || d2 < 0f || d3 < 0f
        val hasPos = d1 > 0f || d2 > 0f || d3 > 0f
        return !(hasNeg && hasPos)
    }

    /** Removes the closing duplicate and repeated neighbours, and collinear points. */
    fun clean(points: List<Vec2>, epsilon: Float = 0.02f): List<Vec2> {
        val out = ArrayList<Vec2>(points.size)
        for (p in points) {
            if (out.isEmpty() || out.last().distanceTo(p) > epsilon) out.add(p)
        }
        while (out.size > 1 && out.first().distanceTo(out.last()) <= epsilon) out.removeAt(out.size - 1)
        if (out.size < 3) return out
        val res = ArrayList<Vec2>(out.size)
        val n = out.size
        for (i in 0 until n) {
            val prev = out[(i + n - 1) % n]
            val cur = out[i]
            val next = out[(i + 1) % n]
            val cross = cross2(prev, cur, next)
            if (kotlin.math.abs(cross) > epsilon * 0.01f) res.add(cur)
        }
        return if (res.size >= 3) res else out
    }

    /** Convex hull by monotone chain, counter-clockwise. */
    fun convexHull(points: List<Vec2>): List<Vec2> {
        if (points.size < 3) return points
        val sorted = points.sortedWith(compareBy({ it.x }, { it.y }))
        val lower = ArrayList<Vec2>()
        for (p in sorted) {
            while (lower.size >= 2 && cross2(lower[lower.size - 2], lower.last(), p) <= 0f) {
                lower.removeAt(lower.size - 1)
            }
            lower.add(p)
        }
        val upper = ArrayList<Vec2>()
        for (p in sorted.asReversed()) {
            while (upper.size >= 2 && cross2(upper[upper.size - 2], upper.last(), p) <= 0f) {
                upper.removeAt(upper.size - 1)
            }
            upper.add(p)
        }
        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        return lower + upper
    }

    /** Point in polygon by ray casting; points on the edge count as inside. */
    fun contains(poly: List<Vec2>, p: Vec2): Boolean {
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[j]
            val cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
            if (kotlin.math.abs(cross) < 0.01f &&
                p.x >= minOf(a.x, b.x) - 0.01f && p.x <= maxOf(a.x, b.x) + 0.01f &&
                p.y >= minOf(a.y, b.y) - 0.01f && p.y <= maxOf(a.y, b.y) + 0.01f
            ) {
                return true
            }
            if ((a.y > p.y) != (b.y > p.y)) {
                val x = a.x + (p.y - a.y) / (b.y - a.y) * (b.x - a.x)
                if (p.x < x) inside = !inside
            }
            j = i
        }
        return inside
    }

    /** Centroid of a simple polygon by the shoelace formula. */
    fun centroid(points: List<Vec2>): Vec2 {
        if (points.isEmpty()) return Vec2(0f, 0f)
        var cx = 0.0
        var cy = 0.0
        var a2 = 0.0
        for (i in points.indices) {
            val p = points[i]
            val q = points[(i + 1) % points.size]
            val cr = p.x.toDouble() * q.y - q.x.toDouble() * p.y
            a2 += cr
            cx += (p.x + q.x) * cr
            cy += (p.y + q.y) * cr
        }
        if (kotlin.math.abs(a2) < 1e-4) {
            var sx = 0f
            var sy = 0f
            for (p in points) {
                sx += p.x
                sy += p.y
            }
            return Vec2(sx / points.size, sy / points.size)
        }
        return Vec2((cx / (3.0 * a2)).toFloat(), (cy / (3.0 * a2)).toFloat())
    }
}
