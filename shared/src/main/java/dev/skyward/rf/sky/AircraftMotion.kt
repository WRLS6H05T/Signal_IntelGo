package dev.skyward.rf.sky

import dev.skyward.rf.core.AircraftView
import dev.skyward.rf.core.Geo
import dev.skyward.rf.core.LatLon
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Dead reckoning for aircraft between feed polls.
 *
 * The feed reports a position a few seconds after it was measured, and polls are seconds apart.
 * Drawing the last reported point leaves a plane parked until the next poll; drawing it along the
 * heading it is already flying at its ground speed keeps it moving every frame. The extrapolation
 * is capped so a contact that drops out of the feed stops flying off the map.
 */
object AircraftMotion {

    /** Longest stretch a contact is carried forward before it is left at its last fix. */
    const val MAX_EXTRAPOLATE_S = 90.0

    /** One knot in metres per second. */
    private const val KT_TO_MS = 1852.0 / 3600.0

    /** The aircraft's position at [nowMs], carried forward from its last reported fix. */
    fun position(plane: AircraftView, nowMs: Long): LatLon =
        project(plane.lat, plane.lon, plane.trackDeg, plane.groundSpeedKt, plane.seenAtMs, nowMs)

    /** The same for a saved fix, e.g. a map marker built from an aircraft row. */
    fun position(
        lat: Double,
        lon: Double,
        trackDeg: Double,
        speedKt: Double,
        seenAtMs: Long,
        nowMs: Long,
    ): LatLon = project(lat, lon, trackDeg, speedKt, seenAtMs, nowMs)

    /**
     * Moves a fix along [trackDeg] (0 = north, clockwise) at [speedKt] for the time since
     * [seenAtMs], on the sphere. A zero or bad speed, a non-finite track, or a missing timestamp
     * leaves the fix in place.
     */
    fun project(
        lat: Double,
        lon: Double,
        trackDeg: Double,
        speedKt: Double,
        seenAtMs: Long,
        nowMs: Long,
    ): LatLon {
        if (!lat.isFinite() || !lon.isFinite() || !trackDeg.isFinite() || !speedKt.isFinite()) {
            return LatLon(lat, lon)
        }
        if (seenAtMs <= 0L || speedKt <= 0.5) return LatLon(lat, lon)
        val elapsed = ((nowMs - seenAtMs) / 1000.0).coerceIn(0.0, MAX_EXTRAPOLATE_S)
        if (elapsed <= 0.0) return LatLon(lat, lon)

        val distanceM = speedKt * KT_TO_MS * elapsed
        val angular = distanceM / Geo.EARTH_R_M
        val p1 = lat * PI / 180.0
        val l1 = lon * PI / 180.0
        val bearing = trackDeg * PI / 180.0

        val p2 = asin((sin(p1) * cos(angular) + cos(p1) * sin(angular) * cos(bearing)).coerceIn(-1.0, 1.0))
        val l2 = l1 + atan2(
            sin(bearing) * sin(angular) * cos(p1),
            cos(angular) - sin(p1) * sin(p2),
        )
        val newLat = p2 * 180.0 / PI
        var newLon = l2 * 180.0 / PI
        newLon = ((newLon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        if (!newLat.isFinite() || !newLon.isFinite()) return LatLon(lat, lon)
        return LatLon(newLat, newLon)
    }
}
