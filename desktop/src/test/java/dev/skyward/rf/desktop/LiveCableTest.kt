package dev.skyward.rf.desktop

import dev.skyward.rf.desktop.hardware.Bands
import dev.skyward.rf.desktop.hardware.Ports
import dev.skyward.rf.desktop.hardware.SerialLink
import dev.skyward.rf.desktop.hardware.SensorIdentity
import dev.skyward.rf.scan.BoardFamily
import dev.skyward.rf.scan.Esp32Console
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The desk against a board that is actually on this machine.
 *
 * The parser tests prove the shape; this one proves the cable. It opens the port with the same
 * [SerialLink] the command centre uses - DTR held, RTS clear, so the board is not reset mid-read -
 * asks the question the desk asks first, and then the sweep, and checks that a named network and
 * a 5 GHz row come back out of a real transcript.
 *
 * Skipped, not failed, on a machine with nothing plugged in: an absent board is not a broken build.
 */
class LiveCableTest {

    @Test
    fun `a board on this desk's cable is identified, swept and parsed`() {
        val port = Ports.list().firstOrNull { it.vendorId == ESPRESSIF_VID && it.productId == CDC_PID }
        assumeTrue("no Espressif board on this machine", port != null)

        val link = SerialLink(port!!.path)
        try {
            assertTrue("port ${port.path} did not open", link.open())

            val greeting = exchange(link, "\r\n", 2_500)
            val identity = SensorIdentity.from(greeting)
            assertEquals(
                "expected this project's own firmware on ${port.path}, got: $greeting",
                BoardFamily.SIGNALSENSOR,
                identity?.family,
            )

            // `status` is what the desk now asks on every poll: it is the only verb that prints
            // the wire to the second chip, and the panel's link line is read from it.
            val status = exchange(link, "status\r\n", 2_500)
            val reading = Esp32Console.parse(status)
            if (greeting.contains("C3", ignoreCase = true) || greeting.contains("C5", ignoreCase = true)) {
                assertEquals("link state missing from: $status", "ok", reading.link)
            }

            val text = exchange(link, "scanap\r\n", 4_000)
            val sweep = Esp32Console.parseScan(text)
            assertTrue("no networks parsed from: $text", sweep.aps.isNotEmpty())
            assertTrue(
                "no named network in the listing",
                sweep.aps.any { it.ssid.isNotBlank() },
            )
            // The C3 has no Wi-Fi radio: a 5 GHz channel in its listing arrived over the wire from
            // the second chip. This is the desk seeing the whole rig, not half of it.
            assertTrue(
                "no 5 GHz network in the listing: ${sweep.aps.map { it.channel }}",
                sweep.aps.any { Bands.of(it.channel) == Bands.W5 },
            )
        } finally {
            link.close()
        }
    }

    private fun exchange(link: SerialLink, verb: String, millis: Long): String {
        assertTrue("write failed", link.write(verb))
        val out = ByteArrayOutputStream()
        link.readFor(millis) { out.write(it) }
        return out.toString(Charsets.UTF_8.name())
    }

    private companion object {
        const val ESPRESSIF_VID = 0x303A
        const val CDC_PID = 0x1001
    }
}
