package dev.skyward.rf.sky

import dev.skyward.rf.core.CyberAttackView
import dev.skyward.rf.core.FeedStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Live cyber attack events from Check Point's public threat map feed.
 *
 * The event stream is the same one the public map at https://threatmap.checkpoint.com/ reads.
 * It is a server-sent event stream of `attack` records, each with a source and a destination
 * latitude and longitude; events are kept briefly so the map can animate an arc from one place
 * to the other. No key is used. The endpoint is not a documented product API, so a failure here
 * leaves the rest of the map alone and the layer shows why it is empty.
 */
class CyberThreatSource {

    companion object {
        const val FEED_URL = "https://threatmap-api.checkpoint.com/ThreatMap/api/feed"

        /** How long an attack stays on screen, so arcs keep shooting across. */
        const val TTL_MS = 4_000L

        /** Most attacks held at once, so a burst cannot bury the map. */
        const val MAX_EVENTS = 80

        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * Parses one `attack` event's JSON. Null when the event has no usable pair of points:
         * an event without a source or destination cannot be drawn as an arc.
         */
        internal fun parseAttack(
            data: String,
            id: String = "0",
            at: Long = 0L,
        ): CyberAttackView? {
            val o = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return null
            fun num(key: String): Double? = (o[key] as? JsonPrimitive)?.let { p ->
                p.doubleOrNull ?: p.intOrNull?.toDouble()
            }
            fun str(key: String): String = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

            val sLat = num("s_la") ?: return null
            val sLon = num("s_lo") ?: return null
            val dLat = num("d_la") ?: return null
            val dLon = num("d_lo") ?: return null
            if (!sLat.isFinite() || !sLon.isFinite() || !dLat.isFinite() || !dLon.isFinite()) return null
            if (sLat !in -90.0..90.0 || dLat !in -90.0..90.0) return null
            if (sLon !in -180.0..180.0 || dLon !in -180.0..180.0) return null

            val count = (o["a_c"] as? JsonPrimitive)?.let { p ->
                p.intOrNull ?: p.doubleOrNull?.toInt()
            } ?: 1
            return CyberAttackView(
                id = id,
                at = at,
                kind = str("a_t").ifBlank { "attack" },
                name = str("a_n").ifBlank { "Cyber attack" },
                srcCountry = str("s_co"),
                dstCountry = str("d_co"),
                srcLat = sLat,
                srcLon = sLon,
                dstLat = dLat,
                dstLon = dLon,
                count = count.coerceAtLeast(1),
            )
        }
    }

    /**
     * The stream's own HTTP client. A server-sent event stream is one long read, so call and
     * read timeouts are off: a shared client with a 25-second call timeout cut the feed every
     * 25 seconds and forced a reconnect. Only the connect step has a limit.
     */
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val _attacks = MutableStateFlow<List<CyberAttackView>>(emptyList())
    val attacks: StateFlow<List<CyberAttackView>> = _attacks

    private val _status = MutableStateFlow(FeedStatus(null, "idle", 0L, 0))
    val status: StateFlow<FeedStatus> = _status

    private val seq = AtomicLong(0)
    private var job: Job? = null

    @Volatile
    private var conn: Call? = null

