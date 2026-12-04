package dev.skyward.rf.ui

import dev.skyward.rf.scan.Esp32Console
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the ESP32 card says about the wire to the second chip, across real polls.
 *
 * The figure beside the state is the number of networks the C5 is contributing now: one row per
 * network, dropped when it stops being heard. It used to be a count of every line the C3 had ever
 * received, so it climbed all drive while the listing stayed capped at 64 rows - a number that
 * was always going up and never meant anything.
 */
class C5LinkTest {

    /** One `status` reply from the C3, in the shape v1.5.4 prints it. */
    private fun status(aps: Int, heard: Long, link: String = "ok"): String = """
        SignalSensor v1.5.4 esp32 (ESP32-C3)
        BLE devices: 0
        GPS: 3D fix, Sats: 17, HDOP: 0.70
        Lat: 34.230636
        Lon: -86.147103
        Alt: 337
        GPS pin: 8 baud: 9600
        link: $link, aps $aps, heard $heard, sent 12/12 rc 3 installed 1 (rx 3 tx 2)
    """.trimIndent()

    /** Polls merged the way [dev.skyward.rf.scan.UsbBoards] merges them. */
    private fun polls(vararg replies: String): Esp32Console.Reading =
        replies.fold(Esp32Console.Reading()) { reading, reply ->
            reading.merge(Esp32Console.parse(reply))
        }

    @Test
    fun `the count holds still across polls instead of climbing with the line count`() {
        val card = c5LinkLine(
            polls(
                status(aps = 41, heard = 213),
                status(aps = 41, heard = 258),
                status(aps = 41, heard = 303),
            ),
        )
        // The wire counter goes up by a pass every poll; the number of networks the C5 is
        // contributing does not, because it is the same 41 networks re-heard.
        assertEquals("ok \u00b7 41 aps", card)
    }

    @Test
    fun `a pass that finds fewer networks lowers the count`() {
        val card = c5LinkLine(
            polls(
                status(aps = 41, heard = 213),
                status(aps = 12, heard = 258),
            ),
        )
        assertEquals("ok \u00b7 12 aps", card)
    }

    @Test
    fun `a wire that has gone quiet counts nothing and says so`() {
        val card = c5LinkLine(polls(status(aps = 0, heard = 184, link = "lost")))
        assertEquals("lost \u00b7 0 aps", card)
    }

    @Test
    fun `a board with no second radio has no link line to show`() {
        val reading = Esp32Console.parse("ESP32 Marauder v1.10.0\nAPs found: 12")
        assertEquals("\u2014", c5LinkLine(reading))
    }
}
