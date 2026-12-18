package dev.skyward.rf.meshcore

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

/**
 * A direct link to a MeshCore companion radio, such as a WADAMESH device on Wi-Fi.
 *
 * WADAMESH exposes the MeshCore companion protocol on TCP port 5000. Every frame is framed the
 * same way as the USB serial link: the host sends `<`, the length as two little-endian bytes and
 * the command; the radio answers with `>`, the length and the response. The app sends
 * `APP_START`, asks for the contact list, and folds every contact advert into the mesh table, so
 * the radio's repeaters, room servers and other nodes appear without any MQTT feed.
 *
 * Every status message starts with one debug word so a field report can name the step that
 * failed. The list is in the README under "WADAMESH debug words": NO-ADDR, BAD-ADDR,
 * CONNECT, TCP-FAIL, ASK, FRAME, SELF, LIVE, REFUSED, CLOSED, TIMEOUT, READ-FAIL,
 * POLL and OFF. Keep these words stable when the messages change.
 */
class MeshCoreCompanion(
    private val onAdvert: (MeshCore.Advert) -> Unit,
    private val onStatus: (Phase, String) -> Unit,
) {

    enum class Phase { IDLE, CONNECTING, CONNECTED, ERROR }

    @Volatile private var wanted = false
    @Volatile private var thread: Thread? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var connected = false

    private val _phase = MutableStateFlow(Phase.IDLE)
    val phase: StateFlow<Phase> = _phase

    fun isConnected(): Boolean = connected

    fun start(address: String) {
        stop()
        val target = MeshCoreFrames.parseAddress(address)
        if (target == null) {
            announce(Phase.ERROR, "BAD-ADDR type the WADAMESH address, e.g. 192.168.1.42")
            return
        }
        wanted = true
        thread = Thread({ runLoop(target.first, target.second) }, "meshcore-companion").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        wanted = false
        connected = false
        runCatching { socket?.close() }
        socket = null
        thread?.interrupt()
        thread = null
        if (_phase.value != Phase.IDLE) announce(Phase.IDLE, "OFF radio off")
    }

    private fun announce(phase: Phase, message: String) {
        _phase.value = phase
        onStatus(phase, message)
    }

    private fun runLoop(host: String, port: Int) {
        var backoff = RETRY_MIN_MS
        while (wanted) {
            var s: Socket? = null
            try {
                announce(Phase.CONNECTING, "CONNECT $host:$port")
                s = Socket()
                socket = s
                s.connect(InetSocketAddress(host, port), CONNECT_MS)
                s.soTimeout = READ_MS
                s.tcpNoDelay = true
                val input = BufferedInputStream(s.getInputStream())
                val output = BufferedOutputStream(s.getOutputStream())
                // APP_START identifies the app to the radio; the contact list follows straight
                // after it, and the radio's own self info arrives on the same stream.
                MeshCoreFrames.writeCommand(output, MeshCoreFrames.commandAppStart())
                MeshCoreFrames.writeCommand(output, byteArrayOf(MeshCoreFrames.CMD_GET_CONTACTS.toByte()))
                announce(Phase.CONNECTING, "ASK $host:$port")
                var pending = ArrayList<MeshCore.Advert>()
                var announced = false
                val seenFrames = HashSet<Int>()
                while (wanted) {
                    val frame = MeshCoreFrames.readFrame(input)
                        ?: throw IOException("CLOSED the radio closed the link")
                    val code = frame[0].toInt() and 0xFF
                    if (seenFrames.add(code)) {
                        announce(
                            Phase.CONNECTING,
                            "FRAME 0x" + String.format(Locale.US, "%02X", code) + " $host",
                        )
                    }
                    when (code) {
                        MeshCoreFrames.RESP_SELF_INFO ->
                            MeshCoreFrames.parseSelfInfo(frame)?.let {
                                announce(Phase.CONNECTING, "SELF $host")
                                onAdvert(it)
                            }

                        MeshCoreFrames.RESP_CONTACTS_START -> pending = ArrayList()

                        MeshCoreFrames.RESP_CONTACT ->
                            MeshCoreFrames.parseContact(frame)?.let { pending.add(it) }

                        MeshCoreFrames.RESP_END_OF_CONTACTS -> {
                            val count = pending.size
                            for (advert in pending) onAdvert(advert)
                            pending = ArrayList()
                            if (!announced) {
                                announced = true
                                connected = true
                                backoff = RETRY_MIN_MS
                            }
                            announce(Phase.CONNECTED, "LIVE $host · $count contacts")
                            // Contacts change as new adverts arrive, so the list is re-read.
                            if (!waitWhileWanted(POLL_MS)) break
                            announce(Phase.CONNECTED, "POLL $host")
                            MeshCoreFrames.writeCommand(output, byteArrayOf(MeshCoreFrames.CMD_GET_CONTACTS.toByte()))
                        }

                        MeshCoreFrames.RESP_ERROR -> {
                            val err = if (frame.size > 1) frame[1].toInt() and 0xFF else 0
                            throw IOException("REFUSED the radio refused the request (error $err)")
                        }
                    }
                }
            } catch (e: java.net.SocketTimeoutException) {
                if (!wanted) break
                announce(Phase.ERROR, "TIMEOUT no frame for ${READ_MS / 1000}s from $host:$port")
                if (!waitWhileWanted(backoff)) break
                backoff = (backoff * 2).coerceAtMost(RETRY_MAX_MS)
            } catch (e: Throwable) {
                if (!wanted) break
                val raw = e.message ?: "could not reach the radio"
                val word = when {
                    raw.startsWith("CLOSED ") || raw.startsWith("REFUSED ") -> ""
                    e is java.net.ConnectException -> "TCP-FAIL "
                    else -> "READ-FAIL "
                }
                announce(Phase.ERROR, word + raw)
                if (!waitWhileWanted(backoff)) break
                backoff = (backoff * 2).coerceAtMost(RETRY_MAX_MS)
            } finally {
                connected = false
                runCatching { s?.close() }
                if (socket === s) socket = null
            }
        }
    }

    /** Sleeps in short steps so [stop] ends a waiting link at once. False when stopped. */
    private fun waitWhileWanted(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (wanted && System.currentTimeMillis() < end) {
            try {
                Thread.sleep(200)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return wanted
    }

    private companion object {
        const val CONNECT_MS = 5_000
        const val READ_MS = 15_000
        const val POLL_MS = 60_000L
        const val RETRY_MIN_MS = 2_000L
        const val RETRY_MAX_MS = 30_000L
    }
}

/**
 * The wire side of the companion link: framing, commands and the contact record.
 *
 * Public rather than internal so the phone's unit tests can drive it across the module boundary.
 */
object MeshCoreFrames {

    const val CMD_APP_START = 0x01
    const val CMD_GET_CONTACTS = 0x04

    const val RESP_OK = 0x00
    const val RESP_ERROR = 0x01
    const val RESP_CONTACTS_START = 0x02
    const val RESP_CONTACT = 0x03
    const val RESP_END_OF_CONTACTS = 0x04
    const val RESP_SELF_INFO = 0x05

    const val DEFAULT_PORT = 5000

    /** A contact record: 1 code + 32 key + type + flags + path_len + 64 path + 32 name + 4+4+4+4. */
    const val CONTACT_FRAME = 148

    private const val MAX_FRAME = 4096

    /** `APP_START`: code, seven reserved bytes, then the app name. */
    fun commandAppStart(appName: String = "Signal_IntelGo"): ByteArray {
        val name = appName.toByteArray(Charsets.UTF_8)
        val out = ByteArray(8 + name.size)
        out[0] = CMD_APP_START.toByte()
        System.arraycopy(name, 0, out, 8, name.size)
        return out
    }

    /** Host frame: `<` + length (little-endian u16) + payload. */
    fun encodeCommand(payload: ByteArray): ByteArray {
        val out = ByteArray(3 + payload.size)
        out[0] = '<'.code.toByte()
        out[1] = (payload.size and 0xFF).toByte()
        out[2] = ((payload.size shr 8) and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 3, payload.size)
        return out
    }

    fun writeCommand(output: OutputStream, payload: ByteArray) {
        output.write(encodeCommand(payload))
        output.flush()
    }

    /** One device frame, or null when the stream ends. Skips bytes before the `>` marker. */
    fun readFrame(input: InputStream): ByteArray? {
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '>'.code) break
        }
        val lo = input.read()
        val hi = input.read()
        if (lo < 0 || hi < 0) return null
        val length = lo or (hi shl 8)
        if (length > MAX_FRAME) throw IOException("a frame of $length bytes")
        val payload = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(payload, read, length - read)
            if (n < 0) return null
            read += n
        }
        return payload
    }

    /**
     * One contact record as the radio stores it. The name is fixed-width UTF-8, the position is
     * millionths of a degree, and a zero pair means the node shares no location.
     */
    fun parseContact(frame: ByteArray): MeshCore.Advert? {
        if (frame.size < CONTACT_FRAME) return null
        if ((frame[0].toInt() and 0xFF) != RESP_CONTACT) return null
        val pubkey = hexOf(frame, 1, 32)
        if (pubkey.isBlank()) return null
        var i = 33
        val type = frame[i++].toInt() and 0xFF
        i++ // flags
        val pathLen = frame[i++].toInt() and 0xFF
        i += 64
        val name = cstring(frame, i, 32)
        i += 32
        val advAt = u32(frame, i)
        i += 4
        val latRaw = i32(frame, i)
        i += 4
        val lonRaw = i32(frame, i)
        val lat = cleanCoord(latRaw / 1_000_000.0, 90.0)
        val lon = cleanCoord(lonRaw / 1_000_000.0, 180.0)
        val role = when (type) {
            1 -> MeshCore.Role.CHAT
            2 -> MeshCore.Role.REPEATER
            3 -> MeshCore.Role.ROOM
            4 -> MeshCore.Role.SENSOR
            else -> MeshCore.Role.UNKNOWN
        }
        val hops = if (pathLen == 0xFF) 0 else pathLen and 0x3F
        val at = if (advAt in 1_000_000_000L..4_000_000_000L) advAt * 1000L else 0L
        return MeshCore.Advert(
            pubkey = pubkey,
            name = name,
            role = role,
            lat = if (lat != null && lon != null) lat else null,
            lon = if (lat != null && lon != null) lon else null,
            at = at,
            hops = hops,
        )
    }

    /** The radio's own node from `SELF_INFO`, so the device the phone is linked to is on the map. */
    fun parseSelfInfo(frame: ByteArray): MeshCore.Advert? {
        if (frame.size < 58) return null
        if ((frame[0].toInt() and 0xFF) != RESP_SELF_INFO) return null
        val pubkey = hexOf(frame, 4, 32)
        if (pubkey.isBlank()) return null
        val latRaw = i32(frame, 36)
        val lonRaw = i32(frame, 40)
        val lat = cleanCoord(latRaw / 1_000_000.0, 90.0)
        val lon = cleanCoord(lonRaw / 1_000_000.0, 180.0)
        val name = if (frame.size > 58) {
            String(frame, 58, frame.size - 58, Charsets.UTF_8).filter { it.code in 32..126 }.trim().take(48)
        } else {
            ""
        }
        return MeshCore.Advert(
            pubkey = pubkey,
            name = name.ifBlank { "WADAMESH " + pubkey.take(6) },
            role = MeshCore.Role.CHAT,
            lat = if (lat != null && lon != null) lat else null,
            lon = if (lat != null && lon != null) lon else null,
        )
    }

    /**
     * "192.168.1.42", "192.168.1.42:5000" and "http://192.168.1.42/" all reach the same device.
     * A bare address uses the companion port 5000.
     */
    fun parseAddress(raw: String): Pair<String, Int>? {
        var text = raw.trim()
        val scheme = text.indexOf("://")
        if (scheme >= 0) text = text.substring(scheme + 3)
        text = text.substringBefore('/').substringBefore('?').substringBefore('#').trim()
        if (text.isEmpty()) return null
        val host: String
        val portText: String?
        if (text.startsWith("[")) {
            val close = text.indexOf(']')
            if (close < 0) return null
            host = text.substring(1, close)
            portText = text.substring(close + 1).takeIf { it.isNotEmpty() }?.removePrefix(":")
        } else {
            host = text.substringBefore(':')
            portText = if (text.contains(':')) text.substringAfter(':') else null
        }
        if (host.isEmpty()) return null
        val port = if (portText == null) {
            DEFAULT_PORT
        } else {
            val typed = portText.toIntOrNull() ?: return null
            if (typed !in 1..65535) return null
            typed
        }
        return host to port
    }

    private fun cleanCoord(value: Double, limit: Double): Double? {
        if (!value.isFinite()) return null
        if (value !in -limit..limit) return null
        if (value == 0.0) return null
        return value
    }

    private fun cstring(frame: ByteArray, from: Int, len: Int): String {
        var end = from
        while (end < from + len && end < frame.size && frame[end].toInt() != 0) end++
        return String(frame, from, end - from, Charsets.UTF_8)
            .filter { it.code in 32..126 }
            .trim()
            .take(48)
    }

    private fun hexOf(b: ByteArray, from: Int, len: Int): String {
        val sb = StringBuilder(len * 2)
        for (i in from until from + len) sb.append(String.format(Locale.US, "%02X", b[i].toInt() and 0xFF))
        return sb.toString()
    }

    private fun u32(b: ByteArray, i: Int): Long =
        (b[i].toLong() and 0xFF) or
            ((b[i + 1].toLong() and 0xFF) shl 8) or
            ((b[i + 2].toLong() and 0xFF) shl 16) or
            ((b[i + 3].toLong() and 0xFF) shl 24)

    private fun i32(b: ByteArray, i: Int): Int = u32(b, i).toInt()
}
