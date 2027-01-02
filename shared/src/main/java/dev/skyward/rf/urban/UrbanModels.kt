package dev.skyward.rf.urban

import dev.skyward.rf.core.Geo
import dev.skyward.rf.core.LatLon
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A point in the local flat frame around a building, in metres: x east, y north. */
data class Vec2(val x: Float, val y: Float) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(k: Float) = Vec2(x * k, y * k)
    fun length(): Float = sqrt(x * x + y * y)
    fun distanceTo(o: Vec2): Float = (this - o).length()
}

/** A point in 3D local metres: x east, y north, z up. */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Float) = Vec3(x * k, y * k, z * k)
    fun length(): Float = sqrt(x * x + y * y + z * z)
}

fun dot(a: Vec3, b: Vec3): Float = a.x * b.x + a.y * b.y + a.z * b.z

fun cross(a: Vec3, b: Vec3): Vec3 = Vec3(
    a.y * b.z - a.z * b.y,
    a.z * b.x - a.x * b.z,
    a.x * b.y - a.y * b.x,
)

fun normalize(v: Vec3): Vec3 {
    val len = v.length()
    return if (len <= 1e-6f) Vec3(0f, 0f, 0f) else Vec3(v.x / len, v.y / len, v.z / len)
}

/**
 * Flat metre coordinates around one origin point.
 *
 * Every piece of the scanner works in this frame: the footprints, the 3D mesh, the floor plan
 * and the simulations. The distortion over a few hundred metres is far below the width of a
 * wall, and one flat frame keeps the geometry code simple.
 */
class LocalFrame(val originLat: Double, val originLon: Double) {
    private val cosLat = cos(originLat * PI / 180.0)

    fun toLocal(lat: Double, lon: Double): Vec2 = Vec2(
        ((lon - originLon) * PI / 180.0 * Geo.EARTH_R_M * cosLat).toFloat(),
        ((lat - originLat) * PI / 180.0 * Geo.EARTH_R_M).toFloat(),
    )

    fun toLocal(p: LatLon): Vec2 = toLocal(p.lat, p.lon)

    fun toLatLon(p: Vec2): LatLon = LatLon(
        originLat + (p.y / Geo.EARTH_R_M) * 180.0 / PI,
        originLon + (p.x / (Geo.EARTH_R_M * cosLat)) * 180.0 / PI,
    )
}

/**
 * One mapped building, from OpenStreetMap.
 *
 * [heightM] is never zero: an explicit height tag wins, then levels x 3.2 m, then a default of
 * two levels. [heightSource] says which of those was used so the card never presents a guess
 * as a surveyed measurement.
 */
data class Building(
    val id: String,
    val footprint: List<LatLon>,
    val levels: Int?,
    val heightM: Double,
    val heightSource: String,
    val roofShape: String,
    val kind: String,
    val name: String,
    val baseElevM: Double?,
    val distanceM: Double,
    val centre: LatLon,
    val areaM2: Double,
)

/** A named road from OpenStreetMap, as a line of points in latitude and longitude. */
data class Street(
    val id: String,
    val name: String,
    val points: List<LatLon>,
    val kind: String,
)

/** One straight user-drawn plan line. [kind] is "wall", "door", "window", "counter", "garage", "porch", "steps" or "truss". */
data class PlanLine(val a: Vec2, val b: Vec2, val kind: String)

/** One user-placed plan symbol: a sink, an electric meter or a furniture item. [rotDeg] turns it in degrees. */
data class PlanMark(val at: Vec2, val kind: String, val rotDeg: Float = 0f)

/** True for furniture marks that turn in 90 degree steps: the couch, bathtub and bed. */
fun planMarkRotatable(kind: String): Boolean =
    kind == "couch" || kind == "bathtub" || kind == "bed"

