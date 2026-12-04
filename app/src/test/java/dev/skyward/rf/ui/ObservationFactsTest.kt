package dev.skyward.rf.ui

import dev.skyward.rf.core.RfKind
import dev.skyward.rf.core.RfObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the live scan row says under each network: security, band, maker and the identifier facts.
 *
 * The point of the extra line is that each part of it is evidence the observation actually carries -
 * a stated security mode, a reported frequency, a SIG company id or an IEEE prefix, the address's
 * own bits - and never a guess. A row with nothing to add adds nothing, so an ordinary closed
 * network on an unknown prefix stays two lines.
 */
class ObservationFactsTest {

    /** An unseeded, globally administered prefix: the row must add nothing about the maker. */
    private fun wifi(
        id: String = "00:00:00:11:22:33",
        security: String = "WPA2",
        freq: Int = 2437,
    ) = RfObservation(
        kind = RfKind.WIFI,
        id = id,
        name = "home",
        rssi = -55,
        channel = 6,
        security = security,
        freqMhz = freq,
    )

    private fun ble(id: String, companyId: Int = 0, name: String = "Pixel 7") = RfObservation(
        kind = RfKind.BLE,
        id = id,
        name = name,
        rssi = -60,
        companyId = companyId,
    )

    @Test
    fun `an open network leads with the word, then its band`() {
        assertEquals(listOf("OPEN", "2.4 GHz"), observationFacts(wifi(security = "OPEN")))
        // OWE has no password either, so it is open for the purpose of the row.
        assertEquals(listOf("OWE", "5 GHz"), observationFacts(wifi(security = "OWE", freq = 5745)))
    }

    @Test
    fun `a closed network names its security and its band`() {
        assertEquals(listOf("WPA2", "2.4 GHz"), observationFacts(wifi()))
        assertEquals(listOf("WPA3", "6 GHz"), observationFacts(wifi(security = "WPA3", freq = 6135)))
    }

    @Test
    fun `a seeded prefix names the maker of a real access point`() {
        assertEquals(
            listOf("WPA2", "5 GHz", "tp-link"),
            observationFacts(wifi(id = "50:C7:BF:11:22:33", freq = 5745)),
        )
        assertEquals(
            listOf("WPA3", "2.4 GHz", "ubiquiti"),
            observationFacts(wifi(id = "78:8A:20:33:44:55", security = "WPA3")),
        )
        // The box an ISP hands out, and the camera on the next wall: most of a street's other SSIDs.
        assertEquals(
            listOf("WPA2", "2.4 GHz", "sagemcom"),
            observationFacts(wifi(id = "34:8A:AE:11:22:33")),
        )
        assertEquals(
            listOf("WPA2", "2.4 GHz", "hikvision"),
            observationFacts(wifi(id = "C0:56:E3:11:22:33")),
        )
    }

    @Test
    fun `a virtual BSSID is tagged and never given a maker`() {
        // The local bit is set on the same octets as a TP-Link block: a hotspot, not an AP.
        assertEquals(
            listOf("WPA2", "2.4 GHz", "local BSSID"),
            observationFacts(wifi(id = "52:C7:BF:11:22:33")),
        )
        assertEquals(
            listOf("WPA2", "2.4 GHz", "local BSSID"),
            observationFacts(wifi(id = "DA:11:22:33:44:55")),
        )
    }

    @Test
    fun `a randomised advertiser still names its platform from the company id`() {
        // Apple's SIG company id on a made-up address: the maker is still readable.
        val facts = observationFacts(ble("7A:11:22:33:44:55", companyId = 0x004C))
        assertTrue(facts.any { it.contains("apple") })
        assertTrue(facts.contains("randomised address"))
        // The address is not what named the maker, and it is not offered as one.
        assertTrue(facts.none { it.contains("7A:11") })
    }

    @Test
    fun `a silent advertiser says only what the identifiers prove`() {
        // No name, no company id, no services: only the address's own bit is left to report.
        assertEquals(listOf("randomised address"), observationFacts(ble("7A:11:22:33:44:55", name = "")))
        // A real address on a prefix the seed table knows names the maker, from the address alone.
        assertEquals(listOf("apple"), observationFacts(ble("F0:18:98:AA:BB:CC", name = "")))
        // A global address on a prefix nobody has taught it: the row adds no line at all.
        assertEquals(emptyList<String>(), observationFacts(ble("00:00:00:11:22:33", name = "")))
    }

    @Test
    fun `a sub-GHz carrier has no address line`() {
        val carrier = RfObservation(kind = RfKind.SUBGHZ, id = "433.92", name = "", rssi = -70)
        assertEquals(emptyList<String>(), observationFacts(carrier))
    }
}
