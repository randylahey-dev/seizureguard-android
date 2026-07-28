package dev.randylahey.seizureguard.detect

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure-Kotlin detection core. No Android imports on purpose — this is unit-tested
 * on the JVM against synthetic accelerometer traces (see SeizureDetectorTest).
 *
 * Input is acceleration in **g**, including gravity, so a phone at rest reads ~1.0.
 * Android's TYPE_ACCELEROMETER reports m/s^2 including gravity, so the sensor layer
 * divides by 9.80665 before calling in.
 *
 * ## Why this differs from the original iOS/watchOS implementation
 *
 * The iOS version derived shaking frequency from the *magnitude* of the
 * acceleration vector. Magnitude is a rectifying operation: an oscillation that
 * swings symmetrically about gravity produces a magnitude peak on both the
 * positive and negative half of every cycle, so a genuine 5 Hz tremor reads as
 * ~10 Hz and falls straight out of the 3-8 Hz tonic-clonic band. Unit tests with
 * synthetic 3-7 Hz traces fire nothing at all against that algorithm.
 *
 * This version instead:
 *   1. estimates gravity with a per-axis low-pass filter (~0.8 Hz corner),
 *   2. subtracts it to get linear acceleration,
 *   3. picks the axis carrying the most energy, and
 *   4. measures amplitude and frequency on that signed axis.
 *
 * No rectification, so the measured frequency is the real one.
 */

enum class DetectionEvent { FALL, SEIZURE }

data class DetectorConfig(
    /** Total-magnitude g-force spike that counts as an impact. */
    val fallImpactG: Float = 3.0f,
    /**
     * RMS linear acceleration (g) below which we call it "not moving". Gravity is
     * already removed, so a phone lying untouched reads ~0.01 and a hand casually
     * holding one reads several tenths.
     */
    val fallStillnessG: Float = 0.15f,
    /** How long after impact we look for stillness. */
    val fallStillnessSeconds: Float = 2.0f,
    /**
     * Ignore this much time right after the impact when judging stillness —
     * otherwise the impact spike itself sits inside the window and its variance
     * masks the stillness that follows.
     */
    val fallSettleSeconds: Float = 0.4f,
    /** Variance floor on the dominant linear axis, in g². */
    val seizureVariance: Float = 1.5f,
    /** Analysis window for the shaking test. */
    val seizureWindowSeconds: Float = 3.0f,
    /** Tonic-clonic band, lower bound. */
    val seizureFreqMinHz: Float = 3.0f,
    /** Tonic-clonic band, upper bound. */
    val seizureFreqMaxHz: Float = 8.0f,
    /** Suppress further detections after one fires. */
    val cooldownSeconds: Float = 60f,
    /**
     * Consecutive qualifying evaluations required before a seizure fires.
     * Evaluations run at ~5 Hz, so 3 means the pattern held for ~0.6s beyond
     * the 3s window. Guards against a single glitchy window.
     */
    val confirmations: Int = 3,
    /**
     * Low-pass coefficient for the gravity estimate. 0.9 at 50 Hz is roughly a
     * 0.8 Hz corner — well below the 3 Hz band floor, so real tremor survives.
     */
    val gravityAlpha: Float = 0.9f,
)

class SeizureDetector(private val cfg: DetectorConfig = DetectorConfig()) {

    private val capacity = 512

    /** Linear (gravity-removed) acceleration per axis. */
    private val lx = FloatArray(capacity)
    private val ly = FloatArray(capacity)
    private val lz = FloatArray(capacity)

    /** Magnitude of linear acceleration — used for the stillness test. */
    private val lmag = FloatArray(capacity)
    private val times = LongArray(capacity)

    private var head = 0
    private var count = 0

    private var gx = 0f
    private var gy = 0f
    private var gz = 0f
    private var gravityPrimed = false

    private var cooldownUntilMs = Long.MIN_VALUE
    private var pendingImpactMs: Long? = null
    private var consecutive = 0
    private var samplesSinceEval = 0

    /** Live values for the on-device calibration screen. */
    var lastMagnitude: Float = 0f; private set
    var lastVariance: Float = 0f; private set
    var lastFrequencyHz: Float = 0f; private set

    fun reset() {
        head = 0; count = 0
        gx = 0f; gy = 0f; gz = 0f; gravityPrimed = false
        cooldownUntilMs = Long.MIN_VALUE
        pendingImpactMs = null
        consecutive = 0
        samplesSinceEval = 0
        lastMagnitude = 0f; lastVariance = 0f; lastFrequencyHz = 0f
    }

