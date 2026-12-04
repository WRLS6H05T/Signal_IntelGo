package dev.skyward.rf.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Esp32SweepTest {

    @Test
    fun `ghostesp sweep lines become access points`() {
        val text = """
            scanap
            [0] SSID: HomeNet, BSSID: AA:BB:CC:DD:EE:01, RSSI: -51, Channel: 6, Encryption: WPA2
            [1] SSID: Cafe, BSSID: AA:BB:CC:DD:EE:02, RSSI: -77, Channel: 11, Encryption: OPEN
        """.trimIndent()
        val s = Esp32Console.parseScan(text)
        assertEquals(2, s.aps.size)
        assertEquals("HomeNet", s.aps[0].ssid)
        assertEquals("AA:BB:CC:DD:EE:01", s.aps[0].bssid)
        assertEquals(-51, s.aps[0].rssi)
        assertEquals(6, s.aps[0].channel)
        assertEquals(-77, s.aps[1].rssi)
        assertTrue(s.devices.isEmpty())
    }

    @Test
    fun `marauder sweep lines become access points`() {
        val text = "APs: -70 Ch: 6 AA:BB:CC:DD:EE:03 ESSID: DriveBy"
        val s = Esp32Console.parseScan(text)
        assertEquals(1, s.aps.size)
        assertEquals("DriveBy", s.aps[0].ssid)
        assertEquals(6, s.aps[0].channel)
        assertEquals(-70, s.aps[0].rssi)
    }

    @Test
    fun `ble lines stay devices and keep their names`() {
        val text = """
            -55 AA:BB:CC:DD:EE:04 My Speaker
            [1] Name: Buds, MAC: AA:BB:CC:DD:EE:05, RSSI: -62
        """.trimIndent()
        val s = Esp32Console.parseScan(text)
        assertTrue(s.aps.isEmpty())
        assertEquals(2, s.devices.size)
        assertEquals(-55, s.devices[0].rssi)
        assertEquals("My Speaker", s.devices[0].name)
        assertEquals("Buds", s.devices[1].name)
    }

    @Test
    fun `boot noise names nothing`() {
        val text = "ESP-ROM:esp32s3-20210327\nrst:0x1 (POWERON)\nscanap\nAPs found: 3"
        val s = Esp32Console.parseScan(text)
        assertTrue(s.isEmpty)
        assertEquals(0, s.total)
    }

    @Test
    fun `a repeated address is one finding, the newest line winning`() {
        val text = """
            -80 Ch: 1 AA:BB:CC:DD:EE:06 Office
            -61 Ch: 1 AA:BB:CC:DD:EE:06 Office
        """.trimIndent()
        val s = Esp32Console.parseScan(text)
        assertEquals(1, s.aps.size)
        assertEquals(-61, s.aps[0].rssi)
    }

    @Test
    fun `a board that says it has no gps is marked as having none`() {
        assertEquals(false, Esp32Console.parse("GhostESP v1.9\nGPS: not detected").gps)
        assertEquals(false, Esp32Console.parse("Marauder\nNo GPS").gps)
    }

    @Test
    fun `nmea proves the board has a gps`() {
        val r = Esp32Console.parse(
            "\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47",
        )
        assertEquals(true, r.gps)
        assertEquals(8, r.sats)
    }

    @Test
    fun `a board with a fix but no nmea still counts as having a gps`() {
        val r = Esp32Console.parse("GPS: Fix 3D, Sats: 9")
        assertEquals(true, r.gps)
        assertEquals(9, r.sats)
    }

    @Test
    fun `silence leaves gps unknown rather than absent`() {
        assertNull(Esp32Console.parse("ESP-ROM:esp32s3-20210327").gps)
    }

    @Test
    fun `commands stop the previous sweep before starting a new one`() {
        val ghost = Esp32Console.commands(BoardFamily.GHOSTESP)
        assertEquals("stopscan\r\n", ghost.first())
        assertTrue(ghost.any { it.startsWith("scanap") })
        assertTrue(ghost.any { it.startsWith("bledetect") })
        val marauder = Esp32Console.commands(BoardFamily.MARAUDER)
        assertTrue(marauder.any { it.startsWith("blescan") })
        assertTrue(Esp32Console.commands(BoardFamily.BISCUIT).isEmpty())
        assertFalse(Esp32Console.commands(BoardFamily.ESP32).any { it.startsWith("scan") })
    }

    @Test
    fun `the sensor firmware is polled with the verbs its console actually has`() {
        assertEquals(
            // `status` first: it is the only verb that prints the wire the second chip's
            // findings arrive on, and the app has to see that wire on every poll.
            listOf("status\r\n", "gps\r\n", "scanap\r\n", "blescan\r\n"),
            Esp32Console.commands(BoardFamily.SIGNALSENSOR),
        )
    }

    @Test
    fun `the sensor firmware's usb sweep fills both tables and the fix`() {
        val text = """
            APs found: 2
            AP AA:BB:CC:DD:EE:11 RSSI -48 CH 6 SSID=HomeNet
            AP AA:BB:CC:DD:EE:12 RSSI -79 CH 36
            BLE devices: 2
            BLE AA:BB:CC:DD:EE:21 RSSI -60 NAME=Buds
            BLE AA:BB:CC:DD:EE:22 RSSI -72
            GPS: 3D fix, Sats: 9, HDOP: 0.88
            Lat: 51.500000
            Lon: -0.120000
            Alt: 32
        """.trimIndent()
        val sweep = Esp32Console.parseScan(text)
        assertEquals(2, sweep.aps.size)
        assertEquals("HomeNet", sweep.aps[0].ssid)
        assertEquals(-48, sweep.aps[0].rssi)
        // A hidden SSID is still a network, and a 5 GHz one keeps its own channel.
        assertEquals(36, sweep.aps[1].channel)
        assertEquals(2, sweep.devices.size)
        assertEquals("Buds", sweep.devices[0].name)
        val reading = Esp32Console.parse(text)
        assertEquals(2, reading.wifi)
        assertEquals(2, reading.ble)
        assertEquals(true, reading.fix)
        assertEquals(9, reading.sats)
        assertEquals(51.5, reading.lat!!, 1e-6)
        assertEquals(-0.12, reading.lon!!, 1e-6)
        assertEquals(32.0, reading.altM!!, 1e-6)
    }

    @Test
    fun `a board with no fix is not read as fixed`() {
        val reading = Esp32Console.parse("GPS: no fix, Sats: 0, HDOP: 0.00")
        assertEquals(false, reading.fix)
        assertEquals(0, reading.sats)
        assertNull(reading.lat)
    }

    @Test
    fun `the sensor firmware's remote id lines become drones, not devices`() {
        val text = """
            BLE devices: 1
            BLE AA:BB:CC:DD:EE:21 RSSI -60 NAME=Buds
            Remote ID: 2
            RID 3C:7F:12:AA:BB:CC RSSI -55 ID=1471ABCDE123 LAT=51.507400 LON=-0.127800 ALT=120
            RID 3C:7F:12:AA:BB:DD RSSI -81 ID=FGHIJKLMNOP
        """.trimIndent()
        val sweep = Esp32Console.parseScan(text)
        // The drone is not an advertiser: its line must not land in the BLE table as well.
        assertEquals(1, sweep.devices.size)
        assertEquals(2, sweep.rids.size)
        assertEquals("3C:7F:12:AA:BB:CC", sweep.rids[0].address)
        assertEquals("1471ABCDE123", sweep.rids[0].uasId)
        assertEquals(-55, sweep.rids[0].rssi)
        assertEquals(51.5074, sweep.rids[0].lat!!, 1e-6)
        assertEquals(-0.1278, sweep.rids[0].lon!!, 1e-6)
        assertEquals(120.0, sweep.rids[0].altM!!, 1e-6)
        // A drone that has only named itself is still a drone.
        assertEquals("FGHIJKLMNOP", sweep.rids[1].uasId)
        assertNull(sweep.rids[1].lat)
        val reading = Esp32Console.parse(text)
        assertEquals(2, reading.remoteId)
        // A drone overhead must never be read as the board's own position.
        assertNull(reading.lat)
        assertNull(reading.lon)
    }

    @Test
    fun `a sweep that only caught a drone is not an empty sweep`() {
        val sweep = Esp32Console.parseScan("Remote ID: 1\nRID 3C:7F:12:AA:BB:CC RSSI -70 ID=ABC")
        assertFalse(sweep.isEmpty)
        assertEquals(1, sweep.rids.size)
    }
}
