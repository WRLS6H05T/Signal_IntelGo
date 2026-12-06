package dev.skyward.rf.peer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A link that can carry nothing.
 *
 * A message sits in its link's queue until a tick drains it, and a link only drains once the far
 * end has subscribed. With no subscription the queue never moves, while both cards say "linked".
 * The age of the oldest queued message is what separates a slow link from a dead direction, and
 * that is all this rule has to do.
 */
class PeerPaceTest {

    @Test
    fun `a message that never leaves is a link that cannot carry it`() {
        assertFalse(
            "queued a second ago",
            PeerPace.stalled(now = 100_000, sinceAt = 99_000, gapMs = PeerPace.STUCK_MS),
        )
        assertTrue(
            "six seconds in a queue nothing drains is not a slow link",
            PeerPace.stalled(now = 106_000, sinceAt = 100_000, gapMs = PeerPace.STUCK_MS),
        )
        assertTrue(
            "thirty seconds without a word back is one direction only",
            PeerPace.stalled(now = 130_000, sinceAt = 100_000, gapMs = PeerPace.ONE_WAY_MS),
        )
        assertFalse("nothing was queued", PeerPace.stalled(now = 200_000, sinceAt = 0, gapMs = PeerPace.STUCK_MS))
    }
}