    /**
     * Feed one accelerometer sample. Returns an event at most once per cooldown.
     * @param tMs monotonic timestamp in milliseconds.
     */
    fun onSample(rawX: Float, rawY: Float, rawZ: Float, tMs: Long): DetectionEvent? {
        val total = sqrt(rawX * rawX + rawY * rawY + rawZ * rawZ)
        lastMagnitude = total

        // Gravity estimate. Seed it from the first sample so the filter doesn't
        // spend its first second reporting a phantom 1g of linear acceleration.
        if (!gravityPrimed) {
            gx = rawX; gy = rawY; gz = rawZ
            gravityPrimed = true
        } else {
            val a = cfg.gravityAlpha
            gx = a * gx + (1 - a) * rawX
            gy = a * gy + (1 - a) * rawY
            gz = a * gz + (1 - a) * rawZ
        }

        val ax = rawX - gx
        val ay = rawY - gy
        val az = rawZ - gz
        push(ax, ay, az, sqrt(ax * ax + ay * ay + az * az), tMs)

        if (tMs < cooldownUntilMs) return null

        // --- Fall, part 2: impact has landed, is the body now still? ---
        //
        // Note this runs *alongside* the seizure test rather than short-circuiting
        // it. Convulsive shaking easily exceeds the impact threshold, so an
        // early-return here would arm a pending fall on the first violent jerk and
        // suppress seizure analysis for as long as the seizure lasted — the
        // detector would never report the thing it exists to report.
        val impactAt = pendingImpactMs
        if (impactAt != null && tMs - impactAt >= (cfg.fallStillnessSeconds * 1000).toLong()) {
            pendingImpactMs = null
            // Measure only the settled part of the window, after the impact
            // transient has passed.
            val from = impactAt + (cfg.fallSettleSeconds * 1000).toLong()
            val rms = rmsBetween(from, tMs)
            if (rms != null && rms < cfg.fallStillnessG) {
                fire(tMs)
                return DetectionEvent.FALL
            }
        }

        // --- Fall, part 1: arm on an impact spike ---
        if (pendingImpactMs == null && total > cfg.fallImpactG) {
            pendingImpactMs = tMs
        }

        // --- Seizure: sustained rhythmic shaking in the tonic-clonic band ---
        // Evaluate at ~5 Hz rather than per-sample; the window is 3s wide, so
        // per-sample evaluation is wasted CPU on a device that runs this all day.
        if (++samplesSinceEval < 10) return null
        samplesSinceEval = 0

        val analysis = analyse(cfg.seizureWindowSeconds, tMs)
        if (analysis == null) { consecutive = 0; return null }

        val (variance, freq) = analysis
        lastVariance = variance
        lastFrequencyHz = freq

        val qualifies = variance > cfg.seizureVariance &&
                freq >= cfg.seizureFreqMinHz &&
                freq <= cfg.seizureFreqMaxHz

        if (!qualifies) { consecutive = 0; return null }

        if (++consecutive >= cfg.confirmations) {
            consecutive = 0
            fire(tMs)
            return DetectionEvent.SEIZURE
        }
        return null
    }

    private fun fire(tMs: Long) {
        cooldownUntilMs = tMs + (cfg.cooldownSeconds * 1000).toLong()
        pendingImpactMs = null
        consecutive = 0
    }

    private fun push(x: Float, y: Float, z: Float, mag: Float, tMs: Long) {
        lx[head] = x; ly[head] = y; lz[head] = z
        lmag[head] = mag; times[head] = tMs
        head = (head + 1) % capacity
        if (count < capacity) count++
    }

    /** Index into the ring buffer, 0 = oldest retained sample. */
    private fun at(i: Int): Int = (head - count + i + capacity) % capacity

    /** Indices whose timestamps fall in [fromMs, toMs]. */
    private fun rangeBetween(fromMs: Long, toMs: Long): IntRange? {
        if (count < 16) return null
        var start = -1
        var end = -1
        for (i in 0 until count) {
            val t = times[at(i)]
            if (start < 0 && t >= fromMs) start = i
            if (t <= toMs) end = i
        }
        if (start < 0 || end < start) return null
        if (end - start + 1 < 16) return null
        return start..end
    }

    /** RMS of linear-acceleration magnitude over a time range. */
    private fun rmsBetween(fromMs: Long, toMs: Long): Float? {
        val r = rangeBetween(fromMs, toMs) ?: return null
        val n = r.last - r.first + 1
        var acc = 0f
        for (i in r) { val v = lmag[at(i)]; acc += v * v }
        return sqrt(acc / n)
    }

    /**
     * Variance and dominant frequency over the last [seconds].
     *
     * Frequency is measured on whichever axis carries the most energy, using the
     * signed linear-acceleration signal, so a symmetric oscillation is not
     * frequency-doubled the way a magnitude-based measurement would be.
     */
    private fun analyse(seconds: Float, nowMs: Long): Pair<Float, Float>? {
        val from = nowMs - (seconds * 1000).toLong()
        val r = rangeBetween(from, nowMs) ?: return null

        val spanMs = times[at(r.last)] - times[at(r.first)]
        if (spanMs <= 0) return null
        // Require most of the window to actually be present.
        if (spanMs < (seconds * 1000).toLong() * 0.6) return null

        val n = r.last - r.first + 1

        // Per-axis variance; pick the dominant one.
        var sx = 0f; var sy = 0f; var sz = 0f
        for (i in r) { val j = at(i); sx += lx[j]; sy += ly[j]; sz += lz[j] }
        val mx = sx / n; val my = sy / n; val mz = sz / n

        var vx = 0f; var vy = 0f; var vz = 0f
        for (i in r) {
            val j = at(i)
            val dx = lx[j] - mx; vx += dx * dx
            val dy = ly[j] - my; vy += dy * dy
            val dz = lz[j] - mz; vz += dz * dz
        }
        vx /= n; vy /= n; vz /= n

        val axis: FloatArray
        val mean: Float
        val variance: Float
        when {
            vx >= vy && vx >= vz -> { axis = lx; mean = mx; variance = vx }
            vy >= vz -> { axis = ly; mean = my; variance = vy }
            else -> { axis = lz; mean = mz; variance = vz }
        }

        // Mean-crossing count with a deadband proportional to the signal's own
        // amplitude, so sensor noise near the mean can't inflate the frequency.
        val deadband = 0.2f * sqrt(variance)
        var crossings = 0
        var wasAbove: Boolean? = null
        for (i in r) {
            val v = axis[at(i)] - mean
            if (abs(v) < deadband) continue
            val isAbove = v > 0
            if (wasAbove == null) { wasAbove = isAbove; continue }
            if (isAbove != wasAbove) { crossings++; wasAbove = isAbove }
        }

        val durSec = spanMs / 1000f
        val freq = crossings / (2f * durSec)
        return variance to freq
    }
}
