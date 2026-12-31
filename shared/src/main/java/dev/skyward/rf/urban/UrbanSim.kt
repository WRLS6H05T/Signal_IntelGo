package dev.skyward.rf.urban

import dev.skyward.rf.core.LatLon
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Result of the evacuation run: total clearance time and the worst bottleneck seen. */
data class EvacResult(
    val totalTimeS: Int,
    val peakQueue: Int,
    val bottleneck: Vec2?,
    val occupants: Int,
    val routes: List<List<Vec2>>,
    val unreachableRooms: Int,
)

/** Predicted 2.4 GHz link between two points through the plan's walls. */
data class RfLink(
    val distanceM: Float,
    val walls: Int,
    val freeSpaceDb: Double,
    val wallLossDb: Double,
    val rssiDbm: Double,
) {
    val totalLossDb: Double get() = freeSpaceDb + wallLossDb
}

/** A grid of predicted RSSI values over the floor plan. */
data class RfGrid(
    val bounds: Rect2,
    val cols: Int,
    val rows: Int,
    val step: Float,
    val rssi: FloatArray,
    val tx: Vec2,
)

/** One vertical wall face in 3D, for the line-of-sight test. */
data class Wall3D(
    val a: Vec2,
    val b: Vec2,
    val z0: Float,
    val z1: Float,
    val buildingId: String,
)

data class LosHit(
    val clear: Boolean,
    val blockerId: String?,
    val atFraction: Float?,
)

/** First Fresnel zone between a transmitter and a receiver. */
data class FresnelInfo(
    val wavelengthM: Double,
    val midpointRadiusM: Double,
    /** 0..1 share of wall crossings that cut into the first Fresnel zone. */
    val blockedFraction: Float,
)

/** One ray of the multipath set: the direct path or a single wall reflection. */
data class MultipathRay(
    val points: List<Vec2>,
    val lengthM: Float,
    val lossDb: Double,
    val direct: Boolean,
)

/**
 * The simulations that sit on top of the generated geometry.
 *
 * - RF: ray from a transmitter to a point, with free-space loss plus a loss for every wall
 *   crossing (material-dependent).
 * - LOS: a 3D segment against every wall rectangle of the nearby buildings.
 * - Evacuation: people flow from every room along the navigation graph to the nearest exit,
 *   limited by door and exit widths.
 */
object UrbanSim {

    const val FREQ_MHZ = 2400.0
    const val TX_DBM = 20.0
    const val FLOW_PER_M_S = 1.3f // persons per second per metre of door or exit width
    const val WALK_SPEED_MPS = 1.2

    /** Free-space path loss at 2.4 GHz for a distance in metres. */
    fun freeSpaceLossDb(distanceM: Float): Double =
        40.05 + 20.0 * log10(max(0.5, distanceM.toDouble()))

    /**
     * Intersection of segment p1->p2 with segment q1->q2.
     * Returns the parameter t along p1->p2, or null when they do not cross.
     */
    fun segmentT(p1: Vec2, p2: Vec2, q1: Vec2, q2: Vec2): Float? {
        val r = p2 - p1
        val s = q2 - q1
        val denom = r.x * s.y - r.y * s.x
        if (kotlin.math.abs(denom) < 1e-6f) return null
        val qp = q1 - p1
        val t = (qp.x * s.y - qp.y * s.x) / denom
        val u = (qp.x * r.y - qp.y * r.x) / denom
        if (t < 0f || t > 1f || u < 0f || u > 1f) return null
        return t
    }

    /** 2D line-of-sight: walls crossed between two points through the floor plan. */
    fun rfLink(walls: List<WallSeg>, from: Vec2, to: Vec2, txDbm: Double = TX_DBM): RfLink {
        val dist = max(0.5f, from.distanceTo(to))
        var loss = 0.0
        var count = 0
        for (w in walls) {
            val t = segmentT(from, to, w.a, w.b)
            if (t != null && t > 0.001f && t < 0.999f) {
                count++
                loss += w.lossDb
            }
        }
        val fs = freeSpaceLossDb(dist)
        return RfLink(dist, count, fs, loss, txDbm - fs - loss)
    }

