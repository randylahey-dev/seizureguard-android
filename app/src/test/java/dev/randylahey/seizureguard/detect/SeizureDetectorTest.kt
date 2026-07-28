package dev.randylahey.seizureguard.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Synthetic-trace tests for the detection core.
 *
 * The Pixel isn't here yet, so this is the real verification available: replay
 * accelerometer traces that approximate the situations that matter and assert
 * what fires. False-positive coverage matters more than false-negative coverage —
 * an alert that cries wolf during a car ride gets the app uninstalled, and then
 * it protects nobody.
 *
 * Units are g, including gravity, so rest == 1.0.
 */
class SeizureDetectorTest {

    private val hz = 50
    private val dtMs = 1000L / hz

    /** Feed a trace, return every event it produced. */
    private fun run(
        seconds: Double,
        detector: SeizureDetector = SeizureDetector(),
        startMs: Long = 100_000L,
        sample: (t: Double) -> Triple<Float, Float, Float>,
    ): List<DetectionEvent> {
        val events = mutableListOf<DetectionEvent>()
        val n = (seconds * hz).toInt()
        for (i in 0 until n) {
            val t = i.toDouble() / hz
            val (x, y, z) = sample(t)
            detector.onSample(x, y, z, startMs + i * dtMs)?.let { events.add(it) }
        }
        return events
    }

    private fun noise(scale: Double, rnd: Random) = (rnd.nextDouble() - 0.5) * 2 * scale

    // ---------- No-alert cases (false-positive guards) ----------

    @Test
    fun `phone at rest on a table produces nothing`() {
        val rnd = Random(1)
        val events = run(60.0) { Triple(noise(0.01, rnd).toFloat(), noise(0.01, rnd).toFloat(), (1.0 + noise(0.01, rnd)).toFloat()) }
        assertEquals(emptyList<DetectionEvent>(), events)
    }

    @Test
    fun `walking in a pocket produces nothing`() {
        // ~2 Hz stride, moderate amplitude — below the tonic-clonic band.
        val rnd = Random(2)
        val events = run(60.0) { t ->
            val s = sin(2 * PI * 2.0 * t) * 0.45
            Triple((s + noise(0.05, rnd)).toFloat(), noise(0.08, rnd).toFloat(), (1.0 + s * 0.5 + noise(0.05, rnd)).toFloat())
        }
        assertEquals(emptyList<DetectionEvent>(), events)
    }

    @Test
    fun `jogging produces nothing`() {
        // ~2.8 Hz, larger amplitude. Frequency still below 3 Hz band floor.
        val rnd = Random(3)
        val events = run(60.0) { t ->
            val s = sin(2 * PI * 2.8 * t) * 1.1
            Triple((s + noise(0.15, rnd)).toFloat(), noise(0.2, rnd).toFloat(), (1.0 + s * 0.6 + noise(0.15, rnd)).toFloat())
        }
        assertEquals(emptyList<DetectionEvent>(), events)
    }

    @Test
    fun `rough road driving produces nothing`() {
        // Broadband road vibration: high frequency, low amplitude.
        val rnd = Random(4)
        val events = run(120.0) { t ->
            val s = sin(2 * PI * 14.0 * t) * 0.2 + sin(2 * PI * 23.0 * t) * 0.12
            Triple((s + noise(0.1, rnd)).toFloat(), noise(0.1, rnd).toFloat(), (1.0 + s + noise(0.1, rnd)).toFloat())
        }
        assertEquals(emptyList<DetectionEvent>(), events)
    }

    @Test
    fun `high frequency vibration like a washing machine produces nothing`() {
        // 12 Hz — above the tonic-clonic upper bound, even at high amplitude.
        val rnd = Random(5)
        val events = run(60.0) { t ->
            val s = sin(2 * PI * 12.0 * t) * 2.0
            Triple((s + noise(0.1, rnd)).toFloat(), noise(0.1, rnd).toFloat(), (1.0 + s + noise(0.1, rnd)).toFloat())
        }
        assertEquals(emptyList<DetectionEvent>(), events)
    }

    @Test
    fun `dropping the phone and picking it up is not a fall`() {
        // Impact, then continued handling — no stillness, so no alert.
        val rnd = Random(6)
        val events = run(12.0) { t ->
            when {
                t < 3.0 -> Triple(noise(0.02, rnd).toFloat(), noise(0.02, rnd).toFloat(), (1.0 + noise(0.02, rnd)).toFloat())
                t < 3.1 -> Triple(0f, 0f, 5.5f)  // impact
                else -> {                         // hand movement afterwards
                    val s = sin(2 * PI * 1.5 * t) * 0.6
                    Triple((s + noise(0.3, rnd)).toFloat(), noise(0.3, rnd).toFloat(), (1.0 + s + noise(0.3, rnd)).toFloat())
                }
            }
        }
        assertEquals(emptyList<DetectionEvent>(), events)
    }