/** True when point [p] is on the furniture mark, or within [padM] metres of its outline. */
fun planMarkTouches(mark: PlanMark, p: Vec2, padM: Float = 0.2f): Boolean {
    val (w, d) = planFurnitureSizeM(mark.kind)
    if (w <= 0f || d <= 0f) return mark.at.distanceTo(p) <= 0.45f
    val ang = Math.toRadians(-mark.rotDeg.toDouble())
    val cs = kotlin.math.cos(ang).toFloat()
    val sn = kotlin.math.sin(ang).toFloat()
    val dx = p.x - mark.at.x
    val dy = p.y - mark.at.y
    val lx = dx * cs - dy * sn
    val ly = dx * sn + dy * cs
    return kotlin.math.abs(lx) <= w * 0.5f + padM && kotlin.math.abs(ly) <= d * 0.5f + padM
}

/** Plan symbols the user can place: sink, furniture and the electric meter. */
val PLAN_MARK_KINDS = listOf("sink", "fridge", "couch", "table", "toilet", "bathtub", "bed", "meter")

/** Footprint size in metres (width, depth) of a furniture mark. Zero for other marks. */
fun planFurnitureSizeM(kind: String): Pair<Float, Float> = when (kind) {
    "fridge" -> 0.8f to 0.75f
    "couch" -> 2.0f to 0.9f
    "table" -> 1.6f to 0.9f
    "toilet" -> 0.45f to 0.7f
    "bathtub" -> 1.7f to 0.8f
    "bed" -> 1.5f to 2.0f
    else -> 0f to 0f
}

/** Height in metres of a furniture mark above the floor. Zero for other marks. */
fun planFurnitureHeightM(kind: String): Float = when (kind) {
    "fridge" -> 1.8f
    "couch" -> 0.85f
    "table" -> 0.75f
    "toilet" -> 0.75f
    "bathtub" -> 0.6f
    "bed" -> 0.55f
    else -> 0f
}

const val PLAN_WALL_WOOD = "wood"
const val PLAN_WALL_BRICK = "brick"
const val PLAN_WALL_TRAILER = "trailer"

/** Wall thickness in metres for each material: brick is thickest, trailer is thinnest. */
fun planWallThicknessM(type: String): Float = when (type) {
    PLAN_WALL_BRICK -> 0.24f
    PLAN_WALL_TRAILER -> 0.09f
    else -> 0.14f
}

/** Height of one storey of a drawn plan, in metres. */
const val PLAN_STORY_HEIGHT_M = 2.8f

/** One foot in metres. The plan shows floor height and stud spacing in feet and inches. */
const val PLAN_FOOT_M = 0.3048f

/** Highest floor elevation: 3.5 ft. */
const val PLAN_FLOOR_MAX_M = 3.5f * PLAN_FOOT_M

/** One floor step: 0.25 ft. */
const val PLAN_FLOOR_STEP_M = 0.25f * PLAN_FOOT_M

/** Stud spacing for wood framing: 16 in on centre. */
const val PLAN_STUD_SPACING_M = 0.4064f

/** Floor joist spacing: 16 in on centre. */
const val PLAN_JOIST_SPACING_M = 0.4064f

/** Floor joist depth: a 2x10 is 0.24 m deep. */
const val PLAN_JOIST_DEPTH_M = 0.24f

/** Porch deck depth from the wall, in metres: 8 ft. */
const val PLAN_PORCH_DEPTH_M = 2.4f

/** Number of steps on a porch or a stairs line. */
const val PLAN_STEP_COUNT = 3

/** Step tread depth: 0.3 m, about 1 ft. */
const val PLAN_STEP_TREAD_M = 0.3f

/** Highest roof pitch in degrees. */
const val PLAN_ROOF_MAX_DEG = 60f

/** Largest gap or overhang the plan fixes automatically, in metres. */
const val PLAN_FIX_TOL_M = 0.75f

