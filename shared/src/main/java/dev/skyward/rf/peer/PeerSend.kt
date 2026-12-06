package dev.skyward.rf.peer

/**
 * What happens to a drive that was asked for: it goes, or the asker is told why it does not.
 *
 * The phone that holds a drive had three ways to stop before a slice was cut - the library is kept
 * on your own devices, the session file has gone, the file is too large for one transfer - and the
 * message for each was written at the call site, in Android code no JVM test can reach. The one
 * that mattered most was the fourth ending: an exception on the way (a file read that throws, a
 * gzip that runs out of memory) escaped into a `runCatching` and said nothing at all. The asking
 * phone then waited out its twenty seconds and reported the other device's silence, which is what
 * it says for a request that never crossed the link.
 *
 * So the decision lives here, returns either the slices or the words to show, and every ending has
 * words. Free of Android types on purpose: this is the rule that turns a silent fetch into an
 * answer, and a JVM test can pin it.
 */
object PeerSend {

    /** Either the slices of a drive on their way, or why they are not. */
    sealed class Plan {

        /** The drive cut to [cap], in order, ready for the link's transfer queue. */
        class Slices(val parts: List<PeerProtocol.LogPart>) : Plan()

        /** Why the drive will not go, in the sentence both cards show. */
        class Refused(val why: String) : Plan()
    }

    /**
     * The plan for [json] - the session file's text, or null when there is none - over a link
     * whose message budget is [cap].
     *
     * [shareMode] is this phone's own choice, so a friend's phone says why it keeps its drives
     * rather than pretending the file is missing.
     */
    fun plan(json: String?, cap: Int, shareMode: String, id: String): Plan {
        if (json.isNullOrBlank()) return Plan.Refused(PeerRefusal.libraryWhy(shareMode))
        // A cap smaller than the JSON around one slice means no slice can be framed at all. It
        // is not an empty drive: saying so sent the asking phone looking for a file that was
        // there, and a drive that was there but unsendable has its own answer.
        val chars = PeerLogs.chars(cap)
        if (chars < 1) return Plan.Refused("the link is too narrow to carry a drive")
        val parts = PeerLogs.pack(json, chars)
        if (parts.isEmpty()) return Plan.Refused("the drive it offered is empty")
        if (parts.size > PeerLogs.MAX_PARTS) {
            // Half a drive would look like a whole one on the other side.
            return Plan.Refused("the drive is too large to send over the link")
        }
        return Plan.Slices(
            parts.mapIndexed { idx, data ->
                PeerProtocol.LogPart(id = id, idx = idx, total = parts.size, data = data)
            },
        )
    }
}
