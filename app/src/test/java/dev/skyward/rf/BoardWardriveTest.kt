package dev.skyward.rf

import dev.skyward.rf.core.FileStore
import dev.skyward.rf.core.RfKind
import dev.skyward.rf.scan.Esp32Console
import dev.skyward.rf.wardrive.LoggedRegistry
import dev.skyward.rf.wardrive.WardriveEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A wired board's sweep must be part of the drive, not only of the signal log.
 *
 * The dual SignalSensor carries the GPS fix and sweeps Wi-Fi/BLE through its second chip, so
 * a drive that moved only on the handset's own fixes could miss every board finding.
 */
class BoardWardriveTest {

    private val sweep = Esp32Console.parseScan(
        """
            APs found: 2
            AP AA:BB:CC:11:22:33 RSSI -61 CH 6 SSID=HomeNet
            AP F0:81:75:EB:58:F7 RSSI -42 CH 157 SSID=Far5G
            BLE devices: 1
            BLE 4C:5E:0C:11:22:33 RSSI -70 NAME=Tag
        """.trimIndent(),
    )

    private fun root(): File =
        File(System.getProperty("java.io.tmpdir"), "boarddrive_" + System.nanoTime()).apply { mkdirs() }

    @Test
    fun `a board sweep becomes board observations for the drive`() {
        val obs = boardSweepObservations(sweep, now = 5_000L)
        assertEquals(3, obs.size)
        assertEquals(2, obs.count { it.kind == RfKind.WIFI })
        assertEquals(1, obs.count { it.kind == RfKind.BLE })
        assertTrue("board findings are tagged as board", obs.all { it.source == "board" })
        assertEquals(157, obs.first { it.id == "F0:81:75:EB:58:F7" }.channel)
        assertEquals("HomeNet", obs.first { it.id == "AA:BB:CC:11:22:33" }.name)
    }

    @Test
    fun `a board sweep with its own fix makes a wardrive point`() {
        val dir = root()
        val engine = WardriveEngine(
            store = FileStore(File(dir, "wardrives")),
            logged = LoggedRegistry(FileStore(File(dir, "logged"))),
        )
        assertTrue(engine.start("board drive"))
        val obs = boardSweepObservations(sweep, now = 5_000L)
        val point = engine.onFix(
            lat = 34.2306,
            lon = -86.1471,
            accuracyM = 0f,
            now = 5_000L,
            wifi = obs.filter { it.kind == RfKind.WIFI },
            ble = obs.filter { it.kind == RfKind.BLE },
        )
        assertNotNull("the board fix should record a point", point)
        assertEquals(2, point!!.wifiCount)
        assertEquals(1, point.bleCount)
        assertEquals(34.2306, point.lat, 0.0001)
        assertEquals(-86.1471, point.lon, 0.0001)

        val session = engine.stop()
        assertNotNull(session)
        assertEquals(2, session!!.wifiAps)
        assertEquals(1, session.bleDevices)
        assertEquals(1, session.points.size)
    }
}
