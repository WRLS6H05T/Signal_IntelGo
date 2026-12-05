package dev.skyward.rf.desktop.wardrive

import dev.skyward.rf.core.Layer
import dev.skyward.rf.core.LoggedEntity
import dev.skyward.rf.core.RfKind
import dev.skyward.rf.core.Settings
import dev.skyward.rf.core.appJson
import dev.skyward.rf.wardrive.LoggedSignal
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * What the phone's data tree reads as once a cable has brought it over.
 *
 * The layout here is the phone's own: `signals_v1.json` in `signals/`, `logged_entities_v1.json`
 * in `logged/`, `settings_v1.json` beside them - the files `SignalLog`, `LoggedRegistry` and
 * `SettingsStore` write.
 */
class PhoneDataTest {

    private fun signal(id: String, rssi: Int, name: String = "HomeNet"): LoggedSignal = LoggedSignal(
        id = id,
        kind = RfKind.WIFI,
        name = name,
        rssi = rssi,
        score = 60,
        bin = 3,
        color = "#00FF00",
        lat = 51.5,
        lon = -0.12,
        at = 1_700_000_000_000L,
        via = "local",
    )

    /** A pulled tree, laid out the way the phone laid it out. */
    private fun pulled(home: File, vararg signals: LoggedSignal): File {
        val data = File(home, "usb-pull/data").apply { mkdirs() }
        File(data, "signals").mkdirs()
        File(data, "logged").mkdirs()
        File(data, "signals/signals_v1.json").writeText(
            appJson.encodeToString(ListSerializer(LoggedSignal.serializer()), signals.toList()),
        )
        File(data, "logged/logged_entities_v1.json").writeText(
            appJson.encodeToString(
                ListSerializer(LoggedEntity.serializer()),
                listOf(
                    LoggedEntity(
                        key = "SATELLITE:25544",
                        layer = Layer.SATELLITE,
                        name = "ISS",
                        lat = 1.0,
                        lon = 2.0,
                        firstSeen = 1L,
                        lastSeen = 2L,
                    ),
                ),
            ),
        )
        // Saved with the quiet start *not* applied, which is what a `SettingsStore` read would
        // rewrite: reading this copy must leave it exactly as the phone wrote it.
        File(data, "settings_v1.json").writeText(
            appJson.encodeToString(
                Settings.serializer(),
                Settings(meshBroker = "ssl://flock:8883", aircraftEnabled = true),
            ),
        )
        return data
    }

    @Test
    fun `a pulled tree brings the phones signals, intel and settings across`() {
        val home = Files.createTempDirectory("phone-data").toFile()
        val phone = PhoneData(home)
        val summary = phone.adopt(pulled(home, signal("aa", -48), signal("bb", -70)))!!

        assertEquals(2, summary.signals)
        assertEquals(1, summary.entities)
        assertTrue(summary.settings)
        assertTrue(summary.any)

        val row = phone.signals.first { it.address == "aa" }
        assertEquals("WIFI", row.kind)
        assertEquals("HomeNet", row.name)
        assertEquals(-48, row.rssi)
        assertEquals(PhoneData.PHONE, row.from)
        assertEquals("ssl://flock:8883", phone.settings?.meshBroker)
    }

    /**
     * `SettingsStore` applies the quiet start on its first read, which rewrites the file. On a copy
     * of the phone's settings that would erase the record of how the handset was actually set, so
     * the desk reads the JSON itself - and this pins that it does.
     */
    @Test
    fun `reading the pulled settings does not rewrite them`() {
        val home = Files.createTempDirectory("phone-settings").toFile()
        val phone = PhoneData(home)
        phone.adopt(pulled(home, signal("aa", -48)))

        val copy = File(phone.dir, "settings_v1.json")
        val before = copy.readText()
        phone.load()

        assertEquals(before, copy.readText())
        assertNotNull(phone.settings)
        assertTrue("what the phone was set to must survive the read", phone.settings!!.aircraftEnabled)
    }

    @Test
    fun `a second pull replaces the copy instead of growing it`() {
        val home = Files.createTempDirectory("phone-replace").toFile()
        val phone = PhoneData(home)
        phone.adopt(pulled(home, signal("aa", -48)))
        phone.adopt(pulled(home, signal("cc", -60)))

        assertEquals(listOf("cc"), phone.signals.map { it.address })
    }

    @Test
    fun `a network heard by a drive and by the phone is one row with the stronger hearing`() {
        val fromDrive = DeskDrives.SignalRow(
            kind = "WIFI",
            address = "aa:bb:cc",
            name = "Home",
            rssi = -70,
            channel = 6,
            security = "WPA2",
            from = "cable loop",
        )
        val fromPhone = DeskDrives.SignalRow(
            kind = "WIFI",
            address = "aa:bb:cc",
            name = "Home",
            rssi = -45,
            channel = 6,
            security = "WPA2",
            from = PhoneData.PHONE,
        )

        val merged = mergeSignals(listOf(fromDrive), listOf(fromPhone))

        assertEquals(1, merged.size)
        assertEquals(-45, merged[0].rssi)
        assertEquals(PhoneData.PHONE, merged[0].from)
    }
}
