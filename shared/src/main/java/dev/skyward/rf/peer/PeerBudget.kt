package dev.skyward.rf.peer

/**
 * How much a single link message may be.
 *
 * Two limits meet here. A message is cut into frames and one frame leaves per tick, so its size is
 * also its duration: the old fixed 4 800-byte cap was 253 frames at the default 23-byte MTU, ten
 * seconds of the pipe for one snapshot, which starved the link it was meant to feed.
 *
 * And a message that does not fit is dropped whole - that is the right thing to do with a sweep,
 * since half a table looks like a quiet radio - so the cap has to be a size the builder can always
 * reach by trimming. See [PeerSnapshot].
 */
object PeerBudget {

    /** The most any message may be, whatever the pipe: a table, not a file transfer. */
    const val CAP = 4_800

    /**
     * Frames one snapshot may take, at one write per 40 ms tick.
     *
     * Fifty frames is about two seconds: long enough to carry the sample a card is drawn from,
     * short enough that the next snapshot is not already overdue when it lands.
     */
    const val FRAMES = 50

    /** Body bytes per frame for a link with this MTU; the four-byte frame header comes off. */
    fun payload(mtu: Int): Int = (mtu - 4).coerceIn(16, 240)

    /** The largest message worth queuing for a link with this MTU. */
    fun cap(mtu: Int): Int = minOf(CAP, payload(mtu) * FRAMES)
}
