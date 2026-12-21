package dev.skyward.rf.peer

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Wire format for the two-device link.
 *
 * Both ends are the same kind of peer. There is no host and no follower: neither phone assigns
 * the other a scan, rewrites its settings or speaks for it. What travels is what each side has
 * to offer - the networks and advertisers its own radios heard, its fix, its boards and the
 * entities it has logged - so your own two devices, or two friends' phones, end up holding the
 * same intel without either of them being in charge.
 *
 * A file crosses the link only when a person chooses one (see [KIND_FILE]). It is compressed when
 * that helps, split into parts sized to that link, checked by size and SHA-256, and confirmed by
 * the receiver. Snapshots pause while a file is in flight, so a big transfer does not starve the
 * live sweep or silently corrupt a file.
 *
 * Data only, deliberately: nothing here asks the other end to do anything. There is no command
 * kind, no recording control and no screen role, because a shared observation is not an
 * instruction, and a link that cannot act on the far end cannot be used to drive it.
 *
 * Kept free of Android and of the app's own models on purpose: this is the one part of the
 * feature that can be tested on the JVM, and a protocol that drifts silently between two phones
 * is exactly the kind of fault no build catches.
 *
 * Messages are one JSON object per line. Anything unreadable is dropped rather than closing the
 * link - a half-written line while the other phone is sending is normal, not fatal.
 */
object PeerProtocol {

    /**
     * Bumped when the link stops being what the old one was. Version 5 adds the file transfer -
     * a header, its parts and an acknowledgement - so a build that still speaks version 4 is
     * refused rather than half-linked into a transfer it cannot finish.
     */
    const val VERSION = 5

    const val KIND_SKY = "sky"

    /** Messages carrying a file: its header, its parts and the receiver's acknowledgement. */
    const val KIND_FILE = "file"

    /** Whose phone is on the other end: a second device of yours, or one a friend is holding. */
    const val SHARE_OWN = "own"
    const val SHARE_FRIEND = "friend"

    /** Discovery payloads. They are UDP datagrams, so they stay tiny and plain. */
    const val PROBE = "SKYWARD?"
    const val HERE = "SKYWARD!"

    @Serializable
    data class Ap(val id: String, val name: String, val rssi: Int, val ch: Int = 0)

    @Serializable
    data class Device(val id: String, val name: String, val rssi: Int)

    /**
     * One entity this phone has logged, offered to the other one.
     *
     * [layer] is the Layer name. The position is where it was caught, not where the object is
     * now, so the receiver plots only fixed catches. Satellite, aircraft and drone catches stay
     * in the shared intel table and are passed on, but are not drawn at the catch spot.
     */
    @Serializable
    data class Entity(
        val layer: String,
        val id: String,
        val name: String,
        val lat: Double,
        val lon: Double,
    ) {
        val key: String get() = "$layer:$id"
    }

    /** The header of one file on its way over: what it is, how big, its checksum and part count. */
    @Serializable
    data class FileInfo(
        val id: String,
        val name: String,
        val mime: String = "application/octet-stream",
        val size: Int,
        val sha256: String,
        val total: Int,
        val gzip: Boolean = false,
    )

    /** One base64 slice of a file; [idx] runs 0 until [FileInfo.total] - 1. */
    @Serializable
    data class FilePart(val id: String, val idx: Int, val data: String)

    /** The receiver's answer once a file has been saved or refused. */
    @Serializable
    data class FileAck(val id: String, val ok: Boolean, val why: String = "")

    @Serializable
    data class Message(
        val v: Int = VERSION,
        val kind: String = KIND_SKY,
        /**
         * Which choice this phone has made: [SHARE_OWN] or [SHARE_FRIEND].
         *
         * It travels so the other end can compare instead of assuming. Blank when the sender has
         * no choice to announce - the desk only listens, and a build older than this field says
         * nothing - and a blank one is taken as agreeing. See [PeerShare].
         */
        val share: String = "",
        val id: String = "",
        val name: String = "",
        val lat: Double? = null,
        val lon: Double? = null,
        val sats: Int = 0,
        val at: Long = 0L,
        /** Full table sizes: [wifi] and [ble] are only the strongest slice the pipe carries. */
        val wifiTotal: Int = 0,
        val bleTotal: Int = 0,
        /** Whether the other phone is using a GPS fix of its own, and its cellular radio. */
        val gpsUsed: Boolean = false,
        val cellUsed: Boolean = false,
        val wifi: List<Ap> = emptyList(),
        val ble: List<Device> = emptyList(),
        /** Whether this phone is recording a drive right now, and what it called that drive. */
        val recording: Boolean = false,
        val recordName: String = "",
        /**
         * Intel from this phone's own ESP32 boards, carried alongside its sweep so the other
         * phone holds it too. The record of it stays with the board that heard it.
         */
        val boardWifi: List<Ap> = emptyList(),
        val boardBle: List<Device> = emptyList(),
        val boardWifiTotal: Int = 0,
        val boardBleTotal: Int = 0,
        /** Entities this phone has logged; [entityTotal] is the table it was sampled from. */
        val entities: List<Entity> = emptyList(),
        val entityTotal: Int = 0,
        /** A file's header, one of its parts, or the receiver's answer; at most one is set. */
        val fileInfo: FileInfo? = null,
        val filePart: FilePart? = null,
        val fileAck: FileAck? = null,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun encode(message: Message): String = json.encodeToString(Message.serializer(), message)

    fun decode(line: String): Message? {
        val text = line.trim()
        if (text.isEmpty() || text.length > 64_000) return null
        val message = runCatching {
            json.decodeFromString(Message.serializer(), text)
        }.getOrNull() ?: return null
        // A different version is not something to guess about: both phones must agree, or one
        // of them reads the other's fields as nonsense.
        if (message.v != VERSION) return null
        if (message.kind.isBlank()) return null
        return message
    }
}
