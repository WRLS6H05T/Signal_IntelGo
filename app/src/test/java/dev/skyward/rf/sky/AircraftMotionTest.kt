package dev.skyward.rf.sky

import dev.skyward.rf.core.AircraftView
import dev.skyward.rf.core.Geo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Dead reckoning between ADS-B polls: the fix carries forward on heading and speed, and stops. */
class AircraftMotionTest {

    private fun plane(
        lat: Double = 34.0,
        lon: Double = -86.0,
        track: Double = 90.0,
        kt: Double = 360.0,
        seenAt: Long = 1_000_000L,
    ) = AircraftView(
        hex = "abc123",
        callSign = "TEST",
        reg = "N1",
        type = "B738",
        lat = lat,
        lon = lon,
        altFt = 30_000,
        groundSpeedKt = kt,
        trackDeg = track,
        verticalRateFpm = 0,
        squawk = "1200",
        category = "A3",
        distanceKm = 10.0,
        score = 40,
        seenAtMs = seenAt,
    )

    @Test
    fun `a fix moves east at 360 knots for ten seconds`() {
        val p = plane()
        val moved = AircraftMotion.position(p, 1_000_000L + 10_000L)
        assertEquals(34.0, moved.lat, 1e-5)
        assertTrue("must travel east", moved.lon > p.lon)
        // 360 kt is 185.2 m/s; ten seconds is 1.852 km along a parallel.
        val expectedM = 360.0 * (1852.0 / 3600.0) * 10.0
        val gotM = Geo.distanceM(p.lat, p.lon, moved.lat, moved.lon)
        assertEquals(expectedM, gotM, 2.0)
    }

    @Test
    fun `a northbound fix gains latitude and keeps its longitude`() {
        val p = plane(track = 0.0)
        val moved = AircraftMotion.position(p, 1_010_000L)
        assertTrue("must travel north", moved.lat > p.lat)
        assertEquals(p.lon, moved.lon, 1e-6)
    }

    @Test
    fun `a parked or timeless contact stays put`() {
        val parked = plane(kt = 0.0)
        assertEquals(parked.lat, AircraftMotion.position(parked, 1_020_000L).lat, 0.0)
        assertEquals(parked.lon, AircraftMotion.position(parked, 1_020_000L).lon, 0.0)

        val timeless = plane(seenAt = 0L)
        assertEquals(timeless.lon, AircraftMotion.position(timeless, 1_020_000L).lon, 0.0)

        val before = AircraftMotion.position(plane(), 999_000L)
        assertEquals(-86.0, before.lon, 0.0)
    }

    @Test
    fun `a bad heading leaves the fix untouched`() {
        val bad = plane(track = Double.NaN)
        val moved = AircraftMotion.position(bad, 1_010_000L)
        assertEquals(bad.lat, moved.lat, 0.0)
        assertEquals(bad.lon, moved.lon, 0.0)
    }

    @Test
    fun `extrapolation stops at the cap so a lost contact does not fly away`() {
        val p = plane()
        val atCap = AircraftMotion.position(p, p.seenAtMs + (AircraftMotion.MAX_EXTRAPOLATE_S * 1000).toLong())
        val muchLater = AircraftMotion.position(p, p.seenAtMs + 600_000L)
        assertEquals(atCap.lat, muchLater.lat, 0.0)
        assertEquals(atCap.lon, muchLater.lon, 0.0)
        assertTrue(abs(atCap.lon - p.lon) > 0.1)
    }
}