/** A hand-drawn floor plan in building local metres. Nothing here is generated. */
data class PlanSketch(
    val lines: List<PlanLine> = emptyList(),
    val marks: List<PlanMark> = emptyList(),
    /** Floor height above the ground, in metres, like a raised foundation. */
    val floorZ: Float = 0f,
    /** Wall material: [PLAN_WALL_WOOD], [PLAN_WALL_BRICK] or [PLAN_WALL_TRAILER]. */
    val wallType: String = PLAN_WALL_WOOD,
    /** Number of storeys, 1 or 2. */
    val stories: Int = 1,
    /** Roof pitch in degrees. 0 is a flat roof, above 0 is a sloped gable roof. */
    val roofPitchDeg: Float = 0f,
) {
    val isEmpty: Boolean get() = lines.isEmpty() && marks.isEmpty()
    val wallTopZ: Float get() = floorZ + stories.coerceAtLeast(1) * PLAN_STORY_HEIGHT_M
}

/** Snaps a plan point to a grid in metres, so walls are straight and exact. */
fun snapPlanPoint(p: Vec2, step: Float = 0.25f): Vec2 = Vec2(
    (p.x / step).roundToInt() * step,
    (p.y / step).roundToInt() * step,
)

/**
 * Squares the real building footprint up to the plan grid. The footprint turns so its longest
 * edge lies flat along an axis, then every corner rounds to a [step] metre grid point. Walls,
 * doors and windows drawn on the grid then line up with the exterior.
 */
fun planStraightFootprint(footprint: List<Vec2>, step: Float = 0.25f): List<Vec2> {
    if (footprint.size < 3) return footprint
    var bestLen = 0f
    var dirX = 1f
    var dirY = 0f
    for (i in footprint.indices) {
        val d = footprint[(i + 1) % footprint.size] - footprint[i]
        val len = d.length()
        if (len > bestLen) {
            bestLen = len
            dirX = d.x
            dirY = d.y
        }
    }
    if (bestLen < 1e-4f) return footprint
    var ang = kotlin.math.atan2(dirY, dirX)
    val quarter = (Math.PI / 2).toFloat()
    val maxA = (Math.PI / 4).toFloat()
    while (ang > maxA) ang -= quarter
    while (ang < -maxA) ang += quarter
    val cs = kotlin.math.cos(-ang)
    val sn = kotlin.math.sin(-ang)
    var cx = 0f
    var cy = 0f
    for (p in footprint) {
        cx += p.x
        cy += p.y
    }
    cx /= footprint.size
    cy /= footprint.size
    return footprint.map { p ->
        val dx = p.x - cx
        val dy = p.y - cy
        val rx = cx + (dx * cs - dy * sn).toFloat()
        val ry = cy + (dx * sn + dy * cs).toFloat()
        Vec2(gridSnap(rx, step), gridSnap(ry, step))
    }
}

/** Nearest point to p on the segment a-b. */
fun closestOnPlanSegment(a: Vec2, b: Vec2, p: Vec2): Vec2 {
    val ab = b - a
    val len2 = ab.x * ab.x + ab.y * ab.y
    if (len2 < 1e-9f) return a
    val t = (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / len2).coerceIn(0f, 1f)
    return Vec2(a.x + ab.x * t, a.y + ab.y * t)
}

/** The wall or garage line that contains p within [tolM] metres, or null. */
fun planWallNear(lines: List<PlanLine>, p: Vec2, tolM: Float = 0.75f): PlanLine? {
    var best: PlanLine? = null
    var bestD = tolM
    for (ln in lines) {
        if (ln.kind != "wall" && ln.kind != "garage") continue
        val q = closestOnPlanSegment(ln.a, ln.b, p)
        val d = q.distanceTo(p)
        if (d <= bestD) {
            bestD = d
            best = ln
        }
    }
    return best
}

/** Snaps a door, window or meter point onto the nearest wall, so it stays on the wall plane. */
fun snapPlanOntoWall(lines: List<PlanLine>, p: Vec2, tolM: Float = 0.75f): Vec2? {
    val wall = planWallNear(lines, p, tolM) ?: return null
    return closestOnPlanSegment(wall.a, wall.b, p)
}

/** Projects p onto the given wall segment. */
fun projectOntoPlanWall(wall: PlanLine, p: Vec2): Vec2 =
    closestOnPlanSegment(wall.a, wall.b, p)

