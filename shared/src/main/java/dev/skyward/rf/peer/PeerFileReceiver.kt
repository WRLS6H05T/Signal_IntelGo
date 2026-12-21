package dev.skyward.rf.peer

/**
 * Reassembles file parts arriving on the peer link, one file per id.
 *
 * Both the phone and the desk use this receiver, so they accept, reject and expire partial files
 * the same way. Partial files live only in memory and are dropped after [timeoutMs] with no new
 * part; the caller saves the bytes and sends the confirmation.
 */
class PeerFileReceiver(
    private val timeoutMs: Long = 60_000L,
    private val maxPending: Int = 4,
) {

    sealed class Update {
        class Started(val info: PeerProtocol.FileInfo) : Update()
        class Progress(val info: PeerProtocol.FileInfo, val filled: Int) : Update()
        class Complete(
            val info: PeerProtocol.FileInfo,
            val parts: List<String?>,
            val link: String,
        ) : Update()
        class Refused(val fileId: String, val why: String) : Update()
    }

    private class Entry(
        val info: PeerProtocol.FileInfo,
        val link: String,
        val parts: Array<String?> = arrayOfNulls(info.total.coerceAtLeast(1)),
        var filled: Int = 0,
        var touchedAt: Long,
    )

    private val lock = Any()
    private val pending = HashMap<String, Entry>()

    /** Registers a header, or refuses it with words the sender can show. */
    fun header(
        info: PeerProtocol.FileInfo,
        link: String,
        now: Long = System.currentTimeMillis(),
    ): Update {
        if (info.id.isBlank() || info.total <= 0 || info.total > PeerFiles.MAX_PARTS ||
            info.size < 0 || info.size > PeerFiles.MAX_BYTES
        ) {
            return Update.Refused(info.id, "the file header was not valid")
        }
        synchronized(lock) {
            pruneLocked(now)
            if (pending.size >= maxPending && info.id !in pending) {
                val oldest = pending.entries.minByOrNull { it.value.touchedAt }?.key
                if (oldest != null) pending.remove(oldest)
            }
            pending[info.id] = Entry(info, link, touchedAt = now)
        }
        return Update.Started(info)
    }

    /** Adds one part; null when it belongs to no pending file or is malformed. */
    fun part(part: PeerProtocol.FilePart, now: Long = System.currentTimeMillis()): Update? {
        synchronized(lock) {
            val entry = pending[part.id] ?: return null
            if (part.idx !in 0 until entry.info.total) return null
            if (part.data.length > PeerFiles.PART_CHARS) return null
            entry.touchedAt = now
            if (entry.parts[part.idx] == null) {
                entry.parts[part.idx] = part.data
                entry.filled++
            }
            if (entry.filled < entry.info.total) return Update.Progress(entry.info, entry.filled)
            pending.remove(part.id)
            return Update.Complete(entry.info, entry.parts.toList(), entry.link)
        }
    }

    /** Drops partial files that have gone quiet for longer than [timeoutMs]. */
    fun prune(now: Long = System.currentTimeMillis()) {
        synchronized(lock) { pruneLocked(now) }
    }

    /** Whether [link] has a file still arriving; used to pause snapshots on that link only. */
    fun hasPending(link: String): Boolean =
        synchronized(lock) { pending.values.any { it.link == link } }

    fun clear() {
        synchronized(lock) { pending.clear() }
    }

    private fun pruneLocked(now: Long) {
        val cutoff = now - timeoutMs
        pending.values.removeAll { it.touchedAt < cutoff }
    }
}
