package dev.skyward.rf.peer

import dev.skyward.rf.core.FileStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * The rule that makes a share a share and not a sighting: what arrives is kept, and is still there
 * after the app that received it has been restarted.
 */
class PeerIntelTest {

    private fun store() = FileStore(Files.createTempDirectory("peer-intel").toFile())

    private fun entity(id: String, name: String = "SAT $id", lat: Double = 1.0): PeerProtocol.Entity =
        PeerProtocol.Entity(layer = "SATELLITE", id = id, name = name, lat = lat, lon = 2.0)

    @Test
    fun `a share is written down and read back by the next start`() {
        val store = store()
        val first = PeerIntel(store)
        first.merge(listOf(entity("25544"), entity("48274")), from = "friend's phone")
        assertTrue(first.isDirty())
        assertTrue(first.saveIfDirty())

        // A new process, the same folder: the intel is still held, which an in-memory table lost.
        val second = PeerIntel(store)
        assertEquals(2, second.count())
        assertEquals(listOf("25544", "48274"), second.all().map { it.id })
        assertFalse(second.isDirty())
    }

    @Test
    fun `the newest share is offered first`() {
        val intel = PeerIntel(store())
        intel.merge(listOf(entity("a")))
        intel.merge(listOf(entity("b")))
        assertEquals(listOf("b", "a"), intel.newestFirst().map { it.id })
    }

    @Test
    fun `the same entity shared again is one row, and not news`() {
        val intel = PeerIntel(store())
        intel.merge(listOf(entity("25544")))
        intel.saveIfDirty()

        // Both ends offer their table every few seconds, so an echo must not look like a change.
        intel.merge(listOf(entity("25544")))
        assertEquals(1, intel.count())
        assertFalse(intel.isDirty())

        // A moved position is a change, though: the entity is somewhere else now.
        intel.merge(listOf(entity("25544", name = "ISS", lat = 51.5)))
        assertTrue(intel.isDirty())
        assertEquals("ISS", intel.all().single().name)
    }

    @Test
    fun `the oldest goes when the table is full`() {
        val intel = PeerIntel(store(), keep = 2)
        intel.merge(listOf(entity("a"), entity("b"), entity("c")))
        assertEquals(listOf("b", "c"), intel.all().map { it.id })
    }

    @Test
    fun `an entity with no position is not intel`() {
        val intel = PeerIntel(store())
        intel.merge(
            listOf(
                entity("nan", lat = Double.NaN),
                PeerProtocol.Entity(layer = "SATELLITE", id = " ", name = "blank", lat = 1.0, lon = 2.0),
                entity("real"),
            ),
        )
        assertEquals(listOf("real"), intel.all().map { it.id })
    }
}
