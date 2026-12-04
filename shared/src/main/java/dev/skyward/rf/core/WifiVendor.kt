package dev.skyward.rf.core

/**
 * The maker behind a BSSID's prefix, from a small seed of IEEE-assigned blocks.
 *
 * A Wi-Fi BSSID has no company identifier in its beacons - unlike a BLE advertisement, which names
 * its company in the manufacturer data - so the only thing that can name the maker is the 24-bit
 * prefix the IEEE assigned. That prefix is the first three octets, and the table below holds only
 * blocks that were read out of the registry: each comment is the registrant's own name for it.
 *
 * A seed on purpose. The registry is 30,000+ blocks and does not belong in a phone binary; a guess
 * is worse than nothing here, because a wrong prefix puts a real maker's name on a stranger's access
 * point. To add one, look it up and quote the entry, as the existing lines do.
 *
 * The lookup is only made for a globally administered address. A locally administered BSSID is a
 * hotspot or a mesh node's virtual interface, and its first octet is not an assigned prefix at all -
 * so the maker and the [MacAddress.identity] tag are deliberately two separate answers, and this
 * table never speaks for an address the tag already describes as made up.
 */
object WifiVendor {

    /**
     * Vendor label to the blocks the registry assigns it.
     *
     * Labels are lower case and short, the way the rest of the intel tables print a maker; the
     * registry's full legal name is in the comment above each line.
     */
    private val byVendor: List<Pair<String, List<String>>> = listOf(
        // Apple, Inc. - AirPort base stations, and the hotspot a phone publishes.
        "apple" to listOf("00:1C:B3", "F0:18:98"),
        // Espressif Inc. - ESP8266/ESP32 modules, which is most of the sensor and camera boards.
        "espressif" to listOf("24:0A:C4", "84:0D:8E", "A4:CF:12"),
        // TP-LINK TECHNOLOGIES CO.,LTD. - home routers, extenders and the Omada line.
        "tp-link" to listOf("00:1D:0F", "14:CC:20", "50:C7:BF", "D8:47:32", "F8:1A:67"),
        // Ubiquiti Inc - UniFi access points.
        "ubiquiti" to listOf("04:18:D6", "74:AC:B9", "78:8A:20"),
        // NETGEAR - home routers and the Orbi mesh.
        "netgear" to listOf("00:1B:2F", "00:24:B2", "2C:30:33", "84:1B:5E"),
        // ASUSTek COMPUTER INC. - the RT/GT router line.
        "asus" to listOf("2C:56:DC", "34:97:F6", "38:2C:4A"),
        // D-Link Corporation / D-Link International
        "d-link" to listOf("00:1E:58", "E4:6F:13"),
        // Cisco-Linksys, LLC
        "linksys" to listOf("00:1D:7E"),
        // TRENDnet, Inc.
        "trendnet" to listOf("00:14:D1"),
        // Actiontec Electronics, Inc - gateways supplied by ISPs.
        "actiontec" to listOf("00:1F:90"),
        // Google, Inc. - Nest Wifi and Chromecast.
        "google" to listOf("00:1A:11", "F4:F5:D8"),
        // Amazon Technologies Inc.
        "amazon" to listOf("44:65:0D"),

        // --- The gateway an ISP hands out: the box whose SSID is the first one seen from a window.

        // Sagemcom Broadband SAS - the Sky and BT home hubs, and a long run of ISP CPE.
        "sagemcom" to listOf("34:8A:AE", "7C:03:D8"),
        // Vantiva USA LLC - formerly Technicolor, which is the same boxes under the old name.
        "vantiva" to listOf("44:32:C8", "8C:04:FF"),
        // Commscope - the Arris cable gateways, SURFboard and the Virgin Media hubs.
        "commscope" to listOf("00:1D:CF", "78:71:9C"),
        // Compal Broadband Networks, Inc.
        "compal" to listOf("38:43:7D"),
        // HUAWEI TECHNOLOGIES CO.,LTD - ONTs and routers for a number of ISPs.
        "huawei" to listOf("00:E0:FC", "48:46:FB", "70:72:3C", "4C:1F:CC"),
        // zte corporation
        "zte" to listOf("00:15:EB"),
        // Arcadyan Corporation - the CPE behind several ISP router designs.
        "arcadyan" to listOf("88:03:55"),

        // --- The camera on a pole or a wall.

        // Axis Communications AB - the camera on a pole.
        "axis" to listOf("00:40:8C"),
        // Hangzhou Hikvision Digital Technology Co.,Ltd. - including the EZVIZ line.
        "hikvision" to listOf("44:19:B6", "4C:BD:8F", "BC:AD:28", "C0:56:E3", "28:57:BE"),
        // Zhejiang Dahua Technology Co., Ltd.
        "dahua" to listOf("3C:EF:8C", "90:02:A9", "E0:50:8B", "3C:E3:6B"),
        // Reolink Innovation Limited
        "reolink" to listOf("EC:71:DB"),
        // Zhejiang Uniview Technologies Co., Ltd.
        "uniview" to listOf("48:EA:63"),
        // SAMSUNG TECHWIN CO.,LTD - the Wisenet cameras, now sold as Hanwha Vision.
        "hanwha" to listOf("00:09:18"),
        // Vivotek, Inc.
        "vivotek" to listOf("00:02:D1"),
        // Xiaomi Communications Co Ltd - the Mi and Imou cameras.
        "xiaomi" to listOf("64:CC:2E"),
        // Ring LLC
        "ring" to listOf("5C:47:5E"),
        // Wyze Labs Inc
        "wyze" to listOf("2C:AA:8E"),

        // VMware, Inc. - a virtual adapter, which is a BSSID on a laptop and not an access point.
        "vmware" to listOf("00:0C:29"),
    )

    private val byOui: Map<String, String> = buildMap {
        byVendor.forEach { (vendor, prefixes) -> prefixes.forEach { put(it, vendor) } }
    }

    /** The seed, for the test that pins every prefix to its house. */
    val seeds: Map<String, String> get() = byOui

    /**
     * The maker's short name, or null when the prefix is not a block this table has been taught.
     *
     * A locally administered address is never looked up: the bits say the interface is virtual, and
     * a prefix read off such an address would be a made-up first octet matched against real ones.
     */
    fun of(bssid: String): String? {
        if (MacAddress.kindOf(bssid) != MacKind.GLOBAL) return null
        val oui = MacAddress.oui(bssid) ?: return null
        return byOui[oui]
    }
}
