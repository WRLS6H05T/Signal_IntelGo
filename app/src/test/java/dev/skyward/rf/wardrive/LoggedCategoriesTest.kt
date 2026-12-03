package dev.skyward.rf.wardrive

import dev.skyward.rf.core.Layer
import dev.skyward.rf.core.LoggedEntity
import dev.skyward.rf.core.RfKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The buckets behind the Log tab's category lines.
 *
 * Each case is a stored field read the way the firmware and the feeds actually write it: a
 * CelesTrak name, an ADS-B type designator, a security string in one of the several forms the
 * different radios print, and a BLE advert identified by its company id rather than its address.
 */
class LoggedCategoriesTest {

    private fun entity(layer: Layer, name: String, detail: String = "") =
        LoggedEntity(
            key = "${layer.name}:$name",
            layer = layer,
            name = name,
            lat = 0.0,
            lon = 0.0,
            firstSeen = 0L,
            lastSeen = 0L,
            sightings = 1,
            detail = detail,
        )

    private fun signal(
        kind: RfKind,
        name: String,
        id: String = "AA:BB:CC:DD:EE:FF",
        security: String = "",
        companyId: Int = 0,
        serviceUuids: List<String> = emptyList(),
    ) = LoggedSignal(
        id = id,
        kind = kind,
        name = name,
        rssi = -60,
        score = 60,
        bin = 2,
        color = "#00FF00",
        lat = 0.0,
        lon = 0.0,
        at = 0L,
        via = "local",
        channel = 6,
        security = security,
        companyId = companyId,
        serviceUuids = serviceUuids,
    )

    private fun counts(buckets: List<Bucket>): Map<String, Int> = buckets.associate { it.label to it.count }

    @Test
    fun `satellites split by constellation and family`() {
        val sats = listOf(
            entity(Layer.SATELLITE, "STARLINK-1007"),
            entity(Layer.SATELLITE, "STARLINK-1008"),
            entity(Layer.SATELLITE, "ISS (ZARYA)"),
            entity(Layer.SATELLITE, "GPS BIIR-2  (PRN 13)"),
            entity(Layer.SATELLITE, "NOAA 19"),
            entity(Layer.SATELLITE, "AO-91"),
            entity(Layer.SATELLITE, "SWISSCUBE"),
        )
        assertEquals(
            mapOf(
                SatKind.STARLINK to 2,
                SatKind.STATION to 1,
                SatKind.NAVIGATION to 1,
                SatKind.WEATHER to 1,
                SatKind.AMATEUR to 1,
                SatKind.OTHER to 1,
            ),
            counts(LoggedCategories.satellites(sats)),
        )
    }

    /** The station is matched by whole name: a cubesat with "ISS" inside it is not the station. */
    @Test
    fun `a name merely containing ISS is not the station`() {
        assertEquals(SatKind.OTHER, SatKind.of("SWISSCUBE"))
        assertEquals(SatKind.STATION, SatKind.of("ISS (ZARYA)"))
        assertEquals(SatKind.STATION, SatKind.of("TIANGONG"))
    }

    @Test
    fun `aircraft split by type designator, category only when there is no type`() {
        val air = listOf(
            entity(Layer.AIRCRAFT, "UAL123", "B738"),
            entity(Layer.AIRCRAFT, "DAL456", "b738"),
            entity(Layer.AIRCRAFT, "N12345", "A3"),
            entity(Layer.AIRCRAFT, "N67890"),
        )
        assertEquals(
            mapOf("B738" to 2, "large" to 1, AircraftKind.NO_TYPE to 1),
            counts(LoggedCategories.aircraft(air)),
        )
    }

    @Test
    fun `wifi splits into the security the advertisement stated`() {
        val wifi = listOf(
            signal(RfKind.WIFI, "HomeNet", id = "AA:BB:CC:00:00:01", security = "WPA2"),
            signal(RfKind.WIFI, "Cafe", id = "AA:BB:CC:00:00:02", security = "OPEN"),
            signal(RfKind.WIFI, "Hidden", id = "AA:BB:CC:00:00:03"),
            signal(RfKind.WIFI, "Office", id = "AA:BB:CC:00:00:04", security = "[ESS]"),
        )
        val c = counts(LoggedCategories.wifi(wifi))
        assertEquals(1, c["WPA2"])
        assertEquals(1, c["OPEN"])
        // A board sweep has no security field, so it is counted as not reported, not as open.
        assertEquals(1, c["not reported"])
        assertEquals(4, c.values.sum())
    }

    @Test
    fun `bluetooth splits by device kind and by the maker its identifier names`() {
        val ble = listOf(
            signal(RfKind.BLE, "iPhone", id = "F0:18:98:00:00:01", companyId = 0x004C),
            signal(RfKind.BLE, "BMW 320i", id = "00:00:00:00:00:02"),
            signal(RfKind.BLE, "", id = "AA:BB:CC:00:00:03"),
            signal(RfKind.BLE, "WH-1000XM4", id = "AA:BB:CC:00:00:04"),
        )
        val kinds = counts(LoggedCategories.bleKinds(ble))
        assertEquals(1, kinds["phone"])
        assertEquals(1, kinds["vehicle"])
        assertEquals(1, kinds["audio"])
        val makers = counts(LoggedCategories.bleMakers(ble))
        assertEquals(1, makers["apple"])
        // Two of the four name no company at all, and that is its own bucket rather than a drop.
        assertEquals(3, makers[LoggedCategories.UNNAMED_MAKER])
    }

    @Test
    fun `the printed line is capped and says how much it left out`() {
        val buckets = (1..9).map { Bucket("b$it", 10 - it) }
        val line = LoggedCategories.line(buckets, cap = 6)
        assertTrue(line, line.endsWith("+3 more"))
        assertEquals("", LoggedCategories.line(emptyList()))
    }

    @Test
    fun `boards split by the silicon they named`() {
        val boards = listOf(
            entity(Layer.ESP32, "usb:1", "ESP32-C5"),
            entity(Layer.ESP32, "usb:2", "ESP32-C3"),
            entity(Layer.ESP32, "ble:AA", ""),
        )
        assertEquals(
            mapOf("ESP32-C5" to 1, "ESP32-C3" to 1, "ESP32" to 1),
            counts(LoggedCategories.boards(boards)),
        )
    }
}
