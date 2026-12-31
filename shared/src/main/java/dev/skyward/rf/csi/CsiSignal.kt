package dev.skyward.rf.csi

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Small complex number for the subspace angle estimator. */
data class CsiComplex(val re: Double, val im: Double) {
    operator fun plus(o: CsiComplex) = CsiComplex(re + o.re, im + o.im)
    operator fun minus(o: CsiComplex) = CsiComplex(re - o.re, im - o.im)
    operator fun times(o: CsiComplex) = CsiComplex(re * o.re - im * o.im, re * o.im + im * o.re)
    operator fun times(k: Double) = CsiComplex(re * k, im * k)
    fun conj() = CsiComplex(re, -im)
    fun abs2(): Double = re * re + im * im
    fun abs(): Double = sqrt(abs2())
}

/**
 * Signal processing for CSI frames, with no Android dependency.
 *
 * Raw subcarrier phase carries the transmitter's carrier frequency offset (CFO) and the
 * receiver's sampling time offset (STO), which add a constant phase and a constant slope across
 * subcarriers. Unwrapping removes the 2-pi jumps, and a least-squares line fit removes both
 * offsets. What remains is the phase shape caused by the channel itself.
 */
object CsiSignal {

    const val SPEED_OF_LIGHT = 299_792_458.0
    /** 802.11n/ac 20 MHz channel: 64 subcarriers over 20 MHz = 312.5 kHz spacing. */
    const val SUB_CARRIER_HZ = 312_500.0
    /** Half a wavelength at 2.4 GHz: the usual spacing of a small antenna array. */
    const val ANTENNA_SPACING_M = 0.0612
    const val DEFAULT_FREQ_MHZ = 2412.0

    /** Unwraps phase so consecutive differences never jump by more than pi. */
    fun unwrapPhase(phases: FloatArray): DoubleArray {
        if (phases.isEmpty()) return DoubleArray(0)
        val out = DoubleArray(phases.size)
        out[0] = phases[0].toDouble()
        for (i in 1 until phases.size) {
            var d = phases[i].toDouble() - phases[i - 1].toDouble()
            while (d > PI) d -= 2.0 * PI
            while (d < -PI) d += 2.0 * PI
            out[i] = out[i - 1] + d
        }
        return out
    }

    /** Least-squares line y = a + b*x over x = 0..n-1. Returns (intercept, slope). */
    fun lineFit(values: DoubleArray): Pair<Double, Double> {
        val n = values.size
        if (n < 2) return (values.firstOrNull() ?: 0.0) to 0.0
        var sx = 0.0
        var sy = 0.0
        var sxx = 0.0
        var sxy = 0.0
        for (i in 0 until n) {
            val x = i.toDouble()
            sx += x
            sy += values[i]
            sxx += x * x
            sxy += x * values[i]
        }
        val denom = n * sxx - sx * sx
        if (abs(denom) < 1e-12) return (sy / n) to 0.0
        val slope = (n * sxy - sx * sy) / denom
        val intercept = (sy - slope * sx) / n
        return intercept to slope
    }

    /**
     * Phase sanitization: unwrap, remove the best-fit straight line (CFO and STO), and return
     * the residual phase per subcarrier.
     */
    fun sanitizePhase(phases: FloatArray): FloatArray {
        val u = unwrapPhase(phases)
        if (u.size < 2) return FloatArray(u.size) { u[it].toFloat() }
        val (a, b) = lineFit(u)
        return FloatArray(u.size) { i -> (u[i] - (a + b * i)).toFloat() }
    }

    /**
     * Time of flight from the raw phase slope across subcarriers.
     *
     * A delay tau adds -2*pi*df*tau radians per subcarrier, so tau = -slope / (2*pi*df).
     * Returns nanoseconds.
     */
    fun tofNs(phases: FloatArray, spacingHz: Double = SUB_CARRIER_HZ): Double {
        if (phases.size < 2) return 0.0
        val u = unwrapPhase(phases)
        val slope = lineFit(u).second
        return -slope / (2.0 * PI * spacingHz) * 1e9
    }

    /** One-way path length in metres from the phase slope. */
    fun tofMeters(phases: FloatArray, spacingHz: Double = SUB_CARRIER_HZ): Double =
        abs(tofNs(phases, spacingHz)) * 1e-9 * SPEED_OF_LIGHT

    /** Variance of a frame's subcarrier amplitudes. */
    fun amplitudeVariance(amps: FloatArray): Double {
        if (amps.isEmpty()) return 0.0
        var sum = 0.0
        var sum2 = 0.0
        for (a in amps) {
            sum += a
            sum2 += a.toDouble() * a
        }
        val mean = sum / amps.size
        return (sum2 / amps.size - mean * mean).coerceAtLeast(0.0)
    }

