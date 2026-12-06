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

    /**
     * A fetch the other side never answers.
     *
     * The desk that asked sat on "fetching" for as long as the link held: nothing ended the
     * request, so a drive that was refused or lost looked like one that was still coming. Every
     * slice pushes the clock back, so a slow drive is never called dead while it is moving.
     */
    @Test
    fun `a fetch ends on silence, never on its own length`() {
        assertFalse("a slice a second ago is a drive on its way", PeerPace.fetchQuiet(now = 100_000, lastHeardAt = 99_000))
        assertFalse("a long drive keeps resetting the clock", PeerPace.fetchQuiet(now = 600_000, lastHeardAt = 595_000))
        assertTrue("twenty seconds of nothing is the end of it", PeerPace.fetchQuiet(now = 120_000, lastHeardAt = 100_000))
        assertTrue("a request nothing ever answered ends", PeerPace.fetchQuiet(now = 101_000, lastHeardAt = 1))
        assertFalse("nothing was asked for, so nothing is overdue", PeerPace.fetchQuiet(now = 100_000, lastHeardAt = 0))
    }

    /**
     * A request that was lost on the way, and one that is already being answered.
     *
     * The question is one message. A queue cleared after refused writes, a frame that never
     * completed or a holder whose own loop had stopped all lose it, and a fetch asked once had no
     * second chance: it sat out its twenty seconds and blamed the other device for not answering
     * a question it never heard. The twenty-second clock is not pushed back by a repeat.
     *
     * A repeat is not free either: the holder starts the transfer over when asked again, so
     * asking while slices are arriving throws away the ones it has sent. The first slice is what
     * ends the repeats.
     */
    @Test
    fun `a request nothing answers is asked again, and one being answered is left alone`() {
        assertFalse(
            "asked a second ago",
            PeerPace.shouldReask(now = 100_000, lastAskedAt = 99_000, lastHeardAt = 99_000),
        )
        assertTrue(
            "four seconds of nothing is a lost request",
            PeerPace.shouldReask(now = 104_000, lastAskedAt = 100_000, lastHeardAt = 100_000),
        )
        assertFalse(
            "a slice arrived since the last ask, so it is being answered",
            PeerPace.shouldReask(now = 104_000, lastAskedAt = 100_000, lastHeardAt = 102_000),
        )
        assertFalse("nothing was asked for", PeerPace.shouldReask(now = 100_000, lastAskedAt = 0, lastHeardAt = 0))
        assertTrue(
            "repeats never stretch the fetch past its own twenty seconds",
            PeerPace.fetchQuiet(now = 120_000, lastHeardAt = 100_000),
        )
    }

    /**
     * A link that can carry nothing.
     *
     * A message sits in its link's queue until a tick drains it, and a link only drains once the
     * far end has subscribed. With no subscription the queue never moves: the drive list and every
     * request in it are written into a buffer nothing reads, while both cards say "linked". The
     * age of the oldest queued message is what separates a slow link from a dead direction - one
     * phone showed FETCH and the other's offer button did nothing at all.
     */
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

    @Test
    fun `a finished transfer queues nothing more`() {
        assertFalse(
            PeerPace.mayPushPart(wireClear = true, slicesLeft = 0, sinceLastMs = 10_000, gapMs = 150),
        )
    }
}
