package dev.skyward.rf.sky

import dev.skyward.rf.core.FeedStatus
import dev.skyward.rf.core.Geo
import dev.skyward.rf.core.IncidentKind
import dev.skyward.rf.core.IncidentView
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.core.TrafficKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Live dispatch calls: car wrecks and medical emergencies, as the centres themselves publish them.
 *
 * There is no national feed for either, and this was checked rather than assumed. The three that
 * would have to exist for one-call coverage each refuse an app:
 *
 *  - PulsePoint is the only national aggregator of EMS calls, and its public endpoint now answers
 *    with a bot challenge instead of incidents. A layer that quietly showed nothing behind a WAF
 *    would look exactly like a broken feed.
 *  - Waze's live map feed covers the whole country with crowd-reported crashes, and answers 403
 *    to every client that is not its own page, headers included.
 *  - Every state 511 and commercial traffic API (TomTom, HERE, Roadscore) wants an API key, which
 *    is an account this rig cannot carry on the user's behalf.
 *
 * A key the user types in themselves closes the wreck half of that gap. [apiKey] is their own
 * TomTom key: with one set, the incidents TomTom publishes for the forty kilometres around the
 * fix are read and drawn anywhere in the country - its accidents as wrecks, and what it says
 * about the road itself (jams, closures, roadworks, weather over a carriageway) as traffic,
 * which is a layer of its own rather than a second meaning for WRECK. It carries no medical
 * calls - no national provider sells those to an app - so the centres below remain the medical
 * half, and with no key set nothing about them changes.
 *
 * What is public and keyless arrives in two shapes, both of them per-centre:
 *
 *  - The California Highway Patrol publishes one XML document for the whole state, updated
 *    continuously, holding every open log with its coordinates. Collisions are logged as
 *    `1180-1183-Trfc Collision-...` and a request for an ambulance as `1141`, so a wreck and a
 *    medical response are both readable from the same record.
 *  - City open-data portals publish their fire/EMS dispatch as JSON, one row per call, with the
 *    coordinate the CAD system geocoded. [CITY_FEEDS] is the table of the ones that were asked
 *    and answered with fresh rows and real coordinates; each carries its own centre, and a city
 *    is only asked for when the phone is near it.
 *
 * Feeds that look like cities but are not live were left out on purpose: Cincinnati's CAD set is
 * metadata-fresh but its newest call is April 2026, Everett's stops in October, Baton Rouge's in
 * November, and San Diego, Tulsa, Houston and Orlando publish HTML or address text with no
 * coordinate to draw. A layer of month-old calls would read as a live road that is lying.
 *
 * Everything here is per-call state, not intel: a cleared call is gone from the next read, and
 * nothing is written to the registry. The card names the centre that logged the call, so the
 * coverage is never a guess.
 */
