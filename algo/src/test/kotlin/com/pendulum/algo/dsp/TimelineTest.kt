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

    /**
     * Two stretches 3 days apart. Before the split was implemented, the grid covered the gap:
     * n ≈ 13 M samples per axis, and every later stage allocated as much again — an OOM on a
     * phone. The grid must stop at the gap.
     */
    @Test
    fun `a gap of 3 days does not lay a grid over the gap`() {
        val blocks = ArrayList<SimpleBlock>()
        var t = 1_000_000_000L
        repeat(5) { blocks.add(block(t, 100).also { b -> t = b.tLastNs + stepNs }) }
        t += 3L * 24 * 3600 * 1_000_000_000L
        repeat(5) { blocks.add(block(t, 100).also { b -> t = b.tLastNs + stepNs }) }

        val tl = TimelineBuilder.build(blocks, fs)

        // 5 blocks of 100 samples, back to back: 500 grid points, give or take the last one.
        assertThat(tl.signal.n).isBetween(499, 501)
        assertThat(tl.segments).hasSize(1)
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
     * Audit finding R1. The watch's off-body sensor is built for the wrist and most likely reads
     * "not worn" all night at the ankle (`docs/04-architecture.md`). A night whose every block
     * carries `FLAG_OFF_BODY`, but whose signal moves, must keep all of its analysable time: the
     * flag is logged, never acted upon.
     */
    @Test
    fun `the hardware off-body flag alone removes no analysable time`() {
        val blocks = ArrayList<SimpleBlock>()
        var t = 1_000_000_000L
        val rnd = java.util.Random(5)
        repeat(150) {
            val n = 500
            val x = FloatArray(n); val y = FloatArray(n); val z = FloatArray(n)
            val spanNs = Math.round((n - 1) * 1e9 / fs)
            for (i in 0 until n) {
                x[i] = (rnd.nextGaussian() * 0.03).toFloat()
                y[i] = (rnd.nextGaussian() * 0.03).toFloat()
                z[i] = (1.0 + rnd.nextGaussian() * 0.03).toFloat()
            }
            blocks.add(SimpleBlock(t, t + spanNs, BlockFlags.OFF_BODY, x, y, z))
            t += spanNs + (1e9 / fs).toLong()
        }
        val tl = TimelineBuilder.build(blocks, fs)
        assertThat(tl.offBody).isEmpty()
        // 25 min recorded; only the 5 s warm-up of the single segment is set aside.
        assertThat(tl.analysableSec).isGreaterThan(1490.0)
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
     * Audit finding R3. The drift of a sleeping leg has no measured time constant; the generator
     * uses 120 s. A leg drifting as much (0.1 degree RMS) but five times more slowly barely moves
     * within one minute: under the deviation-ratio criterion of the morning of 2026-12-18, each of
     * these four hours was classified off-body from end to end. It now moves by more than one
     * quantisation step between the thirds of a window or from one minute to the next often
     * enough that ten still minutes in a row are rare — rare, not impossible: the first of these
     * hours (seed 13) still holds such a run, 13 min measured on 2026-12-18, which is where the
     * confusion with a table now sits. Pins `offBodyDriftG` from above: at two quantisation steps most of these
     * four hours are off-body again.
     */
    @Test
    fun `a worn leg drifting slowly is rarely taken for a watch on the table`() {
        var offMin = 0.0
        for (seed in 13L..16L) {
            val blocks = stillLegBlocks(minutes = 60, wanderDeg = 0.1, noiseG = 0.001, seed = seed, tauSec = 600.0, quantise = true)
            val tl = TimelineBuilder.build(blocks, fs)
            offMin += tl.offBody.sumOf { it.length } / fs / 60.0
        }
        assertThat(offMin).`as`("minutes off-body out of 240 worn").isLessThanOrEqualTo(30.0)
    }

    /**
     * Audit finding R2. A real table is not the generator's ideal one: it is knocked, it sways,
     * the phone beside the watch buzzes, and the case cools after leaving the ankle. One 20 mg knock
     * of 0.3 s per minute or a 1 mg sway at 0.25 Hz was enough, under the criterion of the morning of
     * 2026-12-18, for the table never to be found. Pins `offBodyDriftG` from below: at half a
     * quantisation step the cooling and the sway break the run.
     */
    @Test
    fun `a watch on a knocked swaying table beside a buzzing phone is still off-body`() {
        val blocks = restingBlocks(minutes = 15, noiseG = 0.001, seed = 14)
        val tl = TimelineBuilder.build(blocks, fs)
        val offSec = tl.offBody.sumOf { it.length } / fs
        assertThat(offSec).isGreaterThan(600.0)
    }

    /**
     * Revue finale, constat 4. A sensor whose native step is coarser than the format's (4 mg here,
     * against 1/2048 g = 0.49 mg) and whose noise is smaller than that step: at rest on an
     * orientation that falls between two native levels, its samples take one level or the other at
     * random, and the median of a third of a window jumps by a whole native step from one third to
     * the next. Under a bound of one format step the table is never found; under one native step,
     * read from the chunk header, it is.
     */
    @Test
    fun `a watch on the table is off-body with a sensor whose native step is coarse`() {
        val stepG = 0.004
        val blocks = coarseTableBlocks(minutes = 15, stepG = stepG, noiseG = 0.0005, seed = 21)

        val atFormatStep = TimelineBuilder.build(blocks, fs)
        assertThat(atFormatStep.offBody.sumOf { it.length } / fs).`as`("off-body seconds, bound of one format step").isEqualTo(0.0)

        val cfg = TimelineConfig().forSensorResolution((stepG * 9.80665).toFloat())
        val atNativeStep = TimelineBuilder.build(blocks, fs, cfg)
        assertThat(atNativeStep.offBody.sumOf { it.length } / fs).`as`("off-body seconds, bound of one native step").isGreaterThan(600.0)
    }

    @Test
    fun `the off-body bound is one native step rounded up to the format, never below one format step`() {
        // 4 mg = 8.19 format steps: nine.
        assertThat(TimelineConfig().forSensorResolution((0.004 * 9.80665).toFloat()).offBodyDriftG).isEqualTo(9.0 / 2048.0)
        // A resolution finer than the format (the 0.0024 m/s2 of a common 8 g sensor), none, or nonsense: one format step.
        assertThat(TimelineConfig().forSensorResolution(0.0023956f).offBodyDriftG).isEqualTo(1.0 / 2048.0)
        assertThat(TimelineConfig().forSensorResolution(null).offBodyDriftG).isEqualTo(1.0 / 2048.0)
        assertThat(TimelineConfig().forSensorResolution(Float.NaN).offBodyDriftG).isEqualTo(1.0 / 2048.0)
        assertThat(TimelineConfig().forSensorResolution(0f).offBodyDriftG).isEqualTo(1.0 / 2048.0)
    }

    @Test
    fun `an aberrant resolution leaves the bound at one format step`() {
        // 9.8 m/s2 is one g: a header carrying the range, or a unit error, and not a step. Taken at
        // face value it set the bound at 1 g, and every still minute of sleep became a table.
        assertThat(TimelineConfig().forSensorResolution(9.8f).offBodyDriftG).isEqualTo(1.0 / 2048.0)
        assertThat(TimelineConfig().forSensorResolution(0.5f).offBodyDriftG).isEqualTo(1.0 / 2048.0)
        // 7.8 mg is still a step (+/- 16 g on 12 bits): 15.97 format steps, 16.
        assertThat(TimelineConfig().forSensorResolution((0.0078 * 9.80665).toFloat()).offBodyDriftG).isEqualTo(16.0 / 2048.0)
    }

    /**
     * [minutes] of a case at rest whose x axis sits half-way between two native levels of
     * [stepG]: white noise of [noiseG], quantised to [stepG] by the sensor, then to the format.
     */
    private fun coarseTableBlocks(minutes: Int, stepG: Double, noiseG: Double, seed: Long): List<SimpleBlock> {
        val rnd = java.util.Random(seed)
        val lsb = 1.0 / 2048.0
        fun q(v: Double) = Math.round(Math.round(v / stepG) * stepG / lsb) * lsb
        val n = 500
        val spanNs = Math.round((n - 1) * 1e9 / fs)
        var t = 1_000_000_000L
        val out = ArrayList<SimpleBlock>()
        repeat(minutes * 6) {
            val x = FloatArray(n) { q(stepG / 2 + rnd.nextGaussian() * noiseG).toFloat() }
            val y = FloatArray(n) { q(rnd.nextGaussian() * noiseG).toFloat() }
            val z = FloatArray(n) { q(1.0 + rnd.nextGaussian() * noiseG).toFloat() }
            out.add(SimpleBlock(t, t + spanNs, 0, x, y, z))
            t += spanNs + (1e9 / fs).toLong()
        }
        return out
    }

    /**
     * [minutes] of a case at rest on a table, quantised to the format: white noise of [noiseG] per
     * axis, one 20 mg knock of 0.3 s per minute (vertical, half-sine), a 1 mg RMS sway at 0.23 Hz,
     * a phone notification (two 0.4 s buzzes of 20 mg RMS) every four minutes, and an offset that
     * cools by 2 mg with a 300 s time constant (0.4 mg per minute at first). The amplitudes are
     * hypotheses, not measurements.
     */
    private fun restingBlocks(minutes: Int, noiseG: Double, seed: Long): List<SimpleBlock> {
        val rnd = java.util.Random(seed)
        val total = minutes * 60 * fs.toInt()
        val x = DoubleArray(total) { rnd.nextGaussian() * noiseG }
        val y = DoubleArray(total) { rnd.nextGaussian() * noiseG }
        val z = DoubleArray(total) { 1.0 + rnd.nextGaussian() * noiseG }
        val perMin = 60 * fs.toInt()
        val knock = (0.3 * fs).toInt()
        for (m in 0 until minutes) {
            val at = m * perMin + rnd.nextInt(perMin - knock)
            val sign = if (rnd.nextBoolean()) 1.0 else -1.0
            for (i in 0 until knock) z[at + i] += sign * 0.020 * sin(PI * i / knock)
        }
        val phase = rnd.nextDouble() * 2 * PI
        for (i in 0 until total) {
            val t = i / fs
            z[i] += 0.001 * kotlin.math.sqrt(2.0) * sin(2 * PI * 0.23 * t + phase)
            val cool = 0.002 * (1.0 - kotlin.math.exp(-t / 300.0))
            x[i] += cool; y[i] -= cool; z[i] += cool
        }
        val buzz = (0.4 * fs).toInt()
        for (m in 0 until minutes step 4) {
            val at = m * perMin + rnd.nextInt(perMin - 3 * buzz)
            for (b in 0 until 2) for (i in 0 until buzz) {
                val k = at + b * 2 * buzz + i
                x[k] += rnd.nextGaussian() * 0.020; y[k] += rnd.nextGaussian() * 0.020; z[k] += rnd.nextGaussian() * 0.020
            }
        }
        val lsb = 1.0 / 2048.0
        val n = 500
        val spanNs = Math.round((n - 1) * 1e9 / fs)
        var t = 1_000_000_000L
        val out = ArrayList<SimpleBlock>()
        var s = 0
        while (s + n <= total) {
            val bx = FloatArray(n) { (Math.round(x[s + it] / lsb) * lsb).toFloat() }
            val by = FloatArray(n) { (Math.round(y[s + it] / lsb) * lsb).toFloat() }
            val bz = FloatArray(n) { (Math.round(z[s + it] / lsb) * lsb).toFloat() }
            out.add(SimpleBlock(t, t + spanNs, 0, bx, by, bz))
            t += spanNs + (1e9 / fs).toLong()
            s += n
        }
        return out
    }

    /**
     * [minutes] of a resting segment tilted by an Ornstein-Uhlenbeck drift of [wanderDeg] RMS
     * and time constant [tauSec] (120 s by default, the generator's), plus white noise of [noiseG]
     * per axis.
     */
    private fun stillLegBlocks(
        minutes: Int,
        wanderDeg: Double,
        noiseG: Double,
        seed: Long,
        quantise: Boolean = false,
        tauSec: Double = 120.0,
    ): List<SimpleBlock> {
        val rnd = java.util.Random(seed)
        val n = 500
        val spanNs = Math.round((n - 1) * 1e9 / fs)
        val rho = kotlin.math.exp(-1.0 / (fs * tauSec))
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

    /**
     * The watch falls back from 50 to 25 Hz during the night. Against the step of the session, the
     * regular 40 ms between two blocks at 25 Hz read as a hole of one sample at every block.
     */
    @Test
    fun `a night that falls back to 25 Hz has no gap where nothing is missing`() {
        val blocks = ArrayList<SimpleBlock>()
        var t = 1_000_000_000L
        repeat(10) { val b = block(t, 100).copy(nominalHz = 50.0); blocks.add(b); t = b.tLastNs + stepNs }
        repeat(8) { val b = block(t, 100, 25.0).copy(nominalHz = 25.0); blocks.add(b); t = b.tLastNs + 2 * stepNs }

        val tl = TimelineBuilder.build(blocks, fs)

        assertThat(tl.integrity.blocksRejected).isZero()
        assertThat(tl.gaps).isEmpty()
        assertThat(tl.segments).hasSize(1)
    }

    /**
     * Ten minutes at rest, right after the case was turned over. The window that breaks the first
     * run is itself the first of the second one; dropped, it made nine minutes out of ten and the
     * table was never found.
     */
    @Test
    fun `a watch put down again in another orientation is off-body from the first minute`() {
        val n = 100
        val blocks = ArrayList<SimpleBlock>()
        val minute = 60_000_000_000L
        var t = 0L
        while (t < 15 * minute) {
            val x = FloatArray(n); val y = FloatArray(n); val z = FloatArray(n)
            for (i in 0 until n) {
                val at = t + i * stepNs
                when {
                    at < 3 * minute -> z[i] = 1f
                    at < 13 * minute -> x[i] = 1f
                    // Worn again: 50 mg of movement, far above the criterion.
                    else -> z[i] = 1f + 0.05f * sin(2 * PI * at / 1e9).toFloat()
                }
            }
            // One second later: an instant of zero is refused by the integrity checks.
            val start = t + 1_000_000_000L
            blocks.add(SimpleBlock(start, start + (n - 1) * stepNs, 0, x, y, z))
            t += n * stepNs
        }

        val tl = TimelineBuilder.build(blocks, fs)

        assertThat(tl.offBody).hasSize(1)
        assertThat(tl.offBody.single().length / fs).isBetween(599.0, 601.0)
    }
}