    /**
     * Starts the stream once. [wanted] is read continuously: when the layer is switched off or
     * the phone goes offline the open connection is cancelled and the table is cleared.
     */
    fun start(scope: CoroutineScope, wanted: () -> Boolean) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            val watcher = launch(Dispatchers.IO) {
                while (isActive) {
                    if (!wanted()) conn?.cancel()
                    delay(500L)
                }
            }
            try {
                while (isActive) {
                    if (!wanted()) {
                        conn?.cancel()
                        conn = null
                        if (_attacks.value.isNotEmpty()) _attacks.value = emptyList()
                        _status.value = FeedStatus(false, "cyber layer off", System.currentTimeMillis(), 0)
                        delay(1_000L)
                        continue
                    }
                    val call = http.newCall(
                        Request.Builder()
                            .url(FEED_URL)
                            .header("Accept", "text/event-stream")
                            .build(),
                    )
                    conn = call
                    try {
                        call.execute().use { resp ->
                            val body = resp.body
                            if (!resp.isSuccessful || body == null) {
                                _status.value = FeedStatus(
                                    false,
                                    "cyber feed HTTP ${resp.code}",
                                    System.currentTimeMillis(),
                                    _attacks.value.size,
                                )
                            } else {
                                _status.value = FeedStatus(
                                    true,
                                    "Check Point live feed",
                                    System.currentTimeMillis(),
                                    _attacks.value.size,
                                )
                                read(body.byteStream().bufferedReader(), wanted)
                            }
                        }
                    } catch (t: Throwable) {
                        if (wanted()) {
                            _status.value = FeedStatus(
                                false,
                                t.message ?: "cyber feed error",
                                System.currentTimeMillis(),
                                _attacks.value.size,
                            )
                        }
                    } finally {
                        if (conn === call) conn = null
                    }
                    if (wanted()) delay(4_000L)
                }
            } finally {
                watcher.cancel()
            }
        }
    }

    private fun read(reader: BufferedReader, wanted: () -> Boolean) {
        var event = ""
        val data = StringBuilder()
        while (wanted()) {
            val line = reader.readLine() ?: break
            when {
                line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                line.startsWith("data:") -> data.append(line.removePrefix("data:").trim())
                line.isBlank() -> {
                    if (data.isNotEmpty()) {
                        val payload = data.toString()
                        data.clear()
                        if (event == "attack" || event.isEmpty()) add(payload)
                        event = ""
                    }
                }
            }
        }
    }

    private fun add(data: String) {
        val now = System.currentTimeMillis()
        val hit = parseAttack(
            data,
            id = "cyber-$now-${seq.incrementAndGet()}",
            at = now,
        ) ?: return
        val next = (prune(now) + hit).takeLast(MAX_EVENTS)
        _attacks.value = next
        _status.value = _status.value.copy(ok = true, at = now, count = next.size)
    }

    /** Drops attacks older than [TTL_MS]; publishes a new list when anything left. */
    fun prune(now: Long = System.currentTimeMillis()): List<CyberAttackView> {
        val cur = _attacks.value
        if (cur.isEmpty()) return cur
        val kept = cur.filter { now - it.at <= TTL_MS }
        if (kept.size != cur.size) {
            _attacks.value = kept
            _status.value = _status.value.copy(count = kept.size, at = now)
        }
        return kept
    }

    fun stop() {
        job?.cancel()
        job = null
        conn?.cancel()
        conn = null
        _attacks.value = emptyList()
        _status.value = FeedStatus(false, "stopped", System.currentTimeMillis(), 0)
    }
}

/**
 * Point at fraction [f] (0..1) along the shortest great-circle path between two places.
 *
 * Spherical interpolation keeps an arc on the globe a real route between the two countries
 * instead of a straight line across Mercator space. The endpoints are returned exactly; two
 * identical points stay where they are.
 */
fun greatCirclePoint(
    lat1: Double,
    lon1: Double,
    lat2: Double,
    lon2: Double,
    f: Double,
): Pair<Double, Double> {
    if (f <= 0.0) return lat1 to lon1
    if (f >= 1.0) return lat2 to lon2
    val p1 = Math.toRadians(lat1)
    val l1 = Math.toRadians(lon1)
    val p2 = Math.toRadians(lat2)
    val l2 = Math.toRadians(lon2)
    val x1 = cos(p1) * cos(l1)
    val y1 = cos(p1) * sin(l1)
    val z1 = sin(p1)
    val x2 = cos(p2) * cos(l2)
    val y2 = cos(p2) * sin(l2)
    val z2 = sin(p2)
    val dot = (x1 * x2 + y1 * y2 + z1 * z2).coerceIn(-1.0, 1.0)
    val omega = acos(dot)
    if (omega < 1e-9) return lat1 to lon1
    val sinOmega = sin(omega)
    val a = sin((1.0 - f) * omega) / sinOmega
    val b = sin(f * omega) / sinOmega
    val x = a * x1 + b * x2
    val y = a * y1 + b * y2
    val z = a * z1 + b * z2
    val lat = Math.toDegrees(atan2(z, sqrt(x * x + y * y)))
    val lon = Math.toDegrees(atan2(y, x))
    return lat to lon
}
