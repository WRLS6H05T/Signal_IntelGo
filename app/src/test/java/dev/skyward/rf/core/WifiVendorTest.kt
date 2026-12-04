package dev.skyward.rf.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The Wi-Fi OUI seed: every prefix in it, and the two things it must refuse to do.
 *
 * The table is written out here in full rather than read back from the object, so a prefix typed
 * wrong in the table fails this test instead of agreeing with itself. Each pair was read out of the
 * IEEE registry - the registrant's name is in the table's own comment - and none of these may be
 * invented from memory.
 */
class WifiVendorTest {

    /** Every seeded prefix and the house it must name. */
    private val expected: Map<String, String> = mapOf(
        // Apple, Inc.
        "00:1C:B3" to "apple",
        "F0:18:98" to "apple",
        // Espressif Inc.
        "24:0A:C4" to "espressif",
        "84:0D:8E" to "espressif",
        "A4:CF:12" to "espressif",
        // TP-LINK TECHNOLOGIES CO.,LTD.
        "00:1D:0F" to "tp-link",
        "14:CC:20" to "tp-link",
        "50:C7:BF" to "tp-link",
        "D8:47:32" to "tp-link",
        "F8:1A:67" to "tp-link",
        // Ubiquiti Inc
        "04:18:D6" to "ubiquiti",
        "74:AC:B9" to "ubiquiti",
        "78:8A:20" to "ubiquiti",
        // NETGEAR
        "00:1B:2F" to "netgear",
        "00:24:B2" to "netgear",
        "2C:30:33" to "netgear",
        "84:1B:5E" to "netgear",
        // ASUSTek COMPUTER INC.
        "2C:56:DC" to "asus",
        "34:97:F6" to "asus",
        "38:2C:4A" to "asus",
        // D-Link Corporation / D-Link International
        "00:1E:58" to "d-link",
        "E4:6F:13" to "d-link",
        // Cisco-Linksys, LLC
        "00:1D:7E" to "linksys",
        // TRENDnet, Inc.
        "00:14:D1" to "trendnet",
        // Actiontec Electronics, Inc
        "00:1F:90" to "actiontec",
        // Google, Inc.
        "00:1A:11" to "google",
        "F4:F5:D8" to "google",
        // Amazon Technologies Inc.
        "44:65:0D" to "amazon",
        // Sagemcom Broadband SAS
        "34:8A:AE" to "sagemcom",
        "7C:03:D8" to "sagemcom",
        // Vantiva USA LLC, formerly Technicolor
        "44:32:C8" to "vantiva",
        "8C:04:FF" to "vantiva",
        // Commscope - the Arris gateways
        "00:1D:CF" to "commscope",
        "78:71:9C" to "commscope",
        // Compal Broadband Networks, Inc.
        "38:43:7D" to "compal",
        // HUAWEI TECHNOLOGIES CO.,LTD
        "00:E0:FC" to "huawei",
        "48:46:FB" to "huawei",
        "70:72:3C" to "huawei",
        "4C:1F:CC" to "huawei",
        // zte corporation
        "00:15:EB" to "zte",
        // Arcadyan Corporation
        "88:03:55" to "arcadyan",
        // Axis Communications AB
        "00:40:8C" to "axis",
        // Hangzhou Hikvision Digital Technology Co.,Ltd.
        "44:19:B6" to "hikvision",
        "4C:BD:8F" to "hikvision",
        "BC:AD:28" to "hikvision",
        "C0:56:E3" to "hikvision",
        "28:57:BE" to "hikvision",
        // Zhejiang Dahua Technology Co., Ltd.
        "3C:EF:8C" to "dahua",
        "90:02:A9" to "dahua",
        "E0:50:8B" to "dahua",
        "3C:E3:6B" to "dahua",
        // Reolink Innovation Limited
        "EC:71:DB" to "reolink",
        // Zhejiang Uniview Technologies Co., Ltd.
        "48:EA:63" to "uniview",
        // SAMSUNG TECHWIN CO.,LTD, now Hanwha Vision
        "00:09:18" to "hanwha",
        // Vivotek, Inc.
        "00:02:D1" to "vivotek",
        // Xiaomi Communications Co Ltd
        "64:CC:2E" to "xiaomi",
        // Ring LLC
        "5C:47:5E" to "ring",
        // Wyze Labs Inc
        "2C:AA:8E" to "wyze",
        // VMware, Inc.
        "00:0C:29" to "vmware",
    )

    /** A full BSSID on a seeded prefix: what a scan actually hands to the table. */
    private fun bssid(prefix: String) = prefix + ":11:22:33"

    @Test
    fun `every seeded prefix names its house`() {
        expected.forEach { (prefix, vendor) ->
            assertEquals(prefix, vendor, WifiVendor.of(bssid(prefix)))
        }
    }

    @Test
    fun `the seed holds exactly these prefixes`() {
        assertEquals(expected.keys, WifiVendor.seeds.keys)
        expected.forEach { (prefix, vendor) -> assertEquals(vendor, WifiVendor.seeds[prefix]) }
    }

    @Test
    fun `a locally administered BSSID is never given a maker`() {
        // 0x52 is 0x50 with the local bit set: a hotspot on a block's numbering, but not on the
        // block. The tag and the maker are separate answers, and this is where they part.
        assertNull(WifiVendor.of("52:C7:BF:11:22:33"))
        assertNull(WifiVendor.of("DA:11:22:33:44:55"))
        // A local bit on a gateway's octets is still only a hotspot.
        assertNull(WifiVendor.of("36:4A:AE:11:22:33"))
        // The same address is still tagged as a virtual interface by the bit reader.
        assertEquals("local BSSID", MacAddress.identity("52:C7:BF:11:22:33", RfKind.WIFI))
    }

    @Test
    fun `an unknown or unreadable prefix names nothing`() {
        assertNull(WifiVendor.of("00:00:00:11:22:33"))
        assertNull(WifiVendor.of(""))
        assertNull(WifiVendor.of("zzz"))
        // A prefix alone is not an address: there has to be a full one to read.
        assertNull(WifiVendor.of("50:C7:BF"))
    }

    @Test
    fun `separators and case do not matter`() {
        assertEquals("tp-link", WifiVendor.of("50:C7:BF:11:22:33"))
        assertEquals("tp-link", WifiVendor.of("50c7bf112233"))
        assertEquals("apple", WifiVendor.of("f0-18-98-aa-bb-cc"))
    }
}
