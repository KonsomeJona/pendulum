package com.pendulum.algo.regression

import com.pendulum.algo.dsp.BlockFlags
import com.pendulum.algo.dsp.TimelineBuilder
import com.pendulum.algo.model.SeriesRule
import com.pendulum.algo.model.SimpleBlock
import com.pendulum.algo.model.Stage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Off-body detection against the generator's ground truth (audit findings S2, R1, R2, R3).
 *
 * The nominal night only kept its quiet sleep because the generator gives the leg a postural
 * drift of 0.8 degree RMS. With that drift reduced to 0.3 degree and no respiratory artefact, the
 * 5 mg criterion classified a median of 14.5 minutes of sleep per night as off-body, on 15 nights
 * out of 20 (up to 55.7 minutes), measured on 2026-12-18 by `SelfCalibrationBenchTest`. How still
 * a real sleeping ankle holds is not measured anywhere; 0.3 degree is a stress scenario, not a
 * claim about sleepers. Neither is the time constant of that drift (120 s in the generator), nor
 * what a real bedside table does to a watch left on it: the second test runs a ten times slower
 * drift and a table that is knocked, sways, cools, and has a phone buzzing beside the watch.
 */
class OffBodyRegressionTest {

    @Test
    @DisplayName("S2 — a quiet sleeper loses no worn time to off-body, and the watch on the table is still found")
    fun quietSleepIsNotOffBodyAndTheTableStillIs() {
        assertWornAndTable { seed -> quietSleeperNight(seed, wanderDeg = 0.3) }
    }

    @Test
    @DisplayName("R2/R3 — the same with a drift ten times slower and a realistic table")
    fun slowDriftIsNotOffBodyAndTheRealisticTableStillIs() {
        assertWornAndTable { seed -> quietSleeperNight(seed, wanderDeg = 0.3, tauSec = 600.0, realisticTable = true) }
    }

    private fun assertWornAndTable(factory: (Long) -> com.pendulum.algo.synth.SynthNight) {
        val worn = ArrayList<Double>()
        val table = ArrayList<Double>()
        for (seed in SEEDS) {
            val night = factory(seed)
            val tl = TimelineBuilder.build(night.blocks, FS)
            val fs = tl.signal.fsHz
            val truthOff = BooleanArray(tl.signal.n)
            for (w in night.truth.mask.windows) {
                if (w.stage != Stage.OUT_OF_BED) continue
                val a = Math.round(w.startMsRel * fs / 1000.0).toInt().coerceIn(0, tl.signal.n)
                val b = Math.round(w.endMsRel * fs / 1000.0).toInt().coerceIn(0, tl.signal.n)
                for (i in a until b) truthOff[i] = true
            }
            var inside = 0
            var outside = 0
            for (z in tl.offBody) for (i in z.fromIdx until z.toIdx) if (truthOff[i]) inside++ else outside++
            worn.add(outside / fs / 60.0)
            table.add(inside / fs / 60.0)
        }
        assertThat(worstMax(worn)).`as`("minutes of worn time classified off-body, worst night").isEqualTo(0.0)
        // 12 min on the table, found to the 60 s window: 11 min measured before the change.
        assertThat(medianOf(table)).`as`("median minutes of the table span found").isGreaterThanOrEqualTo(10.0)
    }

    /**
     * Audit finding R1, on the whole chain. The off-body sensor of the watch most likely reads
     * "not worn" all night at the ankle (`docs/04-architecture.md`), so the worst case is a night
     * whose every block carries `FLAG_OFF_BODY`. Before the correction that night had no analysable
     * time and no movement at all; it must now give exactly what the same night gives unflagged.
     */
    @Test
    @DisplayName("R1 — a night whose every block carries the hardware off-body flag is analysed in full")
    fun hardwareOffBodyFlagOnEveryBlockRemovesNothing() {
        for (seed in SEEDS.take(3)) {
            val night = nominalNight(seed)
            val flagged = night.blocks.map {
                SimpleBlock(it.tFirstNs, it.tLastNs, it.flags or BlockFlags.OFF_BODY, it.x, it.y, it.z, it.nominalHz)
            }
            val plain = analyse(night)
            val all = analyseBlocks(night, flagged)
            assertThat(all.analysableFraction).`as`("seed %d: analysable fraction", seed).isGreaterThan(0.90)
            assertThat(all.retained.size).`as`("seed %d: retained CLM", seed).isEqualTo(plain.retained.size)
            assertThat(all.result(SeriesRule.AASM_V3).plmi)
                .`as`("seed %d: PLMI", seed)
                .isEqualTo(plain.result(SeriesRule.AASM_V3).plmi)
        }
    }
}
