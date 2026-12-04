package dev.skyward.rf.sky

import dev.skyward.rf.core.FeedStatus
import dev.skyward.rf.core.Geo
import dev.skyward.rf.core.IncidentKind
import dev.skyward.rf.core.IncidentView
import dev.skyward.rf.core.LatLon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos

/**
 * Live dispatch calls: car wrecks and medical emergencies, as the centres themselves publish them.
 *
 * There is no national feed for either. What exists is public computer-aided-dispatch output, and
 * it comes in two shapes, both keyless:
 *
 *  - The California Highway Patrol publishes one XML document for the whole state, updated
 *    continuously, holding every open log with its coordinates. Collisions are logged as
 *    `1180-1183-Trfc Collision-...` and a request for an ambulance as `1141`, so a wreck and a
 *    medical response are both readable from the same record.
 *  - City open-data portals publish their fire/EMS dispatch as JSON. Seattle's is the one that
 *    lists medical calls with coordinates and refreshes every five minutes; it is where an
 *    ordinary medical emergency actually appears, because a highway patrol log only carries one
 *    when it happens on a highway.
 *
 * PulsePoint would be the natural single source for the medical half and is deliberately not
 * used: its public endpoints now answer with a bot challenge instead of incidents. A layer that
 * quietly showed nothing there would look exactly like a broken feed.
 *
 * Everything here is per-call state, not intel: a cleared call is gone from the next read, and
 * nothing is written to the registry. The card names the centre that logged the call, so the
 * coverage is never a guess.
 */
class IncidentSource(private val http: OkHttpClient) {

    /** One feed's answer: null rows mean it was asked and did not answer. */
    private data class Read(val name: String, val rows: List<IncidentView>?, val note: String)

    data class Result(val incidents: List<IncidentView>, val status: FeedStatus)

