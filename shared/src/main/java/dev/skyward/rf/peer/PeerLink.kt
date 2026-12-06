package dev.skyward.rf.peer

import java.util.concurrent.atomic.AtomicInteger

/**
 * One link's send side: its own queue, its own frame size, its own transfer.
 *
 * This used to be per phone rather than per link - one outbox, one MTU, one subscriber slot - and
 * that is the shape a three-device chain breaks. A tablet serving a phone and a desk has two
 * centrals on one radio:
 *
 *  - the second central's write of the notification descriptor replaced the first's, so the phone
 *    stopped being notified the moment the desk subscribed: the tablet kept writing and that one
 *    end heard nothing;
 *  - a single MTU field was shared by both links, so a message framed for a 517-byte link had its
 *    frames refused on the 23-byte one, which reads exactly like a dead link;
 *  - one outbox meant one link was written to per tick, whichever the code happened to pick;
 *  - and any device disconnecting cleared the queue, cancelling a drive transfer to the other.
 *
 * Each link owns all of it now: [cap] and [payload] come from that link's own negotiated MTU,
 * [clear] touches nothing else, and one link's refusals cannot cancel another's transfer.
 */
class PeerLink(val address: String, val central: Boolean) {

    /** The far end's name, for the status line. */
    @Volatile
    var name: String = ""

    /** What this link negotiated: 23 until the far end says otherwise. */
    @Volatile
    var mtu: Int = 23

    /** Whether the far end will receive: it asked for notifications, or answered ours. */
    @Volatile
    var subscribed: Boolean = false

    /**
     * Which choice the far end announced: [PeerProtocol.SHARE_OWN], [PeerProtocol.SHARE_FRIEND],
     * or blank for a device that has no such choice (the desk, or an older build).
     *
     * Per link, like the MTU: with three devices the tablet may be talking to one phone set to a
     * friend and to a desk that announces nothing at all.
     */
    @Volatile
    var share: String = ""

    /** A write is in flight; BLE refuses a second one behind it. */
    @Volatile
    var busy: Boolean = false

    @Volatile
    var lastPartAt: Long = 0L

    @Volatile
    var lastQueuedAt: Long = 0L

    /**
     * When something was last put in this link's queue.
     *
     * A message queued on a link the far end has not subscribed to can never leave, and nothing
     * said so: OFFER MINE looked like a button that did nothing while its list sat in a queue no
     * tick would drain. The age of this is what turns that silence into a sentence.
     */
    @Volatile
    var queuedAt: Long = 0L

    /** Messages that have arrived from the far end; zero on a link that only goes one way. */
    @Volatile
    var heard: Int = 0

    /** Set once the card has said this link cannot carry what is queued, so it is said once. */
    @Volatile
    var toldStuck: Boolean = false

    /** Messages that have fully left this link. */
    @Volatile
    var sent: Int = 0

    private val queue = ArrayDeque<ByteArray>()
    private val parts = ArrayDeque<PeerProtocol.LogPart>()
    private val frames = AtomicInteger(0)
    private val lock = Any()

    /**
     * Reassembly for the frames arriving on this link.
     *
     * One assembler served every link, and every link numbers its first message 1: a tablet with
     * a phone and a desk on two centrals put the same frame id in the same map, and whichever of
     * the two messages lost each sequence slot was dropped whole. Both ends still reported a live
     * link, and the link that lost read as a device that had nothing to offer.
     */
    val assembler = PeerFrames.Assembler()

    private var failStreak = 0

    /** The largest message worth encoding for this link, and the frame payload it implies. */
    val cap: Int get() = PeerBudget.cap(mtu)
    val payload: Int get() = PeerBudget.payload(mtu)

    fun isEmpty(): Boolean = synchronized(lock) { queue.isEmpty() }

    fun idle(): Boolean = synchronized(lock) { queue.isEmpty() && parts.isEmpty() }

    fun partsPending(): Boolean = synchronized(lock) { parts.isNotEmpty() }

    fun partsLeft(): Int = synchronized(lock) { parts.size }

    /**
     * Encodes [message] into frames for this link; false when it does not fit [cap].
     *
     * Nothing is queued on false, so a caller that cannot be sent to has to be told rather than
     * left holding half a message.
     */
    fun offer(message: PeerProtocol.Message): Boolean {
        val bytes = PeerProtocol.encode(message).toByteArray(Charsets.UTF_8)
        if (bytes.size > cap) return false
        val split = PeerFrames.split(bytes, payload, frames.incrementAndGet() and 0xFF)
        if (split.isEmpty()) return false
        synchronized(lock) { queue.addAll(split) }
        queuedAt = System.currentTimeMillis()
        return true
    }

    /** Counts a message that arrived whole from the far end. */
    fun noteHeard() {
        heard++
        toldStuck = false
    }

    /** Offers a sweep only into an empty queue: a sweep replaces a sweep, never a request. */
    fun offerSweep(message: PeerProtocol.Message): Boolean {
        if (synchronized(lock) { queue.isNotEmpty() }) return false
        return offer(message)
    }

    fun take(): ByteArray? = synchronized(lock) { queue.removeFirstOrNull() }

    /** Puts a refused chunk back at the head of this link's queue. */
    fun putBack(chunk: ByteArray) {
        synchronized(lock) { queue.addFirst(chunk) }
    }

    /**
     * Counts a refused write; true when this link has refused for long enough to be wedged.
     *
     * Never true mid-transfer: a drive's slices are the reason to keep trying, and they end in
     * the fetch timeout rather than in a cleared queue.
     */
    fun refused(limit: Int): Boolean = synchronized(lock) {
        failStreak++
        if (failStreak < limit || parts.isNotEmpty()) {
            false
        } else {
            queue.clear()
            failStreak = 0
            true
        }
    }

    /** Counts a write the far end took. */
    fun accepted() {
        synchronized(lock) {
            failStreak = 0
            if (queue.isEmpty()) sent++
        }
    }

    /** Queues a whole drive, a slice at a time; replaces any transfer already under way. */
    fun startTransfer(slices: List<PeerProtocol.LogPart>) {
        synchronized(lock) {
            parts.clear()
            parts.addAll(slices)
        }
    }

    fun peekPart(): PeerProtocol.LogPart? = synchronized(lock) { parts.firstOrNull() }

    fun dropPart() {
        synchronized(lock) { parts.removeFirstOrNull() }
        lastPartAt = System.currentTimeMillis()
    }

    fun giveUpTransfer() {
        synchronized(lock) { parts.clear() }
    }

    /** Drops this link's queues. Never another link's. */
    fun clear() {
        synchronized(lock) {
            queue.clear()
            parts.clear()
            failStreak = 0
        }
    }
}
