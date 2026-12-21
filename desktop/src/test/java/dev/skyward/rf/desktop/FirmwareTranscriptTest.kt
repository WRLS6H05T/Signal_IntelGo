package dev.skyward.rf.desktop

import dev.skyward.rf.scan.Esp32Console
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one wire format the Attaky field tool prints, read by the parser the phone and the desk share.
 *
 * The firmware in `firmware/AttakyField` has no way to run inside this test, so its transcript is
 * copied here verbatim: the banner, the `status` block, and one AP and one BLE listing in the
 * shapes `console.cpp` writes. If either side drifts, this fails here instead of showing an empty
 * board in the field.
 */
class FirmwareTranscriptTest {

    /** Exactly what the tool prints for `status`. */
    private val status = """
        Signal IntelGo sensor field v1.3.0 (Attaky Cyber Deck Plus, ESP32-S3)
        APs found: 2
        BLE devices: 2
        GPS: not detected
        link: off
        board: Attaky Cyber Deck Plus (ESP32-S3, 16MB)
        touch: ok
        battery: 84% (4020 mV)
    """.trimIndent()

    /** Exactly what the tool prints for `scanap`, including a hidden network with no SSID. */
    private val wifi = """
        APs found: 2
        AP AA:BB:CC:11:22:33 RSSI -61 CH 6 SSID=HomeNet
        AP AA:BB:CC:11:22:34 RSSI -78 CH 11
    """.trimIndent()

    /** Exactly what the tool prints for `blescan`, including an advertiser with no name. */
    private val ble = """
        BLE devices: 2
        BLE F0:18:98:AA:BB:CC RSSI -55 NAME=AirPods Pro
        BLE 4C:5E:0C:11:22:33 RSSI -70
    """.trimIndent()

    @Test
    fun `status gives the panel its counts, no fix, and no second radio`() {
        val reading = Esp32Console.parse(status)
        assertEquals(2, reading.wifi)
        assertEquals(2, reading.ble)
        assertEquals(false, reading.gps)
        assertEquals("off", reading.link)
        // No GNSS on the Core: the panel must not claim a fix of zero.
        assertEquals(null, reading.lat)
        assertEquals(null, reading.sats)
    }

    @Test
    fun `both listings land in the same sweep the app draws`() {
        val sweep = Esp32Console.parseScan(wifi + "\n" + ble)

        assertEquals(2, sweep.aps.size)
        val home = sweep.aps.first { it.bssid == "AA:BB:CC:11:22:33" }
        assertEquals("HomeNet", home.ssid)
        assertEquals(-61, home.rssi)
        assertEquals(6, home.channel)
        // A hidden network is still a finding: the address and channel are the row.
        assertTrue(sweep.aps.any { it.bssid == "AA:BB:CC:11:22:34" && it.channel == 11 })

        assertEquals(2, sweep.devices.size)
        assertEquals("AirPods Pro", sweep.devices.first { it.address == "F0:18:98:AA:BB:CC" }.name)
        assertTrue(sweep.devices.any { it.address == "4C:5E:0C:11:22:33" && it.rssi == -70 })
    }

    @Test
    fun `a dump of everything is read as one poll`() {
        val text = status + "\n" + wifi + "\n" + ble
        val reading = Esp32Console.parse(text)
        val sweep = Esp32Console.parseScan(text)

        assertEquals(2, reading.wifi)
        assertEquals(2, reading.ble)
        assertFalse(sweep.isEmpty)
        assertEquals(4, sweep.total)
    }
}
