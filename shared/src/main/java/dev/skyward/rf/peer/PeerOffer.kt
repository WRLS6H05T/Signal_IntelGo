package dev.skyward.rf.peer

/**
 * What slice of an intel table one snapshot carries.
 *
 * Intel is offered onward, not only counted: a chain of three is meant to carry what the first
 * device caught to the third. That used to be done by concatenating this device's own catches with
 * the table it had been shared and taking the newest few, and own went first - so a device with
 * eight entities of its own offered nothing it had been told. In a chain that means the third
 * device hears the second and never the first, which reads as intel that stopped one hop out.
 *
 * So the two sources are interleaved instead, deduped by layer and id: an entity coming back down
 * the link is a row already held, not a second row.
 *
 * Android-free on purpose, because the rule is what decides whether intel reaches the end of a
 * chain and nothing in a build would catch it going back to own-first.
 */
object PeerOffer {

    /** [limit] entities at most, alternating [own] and [shared], each key offered once. */
    fun sample(
        own: List<PeerProtocol.Entity>,
        shared: List<PeerProtocol.Entity>,
        limit: Int,
    ): List<PeerProtocol.Entity> {
        if (limit <= 0) return emptyList()
        val out = ArrayList<PeerProtocol.Entity>(limit)
        val seen = HashSet<String>()
        var at = 0
        while (out.size < limit && (at < own.size || at < shared.size)) {
            own.getOrNull(at)?.let { if (seen.add(it.key)) out.add(it) }
            if (out.size < limit) shared.getOrNull(at)?.let { if (seen.add(it.key)) out.add(it) }
            at++
        }
        return out
    }
}