    companion object {
        /** Every open CHP log in California, one document, coordinates included. */
        const val CHP_ENDPOINT = "https://media.chp.ca.gov/sa_xml/sa.xml"

        /** Seattle Fire's dispatched calls: the 400 newest, which is the last few hours. */
        const val CITY_ENDPOINT =
            "https://data.seattle.gov/resource/kzjm-xkqj.json?\$limit=400&\$order=datetime%20DESC"

        /**
         * How far out a call is drawn. Forty kilometres is the county, not the street: a wreck
         * layer that only showed the next block would spend most of its life empty, and the
         * point of it is to know what the road ahead is doing.
         */
        const val RADIUS_KM = 40.0

        /** How near the phone must be for a city's own dispatch log to be asked for at all. */
        const val CITY_RANGE_KM = 120.0

        /** The feed is a live picture; only the nearest slice is worth drawing. */
        const val MAX_INCIDENTS = 400

        /**
         * A dispatch document is not a ticker to hammer. One read a minute is faster than the
         * centres update, and slow enough that a phone on a dashboard is not a crawler.
         */
        const val MIN_GAP_MS = 60_000L
        const val RETRY_MS = 60_000L

        /**
         * A log that has not been touched in three hours is not the live picture. The CHP
         * document keeps the day's logs, and drawing the morning's cleared calls at dusk would
         * be a map of history.
         */
        const val MAX_AGE_MS = 10_800_000L

        private const val UA = "Signal_IntelGo/1.0 (live dispatch incident map)"

        /** Seattle, the one city feed wired up: its own logs are what "near" means for it. */
        private val CITY = LatLon(47.6062, -122.3321)

        private val LOG_BLOCK = Regex(
            "<Log\\s+ID\\s*=\\s*\"([^\"]+)\">(.*?)</Log>",
            RegexOption.DOT_MATCHES_ALL,
        )
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val _incidents = MutableStateFlow<List<IncidentView>>(emptyList())
    val incidents: StateFlow<List<IncidentView>> = _incidents

    private val _status = MutableStateFlow(FeedStatus(null, "idle", 0L, 0))
    val status: StateFlow<FeedStatus> = _status

    @Volatile
    private var nextAttempt = 0L

    @Volatile
    private var inFlight = false

    /** Reads the calls around a fix; safe to call every tick, it throttles itself. */
    suspend fun refresh(observer: LatLon, force: Boolean = false) {
        val started = System.currentTimeMillis()
        if (!force && (started < nextAttempt || inFlight)) return
        inFlight = true
        try {
            // Only the feeds that can cover this fix are asked. The CHP document is the whole
            // state of California; the city set is one city's call log, and asking for it from
            // the other side of the country would be a request nobody reads.
            val reads = withContext(Dispatchers.IO) {
                buildList {
                    add(readChp(observer))
                    if (groundKm(CITY, observer) <= CITY_RANGE_KM) add(readCity(observer))
                }
            }
            val answered = reads.filter { it.rows != null }
            val failed = reads.filter { it.rows == null }
            if (answered.isEmpty()) {
                // Every source we tried refused. The calls already on the map stay: a refused
                // read is not a statement that those calls were cleared.
                nextAttempt = System.currentTimeMillis() + RETRY_MS
                _status.value = FeedStatus(
                    false,
                    failed.joinToString(" \u00b7 ") { it.note }.ifBlank { "no dispatch feed answered" },
                    System.currentTimeMillis(),
                    _incidents.value.size,
                )
                return
            }
            val rows = answered.flatMap { it.rows.orEmpty() }
                .distinctBy { it.source + ":" + it.id }
                .sortedBy { it.distanceKm }
                .let { if (it.size > MAX_INCIDENTS) it.subList(0, MAX_INCIDENTS).toList() else it }
            nextAttempt = System.currentTimeMillis() + MIN_GAP_MS
            _incidents.value = rows
            _status.value = FeedStatus(
                ok = true,
                detail = summary(rows, answered.map { it.name }, failed.map { it.note }),
                at = System.currentTimeMillis(),
                count = rows.size,
            )
        } catch (e: IOException) {
            nextAttempt = System.currentTimeMillis() + RETRY_MS
            _status.value = FeedStatus(
                false,
                e.message ?: "network error",
                System.currentTimeMillis(),
                _incidents.value.size,
            )
        } finally {
            inFlight = false
        }
    }

    /** What the two feeds hold, in the one line the layer's card puts on screen. */
    private fun summary(
        rows: List<IncidentView>,
        feeds: List<String>,
        failed: List<String>,
    ): String {
        val wrecks = rows.count { it.kind == IncidentKind.WRECK }
        val medical = rows.count { it.medical }
        val ring = RADIUS_KM.toInt()
        val head = if (rows.isEmpty()) {
            "no live calls within $ring km"
        } else {
            "$wrecks wrecks, $medical medical, within $ring km"
        }
        val from = if (feeds.isEmpty()) "" else " \u00b7 " + feeds.joinToString(" + ")
        val bad = if (failed.isEmpty()) "" else " \u00b7 " + failed.joinToString(" \u00b7 ")
        return head + from + bad
    }

    // ---- the two feeds ----

    private fun readChp(observer: LatLon): Read = try {
        val req = Request.Builder().url(CHP_ENDPOINT).header("User-Agent", UA).get().build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                Read("CHP", null, "CHP HTTP ${resp.code}")
            } else {
                Read("CHP", parseChp(body, observer), "")
            }
        }
    } catch (e: IOException) {
        Read("CHP", null, "CHP " + (e.message ?: "network error"))
    }

    private fun readCity(observer: LatLon): Read = try {
        val req = Request.Builder().url(CITY_ENDPOINT).header("User-Agent", UA).get().build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                Read("Seattle Fire", null, "Seattle Fire HTTP ${resp.code}")
            } else {
                Read("Seattle Fire", parseCity(body, observer), "")
            }
        }
    } catch (e: IOException) {
        Read("Seattle Fire", null, "Seattle Fire " + (e.message ?: "network error"))
    }

    // ---- parsing ----

    /**
     * Parses the CHP document.
     *
     * The values are quoted inside their elements and the file is tab-indented with CRLF line
     * endings, so every field is trimmed of both. A log with no usable coordinate is dropped
     * rather than placed at the phone: an incident on the wrong street is worse than no pin.
     */
    internal fun parseChp(
        body: String,
        observer: LatLon,
        now: Long = System.currentTimeMillis(),
    ): List<IncidentView> {
        val out = ArrayList<IncidentView>()
        for (m in LOG_BLOCK.findAll(body)) {
            val id = m.groupValues[1].trim()
            val block = m.groupValues[2]
            if (id.isBlank()) continue
            val type = tag(block, "LogType")
            val kind = kindOfChp(type) ?: continue
            val cords = latLon(tag(block, "LATLON")) ?: continue
            val lat = cords.first
            val lon = cords.second
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val at = chpTime(tag(block, "LogTime"))
            val touched = chpTime(lastTag(block, "DetailTime")).takeIf { it > 0 } ?: at
            if (now > 0 && maxOf(at, touched) > 0 && now - maxOf(at, touched) > MAX_AGE_MS) continue
            val km = Geo.distanceM(observer.lat, observer.lon, lat, lon) / 1000.0
            if (km > RADIUS_KM) continue
            out.add(
                IncidentView(
                    id = id,
                    kind = kind,
                    lat = lat,
                    lon = lon,
                    type = type,
                    place = tag(block, "LocationDesc").ifBlank { tag(block, "Location") },
                    agency = tag(block, "Area"),
                    at = at,
                    detail = lastTag(block, "IncidentDetail"),
                    units = Regex("<UnitDetail>").findAll(block).count(),
                    medical = medicalResponse(type),
                    source = "CHP",
                    distanceKm = km,
                ),
            )
        }
        return out
    }

    /** Parses one answer from a city's fire/EMS dispatch set. */
    internal fun parseCity(
        body: String,
        observer: LatLon,
        source: String = "Seattle Fire",
    ): List<IncidentView> {
        val rows = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<IncidentView>(rows.size)
        for (row in rows) {
            val o = runCatching { row.jsonObject }.getOrNull() ?: continue
            val type = o.str("type").orEmpty()
            val kind = kindOfCity(type) ?: continue
            val lat = o.num("latitude") ?: continue
            val lon = o.num("longitude") ?: continue
            if (!lat.isFinite() || !lon.isFinite()) continue
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val id = o.str("incident_number") ?: continue
            val km = Geo.distanceM(observer.lat, observer.lon, lat, lon) / 1000.0
            if (km > RADIUS_KM) continue
            out.add(
                IncidentView(
                    id = id,
                    kind = kind,
                    lat = lat,
                    lon = lon,
                    type = type,
                    place = o.str("address").orEmpty(),
                    agency = source,
                    // These sets publish the dispatch time with no zone. It is read for the card
                    // and never for the age filter, because guessing a zone is how a call from
                    // an hour ago becomes a call from four hours ahead.
                    at = cityTime(o.str("datetime").orEmpty()),
                    medical = kind == IncidentKind.MEDIC,
                    source = source,
                    distanceKm = km,
                ),
            )
        }
        return out
    }

    /**
     * Which of the two layers a CHP log belongs to.
     *
     * The collision codes are the wreck: 1180-1183 are the injury grades the log records, and
     * 20001/20002 are the hit-and-runs. A request for an ambulance is `1141`, and 1179/1180 are
     * the two codes the centre writes when a collision has one en route - those stay wrecks,
     * with [medicalResponse] marking the medical half for the card and for the MEDIC layer.
     */
    internal fun kindOfChp(type: String): IncidentKind? {
        val t = type.lowercase(Locale.US)
        if (t.contains("collision") || t.contains("hit and run")) return IncidentKind.WRECK
        if (medicalResponse(type)) return IncidentKind.MEDIC
        // Weather, debris, a signal out, a closure: all on the same log, none of them this layer.
        return null
    }

    /** True when the log says an ambulance was asked for. */
    internal fun medicalResponse(type: String): Boolean {
        val t = type.lowercase(Locale.US)
        return t.contains("1141") ||
            t.contains("amblnce") ||
            t.contains("ambulance") ||
            t.contains("medical aid") ||
            t.contains("medic response")
    }

    /**
     * A city's call types, which are plain words rather than codes.
     *
     * "Aid Response" and "Medic Response- Overdose" are the medical calls; a motor vehicle
     * accident is the wreck. An automatic fire alarm is neither, so it is not drawn.
     */
    internal fun kindOfCity(type: String): IncidentKind? {
        val t = type.lowercase(Locale.US)
        if (t.contains("aid response") || t.contains("medic") || t.contains("medical") ||
            t.contains("overdose") || t.contains("cardiac") || t.contains("cpr")
        ) {
            return IncidentKind.MEDIC
        }
        if (t.contains("motor vehicle") || t.contains("mva") || t.contains("collision") ||
            t.contains("vehicle accident") || t.contains("hit and run")
        ) {
            return IncidentKind.WRECK
        }
        return null
    }

    // ---- field readers ----

    private fun tag(block: String, name: String): String = field(block, name, last = false)

    private fun lastTag(block: String, name: String): String = field(block, name, last = true)

    /** One element's text, unquoted; the first or the latest, as the field needs it. */
    private fun field(block: String, name: String, last: Boolean): String {
        val pattern = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL)
        val match = if (last) pattern.findAll(block).lastOrNull() else pattern.find(block)
        return match?.groupValues?.get(1)?.trim()?.trim('"')?.trim().orEmpty()
    }

    /**
     * The feed's coordinate: microdegrees, latitude then longitude, colon-separated.
     *
     * The longitude is written as a magnitude - every CHP log is in California, which is west of
     * Greenwich - so it is made negative here rather than believing a sign the file never writes.
     */
    internal fun latLon(raw: String): Pair<Double, Double>? {
        val text = raw.trim().trim('"')
        val parts = text.split(':')
        if (parts.size != 2) return null
        val lat = parts[0].trim().toDoubleOrNull()?.div(1_000_000.0) ?: return null
        val lon = parts[1].trim().toDoubleOrNull()?.div(1_000_000.0) ?: return null
        return lat to -abs(lon)
    }

    /** `"Dec  4 2026  8:31AM"` with the feed's own double spaces squeezed out first. */
    private fun chpTime(raw: String): Long {
        val text = raw.replace(Regex("\\s+"), " ").trim()
        if (text.isBlank()) return 0L
        return runCatching {
            SimpleDateFormat("MMM d yyyy h:mma", Locale.US).parse(text)?.time
        }.getOrNull() ?: 0L
    }

    /** `2026-12-04T08:09:00.000` as the portal writes it. */
    private fun cityTime(raw: String): Long {
        val text = raw.trim()
        if (text.isBlank()) return 0L
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS", "yyyy-MM-dd'T'HH:mm:ss")) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.num(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun groundKm(a: LatLon, b: LatLon): Double {
        val dLat = (b.lat - a.lat) * 111.0
        val dLon = (b.lon - a.lon) * 111.0 * cos(((a.lat + b.lat) / 2.0) * Math.PI / 180.0)
        return abs(dLat) + abs(dLon)
    }
}
