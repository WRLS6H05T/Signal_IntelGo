package dev.skyward.rf.ui

import dev.skyward.rf.core.Layer
import dev.skyward.rf.peer.PeerProtocol
import dev.skyward.rf.sky.AirspaceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shared peer catches on the map.
 *
 * A moving catch stores the spot where the other phone heard it, not where the object is now.
 * Plotting those stored spots put a pile of stale satellite and aircraft marks around one place.
 */
class PeerMarkerTest {

    private fun entity(layer: String, id: String) = PeerProtocol.Entity(
        layer = layer,
        id = id,
        name = "$layer $id",
        lat = 34.73,
        lon = -86.58,
    )

    private fun markers(entities: List<PeerProtocol.Entity>): List<MapMarker> = buildMarkers(
        sky = AirspaceEngine.SkyState(),
        showSats = false,
        showAir = false,
        showDrones = false,
        showMesh = false,
        showCells = false,
        showEsp32 = false,
        showWatch = false,
        showCameras = false,
        showKiwi = false,
        showWrecks = false,
        showMedic = false,
        showTraffic = false,
        distanceUnit = "km",
        minScore = 0,
        peerEntities = entities,
    )

    @Test
    fun `moving peer catches are not placed on the map`() {
        val out = markers(
            listOf(
                entity("SATELLITE", "25544"),
                entity("AIRCRAFT", "a1b2c3"),
                entity("DRONE", "d4e5f6"),
            ),
        )

        assertTrue("stale moving catches must not draw markers", out.isEmpty())
    }

    @Test
    fun `fixed peer catches still draw in their own layer as the peer's`() {
        val out = markers(
            listOf(
                entity("SATELLITE", "25544"),
                entity("MESH", "!node"),
                entity("WATCH", "cam-1"),
            ),
        )

        assertEquals(listOf(Layer.MESH, Layer.WATCH), out.map { it.layer })
        assertTrue(out.all { it.peer })
        assertTrue(out.all { it.subtitle == "shared by the linked phone" })
    }
}
