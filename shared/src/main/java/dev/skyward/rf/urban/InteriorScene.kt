package dev.skyward.rf.urban

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** One standing figure inside the wireframe, on floor [floor] (0 is ground). */
data class PersonFigure(
    val at: Vec2,
    val floor: Int,
    val heightM: Float,
)

/** A stair flight from the floor at [bottomZ] to the floor at [topZ]. */
data class StairFlight(
    val bottomLeft: Vec2,
    val bottomRight: Vec2,
    val topLeft: Vec2,
    val topRight: Vec2,
    val bottomZ: Float,
    val topZ: Float,
    val steps: Int,
)

/**
 * Holographic interior scan of one building, in the building's local metre frame.
 *
 * The floors, walls, rooms, doors, exits and stairs are procedural: they come from the
 * footprint only and are not a surveyed plan. [fence] is a yard line around the building and
 * [walkway] is a set of crosswalk stripes from the first exit to the fence.
 */
data class InteriorModel(
    val buildingId: String,
    val kind: String,
    val footprint: List<Vec2>,
    val heightM: Float,
    val levels: Int,
    val floorHeightM: Float,
    val plan: FloorPlan,
    val stairs: List<StairFlight>,
    val people: List<PersonFigure>,
    val fence: List<Vec2>,
    val walkway: List<Pair<Vec2, Vec2>>,
)

object InteriorBuilder {

    const val MAX_LEVELS = 6
    const val MAX_PEOPLE = 70
    const val DEFAULT_FLOOR_H_M = 3.2f

    fun build(building: Building): InteriorModel {
        val frame = LocalFrame(building.centre.lat, building.centre.lon)
        val footprint = Earcut.clean(building.footprint.map { frame.toLocal(it.lat, it.lon) })
        return buildFromFootprint(building.id, footprint, building.kind, building.heightM.toFloat(), building.levels)
    }

    fun buildFromFootprint(
        id: String,
        footprintIn: List<Vec2>,
        kind: String,
        heightM: Float,
        levelsTag: Int?,
    ): InteriorModel {
        val footprint = Earcut.clean(footprintIn)
        if (footprint.size < 3) {
            return InteriorModel(
                id, kind, footprint, max(3.2f, heightM), 1, max(3.2f, heightM),
                FloorPlanBuilder.buildFromFootprint(footprint, kind),
                emptyList(), emptyList(), emptyList(), emptyList(),
            )
        }
        val plan = FloorPlanBuilder.buildFromFootprint(footprint, kind)
        val h = max(DEFAULT_FLOOR_H_M, heightM)
        val levels = (levelsTag ?: (h / DEFAULT_FLOOR_H_M).roundToInt().coerceAtLeast(1))
            .coerceIn(1, MAX_LEVELS)
        val floorH = h / levels
        val stairs = stairsFor(plan, levels, floorH)
        val people = peopleFor(id, plan, levels)
        val bounds = plan.bounds
        val pad = (min(bounds.width, bounds.height) * 0.18f).coerceIn(3f, 12f)
        val fence = listOf(
            Vec2(bounds.minX - pad, bounds.minY - pad),
            Vec2(bounds.maxX + pad, bounds.minY - pad),
            Vec2(bounds.maxX + pad, bounds.maxY + pad),
            Vec2(bounds.minX - pad, bounds.maxY + pad),
        )
        return InteriorModel(
            buildingId = id,
            kind = kind,
            footprint = footprint,
            heightM = h,
            levels = levels,
            floorHeightM = floorH,
            plan = plan,
            stairs = stairs,
            people = people,
            fence = fence,
            walkway = walkwayFor(plan, fence),
        )
    }

