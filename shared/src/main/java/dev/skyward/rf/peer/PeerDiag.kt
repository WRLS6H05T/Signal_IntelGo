package dev.skyward.rf.peer

/**
 * One link's plain readout: what it has sent, what it has heard, whether the far end took its
 * subscription, and the MTU it negotiated.
 *
 * Those four numbers are the difference between a peer with nothing to offer and a direction that
 * is dead. A link that has sent eleven messages and heard none is a phone that cannot hear; a
 * peripheral with no subscription is a phone that cannot be heard, however healthy the other
 * direction looks. None of it was on a card: `sent` and `received` were phone-wide counters that a
 * tablet on two links mixed together, and the subscription and MTU only existed inside [PeerLink].
 *
 * Read off the link itself rather than counted again here, and free of Android types so the mapping
 * from a link to its line can be tested without a radio.
 */
object PeerDiag {

    /** What one link has done, as the card prints it. */
    data class Link(
        val name: String,
        /** Whether this phone dialled: the direction the link was opened from. */
        val central: Boolean,
        val sent: Int,
        val heard: Int,
        /**
         * Whether the far end accepted this phone's notifications, or null when this end does not
         * need one.
         *
         * A central writes without asking permission, so it waits on no subscription; printing
         * "sub yes" there would be a fact about the other end dressed up as one about this one.
         * Its own hearing is what [heard] counts. A peripheral needs it, so a false there is
         * exactly the mute link.
         */
        val subscribed: Boolean?,
        val mtu: Int,
    )

    /** The readout for [link]. A link with no name is named by its address. */
    fun of(link: PeerLink): Link = Link(
        name = link.name.ifBlank { link.address },
        central = link.central,
        sent = link.sent,
        heard = link.heard,
        subscribed = if (link.central) null else link.subscribed,
        mtu = link.mtu,
    )
}
