package dev.skyward.rf.csi

import java.util.Base64
import kotlin.math.PI

/**
 * One channel state information summary from a CSI-capable ESP32 board.
 *
 * Serial line (from firmware/SignalSensor):
 *
 *     CSI <bssid> <ch> <rssi> <variance> <doppler_hz> <subcarrier_b64>
 *
 * The base64 payload is 32 pairs of bytes: one amplitude byte (0-255) and one phase byte
 * (0-255 mapped to -pi..+pi). A higher-resolution board can add pairs; the parser reads every
 * full pair it finds.
 */
data class CsiFrame(
    val bssid: String,
    val channel: Int,
    val rssi: Int,
    /** Subcarrier amplitude variance as the board computed it for this one frame. */
    val variance: Float,
    /** Phase-rate Doppler estimate in Hz from the board, or an estimate from two frames. */
    val dopplerHz: Float,
    val amplitudes: FloatArray,
    val phases: FloatArray,
    /** Which antenna or board this frame came from; 0 for a single-radio setup. */
    val antenna: Int = 0,
    val atMs: Long = 0L,
) {
    val subcarriers: Int get() = minOf(amplitudes.size, phases.size)
}

object CsiParser {

    private val CSI_LINE = Regex(
        """^CSI\s+([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})\s+(-?\d{1,3})\s+(-?\d{1,3})\s+""" +
            """(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)\s+([A-Za-z0-9+/=]+)\s*$""",
    )

    /** True for any line that starts with the CSI prefix, valid or not. */
    fun isCsiLine(line: String): Boolean = line.trimStart().startsWith("CSI ", ignoreCase = true)

    /** Parses every CSI summary line in a board transcript. Invalid lines are skipped. */
    fun parse(text: String): List<CsiFrame> {
        val out = ArrayList<CsiFrame>()
        for (raw in text.lineSequence()) {
            val frame = parseLine(raw)
            if (frame != null) out.add(frame)
        }
        return out
    }

    /** Parses one CSI summary line, or returns null when it is not a valid summary. */
    fun parseLine(line: String): CsiFrame? {
        val m = CSI_LINE.find(line.trim()) ?: return null
        val bssid = m.groupValues[1].uppercase()
        val ch = m.groupValues[2].toIntOrNull() ?: return null
        val rssi = m.groupValues[3].toIntOrNull() ?: return null
        val variance = m.groupValues[4].toFloatOrNull() ?: return null
        val doppler = m.groupValues[5].toFloatOrNull() ?: return null
        val payload = runCatching { Base64.getDecoder().decode(m.groupValues[6]) }.getOrNull()
            ?: return null
        val pairs = payload.size / 2
        if (pairs < 2) return null
        val amps = FloatArray(pairs)
        val phases = FloatArray(pairs)
        for (i in 0 until pairs) {
            amps[i] = (payload[2 * i].toInt() and 0xFF).toFloat()
            val raw = (payload[2 * i + 1].toInt() and 0xFF) / 255.0
            phases[i] = (raw * 2.0 * PI - PI).toFloat()
        }
        return CsiFrame(
            bssid = bssid,
            channel = ch,
            rssi = rssi,
            variance = variance,
            dopplerHz = doppler,
            amplitudes = amps,
            phases = phases,
        )
    }

    /**
     * Builds a CSI summary line from amplitudes and phases, for tests and for the app's own
     * encoder. Uses the same 32-subcarrier, two-byte shape the firmware prints.
     */
    fun formatLine(
        bssid: String,
        channel: Int,
        rssi: Int,
        variance: Float,
        dopplerHz: Float,
        amplitudes: FloatArray,
        phases: FloatArray,
    ): String {
        val n = minOf(amplitudes.size, phases.size, 64)
        val payload = ByteArray(n * 2)
        for (i in 0 until n) {
            val amp = amplitudes[i].coerceIn(0f, 255f).toInt()
            val ph = (((phases[i] + PI.toFloat()) / (2f * PI.toFloat())) * 255f)
                .coerceIn(0f, 255f).toInt()
            payload[2 * i] = amp.toByte()
            payload[2 * i + 1] = ph.toByte()
        }
        val b64 = Base64.getEncoder().encodeToString(payload)
        return String.format(
            java.util.Locale.US,
            "CSI %s %d %d %.2f %.2f %s",
            bssid.uppercase(), channel, rssi, variance, dopplerHz, b64,
        )
    }
}
