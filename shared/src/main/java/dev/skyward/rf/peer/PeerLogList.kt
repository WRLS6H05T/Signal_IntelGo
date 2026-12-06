package dev.skyward.rf.peer

/**
 * The list of drives one device offers the other, trimmed to what its link can carry.
 *
 * OFFER MINE did nothing on a link that had not negotiated an MTU, and nothing anywhere said why.
 * The list was built at full size and handed to [PeerLink.offer], which refuses a message over the
 * link's budget rather than splitting it - correct for a sweep, since half a table looks like a
 * quiet radio, but the whole list was thrown away for being a few hundred bytes too long. At the
 * default MTU the budget is 800 bytes and the JSON around twelve drives is about 1.9 kB, so a
 * phone with more than a couple of drives had no way to show them and no way to say so.
 *
 * So the list is measured and trimmed instead: newest first, as many drives as fit, and the message
 * is built here rather than at the call site so the size that was measured is the size that is
 * sent. A device with no drives still offers an empty list - that is an answer, not a failure.
 *
 * Free of Android types on purpose: an off-by-one here silently empties the other phone's list,
 * which is exactly the fault that no build catches.
 */
object PeerLogList {

    /** How many drives one list may name, whatever the link: a sample, not the library. */
    const val MAX_LIST = 12

    /** Names are cut where they are sent: a long drive name is not worth a frame on its own. */
    private const val NAME_CHARS = 40

    /**
     * The list message for [logs] on a link whose budget is [cap], or null when not even one
     * drive fits - which the caller has to say rather than send silently.
     */
    fun fit(
        cap: Int,
        id: String,
        name: String,
        share: String,
        logs: List<PeerProtocol.LogInfo>,
        at: Long,
    ): PeerProtocol.Message? {
        // Newest first: the drive someone wants across is almost always the last one recorded,
        // and the list is a sample of the library rather than the library.
        val ordered = logs.sortedByDescending { it.at }.take(MAX_LIST)
            .map { it.copy(name = it.name.take(NAME_CHARS)) }
        var keep = 0
        for (n in 1..ordered.size) {
            val message = message(ordered.take(n), id, name, share, at)
            if (PeerProtocol.encode(message).toByteArray(Charsets.UTF_8).size > cap) break
            keep = n
        }
        // An empty library is still an offer: it is how the other phone learns there is nothing
        // to fetch, instead of keeping names it can no longer get.
        if (ordered.isEmpty()) return message(emptyList(), id, name, share, at)
        if (keep == 0) return null
        return message(ordered.take(keep), id, name, share, at)
    }

    private fun message(
        logs: List<PeerProtocol.LogInfo>,
        id: String,
        name: String,
        share: String,
        at: Long,
    ): PeerProtocol.Message = PeerProtocol.Message(
        kind = PeerProtocol.KIND_LOGS,
        id = id,
        name = name,
        at = at,
        share = share,
        logs = logs,
        // Marked as the list itself, so a device with no drives still answers: without this the
        // other card could not tell an empty library from a phone that never said anything, and
        // showed "Nothing offered yet" for both.
        offers = true,
    )
}