    /** RSSI grid over the plan's bounds from a transmitter at [tx]. */
    fun rfHeatmap(plan: FloorPlan, tx: Vec2, stepM: Float = 0f, txDbm: Double = TX_DBM): RfGrid {
        val b = plan.bounds
        val step = if (stepM > 0f) stepM else max(0.8f, max(b.width, b.height) / 70f)
        val cols = ceil(b.width / step).toInt().coerceIn(1, 100)
        val rows = ceil(b.height / step).toInt().coerceIn(1, 100)
        val values = FloatArray(cols * rows)
        for (r in 0 until rows) {
            val y = b.minY + (r + 0.5f) * step
            for (c in 0 until cols) {
                val x = b.minX + (c + 0.5f) * step
                values[r * cols + c] = rfLink(plan.walls, tx, Vec2(x, y), txDbm).rssiDbm.toFloat()
            }
        }
        return RfGrid(b, cols, rows, step, values, tx)
    }

    /** Link from the observer (outside the plan, in the plan's local frame) to a point inside. */
    fun rfFromObserver(plan: FloorPlan, observerLocal: Vec2, target: Vec2, txDbm: Double = TX_DBM): RfLink =
        rfLink(plan.walls, observerLocal, target, txDbm)

    /** 3D segment against all wall faces; returns the nearest blocker, if any. */
    fun lineOfSight(origin: Vec3, target: Vec3, walls: List<Wall3D>): LosHit {
        val p1 = Vec2(origin.x, origin.y)
        val p2 = Vec2(target.x, target.y)
        var bestT = 2f
        var blocker: String? = null
        for (w in walls) {
            val t = segmentT(p1, p2, w.a, w.b) ?: continue
            if (t <= 0.001f || t >= 0.999f) continue
            val z = origin.z + (target.z - origin.z) * t
            if (z < w.z0 || z > w.z1) continue
            if (t < bestT) {
                bestT = t
                blocker = w.buildingId
            }
        }
        return if (blocker != null) LosHit(false, blocker, bestT) else LosHit(true, null, null)
    }

    /** Wall faces of nearby buildings in a local frame, with their heights relative to [observerElevM]. */
    fun wallsForBuildings(
        buildings: List<Building>,
        frame: LocalFrame,
        observerElevM: Double,
    ): List<Wall3D> {
        val out = ArrayList<Wall3D>()
        for (b in buildings) {
            val poly = Earcut.clean(b.footprint.map { frame.toLocal(it.lat, it.lon) })
            if (poly.size < 3) continue
            val baseZ = ((b.baseElevM ?: observerElevM) - observerElevM).toFloat()
            val topZ = baseZ + b.heightM.toFloat()
            for ((a, c) in FloorPlanBuilder.edgesOf(poly)) {
                out.add(Wall3D(a, c, baseZ, topZ, b.id))
            }
        }
        return out
    }

    /**
     * Line of sight from an observer's eye at 1.7 m to the nearest roof edge of [target].
     * Aiming at the nearest edge avoids the target building blocking its own centre.
     */
    fun losToBuilding(
        observer: LatLon,
        observerElevM: Double,
        target: Building,
        allBuildings: List<Building>,
    ): LosHit {
        val frame = LocalFrame(observer.lat, observer.lon)
        val origin = Vec3(0f, 0f, 1.7f)
        val poly = Earcut.clean(target.footprint.map { frame.toLocal(it.lat, it.lon) })
        if (poly.size < 3) return LosHit(true, null, null)
        // Boundary point nearest to the observer (origin).
        var nearest: Vec2? = null
        var bestD = Float.MAX_VALUE
        for ((a, b) in FloorPlanBuilder.edgesOf(poly)) {
            val p = closestPointOnSegment(a, b, Vec2(0f, 0f))
            val d = p.length()
            if (d < bestD) {
                bestD = d
                nearest = p
            }
        }
        val p = nearest ?: return LosHit(true, null, null)
        val baseZ = ((target.baseElevM ?: observerElevM) - observerElevM).toFloat()
        val topZ = baseZ + target.heightM.toFloat()
        val walls = wallsForBuildings(allBuildings, frame, observerElevM)
            .filter { it.buildingId != target.id }
        return lineOfSight(origin, Vec3(p.x, p.y, topZ), walls)
    }

