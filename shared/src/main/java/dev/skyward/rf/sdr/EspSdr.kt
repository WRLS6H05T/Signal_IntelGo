package dev.skyward.rf.sdr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.zip.CRC32
import kotlin.math.roundToInt

/**
 * The ESP-SDR serial protocol, as the firmware speaks it over native USB or a USB-UART bridge.
 *
 * ESP-SDR turns an ESP32's Wi-Fi/Bluetooth radio into a receive-only SDR. The Attaky Core is an
 * ESP32-S3 behind a CH340X USB-UART bridge, so it speaks this protocol at 2 Mbaud over the cable.
 * An ESP32-S3 on its native USB port can also stream on-chip spectra (SPC1 frames); every board
 * can send raw I/Q bursts (CAP16), which the app turns into a trace with [Spectrum] itself.
 *
 * Kept free of Android types so every parser and CRC check can be tested on the JVM.
 */
object EspSdr {

    /** The firmware's UART rate. Native USB ignores the line coding. */
    const val BAUD: Int = 2_000_000

    /** Header bytes before the power codes in an SPC1 spectrum frame. */
    const val SPC_HEADER: Int = 28

    private val INFO = Regex("""^([A-Z0-9]+)SDR\s+(\d+)\s+(\w+)\s+(\d+)$""")
    private val RANGE = Regex("""^RANGE\s+(\d+)\s+(\d+)\s+1$""")
    private val TRANSPORT = Regex("""^TRANSPORT\s+(USB|UART)\s+(\d+)$""")
    private val SPEC_START = Regex("""^SPEC\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)$""")
    private val DATA = Regex("""^DATA\s+(\d+)\s+([0-9a-fA-F]{1,8})\s+(\d+)$""")
    private val SPEC_END = Regex("""^SPECEND(?:\s+\d+){12}$""")

    private val RATE_CODES = linkedMapOf(
        80_000_000 to 0,
        40_000_000 to 1,
        20_000_000 to 2,
        10_000_000 to 3,
        8_000_000 to 4,
        4_000_000 to 5,
        16_000_000 to 6,
        32_000_000 to 7,
        10_666_667 to 8,
        6_400_000 to 9,
    )

    private val BAND_RANGES: Map<String, List<IntRange>> = mapOf(
        "ESP32" to listOf(1850..2850),
        "C2" to listOf(1850..2950),
        "C3" to listOf(1850..2750),
        "C5" to listOf(2200..2650, 5180..5800),
        "C6" to listOf(1950..2850),
        "C61" to listOf(2200..2850),
        "H2" to listOf(2300..2650),
        "S2" to listOf(1850..2750),
        "S3" to listOf(1850..2750),
        "S31" to listOf(2150..2850),
    )

    data class Identity(
        val code: String,
        val protocol: Int,
        val mode: String,
        val maxSamples: Int,
    ) {
        val deviceName: String
            get() = if (code == "ESP32") "ESP32" else "ESP32-$code"
    }

    data class Limits(
        val rates: List<Int>,
        val bits: List<Int>,
    )

    data class SpecProfile(
        val rateHz: Int,
        val rateCode: Int,
        val fftBins: Int,
        val stride: Int,
        val unitsPerFrame: Int,
        val continuous: Boolean,
    )

    data class SpecInfo(
        val continuous: Boolean,
        val transports: Set<String>,
        val profiles: List<SpecProfile>,
    )

    data class DataHeader(
        val samples: Int,
        val crc: Long,
        val captureUs: Long,
    )

    data class SpecStart(
        val bins: Int,
        val sampleRateHz: Int,
        val unitPairs: Int,
        val centerMhz: Int,
    )

    /** "S3SDR 6 burst 16380" -> the chip and protocol this firmware speaks. */
    fun parseInfo(line: String): Identity? {
        val m = INFO.matchEntire(line.trim()) ?: return null
        val code = m.groupValues[1]
        if (code !in listOf("ESP32", "C2", "C3", "C5", "C6", "C61", "H2", "S2", "S3", "S31")) return null
        val protocol = m.groupValues[2].toIntOrNull() ?: return null
        val maxSamples = m.groupValues[4].toIntOrNull() ?: return null
        if (protocol < 1 || maxSamples < 512) return null
        return Identity(code, protocol, m.groupValues[3], maxSamples)
    }

    fun parseCaps(line: String): Set<String> {
        val t = line.trim()
        if (!t.startsWith("CAPS")) return emptySet()
        return t.split(Regex("\\s+")).drop(1).filter { it.isNotBlank() }.toSet()
    }

