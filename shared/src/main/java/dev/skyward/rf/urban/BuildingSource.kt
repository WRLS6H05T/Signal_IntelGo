package dev.skyward.rf.urban

import dev.skyward.rf.core.Geo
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
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reads building footprints around the phone from OpenStreetMap.
 *
 * The Overpass API is keyless, like the camera layer. One request finds building ways and
 * multipolygons around the phone and returns the geometry inline (`out geom`), with the tags
 * needed to place them: levels, height, roof shape and type. The answer is sorted by distance
 * and only the nearest buildings up to the chosen limit are mapped (15 by default, or 30
 * or 50 from [NEAREST_BUILDINGS_OPTIONS]). A second, keyless call
 * to Open-Meteo gives the ground height at each building, so a building on a slope sits on
 * its own ground instead of on a flat plane.
 *
 * Keyless public sources pulled together, each only queried inside its own coverage area:
 * - OpenStreetMap Overpass (worldwide)
 * - FEMA USA Structures (United States)
 * - LINZ NZ Building Outlines (New Zealand)
 * - IGN BD TOPO batiment (France, with height)
 * - PDOK BAG pand (Netherlands)
 * - OS OpenMap Local Buildings (Great Britain)
 * - LIST Building Footprints (Tasmania, Australia, with height)
 * - GlobalBuildingAtlas (GBA) LoD1 (TUM) from the pre-merged Parquet mirror on Source
 *   Cooperative (tge-labs/globalbuildingatlas-lod1), read by HTTP byte ranges per row
 *   group. GBA mixes OSM and Microsoft footprints (ODbL) with Google Open Buildings and
 *   other sources (CC BY-NC 4.0). Raw Hugging Face GBA files and the GBA viewer server are
 *   not used.
 * - AWS Open Data Terrain Tiles (worldwide ground height, z15 Terrarium PNG)
 * - Open-Meteo elevation (fallback ground height for each building)
 * Overture raw files and the standalone Microsoft and Google Open Buildings layers are
 * bulk downloads with no simple keyless point query, so they are not queried directly;
 * their footprints reach the app through the GBA Parquet mirror. Missing heights are
 * estimated as levels x 3.2 m, or a two-storey default when the map has neither tag.
 */
class BuildingSource(http: OkHttpClient) {

    companion object {
        const val ENDPOINT = "https://overpass-api.de/api/interpreter"
        const val ELEVATION_ENDPOINT = "https://api.open-meteo.com/v1/elevation"

        /** FEMA USA Structures feature layer: keyless query by point and distance. */
        const val FEMA_ENDPOINT =
            "https://services2.arcgis.com/FiaPA4ga0iQKduv3/ArcGIS/rest/services/USA_Structures_View/FeatureServer/0/query"

        /** LINZ NZ Building Outlines: keyless ArcGIS layer for New Zealand. */
        const val LINZ_ENDPOINT =
            "https://services.arcgis.com/xdsHIIxuCWByZiCB/ArcGIS/rest/services/LINZ_NZ_Building_Outlines/FeatureServer/0/query"

        /** IGN BD TOPO batiment WFS: keyless WFS for France, with a height attribute. */
        const val IGN_ENDPOINT = "https://data.geopf.fr/wfs/ows"

        /** PDOK BAG pand WFS: keyless building footprints for the Netherlands. */
        const val BAG_ENDPOINT = "https://service.pdok.nl/lv/bag/wfs/v2_0"

        /** OS OpenMap Local Buildings: keyless ArcGIS layer for Great Britain. */
        const val OS_UK_ENDPOINT =
            "https://services.arcgis.com/qHLhLQrcvEnxjtPr/arcgis/rest/services/OS_OpenMap_Local_Buildings/FeatureServer/1/query"

        /** LIST Building Footprints: keyless ArcGIS layer for Tasmania, with a height attribute. */
        const val TAS_ENDPOINT =
            "https://services.thelist.tas.gov.au/arcgis/rest/services/Public/TopographyAndRelief/MapServer/35/query"

        /** AWS Open Data Terrain Tiles: keyless Terrarium PNG tiles, zoom 15. */
        const val TERRAIN_TILE_URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium"

        /** Pre-merged GlobalBuildingAtlas LoD1 Parquet mirror (Taylor Geospatial / Source Cooperative). */
        const val GBA_MIRROR = "https://data.source.coop/tge-labs/globalbuildingatlas-lod1"

        /** Public Overpass servers tried in order when the main one fails or is busy. */
        val ENDPOINTS = listOf(
            ENDPOINT,
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
        )
        const val SEARCH_RADIUS_M = 600

        /** Radius of the separate street query, wider than the first building scan. */
        const val STREET_RADIUS_M = 2_000

        /** Search radii tried in order while the map has no footprints nearby. */
        val SEARCH_RADII_M = intArrayOf(SEARCH_RADIUS_M, 2_000, 5_000)
        /** Default number of nearest buildings loaded by a scan. */
        const val NEAREST_BUILDINGS = 15

        /** Allowed scan counts shown in the 3D Urban Scanner. */
        val NEAREST_BUILDINGS_OPTIONS = listOf(15, 30, 50)
        const val LEVEL_HEIGHT_M = 3.2

        /** Height for a building with no height or levels tag: a low two-storey estimate. */
        const val DEFAULT_HEIGHT_M = 7.0
        private const val UA = "Signal_IntelGo/1.0 (3D urban scanner; OpenStreetMap data)"

        /** Longer waits than a normal feed: Overpass queues a request before it scans. */
        private const val TOTAL_BUDGET_MS = 150_000L

        /** Gap before an automatic retry after a failed scan. */
        private const val RETRY_GAP_MS = 15_000L

        /** One Overpass request for building footprints and tags around a point. */
        fun query(observer: LatLon, radiusM: Int = SEARCH_RADIUS_M): String {
            val lat = String.format(Locale.US, "%.5f", observer.lat)
            val lon = String.format(Locale.US, "%.5f", observer.lon)
            val serverTimeout = if (radiusM > SEARCH_RADIUS_M) 45 else 25
            return buildString {
                appendLine("[out:json][timeout:$serverTimeout];")
                appendLine("(")
                appendLine("  way(around:$radiusM,$lat,$lon)[\"building\"];")
                appendLine("  relation(around:$radiusM,$lat,$lon)[\"building\"];")
                appendLine("  way(around:$radiusM,$lat,$lon)[\"shop\"];")
                appendLine("  relation(around:$radiusM,$lat,$lon)[\"shop\"];")
                // Named streets, drawn as blue-grey lines with their names in the 3D viewer.
                appendLine(
                    "  way(around:$radiusM,$lat,$lon)[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|residential|unclassified|living_street|service|pedestrian|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link)$\"];"
                )
                appendLine(");")
                append("out geom;")
            }
        }

        /** One Overpass request for named roads around a point, with inline geometry. */
        fun streetQuery(observer: LatLon, radiusM: Int = STREET_RADIUS_M): String {
            val lat = String.format(Locale.US, "%.5f", observer.lat)
            val lon = String.format(Locale.US, "%.5f", observer.lon)
            val timeout = if (radiusM > 1_000) 40 else 25
            return buildString {
                appendLine("[out:json][timeout:$timeout];")
                appendLine("(")
                appendLine(
                    "  way(around:$radiusM,$lat,$lon)[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|residential|unclassified|living_street|service|pedestrian|road|track|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link)$\"];"
                )
                appendLine(");")
                append("out geom;")
            }
        }

        /** Query real indoor features (rooms, corridors, doors, stairs) inside a building. */
        fun indoorQuery(b: Building): String {
            var s = 90.0
            var n = -90.0
            var w = 180.0
            var e = -180.0
            for (p in b.footprint) {
                if (p.lat < s) s = p.lat
                if (p.lat > n) n = p.lat
                if (p.lon < w) w = p.lon
                if (p.lon > e) e = p.lon
            }
            val pad = 0.00012
            val bbox = String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f", s - pad, w - pad, n + pad, e + pad)
            val sitePad = 0.002
            val siteBbox = String.format(
                Locale.US, "%.6f,%.6f,%.6f,%.6f",
                s - sitePad, w - sitePad, n + sitePad, e + sitePad,
            )
            return buildString {
                appendLine("[out:json][timeout:25];")
                appendLine("(")
                appendLine("  nwr[\"indoor\"]($bbox);")
                appendLine("  nwr[\"room\"]($bbox);")
                appendLine("  nwr[\"entrance\"]($bbox);")
                appendLine("  node[\"door\"]($bbox);")
                appendLine("  way[\"amenity\"=\"parking\"]($siteBbox);")
                appendLine("  relation[\"amenity\"=\"parking\"]($siteBbox);")
                appendLine(");")
                append("out geom;")
            }
        }

        /** FEMA USA Structures occupancy class and use -> building kind. */
        fun femaKind(occCls: String, primOcc: String): String {
            val o = occCls.lowercase(Locale.US)
            val p = primOcc.lowercase(Locale.US)
            return when {
                p.contains("apartment") || p.contains("multi") || p.contains("dorm") -> "apartments"
                p.contains("single family") || p.contains("manufactured") ||
                    p.contains("mobile") || p.contains("duplex") || o == "residential" -> "house"
                p.contains("mercantile") || p.contains("store") || p.contains("shop") ||
                    p.contains("restaurant") || p.contains("office") ||
                    o.contains("commercial") || o.contains("retail") -> "retail"
                p.contains("warehouse") || p.contains("factory") ||
                    o.contains("industrial") -> "industrial"
                p.contains("school") || p.contains("college") ||
                    o.contains("education") -> "school"
                p.contains("church") || o.contains("religious") -> "church"
                p.contains("government") || o.contains("government") -> "civic"
                else -> "yes"
            }
        }

        /** Level tag: "0", "1", "-1", "0;1" -> the first whole number, default 0. */
        fun parseLevelTag(raw: String?): Int {
            val m = Regex("-?\\d+").find(raw?.trim().orEmpty())?.value ?: return 0
            return m.toIntOrNull() ?: 0
        }

        /** Height tag in metres: "12", "12 m", "12.5m", "40 ft", "40'". */
        fun parseHeight(raw: String?): Double? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            val m = Regex("""-?\d+(?:[.,]\d+)?""").find(text)?.value ?: return null
            val value = m.replace(',', '.').toDoubleOrNull() ?: return null
            if (value <= 0) return null
            val lower = text.lowercase(Locale.US)
            return if (lower.contains("ft") || lower.contains("feet") || lower.endsWith("'")) {
                value * 0.3048
            } else {
                value
            }
        }