    /** Amplitude variance of a transmitter across frames, averaged over subcarriers. */
    fun temporalVariance(frames: List<FloatArray>): Double {
        if (frames.size < 2) return 0.0
        val sub = frames.minOf { it.size }
        if (sub == 0) return 0.0
        var total = 0.0
        for (k in 0 until sub) {
            var sum = 0.0
            var sum2 = 0.0
            for (f in frames) {
                val v = f[k].toDouble()
                sum += v
                sum2 += v * v
            }
            val mean = sum / frames.size
            total += (sum2 / frames.size - mean * mean).coerceAtLeast(0.0)
        }
        return total / sub
    }

    /** Doppler in Hz from the mean phase rotation between two frames. */
    fun temporalDoppler(prevPhases: FloatArray, curPhases: FloatArray, dtS: Double): Double {
        if (dtS <= 1e-4) return 0.0
        val n = minOf(prevPhases.size, curPhases.size)
        if (n == 0) return 0.0
        var sum = 0.0
        for (i in 0 until n) {
            var d = curPhases[i].toDouble() - prevPhases[i].toDouble()
            while (d > PI) d -= 2.0 * PI
            while (d < -PI) d += 2.0 * PI
            sum += d
        }
        return sum / n / (2.0 * PI * dtS)
    }

    /** Complex CSI per subcarrier: amplitude * exp(j * phase). */
    fun frameComplex(frame: CsiFrame): Array<CsiComplex> {
        val n = frame.subcarriers
        return Array(n) { i ->
            val a = frame.amplitudes[i].toDouble()
            val p = frame.phases[i].toDouble()
            CsiComplex(a * cos(p), a * sin(p))
        }
    }

    /**
     * Angle of arrival by ESPRIT on a uniform linear array.
     *
     * Each entry of [snapshots] is one array snapshot: a complex CSI vector across the
     * antennas. The covariance matrix is R = mean(x x^H); its dominant eigenvector spans the
     * signal subspace. The rotational invariance of that subspace gives the phase step between
     * adjacent antennas, and the bearing follows from asin(phaseStep * lambda / (2*pi*d)).
     *
     * Returns degrees in -90..90, or null when the snapshots are too few or the phase step is
     * outside the visible range. A single-antenna board has no angle to give.
     */
    fun espritAoaDeg(
        snapshots: List<Array<CsiComplex>>,
        spacingM: Double = ANTENNA_SPACING_M,
        freqMhz: Double = DEFAULT_FREQ_MHZ,
    ): Double? {
        if (snapshots.size < 1) return null
        val m = snapshots.minOf { it.size }
        if (m < 2 || spacingM <= 0.0 || freqMhz <= 0.0) return null
        val use = snapshots.filter { it.size >= m }
        // Covariance R[i][j] = mean(x_i * conj(x_j)).
        val r = Array(m) { Array(m) { CsiComplex(0.0, 0.0) } }
        for (snap in use) {
            for (i in 0 until m) {
                for (j in 0 until m) {
                    r[i][j] = r[i][j] + snap[i] * snap[j].conj()
                }
            }
        }
        val k = use.size.toDouble()
        for (i in 0 until m) for (j in 0 until m) r[i][j] = r[i][j] * (1.0 / k)

        // Power iteration: the dominant eigenvector of the Hermitian covariance.
        var v = Array(m) { i -> CsiComplex(if (i == 0) 1.0 else 0.0, 0.0) }
        repeat(64) {
            val w = Array(m) { CsiComplex(0.0, 0.0) }
            for (i in 0 until m) {
                var acc = CsiComplex(0.0, 0.0)
                for (j in 0 until m) acc = acc + r[i][j] * v[j]
                w[i] = acc
            }
            var norm = 0.0
            for (x in w) norm += x.abs2()
            norm = sqrt(norm)
            if (norm < 1e-12) return null
            for (i in 0 until m) v[i] = w[i] * (1.0 / norm)
        }

        // Least-squares ESPRIT: psi = (Us1^H Us2) / (Us1^H Us1).
        var num = CsiComplex(0.0, 0.0)
        var den = 0.0
        for (i in 0 until m - 1) {
            num = num + v[i].conj() * v[i + 1]
            den += v[i].abs2()
        }
        if (den < 1e-12) return null
        val psi = num * (1.0 / den)
        if (psi.abs2() < 1e-12) return null
        val phaseStep = atan2(psi.im, psi.re)
        val lambda = SPEED_OF_LIGHT / (freqMhz * 1e6)
        val u = phaseStep * lambda / (2.0 * PI * spacingM)
        if (abs(u) > 1.0) return null
        return Math.toDegrees(asin(u))
    }
}
