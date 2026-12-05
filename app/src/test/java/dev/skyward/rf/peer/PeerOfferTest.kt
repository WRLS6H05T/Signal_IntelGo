package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What one snapshot offers of an intel table.
 *
 * Intel is offered onward so that a chain of three carries the first device's catches to the
 * third. That was own-first concatenation, so a device with a full table of its own spent every
 * slot on it: the tablet the desk is linked to offered nothing it had been told, and the phone's
 * intel stopped one hop out while the link looked healthy.
 */
class PeerOfferTest {

    private fun entity(id: String) = PeerProtocol.Entity(
        layer = "Satellite",
        id = id,
        name = "SAT-$id",
        lat = 1.5,
        lon = 2.5,
    )

    @Test
    fun `a busy own table cannot starve what the device was shared`() {
        val own = (1..20).map { entity("own$it") }
        val shared = (1..3).map { entity("shared$it") }

        val sample = PeerOffer.sample(own, shared, limit = 8)

        assertEquals(8, sample.size)
        assertEquals(
            "every shared entity reaches the next device",
            3,
            sample.count { it.id.startsWith("shared") },
        )
        assertEquals("and its own table still fills the rest", 5, sample.count { it.id.startsWith("own") })
    }

    @Test
    fun `an entity held twice is offered once`() {
        val same = entity("same")
        val sample = PeerOffer.sample(
            own = listOf(same, entity("own2")),
            shared = listOf(same.copy(name = "echo"), entity("shared3")),
            limit = 8,
        )

        assertEquals(3, sample.size)
        assertEquals(1, sample.count { it.id == "same" })
        assertEquals("the row kept is this device's own", "SAT-same", sample.first { it.id == "same" }.name)
    }

    @Test
    fun `the limit is honoured and an empty table offers nothing`() {
        assertTrue(PeerOffer.sample(emptyList(), emptyList(), limit = 8).isEmpty())
        assertTrue(PeerOffer.sample(listOf(entity("a")), listOf(entity("b")), limit = 0).isEmpty())
        assertEquals(
            2,
            PeerOffer.sample((1..5).map { entity("a$it") }, (1..5).map { entity("b$it") }, limit = 2).size,
        )
    }
}
