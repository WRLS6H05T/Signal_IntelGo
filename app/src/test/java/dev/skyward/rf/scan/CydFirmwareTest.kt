package dev.skyward.rf.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The CYD field firmware on a classic ESP32 (Freenove CYD 2.8 FNK0103), read from a live board
 * on a CH340 cable at 115200. Its console shares the sensor transcript and names CYD in the
 * banner and in its own `board:` line.
 */
class CydFirmwareTest {

    private val banner = """
        Signal IntelGo sensor field v1.3.0 (Freenove CYD 2.8 FNK0103, ESP32)
        CYD 2.8: Wi-Fi 2.4 GHz + BLE, touchscreen, USB 115200
        console: status / gps / scanap / blescan / help
    """.trimIndent()

    private val status = """
        Signal IntelGo sensor field v1.3.0 (Freenove CYD 2.8 FNK0103, ESP32)
        APs found: 6
        BLE devices: 3
        GPS: not detected
        link: off
        board: CYD 2.8 FNK0103 (ESP32, 4MB)
        touch: ok
    """.trimIndent()

    private val sweep = """
        APs found: 7
        AP F0:81:75:EB:58:F6 RSSI -35 CH 11 SSID=MySpectrumWiFif0-2G
        AP 90:D3:CF:D5:74:24 RSSI -71 CH 1 SSID=SpectrumSetup-7427
        AP CC:28:AA:40:FC:B0 RSSI -81 CH 8 SSID=PETTYHOUSE
        AP E0:D3:62:84:B2:96 RSSI -83 CH 2
        AP E2:D3:62:24:B2:96 RSSI -84 CH 2 SSID=IglesiaPBN#8
        AP BC:96:E5:BF:83:21 RSSI -89 CH 11 SSID=SpectrumSetup-831D
        AP 0A:DE:93:28:4D:28 RSSI -96 CH 11 SSID=Starlink
        BLE devices: 3
        BLE 2A:84:0F:71:BC:22 RSSI -34 NAME=microsoft
        BLE 73:ED:F9:0D:22:BB RSSI -83 NAME=apple
        BLE E1:75:BD:E6:F5:4F RSSI -83 NAME=apple
    """.trimIndent()

    @Test
    fun `the cyd banner is its own family, not a bare SignalSensor`() {
        val hit = UsbBoardMatch.classify(banner, dualPort = false)
        assertEquals(BoardFamily.CYD, hit?.family)
        assertEquals("1.3.0", hit?.version)
    }

    @Test
    fun `a cyd usb product string names the firmware before the console is read`() {
        val hit = UsbBoardMatch.classify("", dualPort = false, descriptor = "Freenove CYD 2.8")
        assertEquals(BoardFamily.CYD, hit?.family)
    }

    @Test
    fun `the bare sensor banner stays a SignalSensor`() {
        val hit = UsbBoardMatch.classify("Signal IntelGo sensor v1.2.0 esp32 (ESP32-C5)", dualPort = false)
        assertEquals(BoardFamily.SIGNALSENSOR, hit?.family)
    }

    @Test
    fun `the cyd status reply is parsed, including its board and touch lines`() {
        val r = Esp32Console.parse(status)
        assertEquals(6, r.wifi)
        assertEquals(3, r.ble)
        assertEquals(false, r.gps)
        assertEquals("off", r.link)
        assertEquals("CYD 2.8 FNK0103 (ESP32, 4MB)", r.boardModel)
        assertEquals("ok", r.touch)
        assertFalse(r.isEmpty)
    }

    @Test
    fun `the cyd status link line does not invent a second chip`() {
        val r = Esp32Console.parse(status)
        val cyd = UsbBoards.Board(1, 0, 0, "CYD", BoardFamily.CYD, reading = r)
        assertFalse(cyd.hasPeerChip)
        assertNull(cyd.peerLink)
        val sensor = UsbBoards.Board(2, 0, 0, "SignalSensor", BoardFamily.SIGNALSENSOR, reading = r)
        assertTrue(sensor.hasPeerChip)
        assertEquals("off", sensor.peerLink)
        for (family in listOf(
            BoardFamily.GHOSTESP, BoardFamily.MARAUDER, BoardFamily.BISCUIT, BoardFamily.ESP32,
        )) {
            assertFalse(UsbBoards.Board(3, 0, 0, "x", family, reading = r).hasPeerChip)
        }
    }

    @Test
    fun `the cyd sweep listings become access points and ble devices`() {
        val s = Esp32Console.parseScan(sweep)
        assertEquals(7, s.aps.size)
        assertEquals(3, s.devices.size)
        assertEquals("MySpectrumWiFif0-2G", s.aps.first { it.bssid == "F0:81:75:EB:58:F6" }.ssid)
        assertEquals(-35, s.aps.first { it.bssid == "F0:81:75:EB:58:F6" }.rssi)
        assertEquals(11, s.aps.first { it.bssid == "F0:81:75:EB:58:F6" }.channel)
        assertEquals("", s.aps.first { it.bssid == "E0:D3:62:84:B2:96" }.ssid)
        assertEquals("microsoft", s.devices.first { it.address == "2A:84:0F:71:BC:22" }.name)
    }

    @Test
    fun `the cyd board is polled with the verbs it answers`() {
        val verbs = Esp32Console.commands(BoardFamily.CYD).map { it.trim() }
        assertEquals(listOf("status", "gps", "scanap", "blescan"), verbs)
        assertTrue(Esp32Console.commandsFor(BoardFamily.CYD, null, "w24+ble").isNotEmpty())
    }

    @Test
    fun `the cyd board is labelled CYD with its chip`() {
        val board = UsbBoards.Board(
            deviceId = 1,
            vendorId = 0x1A86,
            productId = 0x7523,
            label = "CYD v1.3.0",
            family = BoardFamily.CYD,
            version = "1.3.0",
            chip = "USB-SERIAL CH340",
            banner = banner,
        )
        assertEquals("CYD", board.familyLabel)
        assertEquals("ESP32-C3", UsbBoards.Board(1, 0, 0, "x", BoardFamily.ESP32, banner = "ESP32-C3").silicon)
        assertEquals("ESP32", board.silicon)
        assertFalse(board.dualBand)
    }
}
