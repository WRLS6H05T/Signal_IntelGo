package dev.skyward.rf.sdr

import java.util.Locale

/**
 * ESPsoup packet-catcher frames and BLE advertising decoders.
 *
 * The ESPsoup firmware can demodulate BLE on the chip with `GFSK ... 0` and sends `GPK` frames:
 * a text header line followed by the de-whitened BLE PDU and CRC bytes. Nothing here touches
 * Android, so the framing and every decoder can be tested on the JVM.
 */
object EspSoup {

    /** One `GPK` packet from the firmware's GFSK catcher. */
    data class GfskPacket(
        val seq: Long,
        val timeUs: Long,
        val payload: ByteArray,
        val flags: Int,
        val rssiDbfs10: Int,
        val cfoHz: Int,
        val devHz: Int,
        val errors: Int,
        val crcOk: Boolean,
        val crcStored: Long,
        val crcValid: Boolean,
    )

    /** One decoded radio find shown in the ESPsoup findings list. */
    data class Find(
        val key: String,
        val name: String,
        val kind: String,
        val detail: String,
        val address: String,
        val rssiDbfs: Float,
        val channelMhz: Int,
        val tracker: Boolean = false,
        val packets: Int = 1,
        val firstSeenMs: Long = 0L,
        val lastSeenMs: Long = 0L,
    ) {
        val title: String get() = name.ifBlank { kind }
    }

    /**
     * Incremental parser for the `GPK` stream.
     *
     * A frame is `GPK seq t_us n flags rssi10 cfo dev errs crc32\n` followed by exactly `n`
     * payload bytes. The next frame starts immediately after the payload, with no separator.
     * Non-`GPK` lines (the `OK GFSK ...` start line, `END GFSK ...`) are reported through [lines].
     */
    class GfskParser {
        private var buf = ByteArray(0)
        val lines = ArrayList<String>()

        /** True after the firmware's `END GFSK ...` line has been seen. */
        var ended: Boolean = false
            private set

        fun reset() {
            buf = ByteArray(0)
            lines.clear()
            ended = false
        }

        fun feed(data: ByteArray): List<GfskPacket> {
            if (data.isEmpty()) return emptyList()
            val joined = ByteArray(buf.size + data.size)
            System.arraycopy(buf, 0, joined, 0, buf.size)
            System.arraycopy(data, 0, joined, buf.size, data.size)
            buf = joined
            val out = ArrayList<GfskPacket>()
            var at = 0
            while (at < buf.size) {
                if (!startsWithAt(at, "GPK ")) {
                    val nl = indexOfNewline(at)
                    if (nl < 0) break
                    val line = String(buf, at, nl - at, Charsets.US_ASCII).trim()
                    if (line.isNotEmpty()) {
                        lines.add(line)
                        if (line.startsWith("END ")) ended = true
                    }
                    at = nl + 1
                    continue
                }
                val nl = indexOfNewline(at)
                if (nl < 0) break
                val header = String(buf, at, nl - at, Charsets.US_ASCII).trim()
                val t = header.split(Regex("\\s+"))
                if (t.size < 10 || t[0] != "GPK") {
                    at = nl + 1
                    continue
                }
                val seq = t[1].toLongOrNull()
                val timeUs = t[2].toLongOrNull()
                val n = t[3].toIntOrNull()
                val flags = t[4].toIntOrNull()
                val rssi10 = t[5].toIntOrNull()
                val cfo = t[6].toIntOrNull()
                val dev = t[7].toIntOrNull()
                val errs = t[8].toIntOrNull()
                val crc = t[9].toLongOrNull(16)
                if (seq == null || timeUs == null || n == null || flags == null || rssi10 == null ||
                    cfo == null || dev == null || errs == null || crc == null || n < 0 || n > 2048
                ) {
                    at = nl + 1
                    continue
                }
                val payloadAt = nl + 1
                if (buf.size < payloadAt + n) break
                val payload = buf.copyOfRange(payloadAt, payloadAt + n)
                val valid = n > 0 && EspSdr.crc32(payload) == crc
                out.add(GfskPacket(seq, timeUs, payload, flags, rssi10, cfo, dev, errs, (flags and 1) != 0, crc, valid))
                at = payloadAt + n
            }
            buf = if (at > 0) buf.copyOfRange(at, buf.size) else buf
            return out
        }

