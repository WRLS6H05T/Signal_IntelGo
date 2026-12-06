package dev.skyward.rf.peer

/**
 * Pacing for the drive transfer on the peer link.
 *
 * A recorded drive goes over as a run of slices ([PeerLogs]), and one slice is already dozens
 * of frames at the default 23-byte MTU. Queueing the next slice on a timer outran the pipe by an
 * order of magnitude: the outbox grew for the whole transfer, so the drive took minutes to
 * appear on the other phone and the live sweep had no room until it had finished.
 *
 * So the queue is the pace. A slice is queued only when the wire is clear, which sends the
 * drive at the link's own speed and leaves a window for a sweep between every slice.
 *
 * Free of Android types on purpose: this is the rule that makes a fetch finish, and a JVM test
 * can pin it.
 */
object PeerPace {

    /**
     * Whether the next slice may be queued now.
     *
     * @param wireClear the outbox holds nothing, so the previous slice has left.
     * @param slicesLeft slices still waiting to go; zero means the transfer is done.
     * @param sinceLastMs time since the last slice was queued.
     * @param gapMs the smallest gap between slices, so a sweep still gets a turn.
     */
    fun mayPushPart(wireClear: Boolean, slicesLeft: Int, sinceLastMs: Long, gapMs: Long): Boolean =
        slicesLeft > 0 && wireClear && sinceLastMs >= gapMs

    /** How long a drive that was asked for may stay quiet before the request is called dead. */
    const val FETCH_QUIET_MS = 20_000L

    /** How long a request for a drive waits for an answer before it is asked again. */
    const val REASK_MS = 4_000L

    /** How long a queued message may wait before the link is called unable to carry it. */
    const val STUCK_MS = 6_000L

    /** How long a link may carry nothing back before it is called one-way. */
    const val ONE_WAY_MS = 30_000L

    /**
     * Whether something that was put on the link [sinceAt] has waited long enough to be a fault.
     *
     * A message sits in its link's queue until a tick drains it, and a link only drains when the
     * far end has subscribed. With no subscription the queue simply never moves: the drive list
     * and every request in it are written into a buffer that is never read, and both cards keep
     * saying "linked". The age of the oldest queued message is the one fact that separates a slow
     * link from one that cannot carry anything at all.
     */
    fun stalled(now: Long, sinceAt: Long, gapMs: Long): Boolean =
        sinceAt > 0L && now - sinceAt >= gapMs

    /**
     * Whether the request for a drive should be asked again.
     *
     * A request is one message, and one message on this link can be lost: a queue cleared after a
     * run of refused writes, a frame that never completed, a holder whose own send loop had
     * stopped. Asked once, a fetch had no second chance - it spent the rest of its twenty seconds
     * on a question the other device may never have heard, and the card blamed that device for not
     * answering. Asking again is the cheapest way to tell the two apart.
     *
     * Only while nothing has come back: the holder starts the transfer over when it is asked
     * again, so repeating a request that is already being answered throws away the slices it has
     * sent and takes longer than asking once did. [lastHeardAt] moves on the first slice, which is
     * what ends the repeats.
     */
    fun shouldReask(now: Long, lastAskedAt: Long, lastHeardAt: Long, gapMs: Long = REASK_MS): Boolean =
        lastAskedAt > 0L && now - lastAskedAt >= gapMs && lastHeardAt <= lastAskedAt

    /**
     * Whether a drive that was asked for has gone quiet.
     *
     * A drive over a twenty-byte link takes a while, so every slice that arrives pushes the clock
     * back: only silence ends a fetch, never its own length. Without this the side that asked sat
     * on "fetching" for as long as the link held, which reads as a feature that does nothing.
     */
    fun fetchQuiet(now: Long, lastHeardAt: Long, gapMs: Long = FETCH_QUIET_MS): Boolean =
        lastHeardAt > 0L && now - lastHeardAt >= gapMs
}