    /**
     * CAPS tokens that only the ESPsoup fork advertises.
     *
     * ESPsoup keeps every upstream ESP-SDR command and reply, so the app can talk to it as an
     * ESP-SDR board; these tokens are what tell the two apart. Keep the list to fork-only tokens
     * (SPECDB, SWEEP, DDC, FREQK, TUNEM, ...) so an ordinary ESP-SDR or Attaky board is not
     * labelled ESPsoup just because it has RX16 or IQ8.
     */
    private val ESP_SOUP_CAPS = setOf(
        "SPECDB", "SWEEP", "DDC", "CAPT", "BIGCAP", "FREQK", "TUNEM", "VFM",
        "GFSK", "GFSKPKT", "STREAM8", "STREAM16", "CSPEC", "CPKT", "CGRID",
        "PARLIO", "DCCAL", "DCAUTO",
    )

    /** True when a CAPS reply comes from the ESPsoup firmware fork. */
    fun isEspSoupCaps(caps: Set<String>): Boolean = caps.any { it in ESP_SOUP_CAPS }

    /** The fork-only capabilities, ordered as the firmware listed them, for the SDR readout. */
    fun espSoupCaps(caps: Set<String>): List<String> =
        caps.filter { it in ESP_SOUP_CAPS }.sorted()

    /** "TEMP <celsius>" from an ESPsoup board, or null when the reply is not a temperature. */
    fun parseTemp(line: String): Float? {
        val t = line.trim()
        if (!t.startsWith("TEMP ")) return null
        return t.removePrefix("TEMP ").trim().toFloatOrNull()
    }

    /** "FWOPT <version> [text]" from an ESPsoup board; null when absent. */
    fun parseFwOpt(line: String): String? {
        val t = line.trim()
        if (!t.startsWith("FWOPT ")) return null
        return t.removePrefix("FWOPT ").trim().ifBlank { null }
    }

    /** "FREQK <kHz>" and "FREQK?" reply; null when the line is not a frequency. */
    fun parseFreqK(line: String): Int? {
        val t = line.trim()
        if (!t.startsWith("FREQK ")) return null
        return t.removePrefix("FREQK ").trim().toIntOrNull()
    }

    /**
     * Decodes the ESPsoup legacy 0.01 dB spectrum block (`SPEC <nfft> <crc> <us> <t0>` + nfft
     * little-endian int16 values, -fs/2..+fs/2). Returns null when the block is short or fails
     * its CRC, so a damaged reply never becomes a fake trace.
     */
    fun decodeSpecDb(block: ByteArray): FloatArray? {
        if (block.size < 4) return null
        val lineEnd = (0 until block.size).firstOrNull { block[it].toInt() == 10 } ?: return null
        val header = String(block, 0, lineEnd, Charsets.US_ASCII).trim()
        val m = Regex("""^SPEC\s+(\d+)\s+([0-9a-fA-F]{1,8})\s+(\d+)\s+(\d+)$""").matchEntire(header)
            ?: return null
        val nfft = m.groupValues[1].toIntOrNull() ?: return null
        val stored = m.groupValues[2].toLongOrNull(16) ?: return null
        if (nfft !in 64..1024) return null
        val payloadAt = lineEnd + 1
        val length = nfft * 2
        if (block.size < payloadAt + length) return null
        if (crc32(block, payloadAt, length) != stored) return null
        val out = FloatArray(nfft)
        for (i in 0 until nfft) {
            val lo = block[payloadAt + i * 2].toInt() and 0xFF
            val hi = block[payloadAt + i * 2 + 1].toInt()
            val raw = (hi shl 8) or lo
            out[i] = (raw / 100f).coerceIn(Spectrum.FLOOR, 0f)
        }
        return out
    }

    fun parseTransport(line: String): String? =
        TRANSPORT.matchEntire(line.trim())?.groupValues?.get(1)

    /** "RANGE 100 6000 1" -> the whole-MHz range FREQ accepts. */
    fun parseRange(line: String): IntRange? {
        val m = RANGE.matchEntire(line.trim()) ?: return null
        val lo = m.groupValues[1].toIntOrNull() ?: return null
        val hi = m.groupValues[2].toIntOrNull() ?: return null
        if (lo < 100 || hi > 6000 || lo >= hi) return null
        return lo..hi
    }

