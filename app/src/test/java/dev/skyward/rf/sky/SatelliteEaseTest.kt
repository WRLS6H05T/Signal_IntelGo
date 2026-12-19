package dev.skyward.rf.sky

import dev.skyward.rf.core.SatFix
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A new satellite tick must not jump: the gap between the spot carried forward from the old
 * tick and the new fix slides closed over the ease, while the satellite keeps moving along
 * its new velocity.
 */
class SatelliteEaseTest {

    private val t0 = 1_700_000_000_000L

    private fun fixAt(lat: Double, lon: Double, at: Long, vz: Double = 7.5): SatFix {
        val ecef = OrbitMath.geodeticToEcef(lat, lon, 500.0)
        return SatFix(ecef[0], ecef[1], ecef[2], 0.0, 0.0, vz, at)
    }

    @Test
    fun `a new fix slides from the drawn spot to the predicted one`() {
        val ease = SatelliteEase(easeMs = 1_000)
        val first = fixAt(0.0, 0.0, t0)
        ease.onUpdate("25544", first, 0.0, 0.0, t0)

        val t1 = t0 + 5_000L
        val carried = SatelliteMotion.position(first, 0.0, 0.0, t1)
        val newLat = carried.lat + 0.2
        val newLon = carried.lon + 0.1
        val corrected = fixAt(newLat, newLon, t1)

        ease.onUpdate("25544", corrected, newLat, newLon, t1)

        val newAtUpdate = SatelliteMotion.position(corrected, newLat, newLon, t1)
        val atUpdate = ease.position("25544", newLat, newLon, corrected, t1)
        assertEquals("update does not jump", carried.lat, atUpdate.lat, 1e-9)
        assertEquals("update does not jump", carried.lon, atUpdate.lon, 1e-9)

        val tMid = t1 + 500L
        val newAtMid = SatelliteMotion.position(corrected, newLat, newLon, tMid)
        val mid = ease.position("25544", newLat, newLon, corrected, tMid)
        assertEquals(newAtMid.lat + (carried.lat - newAtUpdate.lat) * 0.5, mid.lat, 1e-9)
        assertEquals(newAtMid.lon + (carried.lon - newAtUpdate.lon) * 0.5, mid.lon, 1e-9)

        val tEnd = t1 + 1_000L
        val expected = SatelliteMotion.position(corrected, newLat, newLon, tEnd)
        val end = ease.position("25544", newLat, newLon, corrected, tEnd)
        assertEquals(expected.lat, end.lat, 1e-9)
        assertEquals(expected.lon, end.lon, 1e-9)
    }

    @Test
    fun `a second tick mid slide starts from the drawn spot`() {
        val ease = SatelliteEase(easeMs = 1_000)
        val first = fixAt(0.0, 0.0, t0)
        ease.onUpdate("25544", first, 0.0, 0.0, t0)

        val t1 = t0 + 5_000L
        val carried = SatelliteMotion.position(first, 0.0, 0.0, t1)
        val second = fixAt(carried.lat + 0.2, carried.lon, t1)
        ease.onUpdate("25544", second, carried.lat + 0.2, carried.lon, t1)

        val t2 = t1 + 600L
        val onScreen = ease.position("25544", carried.lat + 0.2, carried.lon, second, t2)
        val thirdLat = onScreen.lat + 0.05
        val third = fixAt(thirdLat, carried.lon, t2)
        ease.onUpdate("25544", third, thirdLat, carried.lon, t2)

        val after = ease.position("25544", thirdLat, carried.lon, third, t2)
        assertEquals("the next slide starts at what was on screen", onScreen.lat, after.lat, 1e-9)
        assertEquals(onScreen.lon, after.lon, 1e-9)
    }

    @Test
    fun `the same fix again does not restart a slide`() {
        val ease = SatelliteEase(easeMs = 1_000)
        val first = fixAt(0.0, 0.0, t0)
        ease.onUpdate("25544", first, 0.0, 0.0, t0)
        val t1 = t0 + 5_000L
        val carried = SatelliteMotion.position(first, 0.0, 0.0, t1)
        val second = fixAt(carried.lat + 0.2, carried.lon, t1)
        ease.onUpdate("25544", second, carried.lat + 0.2, carried.lon, t1)
        ease.onUpdate("25544", second, carried.lat + 0.2, carried.lon, t1)
        val tEnd = t1 + 1_000L
        val expected = SatelliteMotion.position(second, carried.lat + 0.2, carried.lon, tEnd)
        val end = ease.position("25544", carried.lat + 0.2, carried.lon, second, tEnd)
        assertEquals(expected.lat, end.lat, 1e-9)
        assertEquals(expected.lon, end.lon, 1e-9)
    }

    @Test
    fun `retain drops satellites that left the map`() {
        val ease = SatelliteEase(easeMs = 1_000)
        val first = fixAt(0.0, 0.0, t0)
        ease.onUpdate("25544", first, 0.0, 0.0, t0)
        val t1 = t0 + 5_000L
        val carried = SatelliteMotion.position(first, 0.0, 0.0, t1)
        val second = fixAt(carried.lat + 0.2, carried.lon, t1)
        ease.onUpdate("25544", second, carried.lat + 0.2, carried.lon, t1)
        ease.retain(emptySet())
        val atUpdate = ease.position("25544", carried.lat + 0.2, carried.lon, second, t1)
        val expected = SatelliteMotion.position(second, carried.lat + 0.2, carried.lon, t1)
        assertEquals(expected.lat, atUpdate.lat, 1e-9)
    }
}
