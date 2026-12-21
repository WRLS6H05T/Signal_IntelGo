package dev.skyward.rf.peer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Packaging for a file sent over the BLE peer link.
 *
 * The live sweep still owns the link's budget, so a file is compressed when that makes it
 * smaller, encoded as base64, split into parts that each fit one message at the link's own
 * MTU, and reassembled and checked on arrival by size and SHA-256. The checksum is what
 * stops a lost or mixed part from being saved as a valid file.
 *
 * Free of Android types on purpose: this is the part a JVM test can prove, and an off-by-one
 * here would corrupt every file sent between two phones.
 */
object PeerFiles {

    /** The most a single file may be before compression, in bytes. */
    const val MAX_BYTES = 512 * 1024

    /** Base64 characters one part may carry; a narrower link gets fewer, see [chars]. */
    const val PART_CHARS = 1_200

    /** The most parts one transfer may span, so a large file cannot hold the link forever. */
    const val MAX_PARTS = 1_200

    private const val NAME_CHARS = 80

    /** Device names Windows refuses as files, even with an extension after them. */
    private val reservedNames = setOf("CON", "PRN", "AUX", "NUL") +
        (1..9).flatMap { listOf("COM$it", "LPT$it") }

    sealed class Plan {
        /** [info] and [parts] are ready to send on one link. */
        class Ready(val info: PeerProtocol.FileInfo, val parts: List<PeerProtocol.FilePart>) : Plan()

        /** Why the file will not go, in words the card can show. */
        class Refused(val why: String) : Plan()
    }

    sealed class Unpack {
        class Ok(val bytes: ByteArray) : Unpack()
        class Refused(val why: String) : Unpack()
    }

