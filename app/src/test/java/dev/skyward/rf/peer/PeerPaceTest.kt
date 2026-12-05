package dev.skyward.rf.peer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule a fetched drive needs in order to arrive.
 *
 * Slices used to be queued every 150 ms whether or not the one before had left the outbox, so
 * at the default MTU the queue grew for the whole transfer: the drive took minutes to land and
 * the live sweep was starved until it did. One slice at a time is the fix, and this pins it.
 */
class PeerPaceTest {

    @Test
    fun `a slice waits for the wire to clear`() {
        assertFalse(
            PeerPace.mayPushPart(wireClear = false, slicesLeft = 20, sinceLastMs = 5_000, gapMs = 150),
        )
    }

    @Test
    fun `a clear wire with slices left goes as soon as the gap has passed`() {
        assertTrue(
            PeerPace.mayPushPart(wireClear = true, slicesLeft = 20, sinceLastMs = 150, gapMs = 150),
        )
    }

    @Test
    fun `the gap holds a slice back so a sweep still gets a turn`() {
        assertFalse(
            PeerPace.mayPushPart(wireClear = true, slicesLeft = 20, sinceLastMs = 40, gapMs = 150),
        )
    }

    @Test
    fun `a finished transfer queues nothing more`() {
        assertFalse(
            PeerPace.mayPushPart(wireClear = true, slicesLeft = 0, sinceLastMs = 10_000, gapMs = 150),
        )
    }
}
