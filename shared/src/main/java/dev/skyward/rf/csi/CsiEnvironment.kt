package dev.skyward.rf.csi

/**
 * Local RF environment view built from CSI links.
 *
 * Each link gives a range from time of flight when the board can estimate it. When it cannot,
 * range is estimated from RSSI with a 20 dBm transmitter and a 2.7 indoor path-loss exponent.
 * A bearing is present only when the board has two or more antenna feeds (ESPRIT angle of
 * arrival). Without a bearing the link is a range ring, not a point.
 */
object CsiEnvironment {

    const val TX_DBM = 20.0
    const val LOSS_AT_1M_DB = 40.0
    const val PATH_LOSS_EXPONENT = 2.7
    const val MAX_RANGE_M = 120f

    data class Echo(
        val bssid: String,
        val channel: Int,
        val rssi: Int,
        /** ToF path length when available, otherwise the RSSI range estimate, capped. */
        val rangeM: Float,
        /** True when [rangeM] came from time of flight, false when it is an RSSI estimate. */
        val fromTof: Boolean,
        /** Angle of arrival in degrees relative to the antenna array, or null. */
        val bearingDeg: Float?,
        val variance: Float,
        val motion: Boolean,
        val presence: Float,
    )

    /** Rough distance in metres from RSSI, using a 20 dBm source and indoor path loss. */
    fun estimateRangeM(
        rssi: Int,
        txDbm: Double = TX_DBM,
        exponent: Double = PATH_LOSS_EXPONENT,
    ): Float {
        val e = exponent.coerceAtLeast(1.0)
        val d = Math.pow(10.0, (txDbm - LOSS_AT_1M_DB - rssi) / (10.0 * e))
        return d.coerceIn(0.5, MAX_RANGE_M.toDouble()).toFloat()
    }

    /** Turns tracker links into map echoes. Keeps the tracker order. */
    fun echoes(links: List<CsiTracker.Link>): List<Echo> = links.map { link ->
        val tof = link.tofMeters?.takeIf { it.isFinite() && it >= 0.5f }
        val range = (tof ?: estimateRangeM(link.rssi)).coerceIn(0.5f, MAX_RANGE_M)
        Echo(
            bssid = link.bssid,
            channel = link.channel,
            rssi = link.rssi,
            rangeM = range,
            fromTof = tof != null,
            bearingDeg = link.aoaDeg?.takeIf { it.isFinite() },
            variance = link.variance,
            motion = link.motion,
            presence = link.presence,
        )
    }
}