    /** People who are standing in a room of this type per square metre. */
    fun occupancyDensity(kind: String): Float = when (kind.lowercase()) {
        "residential", "apartments", "house", "detached", "semidetached_house", "terrace",
        "dormitory", "bungalow" -> 1f / 20f
        "commercial", "retail", "supermarket", "office", "hotel", "mall",
        "department_store", "kiosk" -> 1f / 12f
        "industrial", "warehouse", "factory", "hangar", "manufacture", "storage" -> 1f / 70f
        "garage", "garages", "parking", "carport", "shed", "roof" -> 1f / 100f
        else -> 1f / 15f
    }

    /**
     * Runs the interior evacuation model.
     *
     * Every room starts with people based on its floor area. People walk the shortest path
     * along the navigation graph to the nearest exit. Each door and corridor edge passes at
     * most width x 1.3 persons per second, and each exit drains at 1.8 m x 1.3 persons per
     * second. One tick is one second.
     */
    fun simulateEvacuation(plan: FloorPlan): EvacResult {
        val nodes = plan.nodes
        val n = nodes.size
        if (n == 0 || plan.exits.isEmpty()) return EvacResult(0, 0, null, 0, emptyList(), plan.rooms.size)

        // Multi-source Dijkstra from the exits: next[i] is the next node toward an exit.
        val adj = Array(n) { ArrayList<Pair<Int, Float>>() }
        val widths = HashMap<Long, Float>()
        fun key(a: Int, b: Int): Long = (min(a, b).toLong() shl 32) or max(a, b).toLong()
        for (e in plan.edges) {
            adj[e.a].add(e.b to e.length)
            adj[e.b].add(e.a to e.length)
            widths[key(e.a, e.b)] = max(widths[key(e.a, e.b)] ?: 0f, e.width)
        }
        val dist = FloatArray(n) { Float.MAX_VALUE }
        val next = IntArray(n) { -1 }
        val done = BooleanArray(n)
        for (i in 0 until n) if (nodes[i].kind == "exit") dist[i] = 0f
        repeat(n) {
            var u = -1
            var best = Float.MAX_VALUE
            for (i in 0 until n) {
                if (!done[i] && dist[i] < best) {
                    best = dist[i]
                    u = i
                }
            }
            if (u < 0) return@repeat
            done[u] = true
            for ((v, len) in adj[u]) {
                if (dist[u] + len < dist[v]) {
                    dist[v] = dist[u] + len
                    next[v] = u
                }
            }
        }

        // Occupants per room node (rooms are the first nodes added by the plan builder).
        val people = FloatArray(n)
        var totalPeople = 0f
        var unreachable = 0
        for (r in plan.rooms) {
            val nodeId = r.id.coerceIn(0, n - 1)
            val count = max(1f, (r.areaM2 * occupancyDensity(plan.kind)).coerceAtLeast(1f))
            people[nodeId] += count
            totalPeople += count
            if (next[nodeId] < 0) unreachable++
        }
        val initialPeople = totalPeople

        var time = 0
        var peak = 0f
        var bottleneck: Vec2? = null
        val sent = FloatArray(n)
        val arrive = FloatArray(n)
        while (totalPeople > 0.01f && time < 7200) {
            time++
            java.util.Arrays.fill(sent, 0f)
            java.util.Arrays.fill(arrive, 0f)
            for (i in 0 until n) {
                if (people[i] <= 0f || nodes[i].kind == "exit") continue
                val nx = next[i]
                if (nx < 0) continue
                val width = widths[key(i, nx)] ?: 0.95f
                val cap = max(0.2f, width * FLOW_PER_M_S)
                val s = min(people[i], cap)
                sent[i] = s
                arrive[nx] += s
            }
            for (i in 0 until n) {
                if (sent[i] > 0f) people[i] -= sent[i]
                if (arrive[i] > 0f) people[i] += arrive[i]
            }
            // Exits drain at their own width, shared among the exits.
            for (i in 0 until n) {
                if (nodes[i].kind != "exit" || people[i] <= 0f) continue
                val drain = min(people[i], 1.8f * FLOW_PER_M_S)
                people[i] -= drain
                totalPeople -= drain
            }
            // Queue on the corridor and at the exits, the bottleneck measure.
            var queue = 0f
            var worstNode = -1
            for (i in 0 until n) {
                if (nodes[i].kind == "exit") {
                    queue += people[i]
                } else if (nodes[i].kind == "corridor") {
                    queue += people[i]
                    if (worstNode < 0 || people[i] > people[worstNode]) worstNode = i
                }
            }
            if (queue > peak) {
                peak = queue
                bottleneck = if (worstNode >= 0) nodes[worstNode].at else bottleneck
            }
        }

        // Routes: each room's path through the graph to its exit.
        val routes = ArrayList<List<Vec2>>()
        for (r in plan.rooms) {
            val path = ArrayList<Vec2>()
            var cur = r.id.coerceIn(0, n - 1)
            var guard = 0
            path.add(nodes[cur].at)
            while (next[cur] >= 0 && guard < n * 2) {
                cur = next[cur]
                path.add(nodes[cur].at)
                guard++
            }
            routes.add(path)
        }
        return EvacResult(
            totalTimeS = time,
            peakQueue = peak.roundToInt(),
            bottleneck = bottleneck,
            occupants = initialPeople.roundToInt(),
            routes = routes,
            unreachableRooms = unreachable,
        )
    }