/**
 * Removes the part of wall [wallIdx] between points a and b. The wall is split into the parts
 * that remain, and doors or windows inside the removed part are dropped. Returns [lines] as is
 * when nothing can be cut.
 */
fun cutPlanWallSection(
    lines: List<PlanLine>,
    wallIdx: Int,
    a: Vec2,
    b: Vec2,
): List<PlanLine> {
    val wall = lines.getOrNull(wallIdx) ?: return lines
    if (wall.kind != "wall" && wall.kind != "garage") return lines
    val d = wall.b - wall.a
    val len = d.length()
    if (len < 1e-4f) return lines
    val ux = d.x / len
    val uy = d.y / len
    fun frac(p: Vec2): Float =
        (((p.x - wall.a.x) * ux + (p.y - wall.a.y) * uy) / len).coerceIn(0f, 1f)
    var t0 = frac(a)
    var t1 = frac(b)
    if (t0 > t1) {
        val t = t0
        t0 = t1
        t1 = t
    }
    if (t1 - t0 < 0.01f) return lines
    val p0 = Vec2(wall.a.x + d.x * t0, wall.a.y + d.y * t0)
    val p1 = Vec2(wall.a.x + d.x * t1, wall.a.y + d.y * t1)
    val kept = ArrayList<PlanLine>()
    for ((i, ln) in lines.withIndex()) {
        if (i == wallIdx) continue
        if (ln.kind == "door" || ln.kind == "window") {
            val mx = (ln.a.x + ln.b.x) * 0.5f
            val my = (ln.a.y + ln.b.y) * 0.5f
            val rx = mx - wall.a.x
            val ry = my - wall.a.y
            val off = kotlin.math.abs(rx * -uy + ry * ux)
            val tm = ((rx * ux + ry * uy) / len).coerceIn(0f, 1f)
            if (off <= 0.15f && tm > t0 && tm < t1) continue
        }
        kept.add(ln)
    }
    if (t0 > 0.001f) kept.add(PlanLine(wall.a, p0, wall.kind))
    if (t1 < 0.999f) kept.add(PlanLine(p1, wall.b, wall.kind))
    return kept
}

/**
 * Unit vector pointing away from the middle of [footprint] at point [p]. Porches and steps use
 * it to sit on the outside of the building.
 */
fun planOutward(p: Vec2, footprint: List<Vec2>): Vec2 {
    if (footprint.size < 3) return Vec2(1f, 0f)
    var cx = 0f
    var cy = 0f
    for (q in footprint) {
        cx += q.x
        cy += q.y
    }
    cx /= footprint.size
    cy /= footprint.size
    val dx = p.x - cx
    val dy = p.y - cy
    val len = kotlin.math.sqrt(dx * dx + dy * dy)
    if (len < 1e-4f) return Vec2(1f, 0f)
    return Vec2(dx / len, dy / len)
}

/**
 * Returns [lines] with line [wallIdx] replaced by [newWall]. Any door or window that sits on
 * the old wall line moves with the wall, so it stays on the wall plane.
 */
fun rebuildWallWithOpenings(
    lines: List<PlanLine>,
    wallIdx: Int,
    newWall: PlanLine,
): List<PlanLine> {
    val old = lines.getOrNull(wallIdx) ?: return lines
    val od = old.b - old.a
    val olen = od.length()
    val nd = newWall.b - newWall.a
    val out = lines.toMutableList()
    out[wallIdx] = newWall
    if (olen < 1e-4f) return out
    val ux = od.x / olen
    val uy = od.y / olen
    fun tOnOld(q: Vec2): Float? {
        val rel = q - old.a
        val perp = kotlin.math.abs(rel.x * -uy + rel.y * ux)
        if (perp > 0.15f) return null
        val s = rel.x * ux + rel.y * uy
        if (s < -0.05f || s > olen + 0.05f) return null
        return (s / olen).coerceIn(0f, 1f)
    }
    for ((i, ln) in lines.withIndex()) {
        if (i == wallIdx) continue
        if (ln.kind != "door" && ln.kind != "window") continue
        val t0 = tOnOld(ln.a) ?: continue
        val t1 = tOnOld(ln.b) ?: continue
        out[i] = ln.copy(
            a = Vec2(newWall.a.x + nd.x * t0, newWall.a.y + nd.y * t0),
            b = Vec2(newWall.a.x + nd.x * t1, newWall.a.y + nd.y * t1),
        )
    }
    return out
}

