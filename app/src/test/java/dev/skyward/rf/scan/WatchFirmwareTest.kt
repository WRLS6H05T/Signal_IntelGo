package dev.skyward.rf.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Watch field firmware on the Waveshare ESP32-S3 AMOLED 2.06, read from its console and BLE
 * dump. It shares the field console with the CYD and Attaky builds, so the banner, `Watch:` line
 * and Waveshare board name are what identify it.
 */
class WatchFirmwareTest {

    private val banner = """
        Signal IntelGo sensor field v1.5.0 (Waveshare ESP32-S3-Touch-AMOLED-2.06, ESP32-S3)
        Watch: Wi-Fi 2.4 GHz + BLE, touch + BOOT/PWR keys, USB CDC
        console: status / gps / scanap / blescan / help
    """.trimIndent()

    private val status = """
        Signal IntelGo sensor field v1.5.0 (Waveshare ESP32-S3-Touch-AMOLED-2.06, ESP32-S3)
        APs found: 3
        BLE devices: 2
        GPS: not detected
        link: off
        board: Waveshare ESP32-S3-Touch-AMOLED-2.06, ESP32-S3
        touch: ok
        battery: 77% (3980 mV)
    """.trimIndent()

    private val sweep = """
        APs found: 2
        AP AA:BB:CC:11:22:33 RSSI -61 CH 6 SSID=HomeNet
        AP F0:81:75:EB:58:F7 RSSI -44 CH 11 SSID=CoffeeShop
        BLE devices: 1
        BLE 4C:5E:0C:11:22:33 RSSI -70 NAME=WatchTag
    """.trimIndent()

    @Test
    fun `the watch banner is its own family, not a bare SignalSensor`() {
        val hit = UsbBoardMatch.classify(banner, dualPort = false)
        assertEquals(BoardFamily.WATCH, hit?.family)
        assertEquals("1.5.0", hit?.version)
    }

    @Test
    fun `a waveshare usb product string names the watch before the console is read`() {
        val hit = UsbBoardMatch.classify(
            "",
            dualPort = false,
            descriptor = "Waveshare ESP32-S3-Touch-AMOLED-2.06",
        )
        assertEquals(BoardFamily.WATCH, hit?.family)
    }

    @Test
    fun `the watch status reply names the board, touch and battery`() {
        val r = Esp32Console.parse(status)
        assertEquals(3, r.wifi)
        assertEquals(2, r.ble)
        assertEquals(false, r.gps)
        assertEquals("off", r.link)
        assertEquals("Waveshare ESP32-S3-Touch-AMOLED-2.06, ESP32-S3", r.boardModel)
        assertEquals("ok", r.touch)
        assertFalse(r.isEmpty)
    }

    @Test
    fun `the watch link line does not invent a second chip`() {
        val r = Esp32Console.parse(status)
        val watch = UsbBoards.Board(1, 0, 0, "Watch", BoardFamily.WATCH, reading = r, banner = banner)
        assertFalse(watch.hasPeerChip)
        assertNull(watch.peerLink)
        assertEquals("Watch", watch.familyLabel)
        assertEquals("ESP32-S3", watch.silicon)
        assertFalse(watch.dualBand)
    }

    @Test
    fun `the watch sweep becomes access points and ble devices for the drive`() {
        val s = Esp32Console.parseScan(sweep)
        assertEquals(2, s.aps.size)
        assertEquals(1, s.devices.size)
        assertEquals("CoffeeShop", s.aps.first { it.bssid == "F0:81:75:EB:58:F7" }.ssid)
        assertEquals("WatchTag", s.devices.single().name)
    }

    @Test
    fun `the watch board is polled with the same verbs as the other field tools`() {
        val verbs = Esp32Console.commands(BoardFamily.WATCH).map { it.trim() }
        assertEquals(listOf("status", "gps", "scanap", "blescan"), verbs)
        assertTrue(Esp32Console.commandsFor(BoardFamily.WATCH, null, "w24+ble").isNotEmpty())
    }
}