    private fun closestPointOnSegment(a: Vec2, b: Vec2, p: Vec2): Vec2 {
        val ab = b - a
        val len2 = ab.x * ab.x + ab.y * ab.y
        if (len2 < 1e-9f) return a
        val t = (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / len2).coerceIn(0f, 1f)
        return a + ab * t
    }

    // ---- Fresnel zone, multipath and CSI room heat ------------------------------------

    /** Radius of the first Fresnel zone at a point d1 metres from TX and d2 from RX. */
    fun fresnelRadiusM(d1M: Double, d2M: Double, freqMhz: Double = FREQ_MHZ): Double {
        if (d1M <= 0.0 || d2M <= 0.0) return 0.0
        val lambda = 299_792_458.0 / (freqMhz * 1e6)
        return sqrt(lambda * d1M * d2M / (d1M + d2M))
    }

    /**
     * Wireframe rings of the first Fresnel ellipsoid, for the 3D view. Rings are placed at
     * evenly spaced points along the path and sized by the Fresnel radius there.
     */
    fun fresnelRings(
        tx: Vec3,
        rx: Vec3,
        freqMhz: Double = FREQ_MHZ,
        rings: Int = 3,
        segments: Int = 20,
    ): List<List<Vec3>> {
        val delta = rx - tx
        val dist = delta.length().toDouble()
        if (dist < 0.5 || rings < 1 || segments < 3) return emptyList()
        val dir = normalize(delta)
        val helper = if (abs(dir.z) < 0.9f) Vec3(0f, 0f, 1f) else Vec3(1f, 0f, 0f)
        val u = normalize(cross(dir, helper))
        val v = normalize(cross(dir, u))
        val out = ArrayList<List<Vec3>>(rings)
        for (r in 1..rings) {
            val t = r.toDouble() / (rings + 1)
            val centre = tx + delta * t.toFloat()
            val radius = fresnelRadiusM(dist * t, dist * (1.0 - t), freqMhz).toFloat()
            val loop = ArrayList<Vec3>(segments)
            for (i in 0 until segments) {
                val a = 2.0 * PI * i / segments
                val ca = cos(a).toFloat()
                val sa = sin(a).toFloat()
                loop.add(
                    Vec3(
                        centre.x + (u.x * ca + v.x * sa) * radius,
                        centre.y + (u.y * ca + v.y * sa) * radius,
                        centre.z + (u.z * ca + v.z * sa) * radius,
                    ),
                )
            }
            out.add(loop)
        }
        return out
    }

