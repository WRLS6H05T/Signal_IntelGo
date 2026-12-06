package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule behind the PEER card's two choices: two devices exchange their logged entities only
 * when both picked the same one.
 *
 * Before this, both ends shared their whole table on linking and never compared the setting, so a
 * phone set to "a friend" and one set to "my own devices" traded everything while each card said
 * it had not. The comparison is one pure function precisely so that case is pinned here.
 */
class PeerShareTest {

    @Test
    fun `two devices set the same way share their tables`() {
        assertTrue(PeerShare.matches(PeerProtocol.SHARE_OWN, PeerProtocol.SHARE_OWN))
        assertTrue(PeerShare.matches(PeerProtocol.SHARE_FRIEND, PeerProtocol.SHARE_FRIEND))
    }

    @Test
    fun `a friend and your own devices do not`() {
        assertFalse(PeerShare.matches(PeerProtocol.SHARE_OWN, PeerProtocol.SHARE_FRIEND))
        assertFalse(PeerShare.matches(PeerProtocol.SHARE_FRIEND, PeerProtocol.SHARE_OWN))
    }

    /**
     * The desk never announces a choice - it listens and shares nothing of its own - and an older
     * build predates the field. Treating either as a mismatch would stop intel dead on the two
     * links that worked before it existed.
     */
    @Test
    fun `a device that announces no choice agrees`() {
        assertTrue(PeerShare.matches(PeerProtocol.SHARE_OWN, ""))
        assertTrue(PeerShare.matches(PeerProtocol.SHARE_FRIEND, ""))
        assertTrue(PeerShare.matches("", PeerProtocol.SHARE_FRIEND))
    }

    @Test
    fun `the choice travels with the message`() {
        val back = PeerProtocol.decode(
            PeerProtocol.encode(
                PeerProtocol.Message(kind = PeerProtocol.KIND_SKY, share = PeerProtocol.SHARE_FRIEND),
            ),
        )
        assertEquals(PeerProtocol.SHARE_FRIEND, back?.share)
    }

    @Test
    fun `a message from a build without the field announces nothing`() {
        val older = "{\"v\":${PeerProtocol.VERSION},\"kind\":\"sky\",\"id\":\"ab12cd\"}"
        assertEquals("", PeerProtocol.decode(older)?.share)
    }
}
