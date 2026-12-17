package com.pendulum.algo.dsp

import com.pendulum.algo.model.GapKind
import com.pendulum.algo.model.SimpleBlock
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.sin

class TimelineTest {

    private val fs = 50.0
    private val stepNs = (1e9 / fs).toLong()

    /** Block of [n] samples at [fsBlock], starting at [tStartNs]. */
    private fun block(tStartNs: Long, n: Int, fsBlock: Double = fs, value: (Long) -> Float = { 0f }): SimpleBlock {
        val spanNs = Math.round((n - 1) * 1e9 / fsBlock)
        val x = FloatArray(n); val y = FloatArray(n); val z = FloatArray(n)
        for (i in 0 until n) {
            val t = tStartNs + Math.round(i * spanNs.toDouble() / (n - 1))
            x[i] = value(t)
            y[i] = 0f
            z[i] = 1f
        }
        return SimpleBlock(tStartNs, tStartNs + spanNs, 0, x, y, z)
    }

    @Test
    fun `gaps are classified as MICRO BLIND and SEGMENT_BREAK and cut the segments`() {
        val blocks = ArrayList<SimpleBlock>()
        var t = 1_000_000_000L
        fun add(count: Int) {
            repeat(count) {
                val b = block(t, 100)
                blocks.add(b)
                t = b.tLastNs + stepNs
            }
        }
        add(5)
        t += 60_000_000L // micro: 0.06 s of excess
        add(5)
        t += 500_000_000L // blind: 0.5 s
        add(5)
        t += 3_000_000_000L // break: 3 s
        add(5)

        val tl = TimelineBuilder.build(blocks, fs)

        assertThat(tl.gaps.map { it.kind }).containsExactly(
            GapKind.MICRO, GapKind.BLIND, GapKind.SEGMENT_BREAK,
        )
        assertThat(tl.segments).hasSize(2)

        val micro = tl.gaps.first { it.kind == GapKind.MICRO }
        assertThat(micro.durationSec).isCloseTo(0.06, within(1e-3))
        val blind = tl.gaps.first { it.kind == GapKind.BLIND }
        assertThat(blind.durationSec).isCloseTo(0.50, within(1e-3))
        // 0.5 s at 50 Hz: 25 missing samples, give or take one depending on the grid alignment.
        assertThat(blind.toIdx - blind.fromIdx).isBetween(24, 26)

        // The micro gap is interpolated silently, the blind gap is not.
        for (i in micro.fromIdx until micro.toIdx) assertThat(tl.signal.z[i]).isNotNaN()
        for (i in blind.fromIdx until blind.toIdx) assertThat(tl.signal.z[i]).isNaN()

        // Blind zone widened by settleSec = 2 s on each side (100 samples).
        val zone = tl.blindZones.first { it.fromIdx <= blind.fromIdx && it.toIdx >= blind.toIdx }
        assertThat(blind.fromIdx - zone.fromIdx).isGreaterThanOrEqualTo(100)
        assertThat(zone.toIdx - blind.toIdx).isGreaterThanOrEqualTo(100)
    }

    @Test
    fun `the warmupSec of each segment are filed into the blind zones`() {
        val blocks = ArrayList<SimpleBlock>()
        var t = 1_000_000_000L
        repeat(10) {
            val b = block(t, 500)
            blocks.add(b)
            t = b.tLastNs + stepNs
        }
        val tl = TimelineBuilder.build(blocks, fs)
        assertThat(tl.segments).hasSize(1)
        val head = tl.blindZones.first()
        assertThat(head.fromIdx).isEqualTo(0)
        assertThat(head.toIdx).isEqualTo(250) // warmupSec = 5.0 s x 50 Hz
        // 100 s recorded, 5 s of warmup excluded.
        assertThat(tl.analysableSec).isCloseTo(95.0, within(0.1))
    }

    @Test
    fun `the resampling of a 52 Hz source stays faithful at 3 Hz`() {
        // §2 step 0 bounds the point-by-point attenuation of a linear interpolation at 3 Hz by
        // (pi f T)^2 / 2, that is at most 1.8 %. We assert the verifiable bound: instantaneous
        // error under 3 %.
        //
        // This comment used to cite "less than 0.2 %" as a claim of the specification, and
        // proposed to rescue it by reading it as an *envelope-average* attenuation. Both are
        // void: the specification withdrew that figure on 2026-07-31, and the correction box
        // refutes the averaging loophole by name, which comes out at ~1.1 %.
        val fsSrc = 52.0
        val t0 = 1_000_000_000L
        val f = 3.0
        val blocks = ArrayList<SimpleBlock>()
        var t = t0
        repeat(10) {
            val b = block(t, 208, fsSrc) { ts ->
                sin(2 * PI * f * (ts - t0) / 1e9).toFloat()
            }
            blocks.add(b)
            t = b.tLastNs + Math.round(1e9 / fsSrc)
        }
        val tl = TimelineBuilder.build(blocks, fsSrc)
        assertThat(tl.fs.fsSessionHz).isCloseTo(52.0, within(0.05))
        assertThat(tl.signal.fsHz).isEqualTo(50.0)

        var maxErr = 0.0
        for (i in 200 until tl.signal.n - 200) {
            val expected = sin(2 * PI * f * (tl.signal.tNs(i) - t0) / 1e9)
            val got = tl.signal.x[i].toDouble()
            if (!got.isNaN()) maxErr = maxOf(maxErr, kotlin.math.abs(got - expected))
        }
        assertThat(maxErr).isLessThan(0.03)
    }