class IncidentSource(
    private val http: OkHttpClient,
    /**
     * The optional national provider key.
     *
     * Read at every poll rather than captured once, so a key typed into Setup takes effect on the
     * next read instead of after a restart, and cleared again stops the requests just as fast.
     */
    private val apiKey: () -> String = { "" },
) {

    /**
     * One feed's answer: null rows mean it was asked and did not answer.
     *
     * [tally] is what the feed sent rather than what was drawn, and it is only set where the two
     * can differ without anything being wrong: an answer full of jams and roadworks is a working
     * key and an empty wreck layer, and the card has to be able to say which of those it is.
     */
    private data class Read(
        val name: String,
        val rows: List<IncidentView>?,
        val note: String,
        val tally: String = "",
    )

    data class Result(val incidents: List<IncidentView>, val status: FeedStatus)

    /**
     * One city's own dispatch set: where its centre is, where its rows live, and which field is
     * which.
     *
     * The field names are here rather than in the reader because no two portals agree on them -
     * Seattle calls the coordinate `latitude`, Austin the same and San Francisco nests it in a
     * GeoJSON `Point` - and a table of names is the whole difference between the four documents.
     */
    internal data class CityFeed(
        /** The centre's name, as the card credits it. */
        val name: String,
        /** Where it covers, for the status line when nothing is near. */
        val area: String,
        val center: LatLon,
        /** The resource URL, already sorted newest-first and bounded. */
        val url: String,
        val idKey: String,
        val typeKey: String,
        val placeKey: String,
        val timeKey: String,
        /** Flat decimal fields, when the portal writes them that way. */
        val latKey: String = "",
        val lonKey: String = "",
        /** Or a GeoJSON point whose `coordinates` are `[lon, lat]`. */
        val pointKey: String = "",
    )

    companion object {
        /** Every open CHP log in California, one document, coordinates included. */
        const val CHP_ENDPOINT = "https://media.chp.ca.gov/sa_xml/sa.xml"

        /**
         * The national provider: TomTom's traffic incident detail.
         *
         * It answers with a GeoJSON FeatureCollection for any bounding box on earth, keyless for
         * nothing but the user's own free-tier key, and its accident category is a real crash with
         * a coordinate. Nothing here is tied to an account of ours: no key, no request.
         */
        const val NATIONAL_ENDPOINT = "https://api.tomtom.com/traffic/services/5/incidentDetails"

        /**
         * Only the fields this reads, so the answer stays small on a phone connection.
         *
         * The cost of the incident is in here as well as its place: `delay` in seconds, `length`
         * in metres, `magnitudeOfDelay` as the provider's own severity bucket, `numberOfReports`
         * for reports it merged, and `endTime` for when it expects the road open again. They
         * were asked for and dropped before; a key buys them, and they are what tells a crash
         * costing ten minutes from one costing an hour.
         */
        private const val NATIONAL_FIELDS =
            "{incidents{type,geometry{type,coordinates},properties{id,iconCategory," +
                "events{description},from,to,roadNumbers,startTime,endTime,length,delay," +
                "magnitudeOfDelay,numberOfReports}}}"

        /** Accident. The one category of theirs that is a wreck: a jam or roadworks is not. */
        private const val NATIONAL_ACCIDENT = 1

        /**
         * The categories that are the road rather than a crash: fog, dangerous conditions, rain,
         * ice, jam, lane closed, road closed, roadworks, wind, flooding, broken-down vehicle.
         *
         * They are drawn, but as the traffic layer: a closure beside a crash is the same kind of
         * useful at forty kilometres and a completely different thing on the street. Unknown (0)
         * is left out - a category the provider cannot name is not something a layer promises.
         */
        private val NATIONAL_TRAFFIC = setOf(2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 14)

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

        /**
         * The window a city's calls are kept for, measured against that feed's *own* newest call
         * rather than against this phone's clock.
         *
         * City portals publish dispatch times with no zone (Seattle, San Francisco) or in UTC
         * (Austin). Reading a naive local time as UTC makes a call forty minutes old look nine
         * hours old, so an age filter against the phone's clock would empty San Francisco and
         * Seattle entirely. Comparing each row to the newest row in the same document needs no
         * zone at all: the three hours are the feed's, and they are still the last three hours.
         */
        const val CITY_WINDOW_MS = 10_800_000L

        /**
         * A city set whose newest call is a day old has stopped publishing, not gone quiet.
         *
         * This is the guard that keeps a retired dataset off the map: Cincinnati's still carries
         * a fresh modification date while its newest call is eight months old, and eight months
         * of history drawn as live traffic is the one failure a dispatch layer cannot afford.
         */
        const val STALE_FEED_MS = 86_400_000L

        /**
         * The city feeds that were verified to answer with live rows and real coordinates.
         *
         * Adding one is a table entry and nothing else: the reader below is written against the
         * field names in this list.
         */
        internal val CITY_FEEDS: List<CityFeed> = listOf(
            // Aids and medic responses, five-minute refresh, coordinates on every row.
            CityFeed(
                name = "Seattle Fire",
                area = "Seattle",
                center = LatLon(47.6062, -122.3321),
                url = "https://data.seattle.gov/resource/kzjm-xkqj.json?\$limit=400&\$order=datetime%20DESC",
                idKey = "incident_number",
                typeKey = "type",
                placeKey = "address",
                timeKey = "datetime",
                latKey = "latitude",
                lonKey = "longitude",
                pointKey = "report_location",
            ),
            // Austin's live fire/rescue set: five-minute refresh and injury collisions on it.
            // It publishes no medical calls at all, by HIPAA, which the card never pretends.
            CityFeed(
                name = "Austin Fire",
                area = "Austin",
                center = LatLon(30.2672, -97.7431),
                url = "https://datahub.austintexas.gov/resource/wpu4-x69d.json?\$limit=300&\$order=published_date%20DESC",
                idKey = "traffic_report_id",
                typeKey = "issue_reported",
                placeKey = "address",
                timeKey = "published_date",
                latKey = "latitude",
                lonKey = "longitude",
                pointKey = "location",
            ),
            // The city's dispatched police calls, which carry the medical aids and the vehicle
            // accidents an ambulance is sent to. Roughly a quarter-hour behind, not instant.
            CityFeed(
                name = "SFPD",
                area = "San Francisco",
                center = LatLon(37.7749, -122.4194),
                url = "https://data.sf.gov/resource/gnap-fj3t.json?\$limit=300&\$order=received_datetime%20DESC",
                idKey = "id",
                typeKey = "call_type_original_desc",
                placeKey = "intersection_name",
                timeKey = "received_datetime",
                pointKey = "intersection_point",
            ),
        )

        /**
         * The states the highway patrol document covers.
         *
         * The document is all of California and nothing else, so a phone in another state was
         * downloading a megabyte a minute to draw no pins. The box has a border margin: a fix
         * just over the line still gets the logs within forty kilometres of it.
         */
        private val CA_LAT = 32.0..42.5
        private val CA_LON = -125.0..-114.0

        private const val UA = "Signal_IntelGo/1.0 (live dispatch incident map)"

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
            // state of California; a city set is one city's call log, and asking for it from the
            // other side of the country would be a request nobody reads.
            val near = feedsNear(observer)
            val key = apiKey().trim()
            val reads = withContext(Dispatchers.IO) {
                buildList {
                    // The national provider first: with a key set it covers the whole country, and
                    // the city sets below fill in the local detail and the medical calls it does
                    // not carry. Without a key this line never runs at all.
                    if (key.isNotEmpty()) add(readNational(observer, key))
                    if (inCalifornia(observer)) add(readChp(observer))
                    for (feed in near) add(readCity(feed, observer))
                }
            }
            if (reads.isEmpty()) {
                // Nothing here covers this place, and saying so is the honest picture. An empty
                // road and a road nobody is watching look identical on a map, and one of them
                // is a lie.
                nextAttempt = started + MIN_GAP_MS
                _incidents.value = emptyList()
                _status.value = FeedStatus(
                    false,
                    "no dispatch feed covers this area \u00b7 " + areas(),
                    started,
                    0,
                )
                return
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
                detail = summary(rows, answered, failed.map { it.note }),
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

    /** The city feeds close enough to this fix to be worth asking. */
    internal fun feedsNear(observer: LatLon): List<CityFeed> =
        CITY_FEEDS.filter { groundKm(it.center, observer) <= CITY_RANGE_KM }

    /** Whether the highway patrol document covers this fix at all. */
    internal fun inCalifornia(observer: LatLon): Boolean =
        observer.lat in CA_LAT && observer.lon in CA_LON

    /** The areas the wired feeds cover, for the status line when none of them is near. */
    private fun areas(): String =
        "CA" + CITY_FEEDS.joinToString("") { " \u00b7 " + it.area }

    /** What the feeds hold, in the one line the layer's card puts on screen. */
    private fun summary(
        rows: List<IncidentView>,
        answered: List<Read>,
        failed: List<String>,
    ): String {
        val wrecks = rows.count { it.kind == IncidentKind.WRECK }
        val medical = rows.count { it.medical }
        val traffic = rows.count { it.kind == IncidentKind.TRAFFIC }
        val ring = RADIUS_KM.toInt()
        val head = when {
            rows.isEmpty() -> "no live calls within $ring km"
            // Road conditions are not calls: they are counted apart so a jam never inflates
            // the number of crashes, and a driver can see at a glance that only one is there.
            traffic == 0 -> "$wrecks wrecks, $medical medical, within $ring km"
            else -> "$wrecks wrecks, $medical medical, $traffic traffic, within $ring km"
        }
        // A feed that says how much it sent is credited with that, beside its name: an empty
        // layer over a working key and a layer over a dead feed are the same picture otherwise.
        val from = if (answered.isEmpty()) "" else " \u00b7 " + answered.joinToString(" + ") {
            if (it.tally.isBlank()) it.name else it.name + " (" + it.tally + ")"
        }
        val bad = if (failed.isEmpty()) "" else " \u00b7 " + failed.joinToString(" \u00b7 ")
        return head + from + bad
    }

    // ---- the feeds ----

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

    private fun readCity(feed: CityFeed, observer: LatLon): Read = try {
        val req = Request.Builder().url(feed.url).header("User-Agent", UA).get().build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                Read(feed.name, null, feed.name + " HTTP " + resp.code)
            } else {
                val all = parseCity(body, feed, observer)
                if (isStale(all, System.currentTimeMillis())) {
                    // Asked, answered, and the answer was a retired dataset. Reported rather than
                    // drawn: the calls in it are months old.
                    Read(feed.name, emptyList(), feed.name + " stale")
                } else {
                    val newest = all.maxOfOrNull { it.at } ?: 0L
                    // The feed's own last three hours, so no zone has to be guessed.
                    val recent = if (newest <= 0L) {
                        all
                    } else {
                        all.filter { it.at <= 0L || newest - it.at <= CITY_WINDOW_MS }
                    }
                    Read(feed.name, recent, "")
                }
            }
        }
    } catch (e: IOException) {
        Read(feed.name, null, feed.name + " " + (e.message ?: "network error"))
    }

    /**
     * The national provider, read around the fix.
     *
     * The bounding box is the same forty kilometres the layers draw, so the request is for the road
     * ahead and not for a country: a phone on a dashboard should not pull a national dump every
     * minute. A rejected key is reported as a rejected key, because "nothing on the map" and "the
     * key is wrong" must not read the same.
     */
    private fun readNational(observer: LatLon, key: String): Read = try {
        val dLat = RADIUS_KM / 111.0
        val lonScale = cos(Math.toRadians(observer.lat)).coerceAtLeast(0.2)
        val dLon = (RADIUS_KM / (111.0 * lonScale)).coerceAtMost(10.0)
        val bbox = listOf(
            observer.lon - dLon,
            observer.lat - dLat,
            observer.lon + dLon,
            observer.lat + dLat,
        ).joinToString(",") { String.format(Locale.US, "%.5f", it) }
        val url = NATIONAL_ENDPOINT.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("key", key)
            ?.addQueryParameter("bbox", bbox)
            ?.addQueryParameter("fields", NATIONAL_FIELDS)
            ?.addQueryParameter("language", "en-GB")
            ?.addQueryParameter("timeValidityFilter", "present")
            ?.build()
        if (url == null) {
            Read("TomTom", null, "TomTom endpoint unreadable")
        } else {
            val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val why = providerWhy(body)
                when {
                    resp.code == 401 || resp.code == 403 ->
                        Read("TomTom", null, "TomTom rejected the key (${resp.code})" + why)
                    resp.code == 429 ->
                        Read("TomTom", null, "TomTom quota used up (429)" + why)
                    !resp.isSuccessful -> Read("TomTom", null, "TomTom HTTP ${resp.code}" + why)
                    else -> {
                        val answer = parseNationalAnswer(body, observer)
                        if (answer.shapeOk) {
                            Read("TomTom", answer.rows, "", answer.tally)
                        } else {
                            // A 200 this cannot read is a failure, not an empty road.
                            Read("TomTom", null, "TomTom answer unreadable")
                        }
                    }
                }
            }
        }
    } catch (e: IOException) {
        Read("TomTom", null, "TomTom " + (e.message ?: "network error"))
    }

    /** True when every call in the document predates the freshness floor. */
    internal fun isStale(rows: List<IncidentView>, now: Long): Boolean {
        val newest = rows.maxOfOrNull { it.at } ?: 0L
        return newest > 0 && now - newest > STALE_FEED_MS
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

    /**
     * Parses one answer from a city's dispatch set, using that feed's own field names.
     *
     * A row with no id, no coordinate or a call type that is neither a wreck nor a medical
     * response is dropped. A fire alarm is a real call and not one of these two layers, so it is
     * not drawn - the layers are the two things they claim to be.
     */
    internal fun parseCity(
        body: String,
        feed: CityFeed,
        observer: LatLon,
    ): List<IncidentView> {
        val rows = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<IncidentView>(rows.size)
        for (row in rows) {
            val o = runCatching { row.jsonObject }.getOrNull() ?: continue
            val type = o.str(feed.typeKey).orEmpty()
            val kind = kindOfCity(type) ?: continue
            val cords = coordsOf(o, feed) ?: continue
            val lat = cords.first
            val lon = cords.second
            if (!lat.isFinite() || !lon.isFinite()) continue
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val id = o.str(feed.idKey) ?: continue
            val km = Geo.distanceM(observer.lat, observer.lon, lat, lon) / 1000.0
            if (km > RADIUS_KM) continue
            out.add(
                IncidentView(
                    id = id,
                    kind = kind,
                    lat = lat,
                    lon = lon,
                    type = type,
                    place = o.str(feed.placeKey).orEmpty(),
                    agency = feed.name,
                    // Read for the card. It is never compared to this phone's clock: these sets
                    // publish dispatch times with no zone, and guessing one is how a call from an
                    // hour ago becomes a call from four hours ahead.
                    at = cityTime(o.str(feed.timeKey).orEmpty()),
                    medical = kind == IncidentKind.MEDIC || medicalResponse(type),
                    source = feed.name,
                    distanceKm = km,
                ),
            )
        }
        return out
    }

    /**
     * One national answer, counted as well as parsed.
     *
     * The counts are what lets the card tell a country with no accidents in it from an answer
     * this cannot read. Both leave the layers empty, and only one of them is a fault.
     */
    internal data class NationalAnswer(
        /** Every incident in the answer, of any category. */
        val seen: Int,
        /** The accidents in it: the wrecks. */
        val accidents: Int,
        /** The road conditions in it: jams, closures, works, weather over a carriageway. */
        val conditions: Int,
        /** What became a marker: placed, in range and carrying an id. */
        val rows: List<IncidentView>,
        /** False when the answer was not the GeoJSON this reads at all. */
        val shapeOk: Boolean,
    ) {
        /** The provider's half of the status line: what it sent, and how much of it was drawn. */
        val tally: String
            get() {
                if (seen == 0) return "no incidents"
                val wrecks = if (accidents == 0) "no accidents" else plural(accidents, "accident")
                val road = if (conditions == 0) "no road reports" else plural(conditions, "road report")
                val placed = if (rows.size < accidents + conditions) ", ${rows.size} placed" else ""
                return "$seen live, $wrecks, $road$placed"
            }
    }

    /**
     * Parses the national provider's GeoJSON: one feature per incident.
     *
     * A crash is a wreck and everything else it publishes about the road is traffic - the two
     * go to different layers with different glyphs, because a jam is not something an ambulance
     * is sent to. A category this app cannot name is dropped rather than guessed at. There is no
     * medical category at all: a key buys a national picture of the road, and the medical half
     * still belongs to the dispatch centres.
     */
    internal fun parseNational(body: String, observer: LatLon): List<IncidentView> =
        parseNationalAnswer(body, observer).rows

    /** Which layer a provider's icon category belongs to, if this app draws that one at all. */
    internal fun nationalKind(iconCategory: Int?): IncidentKind? {
        val category = iconCategory ?: return null
        return when {
            category == NATIONAL_ACCIDENT -> IncidentKind.WRECK
            category in NATIONAL_TRAFFIC -> IncidentKind.TRAFFIC
            else -> null
        }
    }

    /**
     * Which road glyph a traffic category draws.
     *
     * TomTom's icon categories are the provider's own classification: 6 is a jam, 7 a lane
     * closed, 8 a road closed, 9 roadworks, 14 a broken-down vehicle, and the rest are weather
     * on the carriageway. A jam or a lane closure is not roadworks, so they get different
     * glyphs: the slowdown road, the barricade for closed lanes and roads, and cones for
     * roadworks. Anything else road-related uses the slowdown road.
     */
    internal fun nationalTrafficKind(iconCategory: Int?): TrafficKind = when (iconCategory) {
        7, 8 -> TrafficKind.ROAD_CLOSED
        9 -> TrafficKind.CONSTRUCTION
        else -> TrafficKind.SLOWDOWN
    }

    /** The same read, with the counts the card needs to say what the answer held. */
    internal fun parseNationalAnswer(body: String, observer: LatLon): NationalAnswer {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return NationalAnswer(0, 0, 0, emptyList(), shapeOk = false)
        val incidents = root["incidents"] as? JsonArray
            ?: return NationalAnswer(0, 0, 0, emptyList(), shapeOk = false)
        var accidents = 0
        var conditions = 0
        val out = ArrayList<IncidentView>(incidents.size)
        for (element in incidents) {
            val o = element as? JsonObject ?: continue
            val props = o["properties"] as? JsonObject ?: continue
            val kind = nationalKind(props.int("iconCategory")) ?: continue
            if (kind == IncidentKind.WRECK) accidents++ else conditions++
            val geometry = o["geometry"] as? JsonObject
            val cords = geometry?.get("coordinates")?.let { firstPoint(it) }
            if (cords == null) continue
            val lat = cords.first
            val lon = cords.second
            if (!lat.isFinite() || !lon.isFinite()) continue
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val id = props.str("id") ?: continue
            val km = Geo.distanceM(observer.lat, observer.lon, lat, lon) / 1000.0
            if (km > RADIUS_KM) continue
            val events = props["events"] as? JsonArray
            val lines = events?.mapNotNull { e -> (e as? JsonObject)?.str("description") }
                ?: emptyList()
            val roads = (props["roadNumbers"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?: emptyList()
            val place = listOf(props.str("from").orEmpty(), props.str("to").orEmpty())
                .filter { it.isNotBlank() }
                .joinToString(" \u2192 ")
                .ifBlank { roads.joinToString(", ") }
            out.add(
                IncidentView(
                    id = id,
                    kind = kind,
                    trafficKind = nationalTrafficKind(props.int("iconCategory")),
                    lat = lat,
                    lon = lon,
                    type = lines.firstOrNull().orEmpty()
                        .ifBlank { if (kind == IncidentKind.WRECK) "Accident" else "Traffic" },
                    place = place,
                    agency = "TomTom Traffic",
                    at = nationalTime(props.str("startTime").orEmpty()),
                    detail = lines.drop(1).joinToString(" \u00b7 "),
                    medical = false,
                    source = "TomTom",
                    distanceKm = km,
                    delayS = props.int("delay") ?: 0,
                    lengthM = props.int("length") ?: 0,
                    severity = props.int("magnitudeOfDelay") ?: 0,
                    reports = props.int("numberOfReports") ?: 0,
                    clearsAt = nationalTime(props.str("endTime").orEmpty()),
                    roads = roads.joinToString(", "),
                ),
            )
        }
        return NationalAnswer(incidents.size, accidents, conditions, out, shapeOk = true)
    }

    /**
     * The provider's own reason, when it gives one.
     *
     * TomTom answers a refusal with `{"detailedError":{"message":"…"}}`, and that sentence is
     * the difference between a key that was never enabled for traffic and a key with no traffic
     * left on its plan. Both would otherwise read as "rejected".
     */
    private fun providerWhy(body: String): String {
        val message = runCatching {
            val error = json.parseToJsonElement(body).jsonObject["detailedError"] as? JsonObject
            (error?.get("message") as? JsonPrimitive)?.contentOrNull
        }.getOrNull().orEmpty().trim()
        if (message.isBlank()) return ""
        val short = if (message.length > 120) message.take(117) + "\u2026" else message
        return " \u00b7 " + short
    }

    /** The first point inside a GeoJSON coordinate tree, as latitude and longitude. */
    private fun firstPoint(node: JsonElement): Pair<Double, Double>? {
        val array = node as? JsonArray ?: return null
        if (array.size >= 2) {
            val lon = (array[0] as? JsonPrimitive)?.doubleOrNull
            val lat = (array[1] as? JsonPrimitive)?.doubleOrNull
            // GeoJSON order: longitude first, the reverse of everything the cards read.
            if (lon != null && lat != null) return lat to lon
        }
        for (child in array) firstPoint(child)?.let { return it }
        return null
    }

    /** The provider's ISO instant, which carries a `Z`: it is UTC and is read as UTC. */
    private fun nationalTime(raw: String): Long {
        val text = raw.trim()
        if (text.length < 19) return 0L
        return runCatching {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            format.parse(text.substring(0, 19))?.time
        }.getOrNull() ?: 0L
    }

    /** The row's coordinate: flat decimal fields first, then a GeoJSON `Point`. */
    private fun coordsOf(o: JsonObject, feed: CityFeed): Pair<Double, Double>? {
        if (feed.latKey.isNotEmpty() && feed.lonKey.isNotEmpty()) {
            val lat = o.num(feed.latKey)
            val lon = o.num(feed.lonKey)
            if (lat != null && lon != null) return lat to lon
        }
        if (feed.pointKey.isEmpty()) return null
        val point = o[feed.pointKey] as? JsonObject ?: return null
        val xy = point["coordinates"] as? JsonArray ?: return null
        if (xy.size < 2) return null
        // GeoJSON order: longitude first.
        val lon = (xy[0] as? JsonPrimitive)?.doubleOrNull ?: return null
        val lat = (xy[1] as? JsonPrimitive)?.doubleOrNull ?: return null
        return lat to lon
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

    /** True when the call says an ambulance was asked for, or that it is a cardiac one. */
    internal fun medicalResponse(type: String): Boolean {
        val t = type.lowercase(Locale.US)
        return t.contains("1141") ||
            t.contains("amblnce") ||
            t.contains("ambulance") ||
            t.contains("medical aid") ||
            t.contains("medic response") ||
            // Austin logs an injury collision with a cardiac call on it as "Traffic Injury Pri 1
            // w/Cardiac". The wreck is what it is, and a heart is what it also is.
            t.contains("cardiac") ||
            t.contains("cpr")
    }

    /**
     * A city's call types, which are plain words rather than codes.
     *
     * The vocabulary is the three sets' own wording, checked against what they publish: Seattle's
     * "Aid Response" and "Medic Response- Overdose", Austin's "Traffic Injury Pri 1 w/Cardiac",
     * San Francisco's "MEDICAL AID", "SICK NOT ALERT" and "VEH ACCIDENT". A fire alarm, a
     * "TRAFFIC STOP" and a "TRAFFIC HAZARD" are none of these and are not drawn.
     */
    internal fun kindOfCity(type: String): IncidentKind? {
        val t = type.lowercase(Locale.US)
        // The wreck is read first: an injury collision with a cardiac call on it is one call,
        // and it is a wreck that also carries the medical flag.
        if (t.contains("collision") || t.contains("traffic injury") || t.contains("rollover") ||
            t.contains("vehicle accident") || t.contains("veh accident") ||
            t.contains("motor vehicle") || t.contains("mva") || t.contains("hit and run") ||
            t.contains("accident")
        ) {
            return IncidentKind.WRECK
        }
        if (t.contains("aid response") || t.contains("medic response") || t.contains("medical aid") ||
            t.contains("overdose") || t.contains("cardiac") || t.contains("cpr") ||
            t.contains("sick") || t.contains("medical")
        ) {
            return IncidentKind.MEDIC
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

    /** `2026-12-04T08:09:00.000`, `…00.000Z` and `…00` as the portals write them. */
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

    /**
     * A provider's number, in whichever of the two ways a JSON document can write one.
     *
     * TomTom writes `length` as metres with a fraction on it (`238.553`), and its own documented
     * answer carries `"numberOfReports":"null"` as a string. Asking for an Int kept neither: the
     * length of nearly every incident it published was dropped, so the one field that says how
     * much road a jam covers never reached the card. A quoted number still counts; a quoted
     * "null" is no number at all.
     */
    private fun JsonObject.num(key: String): Double? {
        val value = this[key] as? JsonPrimitive ?: return null
        return value.doubleOrNull ?: value.contentOrNull?.toDoubleOrNull()
    }

    private fun JsonObject.int(key: String): Int? =
        num(key)?.takeIf { it.isFinite() }?.roundToInt()

    private fun groundKm(a: LatLon, b: LatLon): Double {
        val dLat = (b.lat - a.lat) * 111.0
        val dLon = (b.lon - a.lon) * 111.0 * cos(((a.lat + b.lat) / 2.0) * Math.PI / 180.0)
        return abs(dLat) + abs(dLon)
    }
}

/** "1 accident", "0 accidents": the status line counts both halves of a provider's answer. */
private fun plural(n: Int, one: String): String = "$n " + if (n == 1) one else one + "s"
