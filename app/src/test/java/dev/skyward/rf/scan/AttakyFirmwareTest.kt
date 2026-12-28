package dev.skyward.rf.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Attaky field firmware on the Cyber Deck Plus (ESP32-S3), read from its console and BLE dump.
 * It shares the sensor console with the CYD build, so the banner and board line are what name it.
 */
class AttakyFirmwareTest {

    private val banner = """
        Signal IntelGo sensor field v1.3.0 (Attaky Cyber Deck Plus, ESP32-S3)
        Attaky Core: Wi-Fi 2.4 GHz + BLE, touch + gamepad + keys, USB 115200
        console: status / gps / scanap / blescan / help
    """.trimIndent()

    private val status = """
        Signal IntelGo sensor field v1.3.0 (Attaky Cyber Deck Plus, ESP32-S3)
        APs found: 4
        BLE devices: 2
        GPS: not detected
        link: off
        board: Attaky Cyber Deck Plus (ESP32-S3, 16MB)
        touch: ok
        battery: 84% (4020 mV)
    """.trimIndent()

    private val sweep = """
        APs found: 2
        AP AA:BB:CC:11:22:33 RSSI -61 CH 6 SSID=HomeNet
        BLE devices: 1
        BLE F0:18:98:AA:BB:CC RSSI -55 NAME=AirPods Pro
    """.trimIndent()

    @Test
    fun `the attaky banner is its own family, not a bare SignalSensor`() {
        val hit = UsbBoardMatch.classify(banner, dualPort = false)
        assertEquals(BoardFamily.ATTAKY, hit?.family)
        assertEquals("1.3.0", hit?.version)
    }

    @Test
    fun `an attaky usb product string names the firmware before the console is read`() {
        val hit = UsbBoardMatch.classify("", dualPort = false, descriptor = "Attaky Cyber Deck Plus")
        assertEquals(BoardFamily.ATTAKY, hit?.family)
    }

    @Test
    fun `the attaky status reply names the board and touch panel`() {
        val r = Esp32Console.parse(status)
        assertEquals(4, r.wifi)
        assertEquals(2, r.ble)
        assertEquals(false, r.gps)
        assertEquals("off", r.link)
        assertEquals("Attaky Cyber Deck Plus (ESP32-S3, 16MB)", r.boardModel)
        assertEquals("ok", r.touch)
        assertFalse(r.isEmpty)
    }

    @Test
    fun `the attaky status link line does not invent a second chip`() {
        val r = Esp32Console.parse(status)
        val attaky = UsbBoards.Board(1, 0, 0, "Attaky", BoardFamily.ATTAKY, reading = r)
        assertFalse(attaky.hasPeerChip)
        assertNull(attaky.peerLink)
    }

    @Test
    fun `the attaky sweep listings become access points and ble devices`() {
        val s = Esp32Console.parseScan(sweep)
        assertEquals(1, s.aps.size)
        assertEquals("HomeNet", s.aps.single().ssid)
        assertEquals(1, s.devices.size)
        assertEquals("AirPods Pro", s.devices.single().name)
    }

    @Test
    fun `the attaky board is polled with the verbs it answers`() {
        val verbs = Esp32Console.commands(BoardFamily.ATTAKY).map { it.trim() }
        assertEquals(listOf("status", "gps", "scanap", "blescan"), verbs)
        assertTrue(Esp32Console.commandsFor(BoardFamily.ATTAKY, null, "w24+ble").isNotEmpty())
    }

    @Test
    fun `an attaky dump that names a smartwatch stays Attaky`() {
        val dump = """
            Signal IntelGo sensor field v1.5.0 (Attaky Cyber Deck Plus, ESP32-S3)
            APs found: 1
            AP AA:BB:CC:11:22:33 RSSI -61 CH 6 SSID=HomeNet
            BLE devices: 1
            BLE F0:18:98:AA:BB:CC RSSI -55 NAME=Galaxy Watch
            END
        """.trimIndent()
        val hit = UsbBoardMatch.classify(dump, dualPort = false)
        assertEquals(BoardFamily.ATTAKY, hit?.family)
        val s = Esp32Console.parseScan(dump)
        assertEquals(1, s.aps.size)
        assertEquals(1, s.devices.size)
    }

    @Test
    fun `the attaky board is labelled Attaky with ESP32-S3`() {
        val board = UsbBoards.Board(
            deviceId = 1,
            vendorId = 0x1A86,
            productId = 0x55D3,
            label = "Attaky v1.3.0",
            family = BoardFamily.ATTAKY,
            version = "1.3.0",
            chip = "USB-SERIAL CH340",
            banner = banner,
        )
        assertEquals("Attaky", board.familyLabel)
        assertEquals("ESP32-S3", board.silicon)
        assertFalse(board.dualBand)
    }
}