/**
 * The exterior edge of the building footprint that contains p within [tolM] metres, as a wall
 * line, or null. Doors and windows can sit on the real exterior wall of the building.
 */
fun planExteriorNear(footprint: List<Vec2>, p: Vec2, tolM: Float = 0.75f): PlanLine? {
    if (footprint.size < 2) return null
    var best: PlanLine? = null
    var bestD = tolM
    for (i in footprint.indices) {
        val a = footprint[i]
        val b = footprint[(i + 1) % footprint.size]
        val q = closestOnPlanSegment(a, b, p)
        val d = q.distanceTo(p)
        if (d <= bestD) {
            bestD = d
            best = PlanLine(a, b, "wall")
        }
    }
    return best
}

/** Unit vector that points out from [footprint], square to edge [a]-[b]. */
fun planEdgeOutward(a: Vec2, b: Vec2, footprint: List<Vec2>): Vec2 {
    val d = b - a
    val len = d.length()
    if (len < 1e-4f) return Vec2(1f, 0f)
    var nx = -d.y / len
    var ny = d.x / len
    if (footprint.size >= 3) {
        var cx = 0f
        var cy = 0f
        for (q in footprint) {
            cx += q.x
            cy += q.y
        }
        cx /= footprint.size
        cy /= footprint.size
        val mx = (a.x + b.x) * 0.5f
        val my = (a.y + b.y) * 0.5f
        if (nx * (mx - cx) + ny * (my - cy) < 0f) {
            nx = -nx
            ny = -ny
        }
    }
    return Vec2(nx, ny)
}

/**
 * Point just outside the exterior wall of [footprint] nearest to p, [outM] metres clear of the
 * wall. The electric meter uses it so it always sits on the outside of the building.
 */
fun planExteriorOutside(
    footprint: List<Vec2>,
    p: Vec2,
    outM: Float = 0.3f,
    tolM: Float = 0.9f,
): Vec2? {
    if (footprint.size < 3) return null
    var bestA: Vec2? = null
    var bestB: Vec2? = null
    var bestQ: Vec2? = null
    var bestD = tolM
    for (i in footprint.indices) {
        val a = footprint[i]
        val b = footprint[(i + 1) % footprint.size]
        val q = closestOnPlanSegment(a, b, p)
        val dist = q.distanceTo(p)
        if (dist <= bestD) {
            bestD = dist
            bestA = a
            bestB = b
            bestQ = q
        }
    }
    val q = bestQ ?: return null
    val out = planEdgeOutward(bestA ?: q, bestB ?: q, footprint)
    return Vec2(q.x + out.x * outM, q.y + out.y * outM)
}

/** Index of the drawn line nearest to p within [tolM] metres, or null. */
fun planLineNear(lines: List<PlanLine>, p: Vec2, tolM: Float = 0.4f): Int? {
    var best: Int? = null
    var bestD = tolM
    for ((i, ln) in lines.withIndex()) {
        val q = closestOnPlanSegment(ln.a, ln.b, p)
        val d = q.distanceTo(p)
        if (d <= bestD) {
            bestD = d
            best = i
        }
    }
    return best
}

/**
 * Snaps b so the line a-b lines up with the grid: either flat along x or flat along y,
 * whichever way the drag points more. The length rounds to [step] metres. This keeps a drawn
 * building square with the grid instead of crooked. The footprint is no longer used.
 */