        private fun startsWithAt(at: Int, s: String): Boolean {
            if (at + s.length > buf.size) return false
            for (i in s.indices) if (buf[at + i].toInt() != s[i].code) return false
            return true
        }

        private fun indexOfNewline(from: Int): Int {
            for (i in from until buf.size) if (buf[i].toInt() == 10) return i
            return -1
        }
    }

    /** Flags in the GPK frame. */
    const val FLAG_CRC_OK: Int = 1
    const val FLAG_TRUNCATED: Int = 2
    const val FLAG_BLE_PDU: Int = 4
    const val FLAG_LEN_OVER: Int = 8

    private val COMPANY_NAMES: Map<Int, String> = mapOf(
        0x0006 to "Microsoft",
        0x004C to "Apple",
        0x0075 to "Samsung",
        0x0080 to "Tile",
        0x0083 to "Tile",
        0x00E0 to "Google",
        0x0499 to "Ruuvi",
        0x0059 to "Govee",
        0xFE95 to "Xiaomi",
        0xEC88 to "Govee",
        0x02E5 to "Espressif",
        0x0001 to "Ericsson",
        0x000A to "Cambridge Silicon Radio",
        0x00D7 to "Quuppa",
        0x0157 to "Huawei",
        0x01DA to "Logitech",
        0x0171 to "Amazon",
        0x0131 to "Sony",
        0x012D to "Sony",
        0x0219 to "Beats",
        0x0073 to "Bose",
    )

