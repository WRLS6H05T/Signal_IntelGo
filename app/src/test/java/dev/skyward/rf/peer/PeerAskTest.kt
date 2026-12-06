package dev.skyward.rf.peer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the drive card asks the other phone for its list.
 *
 * The list was asked for only by pressing REFRESH LIST, and a phone that did not press it sat on
 * "Nothing offered yet" for as long as the link held. An open card now asks by itself - but only
 * until there is an answer, because a peer with an empty library answers with an empty list, and
 * asking after that would be a loop that never says the honest thing.
 */
class PeerAskTest {

    @Test
    fun `a link with no answer yet is worth asking on`() {
        assertTrue(PeerAsk.wanted(linked = true, answered = false))
    }

    @Test
    fun `nothing to ask when no device is linked`() {
        assertFalse(PeerAsk.wanted(linked = false, answered = false))
    }

    @Test
    fun `a list with no drives in it is an answer, and ends the asking`() {
        assertFalse(
            "a phone with an empty library has answered; asking again would never stop",
            PeerAsk.wanted(linked = true, answered = true),
        )
    }

    @Test
    fun `the card asks again on a clock rather than once`() {
        assertTrue("a repeat needs an interval", PeerAsk.ASK_MS > 0L)
        assertTrue(
            "the interval is short enough to be a card that works by itself",
            PeerAsk.ASK_MS <= 10_000L,
        )
    }
}