@Suppress("UNUSED_PARAMETER")
fun snapPlanParallel(a: Vec2, b: Vec2, footprint: List<Vec2>, step: Float = 0.25f): Vec2 {
    val d = b - a
    if (d.length() < 1e-4f) return a
    if (kotlin.math.abs(d.x) >= kotlin.math.abs(d.y)) {
        val len = kotlin.math.max(step, kotlin.math.round(kotlin.math.abs(d.x) / step) * step)
        val sgn = if (d.x >= 0f) 1f else -1f
        return Vec2(a.x + sgn * len, a.y)
    }
    val len = kotlin.math.max(step, kotlin.math.round(kotlin.math.abs(d.y) / step) * step)
    val sgn = if (d.y >= 0f) 1f else -1f
    return Vec2(a.x, a.y + sgn * len)
}

/** True for lines the plan keeps square to the grid: walls, garages and roof trusses. */
private fun isPlanSolidKind(kind: String): Boolean =
    kind == "wall" || kind == "garage" || kind == "truss"

private fun gridSnap(v: Float, step: Float): Float = kotlin.math.round(v / step) * step

/**
 * Meets the lines of [a]-[b] and [c]-[d]. Returns the meeting point when it sits on or
 * within [tolM] metres of both segments, or null when the lines are parallel or far apart.
 */
private fun planLineMeet(a: Vec2, b: Vec2, c: Vec2, d: Vec2, tolM: Float): Vec2? {
    val r = b - a
    val s = d - c
    val den = r.x * s.y - r.y * s.x
    if (kotlin.math.abs(den) < 1e-5f) return null
    val qp = c - a
    val t = (qp.x * s.y - qp.y * s.x) / den
    val q = Vec2(a.x + r.x * t, a.y + r.y * t)
    if (closestOnPlanSegment(a, b, q).distanceTo(q) > tolM) return null
    if (closestOnPlanSegment(c, d, q).distanceTo(q) > tolM) return null
    return q
}

/**
 * Makes a drawn plan square and tidy, so the building lines up with the grid.
 * - End points round to the 0.25 m grid.
 * - Walls, garages and trusses within about 17 degrees of an axis snap flat to that axis.
 * - A wall end that stops short of or runs past a crossing wall snaps to the corner.
 * - Two wall ends within about 0.5 m meet at one point, which closes small gaps.
 */
