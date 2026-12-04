package dev.skyward.rf.core

/**
 * What an address's own two low bits say about it.
 *
 * The IEEE assigns 24-bit prefixes, but the second-least-significant bit of the first octet is the
 * *local* bit: a device that sets it made the address up rather than using an assigned block. A
 * phone or a watch hands out such an address by default, so on Bluetooth it is the one honest way to
 * say "this identity is not the maker's". On Wi-Fi the same bit on a BSSID marks a virtual interface
 * - a phone hotspot or a mesh node's second radio - which is a different, and useful, fact.
 *
 * The least-significant bit is multicast, and when it is set the address names a group rather than a
 * station, so the local bit means nothing there.
 *
 * This is a read of the address and nothing more: no registry lookup, nothing remembered, nothing
 * guessed. A prefix table is the only thing that could name a maker, and it is not here on purpose.
 */
enum class MacKind(val label: String) {
    /** An assigned block: the prefix is the maker's. */
    GLOBAL("global"),

    /** The local bit is set: a self-made address, or a virtual interface's. */
    RANDOMISED("randomised"),

    /** The multicast bit is set: a group address, not a station. */
    MULTICAST("multicast"),
}

/** Reads the two bits of an address that are not a maker's. */
object MacAddress {

    /** The twelve address digits, upper case, or null when the string is not an address. */
    fun digits(mac: String): String? {
        val hex = mac.uppercase().filter { it in "0123456789ABCDEF" }
        return if (hex.length >= 12) hex.take(12) else null
    }

    /** `AA:BB:CC`: the 24-bit prefix an IEEE block is assigned as. */
    fun oui(mac: String): String? =
        digits(mac)?.take(6)?.chunked(2)?.joinToString(":")

    /** The first octet, or null when the string cannot be read as an address at all. */
    fun firstOctet(mac: String): Int? = digits(mac)?.take(2)?.toIntOrNull(16)

    /** [MacKind] for a well-formed address, or null when it is not one. */
    fun kindOf(mac: String): MacKind? {
        val octet = firstOctet(mac) ?: return null
        return when {
            octet and 0x01 != 0 -> MacKind.MULTICAST
            octet and 0x02 != 0 -> MacKind.RANDOMISED
            else -> MacKind.GLOBAL
        }
    }

    /**
     * One short phrase for a list row, or "" when the address is an ordinary assigned one - a row
     * that said "global" on every normal device would be noise on every line.
     *
     * The radio decides the wording, because the same bit means two different things: a randomised
     * identity on a BLE advertiser, a virtual interface on a BSSID.
     */
    fun identity(mac: String, radio: RfKind): String = when (kindOf(mac)) {
        MacKind.RANDOMISED -> when (radio) {
            RfKind.BLE -> "randomised address"
            RfKind.WIFI -> "local BSSID"
            RfKind.SUBGHZ -> ""
        }
        MacKind.MULTICAST -> when (radio) {
            RfKind.BLE -> "multicast address"
            RfKind.WIFI -> "multicast BSSID"
            RfKind.SUBGHZ -> ""
        }
        MacKind.GLOBAL, null -> ""
    }
}
