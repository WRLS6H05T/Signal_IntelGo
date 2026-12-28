package dev.skyward.rf.desktop.hardware

import dev.skyward.rf.scan.BoardFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BleTranscriptTest {

    @Test
    fun joinsChunksAndEndsOnEndLine() {
        val t = BleTranscript()
        val text = "Signal IntelGo sensor field v1.5.0 (Waveshare Watch)\r\n" +
            "AP aa:bb:cc:dd:ee:ff RSSI -55 CH 6 SSID=Caf\u00e9\r\n" +
            "BLE 11:22:33:44:55:66 RSSI -70 NAME=Watch\r\nEND\r\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val dumps = ArrayList<String>()
        var at = 0
        while (at < bytes.size) {
            val n = minOf(7, bytes.size - at)
            dumps += t.feed(bytes.copyOfRange(at, at + n))
            at += n
        }
        assertEquals(1, dumps.size)
        assertTrue(dumps[0].contains("SSID=Caf\u00e9"))
        assertTrue(dumps[0].contains("NAME=Watch"))
    }

    @Test
    fun keepsTwoDumpsApartAndResetsOnBreak() {
        val t = BleTranscript()
        val first = t.feed("AP one\r\nBLE one\r\nEND\r\n".toByteArray())
        assertEquals(1, first.size)
        assertEquals("AP one\nBLE one\n", first[0])
        t.feed("partial line".toByteArray())
        t.reset()
        val second = t.feed("AP two\r\nEND\r\n".toByteArray())
        assertEquals(listOf("AP two\n"), second)
    }

    @Test
    fun watchFeatureIdentifiesBoard() {
        val id = SensorIdentity.from(
            "Signal IntelGo sensor field v1.5.0 (Waveshare S3 AMOLED 2.06, ESP32-S3)\r\n" +
                "Watch: Wi-Fi 2.4 GHz + BLE, touch + BOOT/PWR keys, USB CDC\r\n",
        )
        assertEquals(BoardFamily.WATCH, id?.family)
        assertEquals("Watch", id?.name)
        assertEquals("1.5.0", id?.firmware)
    }
}
