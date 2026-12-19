package dev.skyward.rf.sky

import dev.skyward.rf.core.LatLon
import dev.skyward.rf.core.SatFix

/**
 * Smooths a new satellite propagation onto the satellite already on the map.
 *
 * Between ticks the satellite is drawn from dead reckoning. When a new tick lands, its
 * projected position can differ slightly from where the last one carried the satellite -
 * more when the catalogue is large enough to stretch the tick. Drawing the new fix at once
 * makes it jump. Instead the gap between the drawn spot and the new fix is closed over
 * [easeMs] while the satellite keeps moving on its new velocity, the same way
 * [AircraftEase] handles a new aircraft fix. A second tick during a slide starts from the
 * position on screen, so updates stay continuous.
 *
 * The map calls [onUpdate] with each new marker list and [positionInto] while drawing. One
 * instance belongs to one map view on the UI thread.
 */
class SatelliteEase(private val easeMs: Long = DEFAULT_EASE_MS) {

    private data class Track(
        val fix: SatFix,
        /** Gap between the old drawn spot and the new projected spot, in degrees. */
        val offsetLat: Double,
        val offsetLon: Double,
        /** When the slide started; 0 means nothing to ease. */
        val startMs: Long,
    )

    private val tracks = HashMap<String, Track>()

    /** Starts an ease for one satellite fix, keyed by NORAD id. The same fix again is ignored. */
    fun onUpdate(key: String, fix: SatFix?, fallbackLat: Double, fallbackLon: Double, nowMs: Long) {
        if (fix == null) {
            tracks.remove(key)
            return
        }
        val old = tracks[key]
        if (old == null) {
            tracks[key] = Track(fix, 0.0, 0.0, 0L)
            return
        }
        if (old.fix == fix) return
        val oldPos = displayed(old, fallbackLat, fallbackLon, nowMs)
        val newPos = SatelliteMotion.position(fix, fallbackLat, fallbackLon, nowMs)
        val offLat = if (oldPos.lat.isFinite() && newPos.lat.isFinite()) oldPos.lat - newPos.lat else 0.0
        val offLon = if (oldPos.lon.isFinite() && newPos.lon.isFinite()) wrapDelta(oldPos.lon - newPos.lon) else 0.0
        val changed = offLat != 0.0 || offLon != 0.0
        tracks[key] = Track(fix, offLat, offLon, if (changed) nowMs else 0L)
    }

    /** Drops tracks for satellites that are no longer on the map. */
    fun retain(keys: Set<String>) {
        tracks.keys.retainAll(keys)
    }

    /** Where the satellite should be drawn at [nowMs], easing any correction from its last fix. */
    fun position(
        key: String,
        fallbackLat: Double,
        fallbackLon: Double,
        fix: SatFix?,
        nowMs: Long,
    ): LatLon {
        val out = DoubleArray(3)
        positionInto(key, fallbackLat, fallbackLon, fix, nowMs, out)
        return LatLon(out[0], out[1])
    }

    /**
     * Allocation-free [position] for the draw loop: writes (latDeg, lonDeg, altKm) into [out].
     * The altitude is not used for easing; it is only filled for the caller's convenience.
     */
    fun positionInto(
        key: String,
        fallbackLat: Double,
        fallbackLon: Double,
        fix: SatFix?,
        nowMs: Long,
        out: DoubleArray,
    ) {
        val track = tracks[key]
        if (track == null) {
            SatelliteMotion.positionInto(fix, fallbackLat, fallbackLon, nowMs, out)
            return
        }
        SatelliteMotion.positionInto(track.fix, fallbackLat, fallbackLon, nowMs, out)
        val p = progress(track, nowMs)
        if (p >= 1.0) return
        val weight = 1.0 - smoothstep(p)
        out[0] = (out[0] + track.offsetLat * weight).coerceIn(-90.0, 90.0)
        out[1] = wrapLon(out[1] + track.offsetLon * weight)
    }

    private fun displayed(track: Track, fallbackLat: Double, fallbackLon: Double, nowMs: Long): LatLon {
        val base = SatelliteMotion.position(track.fix, fallbackLat, fallbackLon, nowMs)
        val p = progress(track, nowMs)
        if (p >= 1.0) return base
        val weight = 1.0 - smoothstep(p)
        return LatLon(
            (base.lat + track.offsetLat * weight).coerceIn(-90.0, 90.0),
            wrapLon(base.lon + track.offsetLon * weight),
        )
    }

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

    private fun wrapLon(lon: Double): Double {
        if (!lon.isFinite()) return lon
        val wrapped = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        return if (wrapped == -180.0) 180.0 else wrapped
    }

    companion object {
        /** The slide is short enough to feel immediate and long enough to hide the correction. */
        const val DEFAULT_EASE_MS = 1_500L
    }
}
