package dev.skyward.rf.peer

/**
 * Which linked device offered each recorded drive.
 *
 * A drive list is per device, but the card that shows it is not: the phone's list is whichever
 * peer offered one last, and the FETCH button only knows the drive's id. The request used to be
 * sent on "primary" - the link this phone dialled, or the first one it had - which with three
 * devices is not the same link. The middle device shows the phone's list while its first link is
 * the desk, and the desk offers no drives and answers no request at all, so the fetch went to a
 * device that never had the file and the card blamed the other phone after twenty seconds.
 *
 * Keyed by drive id and kept per link address. Small on purpose: at most the list a device offers,
 * and an address is forgotten when its link goes.
 */
class PeerOffers {

    private val from = HashMap<String, String>()

    /**
     * Records the drives offered on [address], in the order they were offered.
     *
     * Drives the same address no longer lists are dropped: a deleted drive must not keep pointing
     * at the device that has forgotten it. A blank address is a frame whose link is already gone,
     * so there is nothing to attribute it to.
     */
    @Synchronized
    fun offered(address: String, ids: List<String>) {
        if (address.isBlank()) return
        from.entries.removeAll { it.value == address && it.key !in ids }
        ids.forEach { if (it.isNotBlank()) from[it] = address }
    }

    /** The link that offered [id] last, or null when no link has offered it. */
    @Synchronized
    fun sourceOf(id: String): String? = from[id]

    /** Forgets every drive [address] offered: the device that offered them is gone. */
    @Synchronized
    fun dropped(address: String) {
        from.entries.removeAll { it.value == address }
    }
}
