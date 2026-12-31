package dev.skyward.rf.urban

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class Rect2(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float) {
    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
    val centre: Vec2 get() = Vec2((minX + maxX) / 2f, (minY + maxY) / 2f)
}

data class Room(
    val id: Int,
    val label: String,
    val poly: List<Vec2>,
    val areaM2: Float,
    val centroid: Vec2,
)

data class Door(
    val id: Int,
    val at: Vec2,
    val width: Float,
    val exterior: Boolean = false,
    val fromRoom: Int = -1,
)

/** One node of the interior navigation graph. [kind] is "room", "corridor" or "exit". */
data class NavNode(val id: Int, val at: Vec2, val kind: String)

data class NavEdge(val a: Int, val b: Int, val length: Float, val width: Float)

/**
 * A procedural interior for one building.
 *
 * Nothing here is a real surveyed floor plan. It is a plausible layout made from the
 * footprint alone: a corridor along the long axis, rooms cut by binary space partitioning on
 * each side, one door from every room to the corridor, and exits at the corridor ends. The
 * graph and the walls that follow are what the RF and evacuation simulations run on.
 */
data class FloorPlan(
    val kind: String,
    val footprint: List<Vec2>,
    val bounds: Rect2,
    val corridor: List<Vec2>,
    val spine: List<Vec2>,
    val corridorWidth: Float,
    val rooms: List<Room>,
    val doors: List<Door>,
    val exits: List<Vec2>,
    val walls: List<WallSeg>,
    val nodes: List<NavNode>,
    val edges: List<NavEdge>,
)

object FloorPlanBuilder {

    /** Largest room area in square metres, by building type. */
    fun maxRoomArea(kind: String): Float = when (kind.lowercase()) {
        "residential", "apartments", "house", "detached", "semidetached_house", "terrace",
        "dormitory", "bungalow", "cabin", "hut" -> 30f
        "commercial", "retail", "supermarket", "office", "hotel", "mall",
        "department_store", "kiosk" -> 45f
        "industrial", "warehouse", "factory", "hangar", "manufacture", "storage" -> 150f
        "garage", "garages", "parking", "carport", "shed", "roof" -> 24f
        else -> 36f
    }

    /** Exterior wall loss at 2.4 GHz, in dB per crossing. */
    fun exteriorLoss(kind: String): Double = when (kind.lowercase()) {
        "residential", "apartments", "house", "detached", "semidetached_house", "terrace",
        "dormitory", "bungalow" -> 10.0 // brick and masonry
        "industrial", "warehouse", "factory", "hangar", "manufacture", "storage" -> 8.0 // metal cladding
        "garage", "garages", "parking", "carport", "shed", "roof" -> 6.0
        "commercial", "retail", "supermarket", "office", "hotel", "mall" -> 15.0 // concrete and glass
        else -> 12.0 // concrete
    }

    const val INTERIOR_LOSS_DB = 3.5 // drywall partition
    const val MIN_ROOM_AREA_M2 = 1.2f
    const val MIN_ROOM_SIDE_M = 2.4f

    fun build(building: Building): FloorPlan {
        val frame = LocalFrame(building.centre.lat, building.centre.lon)
        val local = Earcut.clean(building.footprint.map { frame.toLocal(it.lat, it.lon) })
        return buildFromFootprint(local, building.kind)
    }

