package dev.skyward.rf.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A real poll of this project's own board, parsed the way the app parses it.
 *
 * The text below was copied from the C3 on COM6 running v1.5.3, answering the exact verbs the app
 * sends a `SIGNALSENSOR` board: `gps`, `scanap`, `blescan`. It matters because the listing is the
 * C3's own count of what the second chip heard - 109 networks found, the strongest nine printed -
 * so a parser that reads only the count and not the lines puts one number on the panel and
 * nothing on the map.
 */
class BoardTranscriptTest {

    private val transcript = """
        GPS: 3D fix, Sats: 17, HDOP: 0.70
        Lat: 34.230636
        Lon: -86.147103
        Alt: 337
        APs found: 109
        AP F0:81:75:EB:58:F7 RSSI -42 CH 157 SSID=MySpectrumWiFif0-5G
        AP F0:81:75:EB:58:F6 RSSI -48 CH 11 SSID=MySpectrumWiFif0-2G
        AP 90:D3:CF:D5:74:24 RSSI -80 CH 11 SSID=SpectrumSetup-7427
        AP D6:0A:DC:D0:D9:81 RSSI -86 CH 157
        AP CC:28:AA:40:FC:B0 RSSI -90 CH 5 SSID=PETTYHOUSE
        AP E2:D3:62:24:B2:96 RSSI -91 CH 6 SSID=IglesiaPBN#8
        AP E0:D3:62:84:B2:96 RSSI -92 CH 6
        AP BC:96:E5:BF:83:21 RSSI -94 CH 6 SSID=SpectrumSetup-831D
        AP 84:EB:3F:09:4A:7F RSSI -96 CH 11 SSID=tl094a7e
        ; 100 more not listed
        GPS: 3D fix, Sats: 16, HDOP: 0.70
        Lat: 34.230636
        Lon: -86.147103
        Alt: 337
        BLE devices: 0
        Remote ID: 0
    """.trimIndent()

    @Test
    fun `the panel's numbers come from the board's own words`() {
        val r = Esp32Console.parse(transcript)
        assertEquals(109, r.wifi)
        assertEquals(0, r.ble)
        assertEquals(17, r.sats)
        assertEquals(true, r.fix)
        assertEquals(true, r.gps)
        assertEquals(0.70, r.hdop!!, 0.001)
        assertEquals(34.230636, r.lat!!, 0.0001)
        assertEquals(-86.147103, r.lon!!, 0.0001)
        assertEquals(337.0, r.altM!!, 0.001)
    }

    @Test
    fun `every printed network becomes a row, and the tail line becomes nothing`() {
        val sweep = Esp32Console.parseScan(transcript)
        assertEquals(9, sweep.aps.size)
        // `; 100 more not listed` is a note, not a network: it has no address and no level.
        assertTrue(sweep.aps.none { it.bssid.startsWith("100") })

        val strongest = sweep.aps.first()
        assertEquals("F0:81:75:EB:58:F7", strongest.bssid)
        assertEquals("MySpectrumWiFif0-5G", strongest.ssid)
        assertEquals(-42, strongest.rssi)
        assertEquals(157, strongest.channel)
    }

    @Test
    fun `both bands reach the map, and a hidden network keeps its address`() {
        val sweep = Esp32Console.parseScan(transcript)
        // Two of the nine are on channel 157, which only a 5 GHz radio can hear. On a C3 that
        // radio is the second chip's, arriving over the wire - so a 5 GHz row is the app's proof
        // the rig's other half is delivering.
        assertEquals(2, sweep.aps.count { it.channel == 157 })
        val hidden = sweep.aps.first { it.bssid == "D6:0A:DC:D0:D9:81" }
        assertEquals("", hidden.ssid)
        assertEquals(157, hidden.channel)
        assertEquals(-86, hidden.rssi)
    }

    /**
     * The C3's `status` reply, verbatim from COM6: the banner, its fix, and the wire to the C5.
     *
     * `aps 21` on the link line is the second chip's contribution, not a sweep total - the C3
     * image has no Wi-Fi radio - so it has to be read as the link's count and nothing else.
     */
    private val statusTranscript = """
        SignalSensor v1.5.3 esp32 (ESP32-C3)
        BLE devices: 0
        GPS: 3D fix, Sats: 17, HDOP: 0.70
        Lat: 34.230636
        Lon: -86.147103
        Alt: 337
        GPS pin: 3 baud: 9600
        link: ok, aps 21, heard 98, sent 52/52 rc 82 installed 1 (rx 3 tx 2)
    """.trimIndent()

    @Test
    fun `status reports the wire to the second chip`() {
        val r = Esp32Console.parse(statusTranscript)
        assertEquals("ok", r.link)
        assertEquals(21, r.peerAps)
        // The link's own count is not the board's AP sweep: reading `aps 21` as a sweep total
        // would put 21 networks on a panel that has no rows to go with them.
        assertNull(r.wifi)
        assertFalse(r.isEmpty)
    }

    @Test
    fun `a wire that has gone quiet says so, and says it with its own count`() {
        val r = Esp32Console.parse("link: lost, aps 0, heard 184, sent 0/52 rc 0 installed 1 (rx 2 tx 3)")
        assertEquals("lost", r.link)
        assertEquals(0, r.peerAps)
    }

    @Test
    fun `every poll of the rig asks for the wire, not only the first`() {
        val verbs = Esp32Console.commandsFor(BoardFamily.SIGNALSENSOR, null, "w24+ble", identify = false)
        assertTrue(verbs.any { it.startsWith("status") })
        // The rest of the poll is unchanged: the wire is asked about beside the sweeps it carries.
        assertTrue(verbs.any { it.startsWith("scanap") })
        assertTrue(verbs.any { it.startsWith("blescan") })
    }

    @Test
    fun `the verbs this board is polled with are the sweeps it actually prints`() {
        // A BLE-only plan must not start an AP scan, and no SIGNALSENSOR board is ever sent
        // `stopscan`: this firmware sweeps once per verb and has finished before the next line.
        val verbs = Esp32Console.commandsFor(BoardFamily.SIGNALSENSOR, null, null, identify = true)
        assertTrue(verbs.any { it.startsWith("status") })
        assertTrue(verbs.any { it.startsWith("gps") })
        assertTrue(verbs.any { it.startsWith("scanap") })
        assertTrue(verbs.any { it.startsWith("blescan") })
        assertTrue(verbs.none { it.startsWith("stopscan") })
    }
}
