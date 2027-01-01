package dev.skyward.rf.csi

import dev.skyward.rf.core.LatLon
import dev.skyward.rf.scan.Esp32Console
import dev.skyward.rf.urban.Building
import dev.skyward.rf.urban.FloorPlanBuilder
import dev.skyward.rf.urban.LocalFrame
import dev.skyward.rf.urban.UrbanSim
import dev.skyward.rf.urban.Vec2
import dev.skyward.rf.urban.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class CsiTest {

    // ---- serial line parsing ----------------------------------------------------------

    @Test
    fun `a CSI line is parsed into amplitudes and phases`() {
        val amps = FloatArray(8) { (10 + it * 5).toFloat() }
        val phases = FloatArray(8) { -1.0f + it * 0.25f }
        val line = CsiParser.formatLine(
            "aa:bb:cc:dd:ee:ff", 6, -52, 12.5f, 3.25f, amps, phases,
        )
        assertTrue(CsiParser.isCsiLine(line))
        val frame = CsiParser.parseLine(line)
        assertNotNull(frame)
        frame!!
        assertEquals("AA:BB:CC:DD:EE:FF", frame.bssid)
        assertEquals(6, frame.channel)
        assertEquals(-52, frame.rssi)
        assertEquals(12.5f, frame.variance, 0.01f)
        assertEquals(3.25f, frame.dopplerHz, 0.01f)
        assertEquals(8, frame.amplitudes.size)
        for (i in 0 until 8) {
            // 8-bit quantisation: amplitude within 1 unit, phase within ~0.03 rad.
            assertEquals(amps[i], frame.amplitudes[i], 1.5f)
            assertEquals(phases[i], frame.phases[i], 0.03f)
        }
    }

    @Test
    fun `a CSI line does not pollute the AP and BLE sweep tables`() {
        val amps = FloatArray(4) { 50f }
        val phases = FloatArray(4) { 0f }
        val transcript = "APs found: 1\n" +
            "AP AA:BB:CC:DD:EE:01 RSSI -60 CH 6 SSID=Home\n" +
            CsiParser.formatLine("AA:BB:CC:DD:EE:02", 6, -50, 10f, 0f, amps, phases) + "\n"
        val sweep = Esp32Console.parseScan(transcript)
        assertEquals(1, sweep.aps.size)
        assertEquals(0, sweep.devices.size)
        assertEquals(1, sweep.csi.size)
        assertEquals("AA:BB:CC:DD:EE:02", sweep.csi[0].bssid)
        assertFalse(sweep.isEmpty)
    }

    @Test
    fun `a malformed CSI line is skipped`() {
        val frames = CsiParser.parse("CSI not-a-bssid 6 -50 1.0 0.0 AAAA\nCSI AA:BB:CC:DD:EE:FF 6 -50 1 0\n")
        assertTrue(frames.isEmpty())
    }

    // ---- phase sanitization and ToF ---------------------------------------------------

    @Test
    fun `sanitized phase removes a linear CFO and STO ramp`() {
        val slope = 0.4f
        val offset = 1.2f
        val phases = FloatArray(32) { i ->
            (((offset + slope * i + 0.15f * sin(i * 0.7)) + PI).toFloat() % (2f * PI.toFloat()) - PI.toFloat())
        }
        val clean = CsiSignal.sanitizePhase(phases)
        val residual = FloatArray(32) { (0.15 * sin(it * 0.7)).toFloat() }
        // The clean shape follows the residual, up to rounding of the wrapped input.
        for (i in 0 until 32) assertEquals(residual[i], clean[i], 0.08f)
        // No linear trend remains.
        val (_, fittedSlope) = CsiSignal.lineFit(DoubleArray(32) { clean[it].toDouble() })
        assertEquals(0.0, fittedSlope, 1e-3)
    }

    @Test
    fun `time of flight follows the phase slope`() {
        // A delay of 20 ns adds -2*pi*df*tau radians per 312.5 kHz subcarrier.
        val tauS = 20e-9
        val perSub = -2.0 * PI * CsiSignal.SUB_CARRIER_HZ * tauS
        val phases = FloatArray(32) { i -> ((0.3 + perSub * i + PI) % (2.0 * PI) - PI).toFloat() }
        val ns = CsiSignal.tofNs(phases)
        assertEquals(20.0, ns, 0.01)
        assertEquals(20e-9 * 299_792_458.0, CsiSignal.tofMeters(phases), 0.02)
    }

    @Test
    fun `temporal Doppler measures phase rotation`() {
        val prev = FloatArray(8) { 0.2f }
        val dt = 0.001
        // 100 Hz Doppler rotates by 2*pi*100*dt radians in dt.
        val delta = (2.0 * PI * 100.0 * dt).toFloat()
        val cur = FloatArray(8) { prev[it] + delta }
        assertEquals(100.0, CsiSignal.temporalDoppler(prev, cur, dt), 0.5)
    }

    @Test
    fun `amplitude variance grows with movement`() {
        val steady = CsiSignal.amplitudeVariance(FloatArray(16) { 80f })
        assertEquals(0.0, steady, 1e-6)
        val moving = CsiSignal.amplitudeVariance(FloatArray(16) { if (it % 2 == 0) 50f else 110f })
        assertTrue(moving > 100.0)
        val across = CsiSignal.temporalVariance(
            listOf(FloatArray(4) { 80f }, FloatArray(4) { 100f }, FloatArray(4) { 60f }),
        )
        assertTrue("temporal $across", across > 0.0)
    }

    // ---- ESPRIT AoA -------------------------------------------------------------------

    @Test
    fun `ESPRIT finds the angle of a synthetic four-antenna signal`() {
        val trueDeg = 25.0
        val lambda = CsiSignal.SPEED_OF_LIGHT / (2412e6)
        val d = lambda / 2.0
        val phaseStep = 2.0 * PI * d * sin(Math.toRadians(trueDeg)) / lambda
        val m = 4
        val snapshots = (0 until 6).map { k ->
            Array(m) { i ->
                val phase = phaseStep * i + k * 0.2
                CsiComplex(cos(phase), sin(phase))
            }
        }
        val est = CsiSignal.espritAoaDeg(snapshots, CsiSignal.ANTENNA_SPACING_M, 2412.0)
        assertNotNull(est)
        assertEquals(trueDeg, est!!, 1.5)
    }

    @Test
    fun `ESPRIT returns nothing for a single antenna`() {
        val snap = listOf(arrayOf(CsiComplex(1.0, 0.0)))
        assertNull(CsiSignal.espritAoaDeg(snap))
    }

    // ---- tracker ----------------------------------------------------------------------

    @Test
    fun `tracker flags motion and keeps presence above the noise floor`() {
        val tracker = CsiTracker()
        val n = 8
        val base = System.currentTimeMillis()
        val frames = ArrayList<CsiFrame>()
        for (k in 0 until 6) {
            val amps = FloatArray(n) { i -> (60 + k * (if (i == 0) 25 else 6)).toFloat() }
            val phases = FloatArray(n) { i -> (i * 0.1).toFloat() }
            frames.add(
                CsiFrame(
                    bssid = "AA:BB:CC:DD:EE:01",
                    channel = 6,
                    rssi = -50,
                    variance = 20f,
                    dopplerHz = if (k == 5) 15f else 1f,
                    amplitudes = amps,
                    phases = phases,
                    atMs = base + k * 200,
                ),
            )
        }
        tracker.ingest(frames, base + 2000)
        val links = tracker.links.value
        assertEquals(1, links.size)
        val l = links[0]
        assertTrue("variance ${l.variance}", l.variance > CsiTracker.MOTION_VARIANCE)
        assertTrue(l.motion)
        assertTrue(l.presence > 0f)
        assertEquals(6, l.frames)
        assertNotNull(l.tofMeters)
        // Single antenna feed: no angle of arrival.
        assertNull(l.aoaDeg)
    }

    @Test
    fun `tracker computes AoA when two antenna feeds exist and prunes stale links`() {
        val tracker = CsiTracker()
        val lambda = CsiSignal.SPEED_OF_LIGHT / (2412e6)
        val phaseStep = 2.0 * PI * (lambda / 2.0) * sin(Math.toRadians(10.0)) / lambda
        val n = 8
        val amps = FloatArray(n) { 80f }
        val frames = listOf(
            CsiFrame("AA:BB:CC:DD:EE:FF", 6, -55, 1f, 0f, amps, FloatArray(n) { 0f }, antenna = 0, atMs = 1000),
            CsiFrame("AA:BB:CC:DD:EE:FF", 6, -55, 1f, 0f, amps, FloatArray(n) { i -> (phaseStep + 0f * i).toFloat() }, antenna = 1, atMs = 1000),
        )
        tracker.ingest(frames, 1000)
        val l = tracker.links.value.first()
        assertNotNull(l.aoaDeg)
        assertEquals(10.0f, l.aoaDeg!!, 2.0f)
        // 40 seconds later, the link is stale and gone.
        tracker.ingest(emptyList(), 41_000)
        assertTrue(tracker.links.value.isEmpty())
    }

    // ---- environment map ---------------------------------------------------------------

    @Test
    fun `CSI environment keeps ToF range and angle and estimates a range without ToF`() {
        val links = listOf(
            CsiTracker.Link(
                "AA:BB:CC:DD:EE:01", 6, -55, 12f, 1f, false, 0.4f,
                tofMeters = 18f, aoaDeg = 30f, frames = 6, lastSeenMs = 1000L,
            ),
            CsiTracker.Link(
                "AA:BB:CC:DD:EE:02", 11, -60, 4f, 0f, false, 0.1f,
                tofMeters = null, aoaDeg = null, frames = 3, lastSeenMs = 1000L,
            ),
        )
        val echoes = CsiEnvironment.echoes(links)
        assertEquals(2, echoes.size)
        assertEquals(18f, echoes[0].rangeM, 0.01f)
        assertTrue(echoes[0].fromTof)
        assertEquals(30f, echoes[0].bearingDeg!!, 0.01f)
        assertEquals("AA:BB:CC:DD:EE:02", echoes[1].bssid)
        assertFalse(echoes[1].fromTof)
        assertNull(echoes[1].bearingDeg)
        assertEquals(CsiEnvironment.estimateRangeM(-60), echoes[1].rangeM, 0.01f)
        assertTrue(CsiEnvironment.estimateRangeM(-50) < CsiEnvironment.estimateRangeM(-70))
        assertEquals(CsiEnvironment.MAX_RANGE_M, CsiEnvironment.estimateRangeM(-120), 0.01f)
    }

    // ---- urban mapping: Fresnel, multipath and rooms ----------------------------------

    private fun officePlan() = FloorPlanBuilder.build(
        run {
            val frame = LocalFrame(51.5, -0.1)
            val corners = listOf(Vec2(-20f, -7f), Vec2(20f, -7f), Vec2(20f, 7f), Vec2(-20f, 7f))
            Building(
                "way/1", corners.map { frame.toLatLon(it) }, 4, 12.8, "levels x 3.2 m",
                "flat", "office", "Hall", 0.0, 20.0, LatLon(51.5, -0.1), 560.0,
            )
        },
    )

    @Test
    fun `Fresnel radius follows the standard formula and peaks at the midpoint`() {
        val mid = UrbanSim.fresnelRadiusM(10.0, 10.0)
        val lambda = 299_792_458.0 / 2400e6
        assertEquals(kotlin.math.sqrt(lambda * 5.0), mid, 1e-6)
        assertTrue(UrbanSim.fresnelRadiusM(1.0, 19.0) < mid)
        val rings = UrbanSim.fresnelRings(Vec3(0f, 0f, 1.7f), Vec3(40f, 0f, 1.7f))
        assertEquals(3, rings.size)
        assertEquals(20, rings[0].size)
    }

    @Test
    fun `Fresnel obstruction counts walls that cut the zone`() {
        val tx = Vec3(0f, 0f, 1.7f)
        val rx = Vec3(20f, 0f, 1.7f)
        val walls = listOf(
            dev.skyward.rf.urban.Wall3D(Vec2(10f, -8f), Vec2(10f, 8f), 0f, 12f, "way/1"),
        )
        val info = UrbanSim.fresnelInfo(tx, rx, walls)
        assertEquals(1f, info.blockedFraction, 0.001f)
        val above = listOf(
            dev.skyward.rf.urban.Wall3D(Vec2(10f, -8f), Vec2(10f, 8f), 20f, 30f, "way/1"),
        )
        assertEquals(0f, UrbanSim.fresnelInfo(tx, rx, above).blockedFraction, 0.001f)
    }

    @Test
    fun `multipath includes the direct ray and a wall reflection`() {
        val plan = officePlan()
        val tx = plan.rooms.first().centroid
        val rx = plan.exits.last()
        val rays = UrbanSim.multipath(plan, tx, rx, maxRays = 6)
        assertTrue(rays.isNotEmpty())
        assertTrue(rays.first().direct)
        assertEquals(2, rays.first().points.size)
        assertTrue(rays.all { it.lengthM > 0f && it.lossDb > 0.0 })
        // Any reflection has three points and a bounce point on a wall.
        val reflected = rays.filter { !it.direct }
        for (r in reflected) {
            assertEquals(3, r.points.size)
            assertTrue(r.lengthM >= r.points[0].distanceTo(r.points[2]) - 0.01f)
        }
    }

    @Test
    fun `rooms on a link are the rooms the TX-RX line crosses`() {
        val plan = officePlan()
        val tx = plan.rooms.first().centroid
        val firstRoom = plan.rooms.first()
        assertTrue(UrbanSim.roomsOnLink(plan, firstRoom.centroid, firstRoom.centroid).contains(firstRoom.id))
        assertTrue(UrbanSim.roomsOnLink(plan, tx, tx) is List<Int>)
        val rx = plan.exits.last()
        val crossed = UrbanSim.roomsOnLink(plan, tx, rx)
        assertTrue(crossed.isNotEmpty())
        assertTrue(UrbanSim.csiHeat(200f) > UrbanSim.csiHeat(4f))
    }
}