    @Test
    fun `a watch left on the table is marked off-body`() {
        val blocks = ArrayList<SimpleBlock>()
        var t = 1_000_000_000L
        val rnd = java.util.Random(7)
        // 5 min worn (micro-movements), then 12 min on the table (MEMS noise only).
        repeat(700) { b ->
            val worn = b < 150
            val n = 500
            val x = FloatArray(n); val y = FloatArray(n); val z = FloatArray(n)
            val spanNs = Math.round((n - 1) * 1e9 / fs)
            for (i in 0 until n) {
                val noise = if (worn) 0.03 else 0.001
                x[i] = (rnd.nextGaussian() * noise).toFloat()
                y[i] = (rnd.nextGaussian() * noise).toFloat()
                z[i] = (1.0 + rnd.nextGaussian() * noise).toFloat()
            }
            blocks.add(SimpleBlock(t, t + spanNs, 0, x, y, z))
            t += spanNs + (1e9 / fs).toLong()
        }
        val tl = TimelineBuilder.build(blocks, fs)
        assertThat(tl.offBody).isNotEmpty()
        val offSec = tl.offBody.sumOf { it.length } / fs
        assertThat(offSec).isGreaterThan(600.0)
        // The off-body time is removed from the denominator.
        assertThat(tl.analysableSec).isLessThan(tl.signal.n / fs - 600.0)
    }

    /**
     * Audit finding S2. A leg asleep that holds still to within 0.3 degree — slow drift, sensor
     * noise, nothing else — has a standard deviation of about 2 mg over 60 s: under the old 5 mg
     * criterion, twenty minutes of it were classified off-body, removed from the denominator and
     * made "unknown" for the sleep mask. The drift is what tells it from a table, and the drift is
     * what the criterion now reads.
     */
    @Test
    fun `a worn leg holding still is not taken for a watch on the table`() {
        val blocks = stillLegBlocks(minutes = 20, wanderDeg = 0.3, noiseG = 0.001, seed = 11)
        val tl = TimelineBuilder.build(blocks, fs)
        assertThat(tl.offBody).isEmpty()
    }

    /**
     * The other side of the same criterion: a case at rest whose noise sits close to the format's
     * quantisation step (0.6 mg against 1/2048 g = 0.49 mg) must still read as off-body. Pure
     * noise, whatever its level, has the same deviation over 60 s as over 1 s.
     */
    @Test
    fun `a watch on the table is off-body even when its noise is near one quantisation step`() {
        val blocks = stillLegBlocks(minutes = 15, wanderDeg = 0.0, noiseG = 0.0006, seed = 12, quantise = true)
        val tl = TimelineBuilder.build(blocks, fs)
        val offSec = tl.offBody.sumOf { it.length } / fs
        assertThat(offSec).isGreaterThan(600.0)
    }

    /**
     * [minutes] of a resting segment tilted by an Ornstein-Uhlenbeck drift of [wanderDeg] RMS
     * (time constant 120 s, the generator's), plus white noise of [noiseG] per axis.
     */
    private fun stillLegBlocks(
        minutes: Int,
        wanderDeg: Double,
        noiseG: Double,
        seed: Long,
        quantise: Boolean = false,
    ): List<SimpleBlock> {
        val rnd = java.util.Random(seed)
        val n = 500
        val spanNs = Math.round((n - 1) * 1e9 / fs)
        val rho = kotlin.math.exp(-1.0 / (fs * 120.0))
        val innov = Math.toRadians(wanderDeg) * kotlin.math.sqrt(1.0 - rho * rho)
        val lsb = 1.0 / 2048.0
        fun q(v: Double) = if (quantise) Math.round(v / lsb) * lsb else v
        var theta = 0.0
        var t = 1_000_000_000L
        val out = ArrayList<SimpleBlock>()
        repeat(minutes * 6) {
            val x = FloatArray(n); val y = FloatArray(n); val z = FloatArray(n)
            for (i in 0 until n) {
                theta = rho * theta + innov * rnd.nextGaussian()
                x[i] = q(kotlin.math.sin(theta) + rnd.nextGaussian() * noiseG).toFloat()
                y[i] = q(rnd.nextGaussian() * noiseG).toFloat()
                z[i] = q(kotlin.math.cos(theta) + rnd.nextGaussian() * noiseG).toFloat()
            }
            out.add(SimpleBlock(t, t + spanNs, 0, x, y, z))
            t += spanNs + (1e9 / fs).toLong()
        }
        return out
    }
}