    internal fun buildFromFootprint(footprintIn: List<Vec2>, kind: String): FloorPlan {
        val footprint = Earcut.clean(footprintIn)
        if (footprint.size < 3) return empty(kind)
        val obb = ObbFit.fit(footprint)
        val obbPoly = footprint.map { obb.toObb(it) }

        val corridorHalf = min(1.0f, max(0.6f, obb.hv * 0.3f))
        val corridorObb = PolyClip.toRect(obbPoly, -obb.hu, -corridorHalf, obb.hu, corridorHalf)
        val corridorArea = Earcut.area(corridorObb)

        // Tiny or thin buildings: one room, one exit, no corridor.
        if (corridorArea < 0.8f || obb.hv < 1.4f || Earcut.area(footprint) < 30f) {
            return singleRoom(kind, footprint, obb, corridorHalf * 2f)
        }

        val maxArea = maxRoomArea(kind)
        val roomsObb = ArrayList<List<Vec2>>()
        val strips = listOf(
            Rect2(-obb.hu, corridorHalf, obb.hu, obb.hv),
            Rect2(-obb.hu, -obb.hv, obb.hu, -corridorHalf),
        )
        for (strip in strips) {
            if (strip.height <= 0.2f) continue
            bsp(strip, obbPoly, maxArea, 0, roomsObb)
        }

        // If the footprint is almost all corridor, keep the whole thing as one room.
        if (roomsObb.isEmpty()) return singleRoom(kind, footprint, obb, corridorHalf * 2f)

        val corridor = corridorObb.map { obb.toLocal(it) }
        val corridorWidth = corridorHalf * 2f

        val rooms = roomsObb.map { polyObb ->
            val poly = polyObb.map { obb.toLocal(it) }
            Room(0, "", poly, Earcut.area(poly), Earcut.centroid(poly))
        }
        val labelled = rooms.sortedWith(compareBy({ it.centroid.y }, { it.centroid.x }))
            .mapIndexed { i, r -> r.copy(id = i, label = "R${i + 1}") }

        // Corridor spine: the pieces of the long axis that lie inside the corridor polygon.
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var x = -obb.hu
        while (x <= obb.hu) {
            if (Earcut.contains(corridorObb, Vec2(x, 0f))) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
            }
            x += 0.4f
        }
        val spine = if (minX <= maxX) {
            listOf(obb.toLocal(Vec2(minX, 0f)), obb.toLocal(Vec2(maxX, 0f)))
        } else {
            val c = obb.toLocal(Earcut.centroid(corridorObb))
            listOf(c, c)
        }

        val doors = ArrayList<Door>()
        val doorTargets = ArrayList<Pair<Int, Vec2>>() // room id -> door point on corridor
        val corridorEdges = edgesOf(corridor)
        for (room in labelled) {
            val nearest = closestBetween(edgesOf(room.poly), corridorEdges)
            val doorPoint = nearest.second
            val w = (0.95f).coerceAtLeast(0.7f)
            doors.add(Door(doors.size, doorPoint, w, exterior = false, fromRoom = room.id))
            doorTargets.add(room.id to doorPoint)
        }

        // Exits at the ends of the corridor. A short corridor gets one exit.
        val exits = ArrayList<Vec2>()
        exits.add(spine[0])
        if (spine[0].distanceTo(spine[1]) >= 8f) exits.add(spine[1])

        val graph = buildGraph(labelled, spine, doors, exits, corridorWidth)

        // Only the footprint walls and the room partitions are opaque: the corridor boundary
        // is the room walls themselves, and counting it twice would double the wall loss.
        val walls = wallsOf(footprint, labelled, emptyList(), exteriorLoss(kind))

