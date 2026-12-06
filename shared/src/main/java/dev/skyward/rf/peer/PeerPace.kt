package dev.skyward.rf.peer

/**
 * How long a message on the peer link may wait before the link is called unable to carry it.
 *
 * A link has one queue and one write in flight, and a message sits in the queue until a tick
 * drains it - and a tick only drains a link the far end has subscribed to. With no subscription
 * the queue simply never moves, and both cards go on saying "linked".
 *
 * Free of Android types on purpose: this is the arithmetic that turns a silent queue into a
 * sentence on the card, and a JVM test can pin it.
 */
object PeerPace {

    /** How long a queued message may wait before the link is called unable to carry it. */
    const val STUCK_MS = 6_000L

    /** How long a link may carry nothing back before it is called one-way. */
    const val ONE_WAY_MS = 30_000L

    /**
     * Whether something that was put on the link [sinceAt] has waited long enough to be a fault.
     *
     * The age of the oldest queued message is the one fact that separates a slow link from one
     * that cannot carry anything at all.
     */
    fun stalled(now: Long, sinceAt: Long, gapMs: Long): Boolean =
        sinceAt > 0L && now - sinceAt >= gapMs
}
