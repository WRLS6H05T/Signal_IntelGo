package dev.skyward.rf.peer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Packaging for a whole drive session sent to the other phone.
 *
 * A session is JSON text that repeats itself heavily - the same access points named at every fix -
 * so it is gzipped first, which shrinks a drive by roughly an order of magnitude. Base64 makes the
 * bytes safe to carry in the same JSON-line protocol the live sweeps use, and the result is cut
 * into parts small enough that each one still fits a single BLE message at the smallest MTU.
 *
 * Free of Android types on purpose: this is the part of the transfer that a JVM test can prove,
 * and an off-by-one here would corrupt every drive sent between two phones.
 */
object PeerLogs {

    /**
     * Base64 characters per part. 1.2 kB is about 64 frames at the default 23-byte MTU, well
     * inside the 255-frame cap, and still tiny at a negotiated 517.
     *
     * This is the most a slice may carry, not what every link gets: see [chars].
     */
    const val PART_CHARS = 1_200

    /** The envelope a slice travels in, measured with the longest ids and names it can carry. */
    private val envelope: Int by lazy {
        PeerProtocol.encode(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_LOGS,
                id = "X".repeat(6),
                name = "X".repeat(40),
                at = Long.MAX_VALUE,
                part = PeerProtocol.LogPart(
                    id = "X".repeat(48),
                    idx = MAX_PARTS,
                    total = MAX_PARTS,
                    data = "",
                ),
            ),
        ).toByteArray(Charsets.UTF_8).size
    }

    /**
     * Base64 characters one slice may carry on a link whose message budget is [cap].
     *
     * A slice is a message like any other, so its data has to leave room for the JSON around it
     * and still fit the link's budget - the size [PeerLink.offer] refuses beyond.
     *
     * The constant above was sized against the frame ceiling and not against that budget: on a
     * link at the default MTU, where the budget is 800 bytes, a 1 200-character slice encoded to
     * about 1.5 kB, `offer` refused it, and a fetch ended in "could not send the drive" before a
     * single slice left. Measured rather than guessed, so the answer follows the envelope.
     */
    fun chars(cap: Int): Int = (cap - envelope).coerceIn(0, PART_CHARS)

    /** A cap on what one transfer may cost, so a runaway file cannot hold the link forever. */
    const val MAX_PARTS = 400

    /** Gzips [json] and cuts the base64 into parts; empty when there is nothing to send. */
    fun pack(json: String, chars: Int = PART_CHARS): List<String> {
        if (json.isBlank() || chars < 1) return emptyList()
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        val encoded = Base64.getEncoder().encodeToString(out.toByteArray())
        return encoded.chunked(chars)
    }

    /** Rebuilds the JSON from parts, or null when they are incomplete or unreadable. */
    fun unpack(parts: List<String>): String? {
        if (parts.isEmpty() || parts.any { it.isBlank() }) return null
        val gz = runCatching { Base64.getDecoder().decode(parts.joinToString("")) }.getOrNull() ?: return null
        return runCatching {
            GZIPInputStream(ByteArrayInputStream(gz)).use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()
    }
}
