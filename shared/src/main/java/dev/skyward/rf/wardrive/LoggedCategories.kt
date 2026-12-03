package dev.skyward.rf.wardrive

import dev.skyward.rf.core.BleIdentity
import dev.skyward.rf.core.Layer
import dev.skyward.rf.core.LoggedEntity
import dev.skyward.rf.core.RfKind
import dev.skyward.rf.core.WifiSecurity

/** One line of a breakdown: a label and how many logged things carry it. */
data class Bucket(val label: String, val count: Int)

/**
 * Which family a logged satellite belongs to, from its catalogue name.
 *
 * CelesTrak's group is not kept: the cache stores element sets, not the query that returned them,
 * and one object can sit in several groups at once. The name is the marker that survives, and each
 * constellation here is named for itself - `STARLINK-1007`, `GPS BIIR-2  (PRN 13)`, `NOAA 19` - so
 * a name read is what the sky actually says. Anything unrecognised is `other`, never a guess.
 */
object SatKind {
    const val STATION = "station"
    const val STARLINK = "starlink"
    const val ONEWEB = "oneweb"
    const val NAVIGATION = "navigation"
    const val WEATHER = "weather"
    const val AMATEUR = "amateur"
    const val SCIENCE = "science"
    const val OTHER = "other"

    /** Constellations are named at the front of the catalogue name. */
    private val prefixes: List<Pair<String, List<String>>> = listOf(
        NAVIGATION to listOf(
            "GPS", "NAVSTAR", "GALILEO", "GLONASS", "BEIDOU", "BEI DOU", "BDS-", "IRNSS",
            "NAVIC", "QZS", "WAAS", "EGNOS", "GAGAN", "SDCM",
        ),
        STARLINK to listOf("STARLINK"),
        ONEWEB to listOf("ONEWEB"),
        WEATHER to listOf(
            "NOAA", "GOES", "METOP", "METEOR", "FENGYUN", "ELEKTRO", "HIMAWARI", "SUOMI", "JPSS",
            "DMSP", "OCEANSAT", "HY-", "INSAT",
        ),
        SCIENCE to listOf(
            "HST", "HUBBLE", "LANDSAT", "TERRA", "AQUA", "SWIFT", "FERMI", "CHANDRA", "XMM",
            "SENTINEL", "SWARM", "GRACE", "JASON", "CRYOSAT", "ICESAT", "CALIPSO",
        ),
        AMATEUR to listOf(
            "OSCAR", "AMSAT", "AO-", "SO-", "FO-", "NO-", "HO-", "IO-", "PO-", "TO-", "VO-", "XO-",
        ),
    )

    /**
     * The station by whole name, not by prefix: `SWISSCUBE` contains "ISS" and is not the station,
     * so the bare three letters count only as the name itself or as the catalogue's `ISS (ZARYA)`.
     */
    private fun isStation(n: String): Boolean =
        n == "ISS" || n.startsWith("ISS (") || n.startsWith("ZARYA") ||
            n.startsWith("TIANGONG") || n == "CSS" || n.startsWith("CSS (") ||
            n.startsWith("TIANHE")

    fun of(name: String): String {
        val n = name.trim().uppercase()
        if (n.isEmpty()) return OTHER
        if (isStation(n)) return STATION
        prefixes.forEach { (kind, words) -> if (words.any { n.startsWith(it) }) return kind }
        return OTHER
    }
}

/**
 * How a logged aircraft is grouped: by type designator when the feed reported one, and by the
 * ADS-B emitter category when it did not.
 *
 * A type designator is the model - `B738`, `A20N`, `C172`, `H60` - and is exact. The category is
 * the emitter's own claim about its size and role, and only stands in when there is no type, so a
 * row never says `large` about an aircraft that named itself.
 */
object AircraftKind {
    const val NO_TYPE = "no type"

    private val categories = mapOf(
        "A1" to "light", "A2" to "small", "A3" to "large", "A4" to "high-vortex large",
        "A5" to "heavy", "A6" to "high performance", "A7" to "rotorcraft",
        "B1" to "glider", "B2" to "lighter-than-air", "B3" to "parachutist",
        "B4" to "ultralight", "B6" to "UAV", "B7" to "space",
        "C0" to "no category", "C1" to "emergency vehicle", "C2" to "service vehicle",
        "C3" to "point obstacle", "C4" to "cluster obstacle", "C5" to "line obstacle",
    )

    fun label(detail: String): String {
        val d = detail.trim().uppercase()
        if (d.isEmpty()) return NO_TYPE
        return categories[d] ?: d
    }
}

/**
 * The logged table, split into the categories a person actually asks about.
 *
 * Pure counts over what the registry and the signal log already hold, so the phone and anything
 * else reading them agree, and so a bucket can be checked in a test instead of on a screen. Every
 * bucket comes from a stored field: the aircraft's type, the security the advertisement stated,
 * the company id or service UUID the advertiser carried. A satellite's constellation and an
 * advertiser's kind are the two reads from a name, because neither has a stored field of its own.
 */
object LoggedCategories {

    /** Makers no company id in the table knows: honest, and still a bucket rather than a drop. */
    const val UNNAMED_MAKER = "unnamed maker"

    fun satellites(entities: Collection<LoggedEntity>): List<Bucket> =
        fold(entities.filter { it.layer == Layer.SATELLITE }.map { SatKind.of(it.name) })

    fun aircraft(entities: Collection<LoggedEntity>): List<Bucket> =
        fold(entities.filter { it.layer == Layer.AIRCRAFT }.map { AircraftKind.label(it.detail) })

    /** Boards by the silicon they named, so a dual-ESP32 board reads as its two chips. */
    fun boards(entities: Collection<LoggedEntity>): List<Bucket> =
        fold(entities.filter { it.layer == Layer.ESP32 }.map { it.detail.ifBlank { "ESP32" } })

    fun wifi(signals: Collection<LoggedSignal>): List<Bucket> =
        fold(signals.filter { it.kind == RfKind.WIFI }.map { WifiSecurity.label(it.security) })

    fun bleKinds(signals: Collection<LoggedSignal>): List<Bucket> =
        fold(ble(signals).map { BleIdentity.kindOf(it.name, it.companyId, it.serviceUuids, it.id).label })

    fun bleMakers(signals: Collection<LoggedSignal>): List<Bucket> =
        fold(ble(signals).map { BleIdentity.vendorOf(it.companyId, it.serviceUuids, it.id) ?: UNNAMED_MAKER })

    private fun ble(signals: Collection<LoggedSignal>) = signals.filter { it.kind == RfKind.BLE }

    /** `starlink 412 · navigation 24 · … +6 more`, or "" when nothing matched. */
    fun line(buckets: List<Bucket>, cap: Int = 6): String {
        if (buckets.isEmpty()) return ""
        val head = buckets.take(cap).joinToString(" \u00B7 ") { "${it.label} ${it.count}" }
        val rest = buckets.size - cap
        return if (rest > 0) "$head \u00B7 +$rest more" else head
    }

    /** Biggest bucket first, ties alphabetical, so the line does not reshuffle between ticks. */
    private fun fold(values: List<String>): List<Bucket> = values
        .groupingBy { it }
        .eachCount()
        .map { (label, count) -> Bucket(label, count) }
        .sortedWith(compareByDescending<Bucket> { it.count }.thenBy { it.label })
}
