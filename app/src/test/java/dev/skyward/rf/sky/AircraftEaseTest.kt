package dev.skyward.rf.sky

import dev.skyward.rf.core.AircraftView
import dev.skyward.rf.core.Geo
import dev.skyward.rf.core.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A new plane update slides from the old drawn spot to the new one instead of jumping. */
class AircraftEaseTest {

    private fun plane(
        lat: Double,
        lon: Double,
        track: Double = 90.0,
        kt: Double = 360.0,
        seenAt: Long,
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
    fun `a corrected fix starts where the plane was drawn and slides to the new spot`() {
        val ease = AircraftEase(easeMs = 1_000)
        val t0 = 1_000_000L
        val first = plane(lat = 34.0, lon = -86.0, seenAt = t0)
        ease.onUpdate(listOf(first), t0)
        val shown0 = ease.position(first, t0)
        assertEquals(34.0, shown0.lat, 0.0)
        assertEquals(-86.0, shown0.lon, 0.0)

        // Ten seconds later the plane has flown east; the new report is 3 km south of the
        // prediction - a correction that must not snap.
        val t1 = t0 + 10_000L
        val predicted = AircraftMotion.position(first, t1)
        val moved = Geo.distanceM(predicted.lat, predicted.lon, predicted.lat - 0.027, predicted.lon)
        assertTrue(moved > 2_900.0)
        val corrected = plane(lat = predicted.lat - 0.027, lon = predicted.lon, seenAt = t1)
        ease.onUpdate(listOf(corrected), t1)

        // At the moment of the update the plane is still exactly where it was drawn.
        val atUpdate = ease.position(corrected, t1)
        assertEquals(predicted.lat, atUpdate.lat, 1e-9)
        assertEquals(predicted.lon, atUpdate.lon, 1e-9)

        // Halfway through the ease the gap is half closed (smoothstep at 0.5).
        val newAtUpdate = AircraftMotion.position(corrected, t1)
        val newAtMid = AircraftMotion.position(corrected, t1 + 500)
        val mid = ease.position(corrected, t1 + 500)
        val expectedLat = newAtMid.lat + (predicted.lat - newAtUpdate.lat) * 0.5
        assertEquals(expectedLat, mid.lat, 1e-9)

        // At the end of the ease the plane is exactly on the new track.
        val newAtEnd = AircraftMotion.position(corrected, t1 + 1_000)
        val end = ease.position(corrected, t1 + 1_000)
        assertEquals(newAtEnd.lat, end.lat, 1e-12)
        assertEquals(newAtEnd.lon, end.lon, 1e-12)
    }

    @Test
    fun `a turn slides the heading instead of snapping`() {
        val ease = AircraftEase(easeMs = 1_000)
        val t0 = 2_000_000L
        val east = plane(lat = 34.0, lon = -86.0, track = 90.0, seenAt = t0)
        ease.onUpdate(listOf(east), t0)
        val t1 = t0 + 5_000L
        val north = east.copy(lat = 34.05, lon = -85.99, trackDeg = 180.0, seenAtMs = t1)
        ease.onUpdate(listOf(north), t1)

        assertEquals(90.0, ease.headingDeg(north, t1), 1e-9)
        assertEquals(135.0, ease.headingDeg(north, t1 + 500), 1e-9)
        assertEquals(180.0, ease.headingDeg(north, t1 + 1_000), 1e-9)
    }

    @Test
    fun `a second update during a slide starts from the position on screen`() {
        val ease = AircraftEase(easeMs = 1_000)
        val t0 = 3_000_000L
        val first = plane(lat = 34.0, lon = -86.0, seenAt = t0)
        ease.onUpdate(listOf(first), t0)

        val t1 = t0 + 10_000L
        val predicted = AircraftMotion.position(first, t1)
        val update1 = plane(lat = predicted.lat - 0.02, lon = predicted.lon, seenAt = t1)
        ease.onUpdate(listOf(update1), t1)

        // Another correction arrives 300 ms in, while the first slide is still running.
        val t2 = t1 + 300L
        val onScreen = ease.position(update1, t2)
        val predicted2 = AircraftMotion.position(update1, t2)
        val update2 = plane(lat = predicted2.lat + 0.01, lon = predicted2.lon, seenAt = t2)
        ease.onUpdate(listOf(update2), t2)

        val after = ease.position(update2, t2)
        assertEquals(onScreen.lat, after.lat, 1e-9)
        assertEquals(onScreen.lon, after.lon, 1e-9)

        val end = ease.position(update2, t2 + 1_000)
        val expected = AircraftMotion.position(update2, t2 + 1_000)
        assertEquals(expected.lat, end.lat, 1e-12)
        assertEquals(expected.lon, end.lon, 1e-12)
    }

    @Test
    fun `the same list again does not restart the slide`() {
        val ease = AircraftEase(easeMs = 1_000)
        val t0 = 4_000_000L
        val first = plane(lat = 34.0, lon = -86.0, seenAt = t0)
        ease.onUpdate(listOf(first), t0)
        val t1 = t0 + 10_000L
        val predicted = AircraftMotion.position(first, t1)
        val updated = listOf(plane(lat = predicted.lat - 0.02, lon = predicted.lon, seenAt = t1))
        ease.onUpdate(updated, t1)
        val mid = ease.position(updated.first(), t1 + 500)
        ease.onUpdate(updated, t1 + 600)
        val after = ease.position(updated.first(), t1 + 600)
        val expectedBase = AircraftMotion.position(updated.first(), t1 + 600)
        val prevBase = AircraftMotion.position(updated.first(), t1 + 500)
        // The offset kept shrinking; it did not jump back to the full old gap.
        val gapBefore = kotlin.math.abs(mid.lat - prevBase.lat)
        val gapAfter = kotlin.math.abs(after.lat - expectedBase.lat)
        assertTrue(gapAfter < gapBefore)
    }

    @Test
    fun `a new plane appears at its reported place`() {
        val ease = AircraftEase()
        val p = plane(lat = 35.0, lon = -85.0, seenAt = 5_000_000L)
        ease.onUpdate(listOf(p), 5_000_000L)
        val shown = ease.position(p, 5_000_000L)
        assertEquals(LatLon(35.0, -85.0), LatLon(shown.lat, shown.lon))
    }
}