    /**
     * Decodes one BLE advertising PDU from a GFSK packet.
     *
     * The firmware sends the de-whitened PDU including its 2-byte header and 3-byte CRC. We accept
     * only BLE PDU frames and use the header length to bound the AD structures, so a truncated
     * last packet never turns compressed bytes into a fake name.
     */
    fun decodeBle(packet: GfskPacket, channelMhz: Int, nowMs: Long = System.currentTimeMillis()): Find? {
        if ((packet.flags and FLAG_BLE_PDU) == 0) return null
        if (packet.payload.size < 5) return null
        if ((packet.flags and FLAG_LEN_OVER) != 0) return null
        val pdu = packet.payload
        val header = pdu[0].toInt() and 0xFF
        val pduType = header and 0x0F
        val txAdd = (header and 0x40) != 0
        val len = pdu[1].toInt() and 0xFF
        val end = minOf(2 + len, pdu.size - 3)
        if (end < 8) return null

        // Types with AdvA first: ADV_IND, ADV_DIRECT_IND, ADV_NONCONN_IND, SCAN_RSP, ADV_SCAN_IND.
        val advAAt = when (pduType) {
            0, 1, 2, 4, 6 -> 2
            3, 5 -> 2
            else -> return null
        }
        val address = addressAt(pdu, advAAt) ?: return null
        val dataAt = when (pduType) {
            0, 1, 2, 4, 6 -> advAAt + 6
            3, 5 -> advAAt + 12
            else -> return null
        }
        val dataEnd = if (pduType == 3 || pduType == 5) dataAt else minOf(end, pdu.size - 3)
        val adData = if (dataAt <= dataEnd) pdu.copyOfRange(dataAt, dataEnd) else ByteArray(0)

        var name = ""
        var kind = when (pduType) {
            4 -> "BLE scan response"
            else -> "BLE advertising"
        }
        val detail = ArrayList<String>()
        var tracker = false
        var serviceUuid: String? = null
        val mfr = HashMap<Int, ByteArray>()
        val serviceData = ArrayList<Pair<Int, ByteArray>>()

        var i = 0
        while (i < adData.size) {
            val itemLen = adData[i].toInt() and 0xFF
            if (itemLen == 0) break
            if (i + itemLen + 1 > adData.size) break
            val adType = adData[i + 1].toInt() and 0xFF
            val value = adData.copyOfRange(i + 2, i + 1 + itemLen)
            i += 1 + itemLen
            when (adType) {
                0x01 -> {
                    val flags = value.firstOrNull()?.toInt()?.and(0xFF) ?: 0
                    detail.add("flags 0x%02X".format(flags))
                }
                0x02, 0x03 -> {
                    if (value.size >= 2) {
                        serviceUuid = "0x%04X".format(le16(value, 0))
                        detail.add("service $serviceUuid")
                    }
                }
                0x08, 0x09 -> {
                    val s = sanitizeName(value)
                    if (s.isNotBlank()) {
                        name = s
                        if (adType == 0x08) kind = "BLE short name"
                    }
                }
                0x0A -> value.firstOrNull()?.let { detail.add("TX ${it.toInt()} dBm") }
                0x16 -> {
                    if (value.size >= 2) {
                        val uuid = le16(value, 0)
                        serviceData.add(uuid to value.copyOfRange(2, value.size))
                    }
                }
                0xFE -> {
                    if (value.size >= 2) {
                        val company = le16(value, 0)
                        mfr[company] = value.copyOfRange(2, value.size)
                    }
                }
                else -> Unit
            }
        }

        for ((company, data) in mfr) {
            when (company) {
                0x004C -> decodeApple(data)?.let { d ->
                    if (d.first) {
                        tracker = true
                        if (name.isBlank()) name = "Apple Find My"
                    } else if ((data[0].toInt() and 0xFF) == 0x02 && (data.size < 2 || (data[1].toInt() and 0xFF) == 0x15)) {
                        kind = "iBeacon"
                        if (name.isBlank()) name = "iBeacon"
                    }
                    if (d.second.isNotBlank()) detail.add(d.second)
                }
                0x0075 -> {
                    tracker = true
                    if (name.isBlank()) name = "Samsung SmartTag"
                    detail.add("Samsung tracker")
                }
                0x0080, 0x0083 -> {
                    tracker = true
                    if (name.isBlank()) name = "Tile tracker"
                    detail.add("Tile tracker")
                }
                0x00E0 -> {
                    val fastPair = data.isNotEmpty() && data[0].toInt() == 0x00
                    if (fastPair) detail.add("Google Fast Pair")
                    else detail.add("Google advert")
                    if (name.isBlank()) name = if (fastPair) "Google Fast Pair" else "Google device"
                }
                0x0499 -> decodeRuuvi(data)?.let { s ->
                    if (name.isBlank()) name = "RuuviTag"
                    detail.add(s)
                }
                else -> {
                    val cname = COMPANY_NAMES[company] ?: "company 0x%04X".format(company)
                    detail.add(cname)
                }
            }
        }

        for ((uuid, data) in serviceData) {
            when (uuid) {
                0xFEAA -> decodeEddystone(data)?.let { d ->
                    if (name.isBlank()) name = d.first
                    if (kind == "BLE advertising" || kind == "BLE scan response") kind = d.first
                    detail.add(d.second)
                }
                0xFCD2 -> decodeBthome(data)?.let { d ->
                    if (name.isBlank()) name = d.first
                    if (kind == "BLE advertising" || kind == "BLE scan response") kind = "BTHome sensor"
                    detail.add(d.second)
                }
                else -> detail.add("service data 0x%04X".format(uuid))
            }
        }

        if (serviceUuid != null && name.isBlank()) {
            name = when (serviceUuid) {
                "0xFEAA" -> "Eddystone"
                "0xFCD2" -> "BTHome sensor"
                "0x181A" -> "Env sensor"
                else -> "BLE service $serviceUuid"
            }
        }

        // A tracker signature is more useful than a generic local name.
        if (tracker && name.isBlank()) name = "BLE tracker"
        val shownName = name.ifBlank { "Unnamed BLE device" }
        val body = detail.joinToString(" · ")
        val rssi = packet.rssiDbfs10 / 10f
        val kindText = if (tracker) "Tracker · $kind" else kind
        return Find(
            key = address,
            name = shownName,
            kind = kindText,
            detail = if (body.isBlank()) {
                (if (txAdd) "random address" else "public address")
            } else {
                body + (if (txAdd) " · random address" else "")
            },
            address = address,
            rssiDbfs = rssi,
            channelMhz = channelMhz,
            tracker = tracker,
            packets = 1,
            firstSeenMs = nowMs,
            lastSeenMs = nowMs,
        )
    }

