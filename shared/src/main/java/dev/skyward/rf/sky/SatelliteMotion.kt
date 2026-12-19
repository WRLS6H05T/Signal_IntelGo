package dev.skyward.rf.sky

import dev.skyward.rf.core.LatLon
import dev.skyward.rf.core.SatFix
import dev.skyward.rf.core.SatView

/**
 * Dead reckoning for satellites between propagation ticks.
 *
 * SGP4 gives a position and velocity at each tick. A satellite crosses the sky at about
 * 7.5 km/s, so drawing only the tick position makes it jump every tick and then sit still.
 * Carrying the last ECEF position forward along its own ECEF velocity keeps it moving on
 * every frame, the same way [AircraftMotion] carries an aircraft along its track between
 * polls. Both vector and velocity are in the rotating Earth frame, so the apparent ground
 * track is right too.
 *
 * The extrapolation is capped so a satellite whose ticks stopped stays near its last fix
 * instead of flying away.
 */
object SatelliteMotion {

    /** Longest stretch a satellite is carried forward before it is left at its last fix. */
    const val MAX_EXTRAPOLATE_S = 90.0

    /** The satellite's position at [nowMs], or its last tick position when no fix is held. */
    fun position(sat: SatView, nowMs: Long): LatLon {
        val fix = sat.fix
        if (fix == null) return LatLon(sat.lat, sat.lon)
        return position(fix, sat.lat, sat.lon, nowMs)
    }

    /** The fix's position at [nowMs]; [fallbackLat]/[fallbackLon] are used if it is unusable. */
    fun position(fix: SatFix?, fallbackLat: Double, fallbackLon: Double, nowMs: Long): LatLon {
        val out = DoubleArray(3)
        positionInto(fix, fallbackLat, fallbackLon, nowMs, out)
        return LatLon(out[0], out[1])
    }

    /**
     * Writes the fix's position at [nowMs] into [out] as (latDeg, lonDeg, altKm).
     *
     * The draw loop calls this for every satellite on every frame: it reuses one output
     * array and allocates nothing.
     */
    fun positionInto(
        fix: SatFix?,
        fallbackLat: Double,
        fallbackLon: Double,
        nowMs: Long,
        out: DoubleArray,
    ) {
        if (fix == null || fix.atMs <= 0L ||
            !fix.xKm.isFinite() || !fix.yKm.isFinite() || !fix.zKm.isFinite() ||
            !fix.vxKms.isFinite() || !fix.vyKms.isFinite() || !fix.vzKms.isFinite()
        ) {
            out[0] = fallbackLat
            out[1] = fallbackLon
            out[2] = 0.0
            return
        }
        val dt = ((nowMs - fix.atMs) / 1000.0).coerceIn(0.0, MAX_EXTRAPOLATE_S)
        if (dt <= 0.0) {
            out[0] = fallbackLat
            out[1] = fallbackLon
            out[2] = 0.0
            return
        }
        val x = fix.xKm + fix.vxKms * dt
        val y = fix.yKm + fix.vyKms * dt
        val z = fix.zKm + fix.vzKms * dt
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) {
            out[0] = fallbackLat
            out[1] = fallbackLon
            out[2] = 0.0
            return
        }
        OrbitMath.ecefToGeodeticInto(x, y, z, out)
        if (!out[0].isFinite() || !out[1].isFinite()) {
            out[0] = fallbackLat
            out[1] = fallbackLon
            out[2] = 0.0
        }
    }
}
