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

/** One straight user-drawn plan line. [kind] is "wall", "door", "window", "counter", "garage", "porch" or "steps". */
data class PlanLine(val a: Vec2, val b: Vec2, val kind: String)

/** One user-placed plan symbol: a "sink" or an electric "meter". */
data class PlanMark(val at: Vec2, val kind: String)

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
 * Snaps b so the line a-b runs parallel to the nearest edge of the building footprint, which
 * is the outer wall of the selected building. When the direction points away from every edge,
 * it snaps to the x or y axis instead. The length rounds to [step] metres.
 */
fun snapPlanParallel(a: Vec2, b: Vec2, footprint: List<Vec2>, step: Float = 0.25f): Vec2 {
    val d = b - a
    val len = d.length()
    if (len < 1e-4f) return a
    val want = Vec2(d.x / len, d.y / len)
    var best = Vec2(1f, 0f)
    var bestDot = 0f
    if (footprint.size >= 2) {
        for (i in footprint.indices) {
            val p = footprint[i]
            val q = footprint[(i + 1) % footprint.size]
            val e = q - p
            val el = e.length()
            if (el < 1e-4f) continue
            var ux = e.x / el
            var uy = e.y / el
            var c = want.x * ux + want.y * uy
            if (c < 0f) {
                ux = -ux
                uy = -uy
                c = -c
            }
            if (c > bestDot) {
                bestDot = c
                best = Vec2(ux, uy)
            }
        }
    }
    if (bestDot < 0.5f) {
        best = if (kotlin.math.abs(want.x) >= kotlin.math.abs(want.y)) {
            Vec2(if (want.x >= 0f) 1f else -1f, 0f)
        } else {
            Vec2(0f, if (want.y >= 0f) 1f else -1f)
        }
    }
    val along = d.x * best.x + d.y * best.y
    val snapLen = kotlin.math.max(step, kotlin.math.round(along / step) * step)
    return Vec2(a.x + best.x * snapLen, a.y + best.y * snapLen)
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