        return FloorPlan(
            kind = kind,
            footprint = footprint,
            bounds = boundsOf(footprint),
            corridor = corridor,
            spine = spine,
            corridorWidth = corridorWidth,
            rooms = labelled,
            doors = doors,
            exits = exits,
            walls = walls,
            nodes = graph.first,
            edges = graph.second,
        )
    }

    private fun empty(kind: String) = FloorPlan(
        kind, emptyList(), Rect2(-1f, -1f, 1f, 1f), emptyList(), emptyList(), 1.6f,
        emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
    )

    private fun singleRoom(kind: String, footprint: List<Vec2>, obb: Obb, corridorWidth: Float): FloorPlan {
        val centroid = Earcut.centroid(footprint)
        val room = Room(0, "R1", footprint, Earcut.area(footprint), centroid)
        val exit = Vec2(footprint.maxOf { it.x }, centroid.y)
        val nodes = listOf(
            NavNode(0, centroid, "room"),
            NavNode(1, exit, "exit"),
        )
        val edges = listOf(NavEdge(0, 1, max(0.5f, centroid.distanceTo(exit)), 1.8f))
        val doors = listOf(Door(0, exit, 0.95f, exterior = true, fromRoom = 0))
        val walls = wallsOf(footprint, listOf(room), emptyList(), exteriorLoss(kind))
        return FloorPlan(
            kind = kind,
            footprint = footprint,
            bounds = boundsOf(footprint),
            corridor = emptyList(),
            spine = emptyList(),
            corridorWidth = corridorWidth,
            rooms = listOf(room),
            doors = doors,
            exits = listOf(exit),
            walls = walls,
            nodes = nodes,
            edges = edges,
        )
    }

    /** Binary space partitioning in the OBB frame, clipped to the footprint on every leaf. */
    private fun bsp(
        rect: Rect2,
        obbPoly: List<Vec2>,
        maxArea: Float,
        depth: Int,
        out: MutableList<List<Vec2>>,
    ) {
        val clipped = PolyClip.toRect(obbPoly, rect.minX, rect.minY, rect.maxX, rect.maxY)
        val area = Earcut.area(clipped)
        if (area < MIN_ROOM_AREA_M2) return
        val tooSmall = min(rect.width, rect.height) <= MIN_ROOM_SIDE_M || depth >= 5
        if (area <= maxArea || tooSmall) {
            out.add(clipped)
            return
        }
        if (rect.width >= rect.height) {
            val mid = (rect.minX + rect.maxX) / 2f
            bsp(Rect2(rect.minX, rect.minY, mid, rect.maxY), obbPoly, maxArea, depth + 1, out)
            bsp(Rect2(mid, rect.minY, rect.maxX, rect.maxY), obbPoly, maxArea, depth + 1, out)
        } else {
            val mid = (rect.minY + rect.maxY) / 2f
            bsp(Rect2(rect.minX, rect.minY, rect.maxX, mid), obbPoly, maxArea, depth + 1, out)
            bsp(Rect2(rect.minX, mid, rect.maxX, rect.maxY), obbPoly, maxArea, depth + 1, out)
        }
    }

    private fun buildGraph(
        rooms: List<Room>,
        spine: List<Vec2>,
        doors: List<Door>,
        exits: List<Vec2>,
        corridorWidth: Float,
    ): Pair<List<NavNode>, List<NavEdge>> {
        val nodes = ArrayList<NavNode>()
        val edges = ArrayList<NavEdge>()
        // Rooms first.
        for (r in rooms) nodes.add(NavNode(nodes.size, r.centroid, "room"))
        val roomNode = IntArray(rooms.size) { it }

        // Corridor nodes: one per door, merged when two doors are almost at the same spot.
        val spineA = spine.firstOrNull() ?: Vec2(0f, 0f)
        val spineB = spine.lastOrNull() ?: Vec2(0f, 0f)
        val spineVec = spineB - spineA
        val spineLen = spineVec.length()
        fun along(p: Vec2): Float {
            if (spineLen < 1e-3f) return 0f
            return ((p.x - spineA.x) * spineVec.x + (p.y - spineA.y) * spineVec.y) / spineLen
        }
        val corridorNodes = ArrayList<Pair<NavNode, Float>>() // node, distance along spine
        val roomCorridorNode = IntArray(rooms.size) { -1 }

        for (d in doors) {
            if (d.fromRoom < 0) continue
            var chosen: NavNode? = null
            for ((n, _) in corridorNodes) {
                if (n.at.distanceTo(d.at) < 0.45f) {
                    chosen = n
                    break
                }
            }
            if (chosen == null) {
                val n = NavNode(nodes.size, d.at, "corridor")
                nodes.add(n)
                corridorNodes.add(n to along(d.at))
                chosen = n
            }
            roomCorridorNode[d.fromRoom] = chosen.id
        }
        corridorNodes.sortBy { it.second }
        for (i in 0 until corridorNodes.size - 1) {
            val a = corridorNodes[i].first
            val b = corridorNodes[i + 1].first
            edges.add(NavEdge(a.id, b.id, max(0.3f, a.at.distanceTo(b.at)), corridorWidth))
        }
        for (r in rooms) {
            val cn = roomCorridorNode[r.id]
            if (cn >= 0) {
                edges.add(NavEdge(roomNode[r.id], cn, max(0.3f, r.centroid.distanceTo(nodes[cn].at)), 0.95f))
            }
        }
        // Exits connect to the nearest corridor node, or to the nearest room when there is no corridor.
        for (exit in exits) {
            val en = NavNode(nodes.size, exit, "exit")
            nodes.add(en)
            var best = -1
            var bestD = Float.MAX_VALUE
            for (n in nodes) {
                if (n.id == en.id || n.kind == "exit") continue
                val d = n.at.distanceTo(exit)
                if (d < bestD) {
                    bestD = d
                    best = n.id
                }
            }
            if (best >= 0) edges.add(NavEdge(en.id, best, max(0.3f, bestD), 1.8f))
        }
        return nodes to edges
    }

    private fun wallsOf(
        footprint: List<Vec2>,
        rooms: List<Room>,
        corridor: List<Vec2>,
        extLossDb: Double,
    ): List<WallSeg> {
        val out = ArrayList<WallSeg>()
        val fp = edgesOf(footprint)
        for ((a, b) in fp) out.add(WallSeg(a, b, extLossDb))
        val seen = HashSet<String>()
        fun addInterior(poly: List<Vec2>) {
            for ((a, b) in edgesOf(poly)) {
                if (a.distanceTo(b) < 0.15f) continue
                if (onFootprintEdge(a, b, fp)) continue
                val key = listOf(a, b).map {
                    "${(it.x * 20f).toInt()},${(it.y * 20f).toInt()}"
                }.sorted().joinToString("|")
                if (!seen.add(key)) continue
                out.add(WallSeg(a, b, IF_INTERIOR))
            }
        }
        for (r in rooms) addInterior(r.poly)
        if (corridor.isNotEmpty()) addInterior(corridor)
        return out
    }

    private val IF_INTERIOR = INTERIOR_LOSS_DB

    private fun onFootprintEdge(a: Vec2, b: Vec2, fp: List<Pair<Vec2, Vec2>>): Boolean {
        val mid = (a + b) * 0.5f
        for ((p, q) in fp) {
            if (distPointSeg(mid, p, q) < 0.25f && edgeOverlap(a, b, p, q)) return true
        }
        return false
    }

    private fun edgeOverlap(a: Vec2, b: Vec2, p: Vec2, q: Vec2): Boolean {
        val ab = b - a
        val len2 = ab.x * ab.x + ab.y * ab.y
        if (len2 < 1e-6f) return false
        fun onSeg(x: Vec2): Float = ((x.x - a.x) * ab.x + (x.y - a.y) * ab.y) / len2
        val tp = onSeg(p)
        val tq = onSeg(q)
        return (tp in -0.05f..1.05f || tq in -0.05f..1.05f) &&
            distPointSeg(p, a, b) < 0.15f && distPointSeg(q, a, b) < 0.15f
    }

    fun edgesOf(poly: List<Vec2>): List<Pair<Vec2, Vec2>> {
        if (poly.size < 2) return emptyList()
        return List(poly.size) { i -> poly[i] to poly[(i + 1) % poly.size] }
    }

    /** Closest pair of points between two edge lists: (distance, point on B). */
    private fun closestBetween(aEdges: List<Pair<Vec2, Vec2>>, bEdges: List<Pair<Vec2, Vec2>>): Pair<Float, Vec2> {
        var bestD = Float.MAX_VALUE
        var bestB = bEdges.firstOrNull()?.first ?: Vec2(0f, 0f)
        for ((a1, a2) in aEdges) {
            for ((b1, b2) in bEdges) {
                val pa = closestOnSeg(a1, a2, b1)
                val pb = closestOnSeg(b1, b2, pa)
                val pa2 = closestOnSeg(a1, a2, pb)
                val d = pa2.distanceTo(pb)
                if (d < bestD) {
                    bestD = d
                    bestB = pb
                }
            }
        }
        return bestD to bestB
    }

    private fun closestOnSeg(a: Vec2, b: Vec2, p: Vec2): Vec2 {
        val ab = b - a
        val len2 = ab.x * ab.x + ab.y * ab.y
        if (len2 < 1e-9f) return a
        val t = (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / len2).coerceIn(0f, 1f)
        return a + ab * t
    }

    fun distPointSeg(p: Vec2, a: Vec2, b: Vec2): Float = p.distanceTo(closestOnSeg(a, b, p))

    fun boundsOf(poly: List<Vec2>): Rect2 {
        if (poly.isEmpty()) return Rect2(-1f, -1f, 1f, 1f)
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in poly) {
            minX = min(minX, p.x); minY = min(minY, p.y)
            maxX = max(maxX, p.x); maxY = max(maxY, p.y)
        }
        if (maxX - minX < 1f) { maxX = minX + 1f }
        if (maxY - minY < 1f) { maxY = minY + 1f }
        return Rect2(minX, minY, maxX, maxY)
    }
}
