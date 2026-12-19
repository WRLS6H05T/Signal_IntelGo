package dev.skyward.rf.sky

import dev.skyward.rf.core.SatFix
import dev.skyward.rf.core.SatView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Satellites move on every frame between element-set ticks, carried along the ECEF velocity
 * from the last propagation instead of waiting for the next one.
 */
class SatelliteMotionTest {

    private val t0 = 1_700_000_000_000L

    private fun fixAt(lat: Double, lon: Double, at: Long = t0): SatFix {
        val ecef = OrbitMath.geodeticToEcef(lat, lon, 500.0)
        return SatFix(ecef[0], ecef[1], ecef[2], 0.0, 0.0, 7.5, at)
    }

    private fun sat(fix: SatFix?) = SatView(
        noradId = "25544",
        name = "ISS (ZARYA)",
        lat = 0.0,
        lon = 0.0,
        altKm = 500.0,
        elevation = 45.0,
        azimuth = 0.0,
        rangeKm = 500.0,
        score = 50,
        fix = fix,
    )

    @Test
    fun `a satellite moves along its velocity between ticks`() {
        val fix = fixAt(0.0, 0.0)
        val moved = SatelliteMotion.position(sat(fix), t0 + 10_000L)
        val ecef = OrbitMath.geodeticToEcef(0.0, 0.0, 500.0)
        val expected = OrbitMath.ecefToGeodetic(ecef[0], ecef[1], ecef[2] + 75.0)

        assertEquals("northward motion", expected[0], moved.lat, 1e-6)
        assertEquals("on the same meridian", expected[1], moved.lon, 1e-6)
        assertTrue("it moved north of the equator", moved.lat > 0.5)
    }

    @Test
    fun `a satellite with no fix stays at its tick position`() {
        val p = SatelliteMotion.position(sat(null), t0 + 10_000L)
        assertEquals(0.0, p.lat, 0.0)
        assertEquals(0.0, p.lon, 0.0)
    }

    @Test
    fun `a satellite with a bad fix falls back to the tick position`() {
        val bad = SatFix(Double.NaN, 0.0, 0.0, 0.0, 0.0, 7.5, t0)
        val p = SatelliteMotion.position(bad, 12.5, -34.5, t0 + 5_000L)
        assertEquals(12.5, p.lat, 0.0)
        assertEquals(-34.5, p.lon, 0.0)
    }

    @Test
    fun `extrapolation stops at the cap`() {
        val fix = fixAt(0.0, 0.0)
        val atCap = SatelliteMotion.position(fix, 0.0, 0.0, t0 + (SatelliteMotion.MAX_EXTRAPOLATE_S * 1000).toLong())
        val muchLater = SatelliteMotion.position(fix, 0.0, 0.0, t0 + 600_000L)
        assertEquals(atCap.lat, muchLater.lat, 1e-12)
        assertEquals(atCap.lon, muchLater.lon, 1e-12)
    }
}