        /** Levels tag: "3", "3.5", "2;3" -> the first positive number, rounded up. */
        fun parseLevels(raw: String?): Int? {
            val m = Regex("""-?\d+(?:[.,]\d+)?""").find(raw?.trim().orEmpty())?.value ?: return null
            val v = m.replace(',', '.').toDoubleOrNull() ?: return null
            if (v <= 0.0 || v > 200.0) return null
            return max(1, v.roundToInt())
        }

        fun elevationUrl(points: List<LatLon>): String {
            val lats = points.joinToString(",") { String.format(Locale.US, "%.5f", it.lat) }
            val lons = points.joinToString(",") { String.format(Locale.US, "%.5f", it.lon) }
            return ELEVATION_ENDPOINT.toHttpUrl().newBuilder()
                .addQueryParameter("latitude", lats)
                .addQueryParameter("longitude", lons)
                .build()
                .toString()
        }
    }

    /**
     * Each Overpass attempt gets a share of [TOTAL_BUDGET_MS], because the server can queue a
     * request for longer than the query itself takes. The earlier 40 s limit cancelled slow
     * answers before they arrived, and the tab then stayed empty for good.
     */
    private val client: OkHttpClient = http.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val _state = MutableStateFlow(UrbanState())
    val state: StateFlow<UrbanState> = _state

    private val _indoor = MutableStateFlow(IndoorState())
    val indoor: StateFlow<IndoorState> = _indoor

    @Volatile
    private var indoorInFlight = false

    @Volatile
    private var inFlight = false

    @Volatile
    private var nextAttemptMs = 0L

    /** Fetches the nearest buildings and their terrain height around [observer]. */
    suspend fun refresh(
        observer: LatLon,
        force: Boolean = false,
        limit: Int = NEAREST_BUILDINGS,
    ) {
        if (inFlight) return
        val cap = limit.coerceIn(1, 100)
        val now = System.currentTimeMillis()
        if (!force && now < nextAttemptMs) return
        val prev = _state.value
        if (!force && prev.centre != null &&
            Geo.distanceM(prev.centre.lat, prev.centre.lon, observer.lat, observer.lon) < 30.0 &&
            prev.buildings.isNotEmpty() && !prev.loading
        ) {
            return
        }
        inFlight = true
        _state.value = prev.copy(loading = true, status = "Scanning nearest buildings...")
        try {
            withContext(Dispatchers.IO) {
                var lastError = "Buildings: network error"
                val deadline = now + TOTAL_BUDGET_MS
                val found = LinkedHashMap<String, Building>()
                val streetMap = LinkedHashMap<String, Street>()
                var answeredAny = false
                var widest = SEARCH_RADIUS_M
                var complete = true
                for (radius in SEARCH_RADII_M) {
                    val q = query(observer, radius)
                    var gotAnswer = false
                    for ((index, endpoint) in ENDPOINTS.withIndex()) {
                        val left = ENDPOINTS.size - index
                        val remaining = deadline - System.currentTimeMillis()
                        if (remaining < 5_000L) break
                        val budget = maxOf(5_000L, remaining / left)
                        val attemptClient = client.newBuilder()
                            .callTimeout(budget, TimeUnit.MILLISECONDS)
                            .build()
                        val label = endpoint.substringAfter("://").substringBefore("/")
                        val parsed = try {
                            val req = Request.Builder()
                                .url(endpoint.toHttpUrl())
                                .header("User-Agent", UA)
                                .post(FormBody.Builder().add("data", q).build())
                                .build()
                            attemptClient.newCall(req).execute().use { resp ->
                                val body = resp.body?.string().orEmpty()
                                if (!resp.isSuccessful) {
                                    lastError = "Overpass HTTP ${resp.code} ($label)"
                                    null
                                } else {
                                    parse(body, observer, radius, cap).also { p ->
                                        if (p.status.startsWith("Overpass")) {
                                            lastError = "${p.status} ($label)"
                                        }
                                    }.takeUnless { it.status.startsWith("Overpass") }
                                }
                            }
                        } catch (e: IOException) {
                            lastError = "Buildings: ${e.message ?: "network error"} ($label)"
                            null
                        }
                        if (parsed == null || parsed.status.startsWith("Overpass")) continue
                        gotAnswer = true
                        answeredAny = true
                        widest = radius
                        for (b in parsed.buildings) found.putIfAbsent(b.id, b)
                        for (st in parsed.streets) streetMap.putIfAbsent(st.id, st)
                        break
                    }
                    // No server answered this radius: stop and use what earlier radii found.
                    if (!gotAnswer) {
                        complete = false
                        break
                    }
                    // Enough buildings, or the widest radius done: stop widening.
                    if (found.size >= cap) break
                    if (radius == SEARCH_RADII_M.last()) break
                }
                // Named streets come from a separate, wider query so the 3D views show the
                // street grid around the selected building, not only the first 600 m circle.
                runCatching { fetchStreets(observer) }.getOrNull()?.forEach { st ->
                    streetMap.putIfAbsent(st.id, st)
                }
                // FEMA USA Structures fills gaps with real footprints (US only, keyless).
                // Homes and shops are often there when OpenStreetMap has few footprints.
                val fema = ArrayList<Building>()
                for (fr in intArrayOf(800, 2_000)) {
                    if (fr > 800 && found.size + fema.size >= cap) break
                    val body = fetchFema(observer, fr, 100)
                    if (body != null) {
                        fema.addAll(parseFema(body, observer, found.values.toList() + fema, fr))
                    }
                }
                // Keyless national building databases: queried only where they cover the point.
                val base = found.values.toList() + fema
                val extra = ArrayList<Building>()
                val regionRadius = 1_000
                extra.addAll(fetchGba(observer, 400, base + extra))
                extra.addAll(fetchLinz(observer, regionRadius, base + extra))
                extra.addAll(fetchIgn(observer, regionRadius, base + extra))
                extra.addAll(fetchBag(observer, regionRadius, base + extra))
                extra.addAll(fetchOsUk(observer, regionRadius, base + extra))
                extra.addAll(fetchTas(observer, regionRadius, base + extra))
                val merged = (base + extra)
                    .sortedBy { it.distanceM }
                    .take(cap)
                when {
                    merged.isNotEmpty() -> {
                        val withElev = addElevation(merged)
                        val where = if (widest > SEARCH_RADIUS_M) " within ${widest / 1000} km" else ""
                        val labels = withElev.mapNotNull { b ->
                            when {
                                b.id.startsWith("fema/") -> "FEMA"
                                b.id.startsWith("gba/") -> "GBA"
                                b.id.startsWith("linz/") -> "LINZ"
                                b.id.startsWith("ign/") -> "IGN"
                                b.id.startsWith("bag/") -> "BAG"
                                b.id.startsWith("os/") -> "OS"
                                b.id.startsWith("tas/") -> "LIST"
                                else -> null
                            }
                        }.distinct()
                        val sourceNote = if (labels.isEmpty()) "" else " · OSM + " + labels.joinToString(" + ")
                        val status = "${withElev.size} nearest buildings" +
                            where + sourceNote +
                            (if (withElev.count { it.baseElevM != null } > 0) " · terrain height loaded" else "")
                        nextAttemptMs = 0L
                        _state.value = UrbanState(
                            buildings = withElev,
                            streets = streetMap.values.toList(),
                            centre = observer,
                            limit = cap,
                            loading = false,
                            status = status,
                            fetchedAt = System.currentTimeMillis(),
                        )
                    }
                    answeredAny && complete -> {
                        nextAttemptMs = 0L
                        val where = String.format(Locale.US, "%.4f, %.4f", observer.lat, observer.lon)
                        _state.value = UrbanState(
                            buildings = emptyList(),
                            streets = streetMap.values.toList(),
                            centre = observer,
                            limit = cap,
                            loading = false,
                            status = "No OSM buildings within ${SEARCH_RADII_M.last() / 1000} km of $where",
                            fetchedAt = System.currentTimeMillis(),
                        )
                    }
                    else -> {
                        nextAttemptMs = System.currentTimeMillis() + RETRY_GAP_MS
                        _state.value = prev.copy(loading = false, status = lastError)
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // The screen was left: this is not a failed scan.
            throw e
        } catch (e: IOException) {
            nextAttemptMs = System.currentTimeMillis() + RETRY_GAP_MS
            _state.value = prev.copy(loading = false, status = "Buildings: ${e.message ?: "network error"}")
        } catch (e: Exception) {
            nextAttemptMs = System.currentTimeMillis() + RETRY_GAP_MS
            _state.value = prev.copy(loading = false, status = "Buildings: ${e.message ?: "error"}")
        } finally {
            inFlight = false
        }
    }

    /**
     * Loads the real indoor map of [b] from OpenStreetMap (Simple Indoor Tagging). If the map
     * has no indoor data for the building, the state says so and the viewer draws only the
     * footprint and height: nothing is generated.
     */
    suspend fun loadIndoor(b: Building, force: Boolean = false) {
        if (indoorInFlight) return
        val cur = _indoor.value
        if (!force && cur.buildingId == b.id && (cur.loading || cur.status.isNotEmpty())) return
        indoorInFlight = true
        _indoor.value = IndoorState(
            buildingId = b.id,
            loading = true,
            status = "Reading indoor map from OpenStreetMap...",
        )
        try {
            withContext(Dispatchers.IO) {
                var lastError = "Indoor map: network error"
                val q = indoorQuery(b)
                val deadline = System.currentTimeMillis() + 90_000L
                for ((index, endpoint) in ENDPOINTS.withIndex()) {
                    val left = ENDPOINTS.size - index
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining < 5_000L) break
                    val budget = maxOf(5_000L, remaining / left)
                    val attemptClient = client.newBuilder()
                        .callTimeout(budget, TimeUnit.MILLISECONDS)
                        .build()
                    val label = endpoint.substringAfter("://").substringBefore("/")
                    val parsed = try {
                        val req = Request.Builder()
                            .url(endpoint.toHttpUrl())
                            .header("User-Agent", UA)
                            .post(FormBody.Builder().add("data", q).build())
                            .build()
                        attemptClient.newCall(req).execute().use { resp ->
                            val body = resp.body?.string().orEmpty()
                            if (!resp.isSuccessful) {
                                lastError = "Indoor HTTP ${resp.code} ($label)"
                                null
                            } else {
                                parseIndoor(body, b).also { p ->
                                    if (p.map == null) lastError = "${p.status} ($label)"
                                }
                            }
                        }
                    } catch (e: IOException) {
                        lastError = "Indoor: ${e.message ?: "network error"} ($label)"
                        null
                    }
                    val map = parsed?.map
                    if (map == null) continue
                    val status = when {
                        map.isEmpty && map.parking.isEmpty() ->
                            "No indoor map or site data on OpenStreetMap for this building"
                        map.rooms.isEmpty() -> {
                            val parts = ArrayList<String>()
                            val exits = map.doors.count { it.exit }
                            if (map.doors.isNotEmpty()) parts.add("${map.doors.size} doors and entrances")
                            if (exits > 0) parts.add("$exits exits")
                            if (map.parking.isNotEmpty()) parts.add("${map.parking.size} parking lots")
                            parts.joinToString(" · ") + " from OpenStreetMap"
                        }
                        else -> "${map.rooms.size} rooms · ${map.stairs.size} stairs · " +
                            "${map.doors.size} doors and entrances · ${map.parking.size} parking lots"
                    }
                    _indoor.value = IndoorState(
                        buildingId = b.id,
                        loading = false,
                        status = status,
                        map = map,
                    )
                    return@withContext
                }
                _indoor.value = IndoorState(
                    buildingId = b.id,
                    loading = false,
                    status = lastError,
                    map = null,
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // The screen was left: keep the last state and do not show a fake error.
            throw e
        } catch (e: Exception) {
            _indoor.value = IndoorState(
                buildingId = b.id,
                loading = false,
                status = "Indoor: ${e.message ?: "error"}",
                map = null,
            )
        } finally {
            indoorInFlight = false
        }
    }

    /** Parses one Overpass indoor answer for [b]. A null map means a failed query. */
    internal fun parseIndoor(body: String, b: Building): IndoorState {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return IndoorState(buildingId = b.id, status = "Overpass: bad answer")
        val elements = root["elements"] as? JsonArray
            ?: return IndoorState(buildingId = b.id, status = "Overpass: no elements")
        val remark = root.str("remark")?.trim().orEmpty()
        if (remark.isNotEmpty() && elements.isEmpty()) {
            return IndoorState(buildingId = b.id, status = "Overpass: $remark")
        }
        val frame = LocalFrame(b.centre.lat, b.centre.lon)
        val fpLocal = b.footprint.map { frame.toLocal(it) }
        val bounds = FloorPlanBuilder.boundsOf(fpLocal)
        fun inside(p: Vec2): Boolean =
            p.x >= bounds.minX - 2f && p.x <= bounds.maxX + 2f &&
                p.y >= bounds.minY - 2f && p.y <= bounds.maxY + 2f
        fun nearEdge(p: Vec2): Boolean {
            if (!Earcut.contains(fpLocal, p)) return true
            for ((a, c) in FloorPlanBuilder.edgesOf(fpLocal)) {
                if (FloorPlanBuilder.distPointSeg(p, a, c) < 0.8f) return true
            }
            return false
        }
        fun nearSite(p: Vec2): Boolean =
            p.x >= bounds.minX - 60f && p.x <= bounds.maxX + 60f &&
                p.y >= bounds.minY - 60f && p.y <= bounds.maxY + 60f
        val rooms = ArrayList<IndoorRoom>()
        val doors = ArrayList<IndoorDoor>()
        val stairs = ArrayList<IndoorStairs>()
        val parking = ArrayList<List<Vec2>>()
        for (el in elements) {
            val o = runCatching { el.jsonObject }.getOrNull() ?: continue
            val type = o.str("type") ?: continue
            val id = o.num("id")?.toLong()?.toString() ?: o.str("id") ?: continue
            val tags = (o["tags"] as? JsonObject)?.entries
                ?.associate { (k, v) -> k to ((v as? JsonPrimitive)?.contentOrNull.orEmpty()) }
                ?: emptyMap()
            val indoor = tags["indoor"]?.trim()?.lowercase(Locale.US).orEmpty()
            val oldRoom = tags["room"]?.trim()?.lowercase(Locale.US).orEmpty()
            val entrance = tags["entrance"]?.trim()?.lowercase(Locale.US).orEmpty()
            val isEntrance = entrance.isNotEmpty()
            val isParking = tags["amenity"]?.trim() == "parking"
            val isDoor = indoor == "door" || isEntrance || (type == "node" && tags["door"] != null)
            val isExit = entrance == "exit" || entrance == "emergency" ||
                entrance == "fire_exit" || tags["exit"] == "yes"
            val isStairs = indoor == "stairs" || indoor == "steps" || tags["highway"] == "steps"
            val isRoom = indoor == "room" || indoor == "corridor" || indoor == "area" ||
                indoor == "yes" || oldRoom.isNotEmpty()
            if (!isDoor && !isStairs && !isRoom && !isParking) continue
            val level = parseLevelTag(tags["level"])
            val label = tags["name"]?.trim().orEmpty().ifEmpty { tags["ref"]?.trim().orEmpty() }
            val fullId = "$type/$id"
            if (type == "node") {
                if (!isDoor) continue
                val lat = o.num("lat") ?: continue
                val lon = o.num("lon") ?: continue
                val p = frame.toLocal(lat, lon)
                if (inside(p)) {
                    doors.add(
                        IndoorDoor(
                            fullId, level, p,
                            exterior = nearEdge(p) || isEntrance,
                            exit = isExit,
                        ),
                    )
                }
                continue
            }
            val ring = when (type) {
                "way" -> ringOf(o["geometry"] as? JsonArray)
                "relation" -> relationOuterRing(o["members"] as? JsonArray)
                else -> emptyList()
            }
            if (ring.isEmpty()) continue
            val local = ring.map { frame.toLocal(it) }
            val centroid = Earcut.centroid(local)
            if (isParking) {
                if (local.size >= 3 && nearSite(centroid) && Earcut.area(local) >= 20f) {
                    parking.add(local)
                }
                continue
            }
            if (!inside(centroid)) continue
            if (isDoor) {
                doors.add(
                    IndoorDoor(
                        fullId, level, centroid,
                        exterior = nearEdge(centroid) || isEntrance,
                        exit = isExit,
                    ),
                )
                continue
            }
            if (isStairs) {
                if (local.size >= 3) stairs.add(IndoorStairs(fullId, level, local))
                continue
            }
            if (local.size < 3) continue
            if (Earcut.area(local) < 0.8f) continue
            val kind = if (indoor == "corridor") "corridor" else "room"
            rooms.add(IndoorRoom(fullId, kind, label, level, local))
        }
        return IndoorState(
            buildingId = b.id,
            map = IndoorMap(b.id, rooms, doors, stairs, parking),
        )
    }

    /** Queries FEMA USA Structures around [observer]. Null when offline or not in the US. */
    private fun fetchFema(observer: LatLon, radiusM: Int, limit: Int): String? {
        return try {
            val geo = String.format(
                Locale.US,
                "{\"x\":%.6f,\"y\":%.6f,\"spatialReference\":{\"wkid\":4326}}",
                observer.lon, observer.lat,
            )
            val url = FEMA_ENDPOINT.toHttpUrl().newBuilder()
                .addQueryParameter("where", "1=1")
                .addQueryParameter("geometry", geo)
                .addQueryParameter("geometryType", "esriGeometryPoint")
                .addQueryParameter("inSR", "4326")
                .addQueryParameter("spatialRel", "esriSpatialRelIntersects")
                .addQueryParameter("distance", radiusM.toString())
                .addQueryParameter("units", "esriSRUnit_Meter")
                .addQueryParameter("outFields", "BUILD_ID,OCC_CLS,PRIM_OCC,HEIGHT,PROP_ADDR,PROP_CITY,PROP_ST")
                .addQueryParameter("returnGeometry", "true")
                .addQueryParameter("outSR", "4326")
                .addQueryParameter("f", "geojson")
                .addQueryParameter("resultRecordCount", limit.toString())
                .build()
            val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---- Other keyless national building databases -------------------------------------

    private fun inBox(lat: Double, lon: Double, s: Double, n: Double, w: Double, e: Double): Boolean =
        lat in s..n && lon in w..e

    private fun fetchGet(url: okhttp3.HttpUrl, timeoutSec: Long = 25): String? = try {
        val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
        client.newBuilder().callTimeout(timeoutSec, TimeUnit.SECONDS).build()
            .newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
    } catch (e: Exception) {
        null
    }

    /** ArcGIS REST query URL for a point and radius, returning GeoJSON in WGS84. */
    private fun arcgisUrl(
        endpoint: String,
        observer: LatLon,
        radiusM: Int,
        outFields: String,
        limit: Int = 200,
    ) = endpoint.toHttpUrl().newBuilder()
        .addQueryParameter("where", "1=1")
        .addQueryParameter(
            "geometry",
            String.format(Locale.US, "%.6f,%.6f", observer.lon, observer.lat),
        )
        .addQueryParameter("geometryType", "esriGeometryPoint")
        .addQueryParameter("inSR", "4326")
        .addQueryParameter("spatialRel", "esriSpatialRelIntersects")
        .addQueryParameter("distance", radiusM.toString())
        .addQueryParameter("units", "esriSRUnit_Meter")
        .addQueryParameter("outFields", outFields)
        .addQueryParameter("returnGeometry", "true")
        .addQueryParameter("outSR", "4326")
        .addQueryParameter("f", "geojson")
        .addQueryParameter("resultRecordCount", limit.toString())
        .build()

    /**
     * Reads a GeoJSON polygon or multipolygon feature collection into buildings.
     * Coordinates are [lon, lat] (an optional altitude is ignored).
     */
    private fun parseProvider(
        body: String,
        observer: LatLon,
        radiusM: Int,
        prefix: String,
        label: String,
        existing: List<Building>,
        heightKey: String?,
        heightSource: String?,
        idOf: (JsonObject, JsonObject, Int) -> String,
        nameOf: (JsonObject) -> String,
        kindOf: (JsonObject) -> String,
    ): List<Building> {
        val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val feats = root["features"] as? JsonArray ?: return emptyList()
        val frame = LocalFrame(observer.lat, observer.lon)
        val out = ArrayList<Building>()
        var index = 0
        for (fe in feats) {
            index++
            val f = fe as? JsonObject ?: continue
            val geom = f["geometry"] as? JsonObject ?: continue
            val props = f["properties"] as? JsonObject ?: JsonObject(emptyMap())
            val coords = geom["coordinates"] as? JsonArray ?: continue
            val rings = when (geom.str("type")) {
                "Polygon" -> listOfNotNull((coords.firstOrNull() as? JsonArray))
                "MultiPolygon" -> coords.mapNotNull { poly ->
                    ((poly as? JsonArray)?.firstOrNull() as? JsonArray)
                }
                else -> emptyList()
            }
            var bestRing: List<LatLon> = emptyList()
            var bestArea = 0f
            for (ringArr in rings) {
                val ring = ArrayList<LatLon>(ringArr.size)
                for (c in ringArr) {
                    val pair = c as? JsonArray ?: continue
                    val lon = (pair.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: continue
                    val lat = (pair.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: continue
                    if (!lat.isFinite() || !lon.isFinite()) continue
                    ring.add(LatLon(lat, lon))
                }
                if (ring.size > 1 && ring.first() == ring.last()) ring.removeAt(ring.size - 1)
                if (ring.size < 3) continue
                val a = Earcut.area(ring.map { frame.toLocal(it) })
                if (a > bestArea) {
                    bestArea = a
                    bestRing = ring
                }
            }
            if (bestRing.size < 3 || bestArea < 4f) continue
            val local = bestRing.map { frame.toLocal(it) }
            val centre = frame.toLatLon(Earcut.centroid(local))
            val dist = Geo.distanceM(observer.lat, observer.lon, centre.lat, centre.lon)
            if (dist > radiusM + 150) continue
            if (existing.any { Geo.distanceM(it.centre.lat, it.centre.lon, centre.lat, centre.lon) < 10.0 }) continue
            if (out.any { Geo.distanceM(it.centre.lat, it.centre.lon, centre.lat, centre.lon) < 10.0 }) continue
            val hRaw = heightKey?.let { props.num(it) }
            val hasHeight = hRaw != null && hRaw >= 2.5 && hRaw <= 400.0
            val height = if (hasHeight) hRaw!! else DEFAULT_HEIGHT_M
            val source = when {
                hasHeight -> heightSource ?: "$label height"
                else -> "$label estimated height"
            }
            val kind = runCatching { kindOf(props) }.getOrNull().orEmpty()
                .trim().lowercase(Locale.US).ifBlank { "building" }
            val name = runCatching { nameOf(props) }.getOrNull().orEmpty().trim()
            val id = runCatching { idOf(props, f, index) }.getOrNull().orEmpty().ifBlank { index.toString() }
            out.add(
                Building(
                    id = "$prefix/$id",
                    footprint = bestRing,
                    levels = null,
                    heightM = height.coerceIn(3.0, 400.0),
                    heightSource = source,
                    roofShape = "flat",
                    kind = kind,
                    name = name,
                    baseElevM = null,
                    distanceM = dist,
                    centre = centre,
                    areaM2 = bestArea.toDouble(),
                ),
            )
        }
        out.sortBy { it.distanceM }
        return out
    }

    /** LINZ NZ Building Outlines (New Zealand). */
    private fun fetchLinz(observer: LatLon, radiusM: Int, existing: List<Building>): List<Building> {
        if (!inBox(observer.lat, observer.lon, -48.0, -34.0, 166.0, 179.5)) return emptyList()
        val url = arcgisUrl(LINZ_ENDPOINT, observer, radiusM, "building_id,name,use_")
        val body = fetchGet(url) ?: return emptyList()
        return parseProvider(
            body, observer, radiusM, "linz", "LINZ", existing, null, null,
            idOf = { p, _, i -> p.str("building_id") ?: i.toString() },
            nameOf = { p -> p.str("name").orEmpty() },
            kindOf = { p -> p.str("use_").orEmpty() },
        )
    }

    /** IGN BD TOPO batiment (France), with real height in metres. */
    private fun fetchIgn(observer: LatLon, radiusM: Int, existing: List<Building>): List<Building> {
        if (!inBox(observer.lat, observer.lon, 41.2, 51.3, -5.5, 9.8)) return emptyList()
        val dLat = radiusM / 111_320.0
        val dLon = dLat / max(0.2, kotlin.math.cos(Math.toRadians(observer.lat)))
        val bbox = String.format(
            Locale.US, "%.6f,%.6f,%.6f,%.6f,EPSG:4326",
            observer.lon - dLon, observer.lat - dLat, observer.lon + dLon, observer.lat + dLat,
        )
        val url = IGN_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("SERVICE", "WFS")
            .addQueryParameter("VERSION", "2.0.0")
            .addQueryParameter("REQUEST", "GetFeature")
            .addQueryParameter("TYPENAMES", "BDTOPO_V3:batiment")
            .addQueryParameter("SRSNAME", "EPSG:4326")
            .addQueryParameter("BBOX", bbox)
            .addQueryParameter("COUNT", "300")
            .addQueryParameter("OUTPUTFORMAT", "application/json")
            .build()
        val body = fetchGet(url) ?: return emptyList()
        return parseProvider(
            body, observer, radiusM, "ign", "IGN", existing, "hauteur", "BD TOPO height",
            idOf = { p, _, i -> p.str("cleabs") ?: i.toString() },
            nameOf = { p -> p.str("nom").orEmpty() },
            kindOf = { p -> p.str("nature").orEmpty() },
        )
    }

    /** PDOK BAG pand (Netherlands). */
    private fun fetchBag(observer: LatLon, radiusM: Int, existing: List<Building>): List<Building> {
        if (!inBox(observer.lat, observer.lon, 50.7, 53.6, 3.2, 7.3)) return emptyList()
        val dLat = radiusM / 111_320.0
        val dLon = dLat / max(0.2, kotlin.math.cos(Math.toRadians(observer.lat)))
        val bbox = String.format(
            Locale.US, "%.6f,%.6f,%.6f,%.6f,EPSG:4326",
            observer.lat - dLat, observer.lon - dLon, observer.lat + dLat, observer.lon + dLon,
        )
        val url = BAG_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("SERVICE", "WFS")
            .addQueryParameter("VERSION", "2.0.0")
            .addQueryParameter("REQUEST", "GetFeature")
            .addQueryParameter("TYPENAMES", "bag:pand")
            .addQueryParameter("SRSNAME", "EPSG:4326")
            .addQueryParameter("BBOX", bbox)
            .addQueryParameter("COUNT", "300")
            .addQueryParameter("OUTPUTFORMAT", "application/json")
            .build()
        val body = fetchGet(url) ?: return emptyList()
        return parseProvider(
            body, observer, radiusM, "bag", "BAG", existing, null, null,
            idOf = { p, _, i -> p.str("identificatie") ?: i.toString() },
            nameOf = { p -> p.str("naam").orEmpty() },
            kindOf = { p -> "building" },
        )
    }

    /** OS OpenMap Local Buildings (Great Britain). */
    private fun fetchOsUk(observer: LatLon, radiusM: Int, existing: List<Building>): List<Building> {
        if (!inBox(observer.lat, observer.lon, 49.8, 61.0, -8.5, 2.0)) return emptyList()
        val url = arcgisUrl(OS_UK_ENDPOINT, observer, radiusM, "*")
        val body = fetchGet(url) ?: return emptyList()
        return parseProvider(
            body, observer, radiusM, "os", "OS", existing, null, null,
            idOf = { p, _, i -> p.str("ESRIUKCASTID") ?: i.toString() },
            nameOf = { p -> p.str("NAME").orEmpty() },
            kindOf = { p -> "building" },
        )
    }

    /** LIST Building Footprints (Tasmania, Australia), with a mean height attribute. */
    private fun fetchTas(observer: LatLon, radiusM: Int, existing: List<Building>): List<Building> {
        if (!inBox(observer.lat, observer.lon, -43.7, -39.0, 143.8, 148.5)) return emptyList()
        val url = arcgisUrl(TAS_ENDPOINT, observer, radiusM, "*")
        val body = fetchGet(url) ?: return emptyList()
        return parseProvider(
            body, observer, radiusM, "tas", "LIST", existing, "MEAN_HGT", "LIST height",
            idOf = { p, _, i -> p.str("BUILD_ID") ?: i.toString() },
            nameOf = { p -> p.str("BUILD_NAME").orEmpty() },
            kindOf = { p -> p.str("BUILD_TY").orEmpty() },
        )
    }

    /** Named roads from Overpass around [observer], with the same server fallbacks. */
    private fun fetchStreets(observer: LatLon, radiusM: Int = STREET_RADIUS_M): List<Street> {
        val q = streetQuery(observer, radiusM)
        for (endpoint in ENDPOINTS) {
            try {
                val attemptClient = client.newBuilder()
                    .callTimeout(20, TimeUnit.SECONDS)
                    .build()
                val req = Request.Builder()
                    .url(endpoint.toHttpUrl())
                    .header("User-Agent", UA)
                    .post(FormBody.Builder().add("data", q).build())
                    .build()
                val streets = attemptClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val body = resp.body?.string().orEmpty()
                    val parsed = parse(body, observer, radiusM)
                    if (parsed.status.startsWith("Overpass")) emptyList() else parsed.streets
                }
                if (streets.isNotEmpty()) return streets
            } catch (e: Exception) {
                // Try the next public Overpass server.
            }
        }
        return emptyList()
    }

    // ---- GlobalBuildingAtlas LoD1 via Source Cooperative Parquet mirror -----------------

    /**
     * GlobalBuildingAtlas LoD1 footprints and heights from the pre-merged Parquet mirror on
     * Source Cooperative (Taylor Geospatial). Reads only the row groups near [observer] by
     * HTTP range requests; no calls go to the GBA viewer server.
     * Data: (c) Technical University of Munich (Zhu lab), CC BY-NC 4.0 / ODbL.
     */
    private fun fetchGba(observer: LatLon, radiusM: Int, existing: List<Building>): List<Building> {
        if (!observer.lat.isFinite() || !observer.lon.isFinite()) return emptyList()
        if (observer.lat < -60.0 || observer.lat > 85.0) return emptyList()
        return try {
            val tile = gbaTileName(observer.lat, observer.lon)
            val file = ParquetFile(HttpRangeSource(client, "$GBA_MIRROR/$tile", UA))
            parseGbaFile(file, tile, observer, radiusM, existing)
        } catch (e: Exception) {
            emptyList()
        }
    }

    internal fun parseGbaFile(
        file: ParquetFile,
        tile: String,
        observer: LatLon,
        radiusM: Int,
        existing: List<Building>,
    ): List<Building> {
        run {
            val dLat = radiusM / 111_320.0
            val dLon = dLat / max(0.2, kotlin.math.cos(Math.toRadians(observer.lat)))
            val minLon = observer.lon - dLon
            val maxLon = observer.lon + dLon
            val minLat = observer.lat - dLat
            val maxLat = observer.lat + dLat
            val frame = LocalFrame(observer.lat, observer.lon)
            val out = ArrayList<Building>()
            for ((rgIndex, rg) in file.rowGroups.withIndex()) {
                val xminCol = rg.columns["bbox.xmin"] ?: continue
                val yminCol = rg.columns["bbox.ymin"] ?: continue
                val xmaxCol = rg.columns["bbox.xmax"] ?: continue
                val ymaxCol = rg.columns["bbox.ymax"] ?: continue
                val heightCol = rg.columns["height"] ?: continue
                val geomCol = rg.columns["geometry"] ?: continue
                // Row-group statistics skip every group that cannot touch the small box.
                if (xminCol.minDouble != null && xminCol.minDouble > maxLon) continue
                if (xmaxCol.maxDouble != null && xmaxCol.maxDouble < minLon) continue
                if (yminCol.minDouble != null && yminCol.minDouble > maxLat) continue
                if (ymaxCol.maxDouble != null && ymaxCol.maxDouble < minLat) continue
                val xs0 = file.readPlainBytes(xminCol)
                val ys0 = file.readPlainBytes(yminCol)
                val xs1 = file.readPlainBytes(xmaxCol)
                val ys1 = file.readPlainBytes(ymaxCol)
                val rows = rg.numRows.coerceAtMost(
                    minOf(xs0.size, ys0.size, xs1.size, ys1.size),
                )
                val hits = ArrayList<Int>()
                for (i in 0 until rows) {
                    val a = xs0[i] ?: continue
                    val b = ys0[i] ?: continue
                    val c = xs1[i] ?: continue
                    val d = ys1[i] ?: continue
                    if (a.size < 8 || b.size < 8 || c.size < 8 || d.size < 8) continue
                    val x0 = doubleLE(a); val y0 = doubleLE(b); val x1 = doubleLE(c); val y1 = doubleLE(d)
                    if (x1 < minLon || x0 > maxLon || y1 < minLat || y0 > maxLat) continue
                    hits.add(i)
                }
                if (hits.isEmpty()) continue
                val heights = file.readPlainBytes(heightCol)
                val geoms = file.readPlainBytes(geomCol)
                for (i in hits) {
                    val gBytes = geoms.getOrNull(i) ?: continue
                    val rings = wkbRings(gBytes)
                    var bestRing: List<LatLon> = emptyList()
                    var bestArea = 0f
                    for (ring in rings) {
                        if (ring.size < 3) continue
                        val a = Earcut.area(ring.map { frame.toLocal(it) })
                        if (a > bestArea) {
                            bestArea = a
                            bestRing = ring
                        }
                    }
                    if (bestRing.size < 3 || bestArea < 4f) continue
                    val local = bestRing.map { frame.toLocal(it) }
                    val centre = frame.toLatLon(Earcut.centroid(local))
                    val dist = Geo.distanceM(observer.lat, observer.lon, centre.lat, centre.lon)
                    if (dist > radiusM + 150) continue
                    if (existing.any { Geo.distanceM(it.centre.lat, it.centre.lon, centre.lat, centre.lon) < 10.0 }) continue
                    if (out.any { Geo.distanceM(it.centre.lat, it.centre.lon, centre.lat, centre.lon) < 10.0 }) continue
                    val hRaw = heights.getOrNull(i)?.takeIf { it.size >= 8 }?.let { doubleLE(it) }
                    val hasHeight = hRaw != null && hRaw >= 2.5 && hRaw <= 400.0
                    val height = if (hasHeight) hRaw!! else DEFAULT_HEIGHT_M
                    out.add(
                        Building(
                            id = "gba/${tile.removeSuffix(".parquet")}_${rgIndex}_$i",
                            footprint = bestRing,
                            levels = null,
                            heightM = height.coerceIn(3.0, 400.0),
                            heightSource = if (hasHeight) "GBA height" else "GBA estimated height",
                            roofShape = "flat",
                            kind = "building",
                            name = "",
                            baseElevM = null,
                            distanceM = dist,
                            centre = centre,
                            areaM2 = bestArea.toDouble(),
                        ),
                    )
                }
            }
            out.sortBy { it.distanceM }
            return out
        }
        @Suppress("UNREACHABLE_CODE")
        return emptyList()
    }

    /** Parses FEMA USA Structures GeoJSON into buildings, skipping ones near [existing]. */
    internal fun parseFema(
        body: String,
        observer: LatLon,
        existing: List<Building> = emptyList(),
        radiusM: Int = 2_000,
    ): List<Building> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val features = root["features"] as? JsonArray ?: return emptyList()
        val frame = LocalFrame(observer.lat, observer.lon)
        val out = ArrayList<Building>()
        for (feat in features) {
            val f = runCatching { feat.jsonObject }.getOrNull() ?: continue
            val geom = runCatching { f["geometry"]?.jsonObject }.getOrNull() ?: continue
            val type = geom.str("type").orEmpty()
            val coords = geom["coordinates"] as? JsonArray ?: continue
            val rings: List<JsonArray> = when (type) {
                "Polygon" -> listOfNotNull(coords.firstOrNull() as? JsonArray)
                "MultiPolygon" -> coords.mapNotNull { poly ->
                    ((poly as? JsonArray)?.firstOrNull()) as? JsonArray
                }
                else -> emptyList()
            }
            var bestRing: List<LatLon> = emptyList()
            var bestArea = 0f
            for (ringArr in rings) {
                val ring = ArrayList<LatLon>(ringArr.size)
                for (c in ringArr) {
                    val pair = c as? JsonArray ?: continue
                    val lon = (pair.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: continue
                    val lat = (pair.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: continue
                    if (!lat.isFinite() || !lon.isFinite()) continue
                    ring.add(LatLon(lat, lon))
                }
                if (ring.size > 1 && ring.first() == ring.last()) ring.removeAt(ring.size - 1)
                if (ring.size < 3) continue
                val a = Earcut.area(ring.map { frame.toLocal(it) })
                if (a > bestArea) {
                    bestArea = a
                    bestRing = ring
                }
            }
            if (bestRing.size < 3 || bestArea < 4f) continue
            val local = bestRing.map { frame.toLocal(it) }
            val centre = frame.toLatLon(Earcut.centroid(local))
            val dist = Geo.distanceM(observer.lat, observer.lon, centre.lat, centre.lon)
            if (dist > radiusM + 150) continue
            if (existing.any { Geo.distanceM(it.centre.lat, it.centre.lon, centre.lat, centre.lon) < 10.0 }) continue
            if (out.any { Geo.distanceM(it.centre.lat, it.centre.lon, centre.lat, centre.lon) < 10.0 }) continue
            val props = runCatching { f["properties"]?.jsonObject }.getOrNull()
            val rawId = props?.get("BUILD_ID")
            val id = when (rawId) {
                is JsonPrimitive -> rawId.contentOrNull ?: rawId.doubleOrNull?.toLong()?.toString()
                else -> null
            }.orEmpty()
            val occCls = props?.str("OCC_CLS").orEmpty()
            val primOcc = props?.str("PRIM_OCC").orEmpty()
            val hRaw = (props?.get("HEIGHT") as? JsonPrimitive)?.doubleOrNull
            val hasHeight = hRaw != null && hRaw >= 2.5 && hRaw <= 400.0
            val height = if (hasHeight) hRaw!! else DEFAULT_HEIGHT_M
            val source = if (hasHeight) "FEMA height" else "FEMA single level height"
            val addr = listOf(
                props?.str("PROP_ADDR")?.trim().orEmpty(),
                props?.str("PROP_CITY")?.trim().orEmpty(),
            ).filter { it.isNotEmpty() }.joinToString(", ")
            out.add(
                Building(
                    id = "fema/$id",
                    footprint = bestRing,
                    levels = null,
                    heightM = height,
                    heightSource = source,
                    roofShape = "flat",
                    kind = femaKind(occCls, primOcc),
                    name = addr,
                    baseElevM = null,
                    distanceM = dist,
                    centre = centre,
                    areaM2 = bestArea.toDouble(),
                ),
            )
        }
        out.sortBy { it.distanceM }
        return out
    }

    /** Parses one Overpass answer into the nearest buildings, sorted and capped. */
    internal fun parse(
        body: String,
        observer: LatLon,
        radiusM: Int = SEARCH_RADIUS_M,
        limit: Int = NEAREST_BUILDINGS,
    ): UrbanState {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return UrbanState(status = "Overpass: bad answer")
        val elements = root["elements"] as? JsonArray
            ?: return UrbanState(status = "Overpass: no elements")
        // A server timeout or busy signal can come back as HTTP 200 with a remark and no
        // elements. That is a failed query, not an empty map, so the next server is tried.
        val remark = root.str("remark")?.trim().orEmpty()
        if (remark.isNotEmpty() && elements.isEmpty()) {
            return UrbanState(status = "Overpass: $remark")
        }
        val frame = LocalFrame(observer.lat, observer.lon)
        val out = ArrayList<Building>(elements.size)
        val streets = ArrayList<Street>()
        val seen = HashSet<String>()
        for (el in elements) {
            val o = runCatching { el.jsonObject }.getOrNull() ?: continue
            val type = o.str("type") ?: continue
            val id = o.num("id")?.toLong()?.toString() ?: o.str("id") ?: continue
            if (!seen.add("$type/$id")) continue
            val tags = (o["tags"] as? JsonObject)?.entries
                ?.associate { (k, v) -> k to ((v as? JsonPrimitive)?.contentOrNull.orEmpty()) }
                ?: emptyMap()
            val highway = tags["highway"]?.trim()?.lowercase(Locale.US).orEmpty()
            if (highway.isNotEmpty() && type == "way") {
                // Named roads only: the viewer labels every street it draws, and an unnamed
                // service lane would add a blue-grey line with no name on it.
                val name = tags["name"]?.trim().orEmpty()
                    .ifEmpty { tags["ref"]?.trim().orEmpty() }
                if (name.isNotEmpty()) {
                    val line = ringOf(o["geometry"] as? JsonArray)
                    if (line.size >= 2) {
                        // Keep a road when any part of it enters the scan circle, not just
                        // when its midpoint does: long roads near the edge still pass by.
                        val limit = radiusM + 150f
                        val near = line.any { frame.toLocal(it).length() <= limit }
                        if (near) {
                            streets.add(Street("$type/$id", name, line, highway))
                        }
                    }
                }
                continue
            }
            val buildingTag = tags["building"]?.trim()?.lowercase(Locale.US).orEmpty()
            val shopTag = tags["shop"]?.trim()?.lowercase(Locale.US).orEmpty()
            if (buildingTag == "no") continue
            if (buildingTag.isEmpty() && shopTag.isEmpty()) continue
            val kindTag = buildingTag.ifEmpty { "shop" }

            val ring = when (type) {
                "way" -> ringOf(o["geometry"] as? JsonArray)
                "relation" -> relationOuterRing(o["members"] as? JsonArray)
                else -> emptyList()
            }
            if (ring.size < 3) continue

            val local = ring.map { frame.toLocal(it.lat, it.lon) }
            val area = Earcut.area(local)
            if (area < 4.0) continue // smaller than a shed: noise at this scale
            val centroidLocal = Earcut.centroid(local)
            val centre = frame.toLatLon(centroidLocal)
            val dist = Geo.distanceM(observer.lat, observer.lon, centre.lat, centre.lon)
            if (dist > radiusM + 150) continue

            val heightTag = parseHeight(tags["height"])
            val levels = parseLevels(tags["building:levels"])
            val heightM: Double
            val source: String
            when {
                heightTag != null -> {
                    heightM = heightTag
                    source = "height tag"
                }
                levels != null -> {
                    heightM = levels * LEVEL_HEIGHT_M
                    source = "levels x 3.2 m"
                }
                else -> {
                    heightM = DEFAULT_HEIGHT_M
                    source = "default single level height"
                }
            }
            val roof = tags["roof:shape"]?.trim()?.lowercase(Locale.US).orEmpty().ifBlank { "flat" }
            out.add(
                Building(
                    id = "$type/$id",
                    footprint = ring,
                    levels = levels,
                    heightM = heightM.coerceIn(3.0, 400.0),
                    heightSource = source,
                    roofShape = roof,
                    kind = kindTag,
                    name = tags["name"].orEmpty().trim(),
                    baseElevM = null,
                    distanceM = dist,
                    centre = centre,
                    areaM2 = area.toDouble(),
                ),
            )
        }
        out.sortBy { it.distanceM }
        val cap = limit.coerceIn(1, 100)
        val kept = if (out.size > cap) out.subList(0, cap).toList() else out
        val status = if (kept.isEmpty()) {
            "No mapped buildings near you"
        } else {
            "${kept.size} nearest buildings"
        }
        return UrbanState(buildings = kept, streets = streets, centre = observer, status = status)
    }

    /**
     * Adds ground elevation to each building. AWS Terrain Tiles (z15 Terrarium PNG) come first;
     * Open-Meteo fills any points whose tile could not be read.
     */
    private suspend fun addElevation(list: List<Building>): List<Building> {
        if (list.isEmpty()) return list
        val heights = arrayOfNulls<Double>(list.size)
        for (i in list.indices) {
            heights[i] = terrariumElevation(list[i].centre.lat, list[i].centre.lon)
        }
        val missing = list.indices.filter { heights[it] == null }
        var j = 0
        while (j < missing.size) {
            val batch = missing.subList(j, minOf(j + 100, missing.size))
            val values = fetchElevation(batch.map { list[it].centre })
            for (k in batch.indices) {
                heights[batch[k]] = values.getOrNull(k)
            }
            j += 100
        }
        return list.mapIndexed { index, b ->
            b.copy(baseElevM = heights[index])
        }
    }

    // Small cache of Terrarium PNG tile bytes, keyed by "x/y" at zoom 15.
    private val terrainTiles = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 24
        },
    )

    /** Ground height in metres from an AWS Terrain Tile, or null when it cannot be read. */
    private fun terrariumElevation(lat: Double, lon: Double): Double? {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -85.0..85.0) return null
        return try {
            val z = 15
            val n = 1 shl z
            val fx = Geo.lonToNorm(lon) * n
            val fy = Geo.latToNorm(lat) * n
            val tx = ((floor(fx).toInt() % n) + n) % n
            val ty = floor(fy).toInt().coerceIn(0, n - 1)
            val px = ((fx - floor(fx)) * 256.0).toInt().coerceIn(0, 255)
            val py = ((fy - floor(fy)) * 256.0).toInt().coerceIn(0, 255)
            val key = "$tx/$ty"
            val png = terrainTiles[key] ?: fetchBytes(
                "$TERRAIN_TILE_URL/$z/$tx/$ty.png".toHttpUrl(),
            )?.also { terrainTiles[key] = it } ?: return null
            val rgb = decodePngPixel(png, px, py) ?: return null
            terrariumMetres(rgb)
        } catch (e: Exception) {
            null
        }
    }

    private fun fetchBytes(url: okhttp3.HttpUrl, timeoutSec: Long = 20): ByteArray? = try {
        val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
        client.newBuilder().callTimeout(timeoutSec, TimeUnit.SECONDS).build()
            .newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.bytes() else null
            }
    } catch (e: Exception) {
        null
    }

    private suspend fun fetchElevation(points: List<LatLon>): List<Double?> {
        if (points.isEmpty()) return emptyList()
        return try {
            val req = Request.Builder()
                .url(elevationUrl(points))
                .header("User-Agent", UA)
                .get()
                .build()
            val body = withContext(Dispatchers.IO) {
                client.newCall(req).execute().use { it.body?.string().orEmpty() }
            }
            parseElevation(body, points.size)
        } catch (e: Exception) {
            List(points.size) { null }
        }
    }

    internal fun parseElevation(body: String, count: Int): List<Double?> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val arr = root?.get("elevation") as? JsonArray
        if (arr == null) return List(count) { null }
        return List(count) { i -> (arr.getOrNull(i) as? JsonPrimitive)?.doubleOrNull }
    }

    private fun ringOf(arr: JsonArray?): List<LatLon> {
        if (arr == null) return emptyList()
        val ring = ArrayList<LatLon>(arr.size)
        for (g in arr) {
            val o = runCatching { g.jsonObject }.getOrNull() ?: continue
            val lat = o.num("lat") ?: continue
            val lon = o.num("lon") ?: continue
            if (!lat.isFinite() || !lon.isFinite()) continue
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val p = LatLon(lat, lon)
            if (ring.isEmpty() || ring.last() != p) ring.add(p)
        }
        if (ring.size > 1 && ring.first() == ring.last()) ring.removeAt(ring.size - 1)
        return ring
    }

    /** Keeps the largest outer ring of a building multipolygon; inner courtyards are dropped. */
    private fun relationOuterRing(members: JsonArray?): List<LatLon> {
        if (members == null) return emptyList()
        var best: List<LatLon> = emptyList()
        var bestArea = -1.0
        for (m in members) {
            val o = runCatching { m.jsonObject }.getOrNull() ?: continue
            val role = o.str("role")?.lowercase(Locale.US).orEmpty()
            if (role.isNotEmpty() && role != "outer") continue
            val ring = ringOf(o["geometry"] as? JsonArray)
            if (ring.size < 3) continue
            val area = ringArea(ring)
            if (area > bestArea) {
                bestArea = area
                best = ring
            }
        }
        return best
    }

    private fun ringArea(ring: List<LatLon>): Double {
        var sum = 0.0
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            sum += a.lon * b.lat - b.lon * a.lat
        }
        return kotlin.math.abs(sum) / 2.0
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.num(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull
}
