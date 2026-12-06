package dev.skyward.rf.peer

/**
 * Whether the drive card should ask the other device for its list.
 *
 * The list was only ever asked for by pressing REFRESH LIST, and a phone that never pressed it sat
 * on "Nothing offered yet" for as long as the link held - the one end that could have offered
 * something had nothing to say, and the end that wanted it had no way to find out whether it had
 * been asked at all. An open card with a link up is the moment the question is obvious, so the card
 * asks it by itself, and says on the card that it did.
 *
 * Asked again until there is an *answer*, not until there are drives: a phone with no drives in its
 * library answers with an empty list, and that is an answer. Asking a peer that has already said
 * "nothing to fetch" would be a request loop that never ends, and the card would never be able to
 * say the honest thing - that there is simply nothing over there.
 *
 * Free of Android types on purpose: it is used from a Compose effect, where the difference between
 * "no answer" and "answered with nothing" is one stale boolean away.
 */
object PeerAsk {

    /** How often an open card asks, while the other device has not answered. */
    const val ASK_MS = 5_000L

    /**
     * Whether to ask now.
     *
     * @param linked this phone has a link up, so there is someone to ask.
     * @param answered the other device has said what drives it has, even when that is none.
     */
    fun wanted(linked: Boolean, answered: Boolean): Boolean = linked && !answered

    /**
     * How long to wait before putting this phone's own list on the link again.
     *
     * [idleMs] once the other device has said what it has: past that a list is a refresh, not a
     * question, and it can wait. Before any answer it goes out on the ask clock instead, because a
     * list is a single message in a run of frames and this link has no retransmit - one lost frame
     * in a fifty-frame list leaves the other card empty, and a card that stays empty for a quarter
     * of a minute reads as a button that did nothing.
     */
    fun offerGap(answered: Boolean, idleMs: Long): Long = if (answered) idleMs else ASK_MS
}
