package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The size a snapshot is allowed to be.
 *
 * A message is one write per tick, so its size is also its duration: at the default 23-byte MTU
 * the old 4 800-byte cap was ten seconds of the pipe for one snapshot, which left the link with
 * nothing to send the next one on.
 */
class PeerBudgetTest {

    @Test
    fun `the default MTU gives a snapshot that fits two seconds`() {
        assertEquals(19, PeerBudget.payload(23))
        assertEquals(950, PeerBudget.cap(23))
    }

    @Test
    fun `a negotiated MTU gets the whole cap`() {
        assertEquals(240, PeerBudget.payload(517))
        assertEquals(PeerBudget.CAP, PeerBudget.cap(517))
        assertEquals(PeerBudget.CAP, PeerBudget.cap(247))
    }

    @Test
    fun `a tiny MTU still leaves a message worth sending`() {
        assertEquals(16, PeerBudget.payload(10))
        assertEquals(800, PeerBudget.cap(16))
    }
}
