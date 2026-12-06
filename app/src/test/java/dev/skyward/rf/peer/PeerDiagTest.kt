package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What a link's readout says.
 *
 * The card had no way to tell a peer with nothing to offer from a direction that is dead, because
 * `sent` and `received` were phone-wide counters and the subscription and MTU lived only inside the
 * link. These pin the mapping: each link reports its own traffic, and a central does not claim a
 * subscription it never needed.
 */
class PeerDiagTest {

    private fun sweep() = PeerProtocol.Message(
        kind = PeerProtocol.KIND_SKY,
        id = "abc123",
        name = "Pixel",
        at = 1_700_000_000_000L,
        wifi = listOf(PeerProtocol.Ap("aa:bb:cc:dd:ee:01", "Net", -51, 6)),
    )

    @Test
    fun `a peripheral reports its traffic and a subscription the far end has not taken`() {
        val link = PeerLink("aa:bb:cc:dd:ee:ff", central = false).apply {
            name = "Pixel"
            mtu = 185
        }
        // One message fully out, two heard coming back: the asymmetry the card exists to show.
        // Every frame of it, because a message counts as sent when its last chunk leaves.
        link.offer(sweep())
        while (link.take() != null) Unit
        link.accepted()
        link.noteHeard()
        link.noteHeard()

        val diag = PeerDiag.of(link)
        assertEquals("Pixel", diag.name)
        assertEquals("this phone answers on the link it did not dial", false, diag.central)
        assertEquals(1, diag.sent)
        assertEquals(2, diag.heard)
        assertEquals("a mute link shows itself here", false, diag.subscribed)
        assertEquals(185, diag.mtu)
    }

    @Test
    fun `a subscriber shows the subscription as taken`() {
        val link = PeerLink("aa:bb:cc:dd:ee:ff", central = false).apply { subscribed = true }
        assertEquals(true, PeerDiag.of(link).subscribed)
    }

    @Test
    fun `a central does not claim a subscription it never needed`() {
        val link = PeerLink("aa:bb:cc:dd:ee:ff", central = true).apply { subscribed = true }
        // Its own hearing is what `heard` counts; the descriptor it wrote is the other end's fact.
        assertNull(PeerDiag.of(link).subscribed)
        assertEquals(true, PeerDiag.of(link).central)
    }

    @Test
    fun `a link with no name is named by its address`() {
        val link = PeerLink("aa:bb:cc:dd:ee:ff", central = true)
        assertEquals("aa:bb:cc:dd:ee:ff", PeerDiag.of(link).name)
    }
}
