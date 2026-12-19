package dev.skyward.rf.ui

import dev.skyward.rf.core.IncidentKind
import dev.skyward.rf.core.IncidentView
import dev.skyward.rf.core.Layer
import dev.skyward.rf.core.TrafficKind
import dev.skyward.rf.sky.AirspaceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live dispatch layers on the map.
 *
 * A wreck and a medical call are the only two layers here that are about a street right now
 * rather than about a radio, and they share one table. What matters is that each switch draws
 * its own half, that a collision with an ambulance on it is drawn once rather than twice, and
 * that neither is ever hidden by the weak-dot filter.
 */
class IncidentMarkerTest {

    private fun call(
        id: String,
        kind: IncidentKind,
        medical: Boolean = false,
        lat: Double = 34.05,
        lon: Double = -118.24,
        trafficKind: TrafficKind = TrafficKind.SLOWDOWN,
    ) = IncidentView(
        id = id,
        kind = kind,
        trafficKind = trafficKind,
        lat = lat,
        lon = lon,
        type = when {
            kind == IncidentKind.WRECK && medical -> "1179-Trfc Collision-1141 Enrt"
            kind == IncidentKind.WRECK -> "1182-Trfc Collision-No Inj"
            kind == IncidentKind.TRAFFIC -> "Jam"
            else -> "Aid Response"
        },
        place = "NB 110 TORRANCE #1 LN",
        agency = "Central Los Angeles CHP",
        at = 1_800_000_000_000L,
        detail = "[6] UNK IF VEH IS DRIVEABLE",
        units = 3,
        medical = medical,
        source = "CHP",
        distanceKm = 4.2,
    )

    private fun markers(
        incidents: List<IncidentView>,
        showWrecks: Boolean = true,
        showMedic: Boolean = true,
        showTraffic: Boolean = true,
        minScore: Int = 0,
    ): List<MapMarker> = buildMarkers(
        sky = AirspaceEngine.SkyState(incidents = incidents),
        showSats = false,
        showAir = false,
        showDrones = false,
        showMesh = false,
        showCells = false,
        showEsp32 = false,
        showWatch = false,
        showCameras = false,
        showKiwi = false,
        showWrecks = showWrecks,
        showMedic = showMedic,
        showTraffic = showTraffic,
        distanceUnit = "km",
        minScore = minScore,
    )

    @Test
    fun `a wreck and a medical call are drawn as their own layers`() {
        val out = markers(
            listOf(
                call("w", IncidentKind.WRECK),
                call("m", IncidentKind.MEDIC, medical = true, lat = 34.06),
            ),
        )

        assertEquals(2, out.size)
        assertEquals(Layer.WRECK, out.first { it.incident?.id == "w" }.layer)
        assertEquals(Layer.MEDIC, out.first { it.incident?.id == "m" }.layer)
    }

    @Test
    fun `switching a dispatch layer off removes only its own calls`() {
        val calls = listOf(
            call("w", IncidentKind.WRECK),
            call("m", IncidentKind.MEDIC, medical = true, lat = 34.06),
        )

        assertEquals(listOf("w"), markers(calls, showMedic = false).map { it.incident?.id })
        assertEquals(listOf("m"), markers(calls, showWrecks = false).map { it.incident?.id })
        assertTrue(markers(calls, showWrecks = false, showMedic = false).isEmpty())
    }

    @Test
    fun `a collision with an ambulance is drawn once, as a wreck when that layer is on`() {
        val both = listOf(call("c", IncidentKind.WRECK, medical = true))

        val onBoth = markers(both)
        assertEquals(1, onBoth.size)
        assertEquals(Layer.WRECK, onBoth[0].layer)

        // Wreck layer off: the same call is still a medical response, so it stays on the map
        // as the medical layer rather than vanishing from both.
        val medicalOnly = markers(both, showWrecks = false)
        assertEquals(1, medicalOnly.size)
        assertEquals(Layer.MEDIC, medicalOnly[0].layer)
    }

    @Test
    fun `a call carries the centre's own words and never a logged number`() {
        val out = markers(listOf(call("w", IncidentKind.WRECK, medical = true)))

        val lines = out[0].lines.toMap()
        assertEquals("CHP", lines["Source"])
        assertEquals("1179-Trfc Collision-1141 Enrt", lines["Type"])
        assertEquals("NB 110 TORRANCE #1 LN", lines["Location"])
        assertEquals("Central Los Angeles CHP", lines["Agency"])
        assertEquals("requested", lines["Ambulance"])
        assertEquals("3", lines["Units"])
        assertEquals("wreck · live dispatch", out[0].subtitle)
        assertTrue(out[0].logged.not())
    }

    @Test
    fun `a road condition is drawn as traffic and never as a crash`() {
        val jam = listOf(call("j", IncidentKind.TRAFFIC))

        val onTraffic = markers(jam)
        assertEquals(1, onTraffic.size)
        assertEquals(Layer.TRAFFIC, onTraffic[0].layer)
        assertEquals("traffic · live road report", onTraffic[0].subtitle)

        // Wrecks and medical calls being on must not claim it.
        assertEquals(Layer.TRAFFIC, markers(jam, showWrecks = true, showMedic = true)[0].layer)
        // And the traffic switch being off takes it away from every other layer too.
        assertTrue(markers(jam, showTraffic = false).isEmpty())
    }

    @Test
    fun `a road report carries no dispatch facts it does not have`() {
        val lines = markers(listOf(call("j", IncidentKind.TRAFFIC)))[0].lines.toMap()

        assertEquals("Jam", lines["Type"])
        assertEquals("CHP", lines["Source"])
        // Units and the ambulance line are dispatch facts; a jam has neither of them.
        assertTrue(!lines.containsKey("Units"))
        assertTrue(!lines.containsKey("Ambulance"))
    }

    @Test
    fun `each road report keeps its kind for its own glyph`() {
        val calls = listOf(
            call("slow", IncidentKind.TRAFFIC, lat = 34.05),
            call("closed", IncidentKind.TRAFFIC, lat = 34.06, trafficKind = TrafficKind.ROAD_CLOSED),
            call("works", IncidentKind.TRAFFIC, lat = 34.07, trafficKind = TrafficKind.CONSTRUCTION),
        )

        val out = markers(calls).associateBy { it.incident?.id }
        assertEquals(TrafficKind.SLOWDOWN, out.getValue("slow").incident?.trafficKind)
        assertEquals(TrafficKind.ROAD_CLOSED, out.getValue("closed").incident?.trafficKind)
        assertEquals(TrafficKind.CONSTRUCTION, out.getValue("works").incident?.trafficKind)
        assertEquals(Layer.TRAFFIC, out.getValue("slow").layer)
        assertEquals(Layer.TRAFFIC, out.getValue("closed").layer)
        assertEquals(Layer.TRAFFIC, out.getValue("works").layer)
    }

    @Test
    fun `a call is never dropped as a weak dot`() {
        // There is no radio behind a dispatch pin, so there is no score for the filter to read.
        val out = markers(listOf(call("w", IncidentKind.WRECK)), minScore = 20)

        assertEquals(1, out.size)
    }
}
