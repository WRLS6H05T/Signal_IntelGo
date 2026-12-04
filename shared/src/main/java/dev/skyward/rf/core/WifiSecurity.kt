package dev.skyward.rf.core

/**
 * Security, as a Wi-Fi advertisement states it.
 *
 * Firmware writes this in half a dozen ways - `WPA2_PSK`, `WPA2-PSK`, `[WPA2-PSK-CCMP][ESS]`,
 * `NONE`, `OPEN` - so the raw string is collapsed to one of the labels a person reads, and the
 * open check is a property of the label rather than of the string: OWE is encrypted but has no
 * password, which is open for the purpose of knowing a network lets anyone in.
 */
object WifiSecurity {

    const val UNKNOWN = "not reported"
    const val OPEN = "OPEN"
    const val OWE = "OWE"
    const val WEP = "WEP"
    const val WPA = "WPA"
    const val WPA2 = "WPA2"
    const val WPA3 = "WPA3"

    fun label(raw: String): String {
        val s = raw.lowercase()
        return when {
            s.isBlank() -> UNKNOWN
            s.contains("owe") || s.contains("enhanced open") -> OWE
            // SAE is WPA3's handshake, and firmware that prints it rarely prints "WPA3" too.
            s.contains("wpa3") || s.contains("sae") -> WPA3
            s.contains("wpa2") -> WPA2
            s.contains("wep") -> WEP
            s.contains("wpa") -> WPA
            s.contains("open") || s.contains("none") -> OPEN
            else -> raw.trim().uppercase().take(12)
        }
    }

    /** True for a network with no key: open, or OWE's passwordless encryption. */
    fun isOpen(raw: String): Boolean = label(raw) == OPEN || label(raw) == OWE
}

/**
 * Which band a network is on, read from the frequency the scan reported.
 *
 * The channel alone does not say it: channel 6 is 2.4 GHz and channel 36 is 5 GHz, but a 6 GHz
 * network also has low channel numbers, and the frequency is the one field that is unambiguous. The
 * ranges are the three Wi-Fi bands as they are actually allocated, not the theoretical edges, so a
 * scan result on a boundary still lands in a band instead of falling through.
 */
object WifiBand {

    fun of(freqMhz: Int): String = when (freqMhz) {
        in 2400..2500 -> "2.4 GHz"
        in 5150..5895 -> "5 GHz"
        in 5925..7125 -> "6 GHz"
        // A board's console sweep, an older record, or a radio that reports no frequency.
        else -> ""
    }
}
