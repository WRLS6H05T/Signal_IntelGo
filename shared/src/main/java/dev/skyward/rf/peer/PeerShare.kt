package dev.skyward.rf.peer

/**
 * Whether two devices have chosen the same thing to share.
 *
 * The PEER card offers two choices - your own devices, or a friend's phone - and the difference
 * between them is the entity table: a friend's phone gets the radios and the fix, not the record of
 * what this phone has caught and where. The choice was made on each phone and never compared, so a
 * phone set to a friend and one set to your own devices linked and swapped their entity tables the
 * moment they connected, while the card on each said the other thing.
 *
 * So the choice travels with every message ([PeerProtocol.Message.share]) and the table is offered
 * only toward a device that announced the same one. A device that announces nothing agrees: the
 * desk only listens and has no choice to announce, and a build older than this field says nothing
 * either, so neither is a disagreement.
 */
object PeerShare {

    /**
     * Whether this phone's logged entities may be offered to a device that announced [theirs].
     *
     * Blank on either side means "no choice announced", which is not a mismatch.
     */
    fun matches(mine: String, theirs: String): Boolean =
        mine.isBlank() || theirs.isBlank() || mine == theirs
}
