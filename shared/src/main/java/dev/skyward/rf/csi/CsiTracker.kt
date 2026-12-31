package dev.skyward.rf.csi

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Rolling per-transmitter CSI state: motion, presence, Doppler, time of flight and angle.
 *
 * A board sends one summary per received packet; this keeps the last few per transmitter and
 * turns them into one link state the UI can read. Motion is a high recent amplitude variance
 * (the Fresnel zone between the access point and the board is disturbed) or a Doppler shift.
 */
class CsiTracker {

    data class Link(
        val bssid: String,
        val channel: Int,
        val rssi: Int,
        /** Temporal amplitude variance across the recent frames (0-255 amplitude scale). */
        val variance: Float,
        val dopplerHz: Float,
        val motion: Boolean,
        /** 0..1: how strong the motion or presence signal is. */
        val presence: Float,
        /** One-way path length from the phase slope, in metres; null when not estimable. */
        val tofMeters: Float?,
        /** Angle of arrival in degrees when a multi-antenna or multi-node feed is present. */
        val aoaDeg: Float?,
        val frames: Int,
        val lastSeenMs: Long,
    )

    companion object {
        const val HISTORY = 24
        const val STALE_MS = 30_000L
        /** Temporal amplitude variance above which the link is called disturbed. */
        const val MOTION_VARIANCE = 16.0
        const val MOTION_DOPPLER_HZ = 8.0
    }

    private val history = HashMap<String, ArrayDeque<CsiFrame>>()

    private val _links = MutableStateFlow<List<Link>>(emptyList())
    val links: StateFlow<List<Link>> = _links

    /** Takes a batch of frames from one board poll. */
    @Synchronized
    fun ingest(frames: List<CsiFrame>, now: Long = System.currentTimeMillis()) {
        for (f in frames) {
            if (f.bssid.isBlank()) continue
            val list = history.getOrPut(f.bssid) { ArrayDeque() }
            list.addLast(f.copy(atMs = now))
            while (list.size > HISTORY) list.removeFirst()
        }
        prune(now)
        recompute(now)
    }

    /** Drops transmitters that have not been heard recently. */
    @Synchronized
    fun prune(now: Long = System.currentTimeMillis()) {
        val it = history.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val last = e.value.lastOrNull()?.atMs ?: 0L
            if (now - last > STALE_MS) it.remove()
        }
    }

    @Synchronized
    fun clear() {
        history.clear()
        _links.value = emptyList()
    }

    @Synchronized
    private fun recompute(now: Long) {
        val out = ArrayList<Link>(history.size)
        for ((bssid, list) in history) {
            val frames = list.toList()
            if (frames.isEmpty()) continue
            val latest = frames.last()
            val amps = frames.map { it.amplitudes }
            val temporal = CsiSignal.temporalVariance(amps)
            val spatial = frames.map { CsiSignal.amplitudeVariance(it.amplitudes) }.average()
            val variance = maxOf(temporal, spatial * 0.05)
            val doppler = latest.dopplerHz
            val motion = variance >= MOTION_VARIANCE || abs(doppler) >= MOTION_DOPPLER_HZ
            val presence = (sqrt(variance) / 16.0 + abs(doppler) / 40.0)
                .coerceIn(0.0, 1.0).toFloat()

            val tof = runCatching { CsiSignal.tofMeters(frames.last().phases) }.getOrNull()
                ?.takeIf { it.isFinite() && it in 0.0..500.0 }?.toFloat()

            // AoA needs at least two antennas or two synchronized boards (different antenna ids).
            val antennas = frames.groupBy { it.antenna }
            val aoa = if (antennas.size >= 2) {
                val ordered = antennas.keys.sorted().mapNotNull { key ->
                    antennas[key]?.lastOrNull()
                }
                val minSub = ordered.minOfOrNull { it.subcarriers } ?: 0
                // One snapshot per subcarrier: the vector across antennas at that subcarrier.
                val snaps = (0 until minSub).map { k ->
                    Array(ordered.size) { a ->
                        val f = ordered[a]
                        val amp = f.amplitudes[k].toDouble()
                        val ph = f.phases[k].toDouble()
                        CsiComplex(amp * kotlin.math.cos(ph), amp * kotlin.math.sin(ph))
                    }
                }
                runCatching { CsiSignal.espritAoaDeg(snaps) }.getOrNull()?.toFloat()
            } else {
                null
            }

            out.add(
                Link(
                    bssid = bssid,
                    channel = latest.channel,
                    rssi = latest.rssi,
                    variance = variance.toFloat(),
                    dopplerHz = doppler,
                    motion = motion,
                    presence = presence,
                    tofMeters = tof,
                    aoaDeg = aoa,
                    frames = list.size,
                    lastSeenMs = latest.atMs,
                ),
            )
        }
        out.sortWith(compareByDescending<Link> { it.motion }.thenByDescending { it.presence })
        _links.value = out
    }
}
