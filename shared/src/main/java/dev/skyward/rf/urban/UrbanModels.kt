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

/** One straight user-drawn plan line. [kind] is "wall", "door", "window" or "counter". */
data class PlanLine(val a: Vec2, val b: Vec2, val kind: String)

/** One user-placed plan symbol, such as a "sink". */
data class PlanMark(val at: Vec2, val kind: String)

/** A hand-drawn floor plan in building local metres. Nothing here is generated. */
data class PlanSketch(
    val lines: List<PlanLine> = emptyList(),
    val marks: List<PlanMark> = emptyList(),
) {
    val isEmpty: Boolean get() = lines.isEmpty() && marks.isEmpty()
}

/** Snaps a plan point to a grid in metres, so walls are straight and exact. */
fun snapPlanPoint(p: Vec2, step: Float = 0.25f): Vec2 = Vec2(
    (p.x / step).roundToInt() * step,
    (p.y / step).roundToInt() * step,
)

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