    /** Merges a fresh find into the map and returns the newest-first list. */
    fun merge(existing: Map<String, Find>, fresh: Find, limit: Int = 100): List<Find> {
        val old = existing[fresh.key]
        val merged = if (old == null) {
            fresh
        } else {
            val betterName = if (old.name.isBlank() || old.name == "Unnamed BLE device" || old.name.startsWith("BLE service")) {
                fresh.name.ifBlank { old.name }
            } else {
                old.name
            }
            val betterDetail = when {
                fresh.detail.isNotBlank() && (old.detail.isBlank() || fresh.detail.length > old.detail.length) -> fresh.detail
                else -> old.detail
            }
            old.copy(
                name = betterName,
                kind = if (old.tracker || fresh.tracker) "Tracker · " + old.kind.removePrefix("Tracker · ") else old.kind,
                detail = betterDetail,
                rssiDbfs = fresh.rssiDbfs,
                channelMhz = fresh.channelMhz,
                tracker = old.tracker || fresh.tracker,
                packets = old.packets + 1,
                lastSeenMs = maxOf(old.lastSeenMs, fresh.lastSeenMs),
            )
        }
        val next = LinkedHashMap(existing)
        next[fresh.key] = merged
        return next.values.sortedByDescending { it.lastSeenMs }.take(limit)
    }

    // ---------------- individual decoders ----------------

    private fun decodeApple(data: ByteArray): Pair<Boolean, String>? {
        if (data.isEmpty()) return null
        return when (data[0].toInt() and 0xFF) {
            0x02 -> {
                // iBeacon: type 02, length 15, UUID(16), major(2 BE), minor(2 BE), tx power.
                if (data.size < 23 || (data[1].toInt() and 0xFF) != 0x15) return null
                val uuid = formatUuid(data, 2)
                val major = be16(data, 18)
                val minor = be16(data, 20)
                val tx = data[22].toInt()
                false to "iBeacon $uuid major $major minor $minor TX $tx dBm"
            }
            0x12 -> {
                if (data.size >= 2 && (data[1].toInt() and 0xFF) == 0x19) {
                    true to "Apple Find My / AirTag advert"
                } else {
                    false to "Apple Find My advert"
                }
            }
            0x10 -> false to "Apple Nearby Info"
            0x0F -> false to "Apple Nearby Action"
            0x0D -> false to "Apple Handoff"
            0x07 -> false to "Apple Proximity Pairing"
            0x05 -> false to "Apple AirDrop"
            else -> false to "Apple advert 0x%02X".format(data[0].toInt() and 0xFF)
        }
    }

    private fun decodeEddystone(data: ByteArray): Pair<String, String>? {
        if (data.isEmpty()) return null
        return when (data[0].toInt() and 0xFF) {
            0x00 -> {
                if (data.size < 18) return null
                val ns = hex(data, 2, 10)
                val inst = hex(data, 12, 6)
                "Eddystone-UID" to "UID $ns / $inst"
            }
            0x10 -> {
                if (data.size < 4) return null
                val url = eddystoneUrl(data, 1)
                if (url.isBlank()) return null
                "Eddystone-URL" to url
            }
            0x20 -> {
                if (data.size < 14) return null
                val batteryMv = be16(data, 2)
                val temp = beSigned16(data, 4) / 256.0
                val adv = be32(data, 6)
                "Eddystone-TLM" to "battery %.3f V · %.2f °C · adv %d".format(Locale.US, batteryMv / 1000.0, temp, adv)
            }
            0x30 -> "Eddystone-EID" to "EID"
            else -> null
        }
    }

    private fun eddystoneUrl(data: ByteArray, txAt: Int): String {
        if (data.size <= txAt + 1) return ""
        val scheme = when (data[txAt + 1].toInt() and 0xFF) {
            0x00 -> "http://www."
            0x01 -> "https://www."
            0x02 -> "http://"
            0x03 -> "https://"
            else -> "https://"
        }
        val sb = StringBuilder(scheme)
        for (i in txAt + 2 until data.size) {
            val b = data[i].toInt() and 0xFF
            sb.append(
                when (b) {
                    in 0x20..0x7E -> b.toChar()
                    0x00 -> ".com/"
                    0x01 -> ".org/"
                    0x02 -> ".edu/"
                    0x03 -> ".net/"
                    0x04 -> ".info/"
                    0x05 -> ".biz/"
                    0x06 -> ".gov/"
                    0x07 -> ".com"
                    0x08 -> ".org"
                    0x09 -> ".edu"
                    0x0A -> ".net"
                    0x0B -> ".info"
                    0x0C -> ".biz"
                    0x0D -> ".gov"
                    else -> ""
                },
            )
        }
        return sb.toString()
    }