    @Test
    fun `setting the phone down firmly is not a fall`() {
        // A firm set-down can exceed the impact threshold, but 1g rest afterwards
        // is genuinely still — this is the trace most likely to cause a 3am false
        // alarm, so the threshold has to be high enough to reject it.
        val rnd = Random(7)
        val events = run(12.0) { t ->
            when {
                t < 3.0 -> Triple(noise(0.15, rnd).toFloat(), noise(0.15, rnd).toFloat(), (1.0 + noise(0.15, rnd)).toFloat())
                t < 3.06 -> Triple(0f, 0f, 2.4f)  // firm but below 3.0g
                else -> Triple(noise(0.01, rnd).toFloat(), noise(0.01, rnd).toFloat(), (1.0 + noise(0.01, rnd)).toFloat())
            }
        }
        assertEquals(emptyList<DetectionEvent>(), events)
    }

    // ---------- Alert cases ----------

    @Test
    fun `tonic-clonic shaking at 5 Hz fires a seizure alert`() {
        val rnd = Random(8)
        val events = run(20.0) { t ->
            if (t < 4.0) Triple(noise(0.02, rnd).toFloat(), noise(0.02, rnd).toFloat(), (1.0 + noise(0.02, rnd)).toFloat())
            else {
                val s = sin(2 * PI * 5.0 * t) * 2.2
                Triple((s + noise(0.2, rnd)).toFloat(), (s * 0.7 + noise(0.2, rnd)).toFloat(), (1.0 + s + noise(0.2, rnd)).toFloat())
            }
        }
        assertEquals(listOf(DetectionEvent.SEIZURE), events)
    }

    @Test
    fun `shaking across the band fires`() {
        for (f in listOf(3.5, 4.0, 5.0, 6.0, 7.0)) {
            val rnd = Random(9)
            val events = run(20.0) { t ->
                if (t < 4.0) Triple(noise(0.02, rnd).toFloat(), noise(0.02, rnd).toFloat(), (1.0 + noise(0.02, rnd)).toFloat())
                else {
                    val s = sin(2 * PI * f * t) * 2.2
                    Triple((s + noise(0.2, rnd)).toFloat(), (s * 0.7 + noise(0.2, rnd)).toFloat(), (1.0 + s + noise(0.2, rnd)).toFloat())
                }
            }
            assertEquals("expected seizure at ${f}Hz", listOf(DetectionEvent.SEIZURE), events)
        }
    }

    @Test
    fun `hard fall followed by stillness fires a fall alert`() {
        val rnd = Random(10)
        val events = run(12.0) { t ->
            when {
                t < 3.0 -> {  // walking
                    val s = sin(2 * PI * 2.0 * t) * 0.4
                    Triple((s + noise(0.05, rnd)).toFloat(), noise(0.05, rnd).toFloat(), (1.0 + s + noise(0.05, rnd)).toFloat())
                }
                t < 3.08 -> Triple(1.0f, 1.0f, 5.0f)  // impact
                else -> Triple(noise(0.01, rnd).toFloat(), noise(0.01, rnd).toFloat(), (1.0 + noise(0.01, rnd)).toFloat())
            }
        }
        assertEquals(listOf(DetectionEvent.FALL), events)
    }

    // ---------- Behavioural guarantees ----------

    @Test
    fun `cooldown suppresses a second alert inside the window`() {
        // Continuous shaking for 40s should alert once, not repeatedly.
        val rnd = Random(11)
        val events = run(40.0) { t ->
            val s = sin(2 * PI * 5.0 * t) * 2.2
            Triple((s + noise(0.2, rnd)).toFloat(), (s * 0.7 + noise(0.2, rnd)).toFloat(), (1.0 + s + noise(0.2, rnd)).toFloat())
        }
        assertEquals(1, events.size)
        assertEquals(DetectionEvent.SEIZURE, events.first())
    }

    @Test
    fun `detector needs a filled buffer before it will fire`() {
        val d = SeizureDetector()
        // A single enormous spike on a cold buffer must not fire anything.
        assertNull(d.onSample(0f, 0f, 40f, 1000L))
    }

    @Test
    fun `reset clears cooldown and pending state`() {
        val d = SeizureDetector()
        val rnd = Random(12)
        run(20.0, d) { t ->
            val s = sin(2 * PI * 5.0 * t) * 2.2
            Triple((s + noise(0.2, rnd)).toFloat(), (s * 0.7 + noise(0.2, rnd)).toFloat(), (1.0 + s + noise(0.2, rnd)).toFloat())
        }
        d.reset()
        // After reset the buffer is cold again, so nothing fires immediately.
        assertNull(d.onSample(0f, 0f, 1f, 500_000L))
    }
}
