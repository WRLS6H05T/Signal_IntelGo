package dev.skyward.rf.peer

import dev.skyward.rf.core.FileStore
import kotlinx.serialization.Serializable

/**
 * Intel other devices have shared, kept on this one.
 *
 * A share used to live in memory and nowhere else: the table was rebuilt from the link every few
 * seconds and it was gone the moment the app closed. Intel a friend's phone had caught survived
 * exactly as long as the process did, so a pair that had been linked for an hour in the morning
 * had nothing to show in the afternoon.
 *
 * Kept here it is kept for good - on disk, reloaded at start, and offered onward by the same
 * mechanism this device offers its own catches, so a third handset gets what the second one
 * learned instead of the intel stopping at the first.
 *
 * Keyed by layer and id: the same satellite arriving twice is one row, so passing intel on cannot
 * grow the table, only refresh it. Oldest first, so a trim drops the oldest and the newest share is
 * what is offered first.
 */
class PeerIntel(
    private val store: FileStore,
    private val keep: Int = KEEP,
    /** False lets the app read the table off the main thread; tests and tools load at once. */
    autoLoad: Boolean = true,
) {

    /** One shared entity, with when it arrived and the device that gave it. */
    @Serializable
    data class Shared(
        val entity: PeerProtocol.Entity,
        val at: Long,
        val from: String = "",
    )

    companion object {
        private const val FILE = "peer_intel_v1.json"

        /** Enough for a wide sky from a second device; a table, not a dump. */
        const val KEEP = 2_000
    }

    private val lock = Any()
    private val table = LinkedHashMap<String, Shared>()

    @Volatile
    private var dirty = false

    /** Counts merges, so a write that raced a merge does not clear the flag for it. */
    private var generation = 0L

    @Volatile
    private var loaded = false

    init {
        if (autoLoad) load()
    }

    /** Reads the saved table. Safe to call from a background thread. */
    fun load() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            store.read<List<Shared>>(FILE)?.forEach { table[it.entity.key] = it }
            loaded = true
        }
    }

    /** The intel held now, oldest first. */
    fun all(): List<PeerProtocol.Entity> {
        load()
        return synchronized(lock) { table.values.map { it.entity } }
    }

    /** As [all], newest first: the order to offer it in. */
    fun newestFirst(): List<PeerProtocol.Entity> = all().asReversed()

    fun count(): Int {
        load()
        return synchronized(lock) { table.size }
    }

    /**
     * Merges what [from] just shared, and returns the whole table oldest first.
     *
     * A repeat of an entity already held is not a change unless its name or position moved: both
     * ends offer their table every few seconds, so treating an echo as news would rewrite the file
     * for as long as a link stayed up.
     */
    fun merge(
        incoming: List<PeerProtocol.Entity>,
        from: String = "",
        now: Long = System.currentTimeMillis(),
    ): List<PeerProtocol.Entity> {
        load()
        synchronized(lock) {
            for (e in incoming) {
                if (e.id.isBlank() || !e.lat.isFinite() || !e.lon.isFinite()) continue
                // Removed and re-added so the table stays in arrival order: an entity shared
                // again is the most recent thing this device was told.
                val previous = table.remove(e.key)
                val same = previous != null &&
                    previous.entity.name == e.name &&
                    previous.entity.lat == e.lat &&
                    previous.entity.lon == e.lon
                if (!same) {
                    dirty = true
                    generation++
                }
                table[e.key] = Shared(
                    entity = e,
                    at = if (same) previous?.at ?: now else now,
                    from = from.ifBlank { previous?.from.orEmpty() },
                )
            }
            while (table.size > keep) {
                val oldest = table.keys.firstOrNull() ?: break
                table.remove(oldest)
            }
            return table.values.map { it.entity }
        }
    }

    fun isDirty(): Boolean = dirty

    /** Writes the table out if it has changed; false when there was nothing to write. */
    fun saveIfDirty(): Boolean {
        load()
        val snapshot: List<Shared>
        val stamp: Long
        synchronized(lock) {
            if (!dirty) return false
            snapshot = table.values.toList()
            stamp = generation
        }
        if (!store.write(FILE, snapshot)) return false
        synchronized(lock) {
            // Only a write that covered every merge so far clears the flag; one that raced a
            // merge leaves it set, so the next pass writes the newer row too.
            if (generation == stamp) dirty = false
        }
        return true
    }
}
