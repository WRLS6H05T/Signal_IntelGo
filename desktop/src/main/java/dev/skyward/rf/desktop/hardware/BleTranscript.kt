package dev.skyward.rf.desktop.hardware

/**
 * Joins the 20-byte notifications from a Signal IntelGo board into its console transcript.
 *
 * The firmware cuts text wherever the MTU ends and closes each dump with a line `END`. Bytes are
 * kept until a newline arrives, so a UTF-8 SSID split across two notifications is still decoded
 * as one name. Nothing here touches Android or SimpleBLE, so it can be tested on the JVM.
 */
class BleTranscript(private val maxText: Int = 64 * 1024) {

    private var pending = ByteArray(0)
    private val text = StringBuilder()

    /** Feeds one notification and returns every dump that ended with `END` in this chunk. */
    fun feed(bytes: ByteArray): List<String> {
        if (bytes.isEmpty()) return emptyList()
        pending += bytes
        val dumps = ArrayList<String>(1)
        var start = 0
        for (i in pending.indices) {
            if (pending[i] != '\n'.code.toByte()) continue
            val end = if (i > start && pending[i - 1] == '\r'.code.toByte()) i - 1 else i
            val line = String(pending, start, end - start, Charsets.UTF_8)
            start = i + 1
            if (line.trim() == "END") {
                dumps += text.toString()
                text.setLength(0)
            } else {
                text.append(line).append('\n')
            }
        }
        if (start > 0) pending = pending.copyOfRange(start, pending.size)
        if (text.length > maxText || pending.size > maxText) reset()
        return dumps
    }

    /** Drops a partial dump, for a link that broke mid-transcript. */
    fun reset() {
        pending = ByteArray(0)
        text.setLength(0)
    }
}
