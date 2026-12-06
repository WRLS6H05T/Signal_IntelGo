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

    /** How many times a list is repeated on the ask clock before it settles to the refresh. */
    const val OFFER_TRIES = 4

    /**
     * How long to wait before putting this phone's own list on the link again.
     *
     * [idleMs] once the other device has said what it has, or once [tries] have been spent: past
     * either a list is a refresh, not a question, and it can wait. Before both it goes out on the
     * ask clock, because a list is a single message in a run of frames and this link has no
     * retransmit - one lost frame in a fifty-frame list leaves the other card empty, and a card
     * that stays empty for a quarter of a minute reads as a button that did nothing.
     *
     * The tries are bounded because waiting for an answer is not something every device does: a
     * desk has no drive list of its own to offer, so it never answers, and a repeat that waited
     * for one would sit on a narrow link's idle wire for ever with a message nobody will reply to.
     */
    fun offerGap(answered: Boolean, tries: Int, idleMs: Long): Long =
        if (answered || tries >= OFFER_TRIES) idleMs else ASK_MS
}