    fun parseSpecStart(line: String): SpecStart? {
        val m = SPEC_START.matchEntire(line.trim()) ?: return null
        return SpecStart(
            bins = m.groupValues[1].toIntOrNull() ?: return null,
            sampleRateHz = m.groupValues[2].toIntOrNull() ?: return null,
            unitPairs = m.groupValues[3].toIntOrNull() ?: return null,
            centerMhz = m.groupValues[4].toIntOrNull() ?: return null,
        )
    }

    fun parseDataHeader(line: String): DataHeader? {
        val m = DATA.matchEntire(line.trim()) ?: return null
        return DataHeader(
            samples = m.groupValues[1].toIntOrNull() ?: return null,
            crc = m.groupValues[2].toLongOrNull(16) ?: return null,
            captureUs = m.groupValues[3].toLongOrNull() ?: return null,
        )
    }

    fun rateCode(rateHz: Int): Int? = RATE_CODES[rateHz]

    fun fallbackRates(family: String): List<Int> = when (family) {
        "H2" -> listOf(32_000_000, 16_000_000, 10_666_667, 6_400_000)
        "S31" -> listOf(16_000_000, 8_000_000, 4_000_000)
        "C5" -> listOf(80_000_000, 40_000_000, 20_000_000, 10_000_000, 8_000_000, 4_000_000)
        else -> listOf(80_000_000, 40_000_000, 16_000_000)
    }

    fun parseLimits(line: String, family: String): Limits? {
        val t = line.trim()
        val default = Limits(fallbackRates(family), listOf(8, 10))
        if (!t.startsWith("LIMITS ")) return null
        val obj = runCatching {
            Json.parseToJsonElement(t.removePrefix("LIMITS ").trim()).jsonObject
        }.getOrNull() ?: return default
        val rates = obj["rates"]?.jsonArray?.mapNotNull { it.jsonPrimitive.intOrNull }
            ?.filter { rateCode(it) != null }?.distinct().orEmpty()
        val bits = obj["bits"]?.jsonArray?.mapNotNull { it.jsonPrimitive.intOrNull }
            ?.filter { it == 8 || it == 10 }?.distinct().orEmpty()
        return Limits(
            rates = rates.ifEmpty { default.rates },
            bits = bits.ifEmpty { default.bits },
        )
    }

