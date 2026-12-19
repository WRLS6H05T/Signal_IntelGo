package dev.skyward.rf.desktop.wardrive

import dev.skyward.rf.wardrive.WardrivePoint
import dev.skyward.rf.wardrive.WardriveSession
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * What a cable pull can be proved to do on a machine with no phone on it: read the layout the phone
 * writes, hand it to the same store the Bluetooth path uses, and say what adb actually said.
 */
class UsbImportTest {

    private fun sessionJson(id: String = "abc"): String = Json.encodeToString(
        WardriveSession.serializer(),
        WardriveSession(
            id = id,
            name = "cable loop",
            startedAt = 1_700_000_000_000L,
            endedAt = 1_700_000_200_000L,
            points = listOf(
                WardrivePoint(lat = 51.5, lon = -0.12, t = 1_700_000_000_000L, score = 40, avgScore = 30, wifiCount = 2, bleCount = 1),
                WardrivePoint(lat = 51.6, lon = -0.10, t = 1_700_000_100_000L, score = 50, avgScore = 35, wifiCount = 3, bleCount = 2),
            ),
            distanceM = 12_300.0,
            wifiAps = 9,
            bleDevices = 4,
        ),
    )

    private fun importer(home: File) = UsbImport(DeskDrives(home), home)

    @Test
    fun `an export folder pulled off a phone is imported, twice without duplicating`() {
        val home = Files.createTempDirectory("usb-import").toFile()
        val drives = DeskDrives(home)
        val importer = UsbImport(drives, home)
        val export = File(home, "SignalIntelGo/wardrives").apply { mkdirs() }
        File(home, "SignalIntelGo/readme.txt").writeText("not a session")
        File(export, "session_abc.json").writeText(sessionJson())

        assertEquals(1, importer.importFolder(File(home, "SignalIntelGo")))
        // A phone left plugged in is pulled again on the next pass, so importing must be idempotent.
        assertEquals(1, importer.importFolder(File(home, "SignalIntelGo")))

        val listed = drives.list()
        assertEquals(1, listed.size)
        assertEquals("cable loop", listed[0].name)
        assertEquals(2, drives.track("abc").size)
    }

    @Test
    fun `an upper-case JSON extension is still a drive`() {
        val home = Files.createTempDirectory("usb-import-caps").toFile()
        val drives = DeskDrives(home)
        val importer = UsbImport(drives, home)
        val export = File(home, "SignalIntelGo/wardrives").apply { mkdirs() }
        File(export, "SESSION_DEF.JSON").writeText(sessionJson("def"))

        assertEquals(1, importer.importFolder(File(home, "SignalIntelGo")))
        assertEquals(listOf("def"), drives.list().map { it.id })
    }

    @Test
    fun `a folder with no sessions imports nothing`() {
        val home = Files.createTempDirectory("usb-import-empty").toFile()
        val importer = UsbImport(DeskDrives(home), home)
        val empty = File(home, "empty").apply { mkdirs() }
        File(empty, "notes.txt").writeText("nothing here")
        assertEquals(0, importer.importFolder(empty))
    }

    /**
     * A handset whose debugging prompt was never accepted says `unauthorized`, and that used to be
     * filtered away with the rest, so the desk said "no phone attached" to a phone on the cable.
     */
    @Test
    fun `adb devices keeps the state, including a phone that was never authorized`() {
        val out = "List of devices attached\r\n" +
            "R58M12ABCDE\tdevice\r\n" +
            "ZY22KLMNOP\tunauthorized\r\n" +
            "emulator-5554\toffline\r\n" +
            "\r\n"
        val devices = importer(Files.createTempDirectory("usb-states").toFile()).parseDevices(out)
        assertEquals(listOf("R58M12ABCDE", "ZY22KLMNOP", "emulator-5554"), devices.map { it.serial })
        assertEquals(listOf("device", "unauthorized", "offline"), devices.map { it.state })
    }

    @Test
    fun `the long listing still reads serial and state, and notices are dropped`() {
        val out = "* daemon not running; starting now at tcp:5037\r\n" +
            "* daemon started successfully\r\n" +
            "List of devices attached\r\n" +
            "R58M12ABCDE\tdevice product:beyond1 model:SM_G973F device:beyond1 transport_id:3\r\n"
        val devices = importer(Files.createTempDirectory("usb-long").toFile()).parseDevices(out)
        assertEquals(1, devices.size)
        assertEquals("R58M12ABCDE", devices[0].serial)
        assertEquals("device", devices[0].state)
    }

    /** adb's reason, not a cheerful "nothing to import", is what the Setup card repeats. */
    @Test
    fun `a failed pull repeats adb's own last line`() {
        val out = "adb: error: failed to stat remote object " +
            "'/sdcard/Android/data/dev.skyward.rf/files/SignalIntelGo': Permission denied\r\n"
        val complaint = importer(Files.createTempDirectory("usb-say").toFile()).complaintOf(out)
        assertTrue(complaint.startsWith("error: failed to stat"))
        assertTrue(complaint.endsWith("Permission denied"))
    }
}