    private fun decodeBthome(data: ByteArray): Pair<String, String>? {
        if (data.size < 2) return null
        val info = data[0].toInt() and 0xFF
        val encrypted = (info and 0x01) != 0
        val parts = ArrayList<String>()
        var i = 1
        while (i < data.size) {
            val id = data[i].toInt() and 0xFF
            i++
            fun need(n: Int): Boolean = i + n <= data.size
            val s = when (id) {
                0x00 -> { if (!need(1)) break; val v = data[i].toInt() and 0xFF; i += 1; "packet $v" }
                0x01 -> { if (!need(1)) break; val v = data[i].toInt() and 0xFF; i += 1; "battery $v%" }
                0x02 -> {
                    if (!need(2)) break
                    val v = signed16(data, i); i += 2
                    "temp %.2f °C".format(Locale.US, v / 100.0)
                }
                0x03 -> {
                    if (!need(2)) break
                    val v = le16(data, i); i += 2
                    "humidity %.2f%%".format(Locale.US, v / 100.0)
                }
                0x04 -> {
                    if (!need(3)) break
                    val v = le24(data, i); i += 3
                    "pressure %.2f hPa".format(Locale.US, v / 100.0)
                }
                0x05 -> {
                    if (!need(3)) break
                    val v = le24(data, i); i += 3
                    "lux %.2f".format(Locale.US, v / 100.0)
                }
                0x08 -> {
                    if (!need(2)) break
                    val v = signed16(data, i); i += 2
                    "dewpoint %.2f °C".format(Locale.US, v / 100.0)
                }
                0x0C -> {
                    if (!need(2)) break
                    val v = le16(data, i); i += 2
                    "voltage %.3f V".format(Locale.US, v / 1000.0)
                }
                else -> break
            }
            parts.add(s)
        }
        val detail = if (parts.isEmpty()) {
            if (encrypted) "encrypted BTHome" else "BTHome v2"
        } else {
            parts.joinToString(" · ") + (if (encrypted) " · encrypted" else "")
        }
        return "BTHome sensor" to detail
    }

    private fun decodeRuuvi(data: ByteArray): String? {
        if (data.isEmpty()) return null
        return when (data[0].toInt() and 0xFF) {
            0x05 -> {
                if (data.size < 10) return null
                val temp = beSigned16(data, 1) * 0.005
                val hum = be16(data, 3) * 0.0025
                val press = be16(data, 5) + 50000
                "temp %.2f °C · humidity %.1f%% · %.0f hPa".format(Locale.US, temp, hum, press / 100.0)
            }
            0x03 -> {
                if (data.size < 7) return null
                val hum = (data[1].toInt() and 0xFF) * 0.5
                val temp = beSigned16(data, 2) * 0.01
                "temp %.2f °C · humidity %.1f%%".format(Locale.US, temp, hum)
            }
            else -> null
        }
    }

    // ---------------- byte helpers ----------------

    private fun addressAt(b: ByteArray, at: Int): String? {
        if (at + 6 > b.size) return null
        val sb = StringBuilder(17)
        for (i in 5 downTo 0) {
            if (sb.isNotEmpty()) sb.append(':')
            sb.append("%02X".format(b[at + i].toInt() and 0xFF))
        }
        return sb.toString()
    }

    private fun sanitizeName(b: ByteArray): String {
        val sb = StringBuilder()
        for (x in b) {
            val c = x.toInt() and 0xFF
            if (c >= 0x20 && c < 0x7F) sb.append(c.toChar())
            else if (c == 0) break
        }
        return sb.toString().trim()
    }

    private fun formatUuid(b: ByteArray, at: Int): String {
        val h = hex(b, at, 16)
        if (h.length < 32) return h
        return "${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}"
    }

    private fun hex(b: ByteArray, at: Int, n: Int): String {
        val sb = StringBuilder(n * 2)
        for (i in 0 until n) {
            if (at + i >= b.size) break
            sb.append("%02X".format(b[at + i].toInt() and 0xFF))
        }
        return sb.toString()
    }

    private fun le16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun le24(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16)

    private fun be16(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

    private fun be32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

    private fun signed16(b: ByteArray, at: Int): Int {
        val v = le16(b, at)
        return if (v >= 0x8000) v - 0x10000 else v
    }

    private fun beSigned16(b: ByteArray, at: Int): Int {
        val v = be16(b, at)
        return if (v >= 0x8000) v - 0x10000 else v
    }
}
