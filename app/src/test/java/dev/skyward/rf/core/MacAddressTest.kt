package dev.skyward.rf.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What an address's own bits say, and which band a frequency belongs to.
 *
 * The two low bits of the first octet are the whole of the address read here: local means the
 * device made the address up (a phone's privacy address) or the interface is virtual (a hotspot's
 * BSSID), and multicast means a group rather than a station. Nothing in this file needs a registry
 * or a network, which is why it can be pinned exactly.
 */
class MacAddressTest {

    @Test
    fun `an assigned prefix is a global address and says nothing extra`() {
        assertEquals(MacKind.GLOBAL, MacAddress.kindOf("00:1C:B3:11:22:33"))
        assertEquals(MacKind.GLOBAL, MacAddress.kindOf("F0:18:98:AA:BB:CC"))
        // A BLE device with a real prefix gets no tag: "global" on every row would be noise.
        assertEquals("", MacAddress.identity("F0:18:98:AA:BB:CC", RfKind.BLE))
        assertEquals("", MacAddress.identity("00:1C:B3:11:22:33", RfKind.WIFI))
    }

    @Test
    fun `the local bit is a random address on BLE and a virtual interface on Wi-Fi`() {
        // 0x7A and 0xDA both have bit 1 set; they differ only in the multicast bit.
        assertEquals(MacKind.RANDOMISED, MacAddress.kindOf("7A:11:22:33:44:55"))
        assertEquals(MacKind.RANDOMISED, MacAddress.kindOf("DA:11:22:33:44:55"))
        assertEquals("randomised address", MacAddress.identity("7A:11:22:33:44:55", RfKind.BLE))
        assertEquals("local BSSID", MacAddress.identity("DA:11:22:33:44:55", RfKind.WIFI))
    }

    @Test
    fun `the multicast bit is its own answer`() {
        assertEquals(MacKind.MULTICAST, MacAddress.kindOf("01:00:5E:00:00:01"))
        assertEquals("multicast address", MacAddress.identity("01:00:5E:00:00:01", RfKind.BLE))
        assertEquals("multicast BSSID", MacAddress.identity("01:00:5E:00:00:01", RfKind.WIFI))
    }

    @Test
    fun `a lower-case address reads the same as an upper-case one`() {
        assertEquals(MacKind.RANDOMISED, MacAddress.kindOf("7a:11:22:33:44:55"))
        assertEquals(MacAddress.kindOf("7A:11:22:33:44:55"), MacAddress.kindOf("7a:11:22:33:44:55"))
    }

    @Test
    fun `a string that is not an address says nothing`() {
        assertNull(MacAddress.kindOf(""))
        assertNull(MacAddress.kindOf("zzz"))
        assertNull(MacAddress.kindOf("hello"))
        assertNull(MacAddress.firstOctet(""))
        assertEquals("", MacAddress.identity("", RfKind.WIFI))
    }

    @Test
    fun `a sub-GHz carrier has no address to read`() {
        assertEquals("", MacAddress.identity("DA:11:22:33:44:55", RfKind.SUBGHZ))
    }

    @Test
    fun `the band comes from the frequency, not the channel`() {
        assertEquals("2.4 GHz", WifiBand.of(2437))
        assertEquals("5 GHz", WifiBand.of(5745))
        assertEquals("6 GHz", WifiBand.of(6135))
        // A board's console sweep and old records have no frequency: a dash, not 2.4 GHz.
        assertEquals("", WifiBand.of(0))
        assertEquals("", WifiBand.of(1234))
    }
}