    /** The JSON around one file part on the wire, measured with the longest fields it carries. */
    private val partEnvelope: Int by lazy {
        PeerProtocol.encode(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_FILE,
                id = "X".repeat(6),
                name = "X".repeat(24),
                at = Long.MAX_VALUE,
                share = PeerProtocol.SHARE_FRIEND,
                filePart = PeerProtocol.FilePart(
                    id = "X".repeat(24),
                    idx = MAX_PARTS,
                    data = "",
                ),
            ),
        ).toByteArray(Charsets.UTF_8).size
    }

    /**
     * Base64 characters one part may carry on a link whose message budget is [cap].
     *
     * A part is a message like any other, so its data has to leave room for the JSON around
     * it and still fit the link's budget - the size [PeerLink.offer] refuses beyond.
     */
    fun chars(cap: Int): Int = (cap - partEnvelope).coerceIn(0, PART_CHARS)

    /**
     * The header message is larger than a part because it carries the name, size and checksum.
     * Callers check it against the link cap before sending; this is the worst case it can take
     * with the fields this object writes.
     */
    private fun headerFits(cap: Int, info: PeerProtocol.FileInfo, deviceName: String): Boolean =
        PeerProtocol.encode(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_FILE,
                id = "XXXXXX",
                name = deviceName.take(24),
                at = Long.MAX_VALUE,
                share = PeerProtocol.SHARE_FRIEND,
                fileInfo = info,
            ),
        ).toByteArray(Charsets.UTF_8).size <= cap

    /** A file name safe to save on any platform: no folders, control characters or rejected characters. */
    fun safeName(raw: String): String {
        val leaf = raw.replace('\\', '/').substringAfterLast('/')
        val cleaned = buildString {
            for (ch in leaf) {
                append(if (ch.isISOControl() || ch in "\\/:*?\"<>|") '_' else ch)
            }
        }.trim().trim('.')
        val base = cleaned.ifBlank { "shared-file.bin" }
        val fallback = if (base.substringBefore('.').uppercase() in reservedNames) "_$base" else base
        if (fallback.length <= NAME_CHARS) return fallback
        val dot = fallback.lastIndexOf('.')
        val ext = if (dot > 0 && fallback.length - dot <= 12) fallback.substring(dot) else ""
        return fallback.take((NAME_CHARS - ext.length).coerceAtLeast(1)) + ext
    }

    /** The file to write in [dir], adding a number instead of overwriting a file already there. */
    fun uniqueFile(dir: File, rawName: String): File {
        val safe = safeName(rawName)
        val dot = safe.lastIndexOf('.')
        val base = if (dot > 0) safe.substring(0, dot) else safe
        val ext = if (dot > 0) safe.substring(dot) else ""
        var file = File(dir, safe)
        var n = 2
        while (file.exists()) {
            file = File(dir, "$base-$n$ext")
            n++
        }
        return file
    }

    /**
     * Plans [bytes] for a link whose message budget is [cap].
     *
     * The original name is sanitised, the payload is gzipped only when that makes it smaller,
     * and the result is cut into parts sized to this link. A null [bytes] or a file over
     * [MAX_BYTES] is refused with words rather than sent halfway.
     */
    fun plan(
        name: String,
        mime: String,
        bytes: ByteArray,
        cap: Int,
    ): Plan {
        if (bytes.size > MAX_BYTES) {
            return Plan.Refused("the file is larger than ${MAX_BYTES / 1024} KB")
        }
        val chars = chars(cap)
        if (chars < 1) return Plan.Refused("the link is too narrow to carry a file")
        val gzipped = runCatching {
            val out = ByteArrayOutputStream()
            GZIPOutputStream(out).use { it.write(bytes) }
            out.toByteArray()
        }.getOrNull()
        val useGzip = gzipped != null && gzipped.size + 64 < bytes.size
        val wire = if (useGzip) gzipped!! else bytes
        val encoded = Base64.getEncoder().encodeToString(wire)
        val chunks = if (encoded.isEmpty()) listOf("") else encoded.chunked(chars)
        if (chunks.size > MAX_PARTS) return Plan.Refused("the file is too large for this link")
        val id = UUID.randomUUID().toString().replace("-", "").take(24)
        val info = PeerProtocol.FileInfo(
            id = id,
            name = safeName(name),
            mime = mime.ifBlank { "application/octet-stream" }.take(80),
            size = bytes.size,
            sha256 = sha256Hex(bytes),
            total = chunks.size,
            gzip = useGzip,
        )
        if (!headerFits(cap, info, "X".repeat(24))) {
            return Plan.Refused("the link is too narrow to carry this file name")
        }
        val parts = chunks.mapIndexed { idx, data ->
            PeerProtocol.FilePart(id = id, idx = idx, data = data)
        }
        return Plan.Ready(info, parts)
    }

    /** Rebuilds the original bytes from [parts], checking size and checksum. */
    fun unpack(info: PeerProtocol.FileInfo, parts: List<String?>): Unpack {
        if (info.total <= 0 || info.total > MAX_PARTS) return Unpack.Refused("the file header was not valid")
        if (info.size < 0 || info.size > MAX_BYTES) return Unpack.Refused("the file size was not valid")
        if (parts.size != info.total || parts.any { it == null || it.length > PART_CHARS }) {
            return Unpack.Refused("the file did not arrive whole")
        }
        val encoded = parts.joinToString("") { it.orEmpty() }
        val decoded = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
            ?: return Unpack.Refused("the file did not decode")
        val raw = if (info.gzip) {
            runCatching {
                GZIPInputStream(ByteArrayInputStream(decoded)).use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8_192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BYTES) return Unpack.Refused("the file was too large")
                    }
                    out.toByteArray()
                }
            }.getOrNull() ?: return Unpack.Refused("the file did not unpack")
        } else {
            if (decoded.size > MAX_BYTES) return Unpack.Refused("the file was too large")
            decoded
        }
        if (raw.size != info.size) return Unpack.Refused("the file size did not match")
        if (!sha256Hex(raw).equals(info.sha256, ignoreCase = true)) {
            return Unpack.Refused("the file checksum did not match")
        }
        return Unpack.Ok(raw)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