fun fixPlanSketch(sketch: PlanSketch, tolM: Float = PLAN_FIX_TOL_M, step: Float = 0.25f): PlanSketch {
    val lines = sketch.lines.map {
        it.copy(a = snapPlanPoint(it.a, step), b = snapPlanPoint(it.b, step))
    }.toMutableList()
    for (i in lines.indices) {
        val ln = lines[i]
        if (!isPlanSolidKind(ln.kind)) continue
        val d = ln.b - ln.a
        if (d.length() < 1e-3f) continue
        if (kotlin.math.abs(d.y) <= kotlin.math.abs(d.x) * 0.3f) {
            val y = gridSnap((ln.a.y + ln.b.y) * 0.5f, step)
            lines[i] = ln.copy(a = Vec2(ln.a.x, y), b = Vec2(ln.b.x, y))
        } else if (kotlin.math.abs(d.x) <= kotlin.math.abs(d.y) * 0.3f) {
            val x = gridSnap((ln.a.x + ln.b.x) * 0.5f, step)
            lines[i] = ln.copy(a = Vec2(x, ln.a.y), b = Vec2(x, ln.b.y))
        }
    }
    for (pass in 0 until 3) {
        var changed = false
        // Snap each wall end to the corner where a crossing wall line meets it.
        for (i in lines.indices) {
            if (!isPlanSolidKind(lines[i].kind)) continue
            for (end in 0..1) {
                val ln = lines[i]
                val p = if (end == 0) ln.a else ln.b
                var best: Vec2? = null
                var bestD = tolM
                for (j in lines.indices) {
                    if (j == i || !isPlanSolidKind(lines[j].kind)) continue
                    val other = lines[j]
                    val q = planLineMeet(ln.a, ln.b, other.a, other.b, tolM) ?: continue
                    val dq = q.distanceTo(p)
                    if (dq <= bestD) {
                        bestD = dq
                        best = q
                    }
                }
                val hit = best
                if (hit != null) {
                    val q = Vec2(gridSnap(hit.x, step), gridSnap(hit.y, step))
                    if (q.distanceTo(p) > 1e-4f) {
                        lines[i] = if (end == 0) ln.copy(a = q) else ln.copy(b = q)
                        changed = true
                    }
                }
            }
        }
        // Join free wall ends that sit close together, closing small gaps.
        val ends = ArrayList<Pair<Int, Int>>()
        for (i in lines.indices) if (isPlanSolidKind(lines[i].kind)) {
            ends.add(i to 0)
            ends.add(i to 1)
        }
        val joinTol = tolM * 0.7f
        for (x in ends.indices) {
            for (y in x + 1 until ends.size) {
                val (i, ei) = ends[x]
                val (j, ej) = ends[y]
                if (i == j) continue
                val pi = lines[i].let { if (ei == 0) it.a else it.b }
                val pj = lines[j].let { if (ej == 0) it.a else it.b }
                if (pi.distanceTo(pj) > joinTol || pi.distanceTo(pj) < 1e-4f) continue
                val mid = Vec2(
                    gridSnap((pi.x + pj.x) * 0.5f, step),
                    gridSnap((pi.y + pj.y) * 0.5f, step),
                )
                lines[i] = if (ei == 0) lines[i].copy(a = mid) else lines[i].copy(b = mid)
                lines[j] = if (ej == 0) lines[j].copy(a = mid) else lines[j].copy(b = mid)
                changed = true
            }
        }
        if (!changed) break
    }
    // Keep each door and window on the nearest wall after the grid snap. Exterior windows
    // already sit on the squared footprint grid line.
    for (i in lines.indices) {
        val ln = lines[i]
        if (ln.kind != "door" && ln.kind != "window") continue
        var best: PlanLine? = null
        var bestD = 0.2f
        for (j in lines.indices) {
            if (j == i || !isPlanSolidKind(lines[j].kind)) continue
            val w = lines[j]
            if (w.a.distanceTo(w.b) < 0.2f) continue
            val qa = closestOnPlanSegment(w.a, w.b, ln.a)
            val qb = closestOnPlanSegment(w.a, w.b, ln.b)
            val d = kotlin.math.max(qa.distanceTo(ln.a), qb.distanceTo(ln.b))
            if (d <= bestD && qa.distanceTo(qb) >= 0.1f) {
                bestD = d
                best = w
            }
        }
        val w = best ?: continue
        val qa = closestOnPlanSegment(w.a, w.b, ln.a)
        val qb = closestOnPlanSegment(w.a, w.b, ln.b)
        if (qa.distanceTo(qb) >= 0.1f) lines[i] = ln.copy(a = qa, b = qb)
    }
    return sketch.copy(lines = lines)
}

/** A loaded set of buildings around a point. */
data class UrbanState(
    val buildings: List<Building> = emptyList(),
    val streets: List<Street> = emptyList(),
    val centre: LatLon? = null,
    val limit: Int = 0,
    val loading: Boolean = false,
    val status: String = "No scan yet. Tap SCAN HERE.",
    val fetchedAt: Long = 0L,
)

/** A triangle that refers to vertices in a mesh. [part] selects the colour family. */
data class Tri(val a: Int, val b: Int, val c: Int, val part: Int)

const val PART_WALL = 0
const val PART_ROOF = 1

data class BuildingMesh(
    val vertices: List<Vec3>,
    val triangles: List<Tri>,
    val footprint: List<Vec2>,
    val baseZ: Float,
    val topZ: Float,
) {
    fun bounds(): FloatArray {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (v in footprint) {
            if (v.x < minX) minX = v.x
            if (v.y < minY) minY = v.y
            if (v.x > maxX) maxX = v.x
            if (v.y > maxY) maxY = v.y
        }
        return floatArrayOf(minX, minY, maxX, maxY)
    }
}

/** A wall segment in the flat frame, for the 2D propagation model. */
data class WallSeg(val a: Vec2, val b: Vec2, val lossDb: Double)
