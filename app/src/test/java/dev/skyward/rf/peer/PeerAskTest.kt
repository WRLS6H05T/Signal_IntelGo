package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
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

    /**
     * A list that never arrived has to go again, not be waited on.
     *
     * A list is one message in a run of frames and the link has no retransmit, so a single lost
     * frame leaves the other card empty with nothing to press. Sent on the refresh clock that was
     * up to fifteen seconds of a button that looked dead; the ask clock is the shortest gap the
     * link already uses for a repeat.
     */
    @Test
    fun `a list goes out on the ask clock until the other side has answered`() {
        assertEquals(
            "before an answer the list repeats on the ask clock",
            PeerAsk.ASK_MS,
            PeerAsk.offerGap(answered = false, idleMs = 15_000L),
        )
        assertEquals(
            "after one, a list is only a refresh",
            15_000L,
            PeerAsk.offerGap(answered = true, idleMs = 15_000L),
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