    /** Fresnel zone size and how many wall crossings cut into it. */
    fun fresnelInfo(
        tx: Vec3,
        rx: Vec3,
        walls: List<Wall3D>,
        freqMhz: Double = FREQ_MHZ,
    ): FresnelInfo {
        val lambda = 299_792_458.0 / (freqMhz * 1e6)
        val d = (rx - tx).length().toDouble()
        val mid = fresnelRadiusM(d / 2.0, d / 2.0, freqMhz)
        if (d < 0.5) return FresnelInfo(lambda, mid, 0f)
        val p1 = Vec2(tx.x, tx.y)
        val p2 = Vec2(rx.x, rx.y)
        var crossed = 0
        var obscured = 0
        for (w in walls) {
            val t = segmentT(p1, p2, w.a, w.b) ?: continue
            if (t <= 0.001f || t >= 0.999f) continue
            crossed++
            val z = tx.z + (rx.z - tx.z) * t
            val r = fresnelRadiusM(d * t, d * (1.0 - t), freqMhz).toFloat()
            if (w.z0 < z + r && w.z1 > z - r) obscured++
        }
        val frac = if (crossed == 0) 0f else obscured.toFloat() / crossed
        return FresnelInfo(lambda, mid, frac)
    }

    /**
     * Multipath set on the floor plan: the direct ray plus the strongest single-bounce wall
     * reflections. Farther and weaker reflections are dropped, and the list is capped.
     */
    fun multipath(plan: FloorPlan, tx: Vec2, rx: Vec2, maxRays: Int = 6): List<MultipathRay> {
        val out = ArrayList<MultipathRay>()
        val direct = rfLink(plan.walls, tx, rx)
        out.add(MultipathRay(listOf(tx, rx), tx.distanceTo(rx), direct.totalLossDb, true))
        if (maxRays <= 1) return out
        val reflections = ArrayList<MultipathRay>()
        for (w in plan.walls) {
            val ab = w.b - w.a
            val len2 = ab.x * ab.x + ab.y * ab.y
            if (len2 < 0.25f) continue
            // Mirror the receiver across the wall line and intersect TX -> mirror with the wall.
            val tproj = ((rx.x - w.a.x) * ab.x + (rx.y - w.a.y) * ab.y) / len2
            val foot = w.a + ab * tproj
            val mirror = Vec2(2f * foot.x - rx.x, 2f * foot.y - rx.y)
            val tb = segmentT(tx, mirror, w.a, w.b) ?: continue
            if (tb <= 0.02f || tb >= 0.98f) continue
            val bounce = tx + (mirror - tx) * tb
            val u = ((bounce.x - w.a.x) * ab.x + (bounce.y - w.a.y) * ab.y) / len2
            if (u < 0f || u > 1f) continue
            val length = tx.distanceTo(bounce) + bounce.distanceTo(rx)
            if (length > 400f || length < 0.5f) continue
            var loss = freeSpaceLossDb(length) + w.lossDb
            for (other in plan.walls) {
                if (other === w) continue
                val t1 = segmentT(tx, bounce, other.a, other.b)
                if (t1 != null && t1 > 0.001f && t1 < 0.999f) loss += other.lossDb
                val t2 = segmentT(bounce, rx, other.a, other.b)
                if (t2 != null && t2 > 0.001f && t2 < 0.999f) loss += other.lossDb
            }
            reflections.add(MultipathRay(listOf(tx, bounce, rx), length, loss, false))
        }
        reflections.sortBy { it.lossDb }
        out.addAll(reflections.take(maxRays - 1))
        return out
    }

    /** Room ids crossed by the straight TX-RX line: the rooms a CSI link passes through. */
    fun roomsOnLink(plan: FloorPlan, tx: Vec2, rx: Vec2): List<Int> {
        if (plan.rooms.isEmpty()) return emptyList()
        val dist = tx.distanceTo(rx)
        val steps = max(2, (dist / 0.5f).toInt())
        val hit = HashSet<Int>()
        for (i in 0..steps) {
            val t = if (steps == 0) 0f else i.toFloat() / steps
            val p = Vec2(tx.x + (rx.x - tx.x) * t, tx.y + (rx.y - tx.y) * t)
            for (r in plan.rooms) {
                if (Earcut.contains(r.poly, p)) hit.add(r.id)
            }
        }
        return hit.sorted()
    }

    /** Maps a CSI variance to a 0..1 heat value for the room tint. */
    fun csiHeat(variance: Float): Float = ((sqrt(max(0f, variance)) - 2f) / 10f).coerceIn(0f, 1f)
}
