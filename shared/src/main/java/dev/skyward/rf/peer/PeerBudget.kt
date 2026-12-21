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

    /** The most any snapshot may be, whatever the pipe: a sweep, not a file transfer. */
    const val CAP = 4_800

    /**
     * Frames one snapshot may take, at one write per 40 ms tick.
     *
     * Fifty frames is about two seconds: long enough to carry the sample a card is drawn from,
     * short enough that the next snapshot is not already overdue when it lands.
     */
    const val FRAMES = 50

    /**
     * Body bytes per frame for a link with this MTU.
     *
     * A GATT write or notification carries an ATT PDU of at most the MTU, and the PDU names its
     * operation and attribute handle before the value: three bytes, whatever the transport. The
     * value is what a frame is, and a frame is [PeerFrames.HEADER] bytes of header plus the body,
     * so the body is `mtu - 3 - HEADER`.
     *
     * This used to be `mtu - HEADER`, which is three bytes too many: at the default MTU of 23 the
     * frames came out 23 bytes long for a write that can carry 20, and neither stack reports that
     * as an error - the write is accepted and the far end truncates or drops it. Every read of the
     * link then found nothing, on any link below an MTU of 247, and looked exactly like a radio
     * that hears no one.
     */
    fun payload(mtu: Int): Int = (mtu - 3 - PeerFrames.HEADER).coerceIn(16, 240)

    /** The largest message worth queuing for a link with this MTU. */
    fun cap(mtu: Int): Int = minOf(CAP, payload(mtu) * FRAMES)
}