    /** One flight per floor change, running along the corridor near its start. */
    private fun stairsFor(plan: FloorPlan, levels: Int, floorH: Float): List<StairFlight> {
        if (levels < 2 || plan.spine.size < 2 || plan.corridorWidth <= 0f) return emptyList()
        val a = plan.spine[0]
        val b = plan.spine[1]
        val len = a.distanceTo(b)
        if (len < 2.0f) return emptyList()
        val d = unit(b - a)
        val n = Vec2(-d.y, d.x)
        val run = min(3.2f, len * 0.4f).coerceAtLeast(1.2f)
        val hw = min(plan.corridorWidth * 0.42f, 0.5f).coerceAtLeast(0.25f)
        val start = a + d * 0.2f
        val out = ArrayList<StairFlight>(levels - 1)
        for (level in 0 until levels - 1) {
            out.add(
                StairFlight(
                    bottomLeft = start + n * hw,
                    bottomRight = start - n * hw,
                    topLeft = start + n * hw + d * run,
                    topRight = start - n * hw + d * run,
                    bottomZ = level * floorH,
                    topZ = (level + 1) * floorH,
                    steps = 10,
                ),
            )
        }
        return out
    }

    /** Deterministic people per room, repeated on every floor, capped at [MAX_PEOPLE]. */
    private fun peopleFor(id: String, plan: FloorPlan, levels: Int): List<PersonFigure> {
        if (plan.rooms.isEmpty()) return emptyList()
        val rnd = Random(id.hashCode() * 31 + 17)
        val out = ArrayList<PersonFigure>()
        outer@ for (floor in 0 until levels) {
            for (room in plan.rooms) {
                val b = FloorPlanBuilder.boundsOf(room.poly)
                val count = (room.areaM2 / 30f).roundToInt().coerceIn(1, 3)
                var placed = 0
                var tries = 0
                while (placed < count && tries < 8) {
                    tries++
                    val x = b.minX + rnd.nextFloat() * b.width
                    val y = b.minY + rnd.nextFloat() * b.height
                    val p = Vec2(x, y)
                    if (!Earcut.contains(room.poly, p)) continue
                    if (out.size >= MAX_PEOPLE) break@outer
                    out.add(PersonFigure(p, floor, 1.55f + rnd.nextFloat() * 0.3f))
                    placed++
                }
            }
        }
        return out
    }

    /** Crosswalk stripes from the first exit or door to the yard fence. */
    private fun walkwayFor(plan: FloorPlan, fence: List<Vec2>): List<Pair<Vec2, Vec2>> {
        if (fence.size < 3) return emptyList()
        val centre = Earcut.centroid(plan.footprint)
        val exit = plan.exits.firstOrNull()
            ?: plan.doors.firstOrNull { it.exterior }?.at
            ?: return emptyList()
        val away = exit - centre
        if (away.length() < 0.5f) return emptyList()
        val d = unit(away)
        val end = rayToFence(exit, d, fence)
        val total = exit.distanceTo(end)
        if (total < 1.0f) return emptyList()
        val n = Vec2(-d.y, d.x)
        val stripes = 5
        val out = ArrayList<Pair<Vec2, Vec2>>(stripes)
        for (i in 0 until stripes) {
            val t = (i + 0.5f) / stripes
            // Keep the stripes in the outer part of the path, clear of the wall.
            val dist = 1.0f + (total - 1.0f) * t
            val c = exit + d * dist
            val half = min(0.7f, total / 8f).coerceAtLeast(0.3f)
            out.add((c + n * half) to (c - n * half))
        }
        return out
    }

    private fun rayToFence(start: Vec2, d: Vec2, fence: List<Vec2>): Vec2 {
        var tMax = Float.MAX_VALUE
        for (i in fence.indices) {
            val p = fence[i]
            val q = fence[(i + 1) % fence.size]
            val e = q - p
            val den = d.x * e.y - d.y * e.x
            if (kotlin.math.abs(den) < 1e-6f) continue
            val any = p - start
            val t = (any.x * e.y - any.y * e.x) / den
            val s = (any.x * d.y - any.y * d.x) / den
            if (t > 0f && s >= 0f && s <= 1f && t < tMax) tMax = t
        }
        return if (tMax == Float.MAX_VALUE) start + d * 5f else start + d * tMax
    }

    private fun unit(v: Vec2): Vec2 {
        val l = v.length()
        return if (l < 1e-6f) Vec2(1f, 0f) else Vec2(v.x / l, v.y / l)
    }
}
