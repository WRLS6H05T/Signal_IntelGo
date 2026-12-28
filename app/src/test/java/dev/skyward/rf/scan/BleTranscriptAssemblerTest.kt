package dev.skyward.rf.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** BLE notifications cut text at arbitrary boundaries; the assembler must rejoin it exactly. */
class BleTranscriptAssemblerTest {

    private val dump = """
        Signal IntelGo sensor field v1.5.0 (Waveshare ESP32-S3-Touch-AMOLED-2.06, ESP32-S3)
        Watch: Wi-Fi 2.4 GHz + BLE, touch + BOOT/PWR keys, USB CDC
        APs found: 1
        AP AA:BB:CC:11:22:33 RSSI -61 CH 6 SSID=HomeNet
        BLE devices: 1
        BLE 4C:5E:0C:11:22:33 RSSI -70 NAME=WatchTag
        END
    """.trimIndent() + "\r\n"

    @Test
    fun `twenty byte chunks split across lines and CRLF still form one dump`() {
        val a = BleTranscriptAssembler()
        val bytes = dump.toByteArray(Charsets.UTF_8)
        var out: String? = null
        var at = 0
        while (at < bytes.size) {
            val n = minOf(20, bytes.size - at)
            val next = a.feed(bytes.copyOfRange(at, at + n))
            if (next != null) out = next
            at += n
        }
        val expected = dump.substringBefore("END").trimEnd('\r', '\n')
        assertEquals(expected, out)
    }

    @Test
    fun `a multi byte character split across chunks is decoded correctly`() {
        val a = BleTranscriptAssembler()
        val line = "AP AA:BB:CC:11:22:33 RSSI -61 CH 6 SSID=Caf\u00e9"
        val prefix = "AP AA:BB:CC:11:22:33 RSSI -61 CH 6 SSID=Caf"
        val text = line + "\nEND\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        // Split inside the two bytes of the accented character.
        val cut = prefix.toByteArray(Charsets.UTF_8).size
        assertNull(a.feed(bytes.copyOfRange(0, cut)))
        val out = a.feed(bytes.copyOfRange(cut, bytes.size))
        assertEquals("AP AA:BB:CC:11:22:33 RSSI -61 CH 6 SSID=Caf\u00e9", out)
    }

    @Test
    fun `END with no lines returns nothing and the next dump starts clean`() {
        val a = BleTranscriptAssembler()
        assertNull(a.feed("END\r\n".toByteArray()))
        val out = a.feed("status ok\nEND\nrest\nEND\n".toByteArray())
        assertEquals("rest", out)
    }
}
