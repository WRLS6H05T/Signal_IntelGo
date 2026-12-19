package dev.skyward.rf.sky

import dev.skyward.rf.core.AircraftView
import dev.skyward.rf.core.LatLon

/**
 * Smooths a new feed update onto the aircraft that is already on the map.
 *
 * A plane is drawn from dead reckoning between polls. When a new fix arrives, the predicted
 * position and the new reported position differ slightly - more when the aircraft turns. Drawing
 * the new fix at once makes the plane jump. Instead the gap between where it was drawn and where
 * the new fix puts it is closed over [easeMs] while the plane keeps moving along its new track,
 * so a turn or a correction slides instead of snapping. A second update during a slide starts
 * from the position on screen, so even back-to-back corrections stay continuous.
 *
 * The map calls [onUpdate] with each new feed list and [position]/[headingDeg] while drawing. One
 * instance belongs to one map view on the UI thread.
 */
class AircraftEase(private val easeMs: Long = DEFAULT_EASE_MS) {

    private data class Fix(
        val lat: Double,
        val lon: Double,
        val trackDeg: Double,
        val speedKt: Double,
        val seenAtMs: Long,
    )

    private data class Track(
        val fix: Fix,
        /** Gap between the old drawn spot and the new predicted spot, in degrees. */
        val offsetLat: Double,
        val offsetLon: Double,
        /** Heading on screen when the update arrived, so turns slide too. */
        val fromTrackDeg: Double,
        val startMs: Long,
    )

    private val tracks = HashMap<String, Track>()
    private var lastList: List<AircraftView>? = null

    /**
     * Starts an ease for every plane in a new feed list. The same list again is ignored: a
     * recomposition for some other state must not restart the slide.
     */
    fun onUpdate(fresh: List<AircraftView>, nowMs: Long) {
        if (fresh === lastList) return
        lastList = fresh
        val keep = HashSet<String>(fresh.size * 2)
        for (plane in fresh) {
            keep.add(plane.hex)
            onFix(
                plane.hex,
                Fix(plane.lat, plane.lon, plane.trackDeg, plane.groundSpeedKt, plane.seenAtMs),
                nowMs,
            )
        }
        tracks.keys.retainAll(keep)
    }

    /**
     * Starts an ease for one saved fix, keyed by the aircraft's hex. Calling this again with the
     * same fix is ignored, so a map can call it from its rebuild loop without restarting a slide.
     */
    fun onUpdate(
        key: String,
        lat: Double,
        lon: Double,
        trackDeg: Double,
        speedKt: Double,
        seenAtMs: Long,
        nowMs: Long,
    ) {
        onFix(key, Fix(lat, lon, trackDeg, speedKt, seenAtMs), nowMs)
    }

    private fun onFix(key: String, fix: Fix, nowMs: Long) {
        val old = tracks[key]
        if (old == null) {
            tracks[key] = Track(fix, 0.0, 0.0, fix.trackDeg, 0L)
            return
        }
        if (old.fix == fix) return
        val oldPos = displayedPosition(old, nowMs)
        val oldTrack = displayedTrack(old, nowMs)
        val newPos = projected(fix, nowMs)
        val offLat = if (oldPos.lat.isFinite() && newPos.lat.isFinite()) oldPos.lat - newPos.lat else 0.0
        val offLon = if (oldPos.lon.isFinite() && newPos.lon.isFinite()) wrapDelta(oldPos.lon - newPos.lon) else 0.0
        val changed = offLat != 0.0 || offLon != 0.0 || oldTrack != fix.trackDeg
        tracks[key] = Track(fix, offLat, offLon, oldTrack, if (changed) nowMs else 0L)
    }

    /** Drops tracks for aircraft that are no longer on the map. */
    fun retain(keys: Set<String>) {
        tracks.keys.retainAll(keys)
    }

    /** Where [plane] should be drawn at [nowMs], easing any correction from the latest update. */
    fun position(plane: AircraftView, nowMs: Long): LatLon =
        position(plane.hex, plane.lat, plane.lon, plane.trackDeg, plane.groundSpeedKt, plane.seenAtMs, nowMs)

    /** The same for a saved fix, e.g. a phone map marker built from an aircraft row. */
    fun position(
        key: String,
        lat: Double,
        lon: Double,
        trackDeg: Double,
        speedKt: Double,
        seenAtMs: Long,
        nowMs: Long,
    ): LatLon {
        val track = tracks[key]
        if (track == null) return AircraftMotion.project(lat, lon, trackDeg, speedKt, seenAtMs, nowMs)
        return displayedPosition(track, nowMs)
    }

    /** The heading to draw at [nowMs]: slides from the old track to the new one over the ease. */
    fun headingDeg(plane: AircraftView, nowMs: Long): Double =
        headingDeg(plane.hex, plane.trackDeg, nowMs)

    /** The same for a map marker, with [fallbackTrackDeg] used when nothing is tracked yet. */
    fun headingDeg(key: String, fallbackTrackDeg: Double, nowMs: Long): Double {
        val track = tracks[key] ?: return fallbackTrackDeg
        return displayedTrack(track, nowMs)
    }

    private fun displayedPosition(track: Track, nowMs: Long): LatLon {
        val base = projected(track.fix, nowMs)
        val p = progress(track, nowMs)
        if (p >= 1.0) return base
        val weight = 1.0 - smoothstep(p)
        return LatLon(base.lat + track.offsetLat * weight, base.lon + track.offsetLon * weight)
    }

    private fun displayedTrack(track: Track, nowMs: Long): Double {
        val p = progress(track, nowMs)
        if (p >= 1.0) return track.fix.trackDeg
        return lerpAngle(track.fromTrackDeg, track.fix.trackDeg, smoothstep(p))
    }

    private fun projected(fix: Fix, nowMs: Long): LatLon =
        AircraftMotion.project(fix.lat, fix.lon, fix.trackDeg, fix.speedKt, fix.seenAtMs, nowMs)

    private fun progress(track: Track, nowMs: Long): Double {
        if (track.startMs <= 0L || easeMs <= 0L) return 1.0
        return ((nowMs - track.startMs) / easeMs.toDouble()).coerceIn(0.0, 1.0)
    }

    private fun smoothstep(t: Double): Double = t * t * (3.0 - 2.0 * t)

    private fun wrapDelta(deg: Double): Double {
        var d = ((deg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        if (d == -180.0) d = 180.0
        return d
    }

    private fun lerpAngle(from: Double, to: Double, t: Double): Double {
        if (!from.isFinite()) return to
        if (!to.isFinite()) return from
        val delta = ((to - from) % 360.0 + 540.0) % 360.0 - 180.0
        return ((from + delta * t) % 360.0 + 360.0) % 360.0
    }

    companion object {
        /** The slide is short enough to feel immediate and long enough to hide the correction. */
        const val DEFAULT_EASE_MS = 1_500L
    }
}
