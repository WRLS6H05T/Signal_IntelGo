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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reads building footprints around the phone from OpenStreetMap.
 *
 * The Overpass API is keyless, like the camera layer. One request asks for every building
 * way and multipolygon within [radiusM] and returns the geometry inline (`out geom`), with
 * the tags needed to place it: levels, height, roof shape and type. A second, keyless call
 * to Open-Meteo gives the ground height at each building, so a building on a slope sits on
 * its own ground instead of on a flat plane.
 *
 * USA Structures (FEMA / ORNL) and Microsoft Global ML Building Footprints are bulk
 * downloads, not point-query services: they are not fetched here. Missing heights are
 * estimated as levels x 3.2 m, or two levels when the map has neither tag, and the card
 * names that source.
 */
class BuildingSource(http: OkHttpClient) {

    companion object {
        const val ENDPOINT = "https://overpass-api.de/api/interpreter"
        const val ELEVATION_ENDPOINT = "https://api.open-meteo.com/v1/elevation"
        const val DEFAULT_RADIUS_M = 600
        const val MAX_RADIUS_M = 1200
        const val MAX_BUILDINGS = 180
        const val LEVEL_HEIGHT_M = 3.2
        const val DEFAULT_LEVELS = 2
        private const val UA = "Signal_IntelGo/1.0 (3D urban scanner; OpenStreetMap data)"

        /** One Overpass request for building footprints and tags around a point. */
        fun query(observer: LatLon, radiusM: Int = DEFAULT_RADIUS_M): String {
            val lat = String.format(Locale.US, "%.5f", observer.lat)
            val lon = String.format(Locale.US, "%.5f", observer.lon)
            return buildString {
                appendLine("[out:json][timeout:40];")
                appendLine("(")
                appendLine("  way(around:$radiusM,$lat,$lon)[\"building\"];")
                appendLine("  relation(around:$radiusM,$lat,$lon)[\"building\"];")
                appendLine(");")
                append("out geom;")
            }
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

    private val client: OkHttpClient = http.newBuilder()
        .callTimeout(150, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val _state = MutableStateFlow(UrbanState())
    val state: StateFlow<UrbanState> = _state

    @Volatile
    private var inFlight = false

    /** Fetches buildings and terrain height around [observer]. */
    suspend fun refresh(observer: LatLon, radiusM: Int = DEFAULT_RADIUS_M, force: Boolean = false) {
        if (inFlight) return
        val r = radiusM.coerceIn(100, MAX_RADIUS_M)
        val prev = _state.value
        if (!force && prev.centre != null &&
            Geo.distanceM(prev.centre.lat, prev.centre.lon, observer.lat, observer.lon) < 30.0 &&
            prev.buildings.isNotEmpty() && !prev.loading
        ) {
            return
        }
        inFlight = true
        _state.value = prev.copy(loading = true, status = "Scanning buildings within $r m...")
        try {
            val url = ENDPOINT.toHttpUrl().newBuilder()
                .addQueryParameter("data", query(observer, r))
                .build()
            val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
            withContext(Dispatchers.IO) {
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        _state.value = prev.copy(
                            loading = false,
                            status = "Overpass HTTP ${resp.code}",
                        )
                        return@use
                    }
                    val parsed = parse(body, observer, r)
                    if (parsed.status.startsWith("no ") || parsed.status.startsWith("Overpass")) {
                        _state.value = prev.copy(loading = false, status = parsed.status)
                        return@use
                    }
                    val withElev = addElevation(parsed.buildings, observer)
                    val status = when {
                        withElev.isEmpty() -> "No mapped buildings within $r m"
                        else -> "${withElev.size} buildings within $r m" +
                            (if (withElev.count { it.baseElevM != null } > 0) " · terrain height loaded" else "")
                    }
                    _state.value = UrbanState(
                        buildings = withElev,
                        centre = observer,
                        radiusM = r,
                        loading = false,
                        status = status,
                        fetchedAt = System.currentTimeMillis(),
                    )
                }
            }
        } catch (e: IOException) {
            _state.value = prev.copy(loading = false, status = "Buildings: ${e.message ?: "network error"}")
        } catch (e: Exception) {
            _state.value = prev.copy(loading = false, status = "Buildings: ${e.message ?: "error"}")
        } finally {
            inFlight = false
        }
    }

    /** Parses one Overpass answer into buildings, nearest first, capped. */
    internal fun parse(body: String, observer: LatLon, radiusM: Int = DEFAULT_RADIUS_M): UrbanState {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return UrbanState(status = "Overpass: bad answer")
        val elements = root["elements"] as? JsonArray
            ?: return UrbanState(status = "Overpass: no elements")
        val frame = LocalFrame(observer.lat, observer.lon)
        val out = ArrayList<Building>(elements.size)
        val seen = HashSet<String>()
        for (el in elements) {
            val o = runCatching { el.jsonObject }.getOrNull() ?: continue
            val type = o.str("type") ?: continue
            val id = o.num("id")?.toLong()?.toString() ?: o.str("id") ?: continue
            if (!seen.add("$type/$id")) continue
            val tags = (o["tags"] as? JsonObject)?.entries
                ?.associate { (k, v) -> k to ((v as? JsonPrimitive)?.contentOrNull.orEmpty()) }
                ?: emptyMap()
            val buildingTag = tags["building"]?.trim()?.lowercase(Locale.US).orEmpty()
            if (buildingTag.isEmpty() || buildingTag == "no") continue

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
                    heightM = DEFAULT_LEVELS * LEVEL_HEIGHT_M
                    source = "default 2 levels"
                }
            }
            val roof = tags["roof:shape"]?.trim()?.lowercase(Locale.US).orEmpty().ifBlank { "flat" }
            out.add(
                Building(
                    id = "$type/$id",
                    footprint = ring,
                    levels = levels,
                    heightM = heightM.coerceIn(2.0, 400.0),
                    heightSource = source,
                    roofShape = roof,
                    kind = buildingTag,
                    name = tags["name"].orEmpty().trim(),
                    baseElevM = null,
                    distanceM = dist,
                    centre = centre,
                    areaM2 = area.toDouble(),
                ),
            )
        }
        out.sortBy { it.distanceM }
        val kept = if (out.size > MAX_BUILDINGS) out.subList(0, MAX_BUILDINGS).toList() else out
        val status = if (kept.isEmpty()) {
            "No mapped buildings within $radiusM m"
        } else {
            "${kept.size} buildings within $radiusM m"
        }
        return UrbanState(buildings = kept, centre = observer, radiusM = radiusM, status = status)
    }

    /** Adds Open-Meteo ground elevation to each building in batches of 100 points. */
    private suspend fun addElevation(list: List<Building>, observer: LatLon): List<Building> {
        if (list.isEmpty()) return list
        val heights = ArrayList<Double?>(list.size)
        var i = 0
        while (i < list.size) {
            val batch = list.subList(i, minOf(i + 100, list.size))
            val values = fetchElevation(batch.map { it.centre })
            heights.addAll(values)
            i += 100
        }
        return list.mapIndexed { index, b ->
            b.copy(baseElevM = heights.getOrNull(index))
        }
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