    fun parseSpecInfo(line: String): SpecInfo? {
        val t = line.trim()
        if (!t.startsWith("SPECINFO ")) return null
        val obj = runCatching {
            Json.parseToJsonElement(t.removePrefix("SPECINFO ").trim()).jsonObject
        }.getOrNull() ?: return null
        val continuous = obj["continuous"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false
        val transports = obj["transports"]?.jsonArray?.mapNotNull { it.jsonPrimitive.content }
            ?.filter { it == "USB" || it == "UART" }?.toSet().orEmpty()
        val profiles = obj["profiles"]?.jsonArray?.mapNotNull { p ->
            val v = p.jsonArray.mapNotNull { it.jsonPrimitive.intOrNull }
            if (v.size != 5 && v.size != 6) return@mapNotNull null
            val rate = v[0]
            val code = v[1]
            val bins = v[2]
            val stride = v[3]
            val upf = v[4]
            if (rateCode(rate) == null || code !in 0..9 || bins !in listOf(256, 512, 1024, 2048)) return@mapNotNull null
            if (stride !in 1..64 || upf !in 1..1000) return@mapNotNull null
            val cont = if (v.size == 6) v[5] == 1 else continuous
            SpecProfile(rate, code, bins, stride, upf, cont)
        }.orEmpty()
        if (transports.isEmpty() || profiles.isEmpty()) return null
        return SpecInfo(continuous, transports, profiles)
    }

    /** Older ESP32-S3 firmware advertised SPECN without SPECCAPS. */
    fun legacyS3SpecInfo(hasSpecN: Boolean): SpecInfo {
        val profiles = ArrayList<SpecProfile>()
        profiles.add(SpecProfile(16_000_000, 6, 256, 4, 1, true))
        profiles.add(SpecProfile(40_000_000, 1, 256, 12, 3, true))
        profiles.add(SpecProfile(80_000_000, 0, 256, 48, 5, true))
        if (hasSpecN) {
            profiles.add(SpecProfile(16_000_000, 6, 1024, 8, 4, true))
            profiles.add(SpecProfile(16_000_000, 6, 2048, 6, 8, true))
            profiles.add(SpecProfile(40_000_000, 1, 1024, 18, 10, true))
            profiles.add(SpecProfile(40_000_000, 1, 2048, 10, 20, true))
        }
        return SpecInfo(true, setOf("USB"), profiles)
    }

    /** Pick the profile the panel can draw: 16 MHz, 256 bins when present. */
    fun pickProfile(info: SpecInfo, transport: String): SpecProfile? {
        if (transport !in info.transports) return null
        return info.profiles.firstOrNull { it.rateHz == 16_000_000 && it.fftBins == 256 }
            ?: info.profiles.firstOrNull()
    }

    fun chooseBurstRate(limits: Limits): Int? {
        val preferred = listOf(
            16_000_000, 40_000_000, 20_000_000, 80_000_000, 10_000_000,
            8_000_000, 4_000_000, 32_000_000, 10_666_667, 6_400_000,
        )
        return preferred.firstOrNull { it in limits.rates } ?: limits.rates.firstOrNull()
    }

    fun specCommand(profile: SpecProfile, hasSpecN: Boolean): String {
        val base = "SPEC 0 ${profile.stride} ${profile.unitsPerFrame} 0 ${profile.rateCode}"
        return if (hasSpecN) "$base ${profile.fftBins}" else base
    }

    /** True when this chip can receive around [mhz]. */
    fun canReceiveAt(family: String, mhz: Int): Boolean {
        val ranges = BAND_RANGES[family] ?: return mhz in 1800..3000
        return ranges.any { mhz in it }
    }

    /**
     * The whole-MHz centre to tune, from the requested value.
     *
     * A preset meant for an RTL-SDR (433.92 MHz) is far outside what an ESP32 radio can hear, so
     * it falls back to 2437 MHz instead of sending the PLL somewhere it cannot lock.
     */
    fun nearestFrequency(
        family: String,
        requestedMhz: Double,
        extended: Boolean,
        range: IntRange?,
    ): Int {
        var target = requestedMhz.roundToInt()
        if (requestedMhz < 1800.0 || (family != "C5" && requestedMhz > 3000.0)) target = 2437
        if (family == "C5" && requestedMhz > 3000.0 && requestedMhz !in 4800.0..6000.0) target = 2437
        if (family != "C5" && target > 3000) target = 2437
        if (extended && range != null) return target.coerceIn(range.first, range.last)
        return when (family) {
            "ESP32" -> snapChannel(target, listOf(2412, 2417, 2422, 2427, 2432, 2437, 2442, 2447, 2452, 2457, 2462, 2467, 2472))
            "C61" -> target.coerceIn(2400, 2500)
            "S31" -> target.coerceIn(2300, 2800)
            "C5" -> if (target >= 4800) target.coerceIn(4800, 6000) else target.coerceIn(2100, 2700)
            else -> snapChannel(target, (0..12).map { 2412 + it * 5 } + 2484)
        }
    }

    private fun snapChannel(target: Int, channels: List<Int>): Int =
        channels.minByOrNull { kotlin.math.abs(it - target) } ?: target

    /** Convert an SPC1 code point to dBFS, shifted to low-to-high frequency order. */
    fun codesToDbfs(codes: IntArray, step: Int): FloatArray {
        val n = codes.size
        val out = FloatArray(n)
        val div = if (step > 0) step else 2
        for (j in 0 until n) {
            val source = ((n / 2 - j) % n + n) % n
            val db = codes[source].toFloat() / div - 84.3f
            out[j] = db.coerceIn(Spectrum.FLOOR, 0f)
        }
        return out
    }

    /**
     * CAP16 sends signed 8-bit (I, -Q). This turns it into unsigned centred I/Q for [Spectrum],
     * negating Q back to standard orientation.
     */
    fun decodeBurst(bytes: ByteArray): ByteArray {
        val out = ByteArray(bytes.size)
        var at = 0
        while (at + 1 < bytes.size) {
            val i = bytes[at].toInt()
            val negQ = bytes[at + 1].toInt()
            out[at] = ((i + 128) and 0xFF).toByte()
            out[at + 1] = ((128 - negQ) and 0xFF).toByte()
            at += 2
        }
        return out
    }

    /** zlib CRC32, the same polynomial as the firmware and the browser viewer. */
    fun crc32(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): Long {
        val crc = CRC32()
        crc.update(bytes, offset, length)
        return crc.value and 0xFFFFFFFFL
    }

    sealed class Event {
        data class Frame(
            val sequence: Long,
            val pairs: Long,
            val ffts: Int,
            val flags: Int,
            val gain: Int,
            val drops: Int,
            val step: Int,
            val codes: IntArray,
        ) : Event()

        data class End(val status: Int, val report: String) : Event()
    }

    /**
     * Incremental parser for the SPEC stream: SPC1 spectrum frames with a CRC32, SPS1 stats and
     * the SPECEND line. A damaged frame is skipped one byte at a time and counted.
     */
    class SpectrumDecoder(private val bins: Int) {

        private var buffer = ByteArray(0)
        var crcErrors: Int = 0
            private set

        fun feed(data: ByteArray): List<Event> {
            val joined = ByteArray(buffer.size + data.size)
            System.arraycopy(buffer, 0, joined, 0, buffer.size)
            System.arraycopy(data, 0, joined, buffer.size, data.size)
            val events = ArrayList<Event>()
            var at = 0
            while (joined.size - at >= 4) {
                val remaining = joined.size - at
                val tag = String(joined, at, 4, Charsets.US_ASCII)
                when {
                    tag == "SPC1" -> {
                        val length = 32 + bins
                        if (remaining < length) {
                            val stop = indexOfSpecEnd(joined, at)
                            if (stop >= 0) {
                                at = stop
                                continue
                            }
                            break
                        }
                        val log2 = joined[at + 26].toInt() and 0xFF
                        val step = joined[at + 27].toInt() and 0xFF
                        val stored = le32(joined, at + length - 4)
                        val computed = crc32(joined, at, length - 4)
                        if (log2 != log2Of(bins) || step != 2 || stored != computed) {
                            crcErrors++
                            at += 1
                        } else {
                            val codes = IntArray(bins) { joined[at + SPC_HEADER + it].toInt() and 0xFF }
                            events.add(
                                Event.Frame(
                                    sequence = le32(joined, at + 4),
                                    pairs = le64(joined, at + 8),
                                    ffts = le16(joined, at + 20),
                                    flags = joined[at + 22].toInt() and 0xFF,
                                    gain = joined[at + 23].toInt() and 0xFF,
                                    drops = le16(joined, at + 24),
                                    step = step,
                                    codes = codes,
                                ),
                            )
                            at += length
                        }
                    }

                    tag == "SPS1" -> {
                        if (remaining < 40) break
                        at += 40
                    }

                    isSpecEndPrefix(joined, at) -> {
                        if (remaining < 8) break
                        val newline = indexOfNewline(joined, at, 256)
                        if (newline < 0) {
                            if (remaining > 256) at += 1 else break
                        } else {
                            val report = String(joined, at, newline - at, Charsets.US_ASCII).trim()
                            if (SPEC_END.matches(report)) {
                                val status = report.substringAfter(' ').substringBefore(' ').toIntOrNull() ?: 0
                                events.add(Event.End(status, report))
                                at = newline + 1
                            } else {
                                at += 1
                            }
                        }
                    }

                    else -> at += 1
                }
            }
            buffer = if (at >= joined.size) ByteArray(0) else joined.copyOfRange(at, joined.size)
            return events
        }

        private fun isSpecEndPrefix(bytes: ByteArray, at: Int): Boolean {
            val marker = "SPECEND "
            val remaining = bytes.size - at
            if (remaining <= 0) return false
            val n = minOf(remaining, marker.length)
            for (i in 0 until n) {
                if ((bytes[at + i].toInt() and 0xFF) != marker[i].code) return false
            }
            return true
        }

        private fun indexOfSpecEnd(bytes: ByteArray, from: Int): Int {
            val marker = "SPECEND ".toByteArray(Charsets.US_ASCII)
            var i = from
            while (i + marker.size <= bytes.size) {
                var match = true
                for (j in marker.indices) {
                    if (bytes[i + j] != marker[j]) {
                        match = false
                        break
                    }
                }
                if (match) return i
                i++
            }
            return -1
        }

        private fun indexOfNewline(bytes: ByteArray, from: Int, limit: Int): Int {
            val end = minOf(bytes.size, from + limit)
            for (i in from until end) if ((bytes[i].toInt() and 0xFF) == 10) return i
            return -1
        }

        private fun log2Of(v: Int): Int {
            var n = v
            var p = 0
            while (n > 1) {
                n = n shr 1
                p++
            }
            return p
        }
    }

    private fun le16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or
            ((b[at + 1].toLong() and 0xFF) shl 8) or
            ((b[at + 2].toLong() and 0xFF) shl 16) or
            ((b[at + 3].toLong() and 0xFF) shl 24)

    private fun le64(b: ByteArray, at: Int): Long =
        le32(b, at) or (le32(b, at + 4) shl 32)
}
