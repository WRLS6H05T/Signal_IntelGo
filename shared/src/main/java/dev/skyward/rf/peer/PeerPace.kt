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
