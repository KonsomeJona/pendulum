package com.pendulum.algo.regression

import com.pendulum.algo.dsp.TimelineBuilder
import com.pendulum.algo.model.SeriesRule
import com.pendulum.algo.model.Stage
import com.pendulum.algo.synth.Scoring
import com.pendulum.algo.synth.SynthNight
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * The calibration the application actually runs, measured against the generator's ground truth.
 *
 * Every other regression test feeds the detector the generator's **ritual** gain
 * ([com.pendulum.algo.synth.GroundTruth.gainCalG]): a clean reference the application no longer
 * has. Production derives its gain from the night itself — a provisional detection without the
 * calibration term, the median of the gross body movements it finds, then a second detection with
 * that gain (`phone/.../work/NightAnalyzer.kt`). [analyseSelfCalibrated] replays that sequence, so
 * that the loop between the gross-body criterion and the gain it calibrates can be measured in the
 * real Kotlin chain rather than in a replica (audit of 2026-12-17, findings S1 and S2).
 *
 * `@Disabled` for its duration; replayed with `-Palgo.runDisabled`. Its product is the printed
 * table, copied into `docs/07-validation.md` §4.6.
 */
class SelfCalibrationBenchTest {

    @Test
    @Disabled("Decision measurement, not an assertion. ~15 min: 100 nights of 8 h.")
    @DisplayName("Self-calibrated chain: recall, precision, index and rhythm, three scenarios")
    fun selfCalibratedChainAgainstTruth() {
        val out = StringBuilder()
        out.append(
            "scenario | gain mg (ritual) | Theta_on mg | GBM bar mg | Se all | Pr all | F1 all | " +
                "Se>=Theta_on | F1>=Theta_on | true legs >= Theta_on rejected GBM | " +
                "PLMI meas | PLMI truth | PLMI truth>=Theta_on | rhythm valid\n",
        )
        for ((name, factory) in SCENARIOS) {
            val rows = SEEDS.map { seed -> measure(analyseSelfCalibrated(factory(seed))) }
            out.append(summarise("$name / self-calibrated", rows)).append('\n')
        }
        // The harness the rest of the suite uses, on the same nights: the gap between the rows is
        // what the self-calibration costs or buys against the generator's ritual gain.
        for ((name, factory) in SCENARIOS.take(2)) {
            val rows = SEEDS.map { seed -> measure(analyse(factory(seed))) }
            out.append(summarise("$name / ritual gain", rows)).append('\n')
        }
        println(out)
    }

    @Test
    @Disabled("Decision measurement, not an assertion. ~2 min: step 0 only, 80 nights.")
    @DisplayName("Off-body: detected minutes inside and outside the true off-body span")
    fun offBodyAgainstTruth() {
        val out = StringBuilder("scenario | true off-body min | detected inside | detected outside (worn) | nights with any worn time excluded\n")
        for ((name, factory) in OFF_BODY_SCENARIOS) {
            val inside = ArrayList<Double>()
            val outside = ArrayList<Double>()
            val truthMin = ArrayList<Double>()
            var nightsWithFalse = 0
            for (seed in SEEDS) {
                val night = factory(seed)
                val tl = TimelineBuilder.build(night.blocks, FS)
                val fs = tl.signal.fsHz
                val offTruth = night.truth.mask.windows.filter { it.stage == Stage.OUT_OF_BED }
                val trueIdx = BooleanArray(tl.signal.n)
                for (w in offTruth) {
                    val a = Math.round(w.startMsRel * fs / 1000.0).toInt().coerceIn(0, tl.signal.n)
                    val b = Math.round(w.endMsRel * fs / 1000.0).toInt().coerceIn(0, tl.signal.n)
                    for (i in a until b) trueIdx[i] = true
                }
                var inS = 0
                var outS = 0
                for (z in tl.offBody) for (i in z.fromIdx until z.toIdx) if (trueIdx[i]) inS++ else outS++
                inside.add(inS / fs / 60.0)
                outside.add(outS / fs / 60.0)
                truthMin.add(trueIdx.count { it } / fs / 60.0)
                if (outS > 0) nightsWithFalse++
            }
            out.append(
                "%s | %.1f | %.1f [%.1f ; %.1f] | %.1f [%.1f ; %.1f] | %d/%d\n".format(
                    name, medianOf(truthMin),
                    medianOf(inside), worstMin(inside), worstMax(inside),
                    medianOf(outside), worstMin(outside), worstMax(outside),
                    nightsWithFalse, SEEDS.size,
                ),
            )
        }
        println(out)
    }

    @Test
    @Disabled("Diagnostic measurement, not an assertion. ~4 min: 20 nights of 8 h.")
    @DisplayName("Strong legs: why the true movements lost to GROSS_BODY were rejected")
    fun strongLegRejectionReasons() {
        var total = 0
        var byTilt = 0
        var byLong = 0
        var byAmp = 0
        var byRefractory = 0
        val gains = ArrayList<Double>()
        val tilts = ArrayList<Double>()
        for (seed in SEEDS) {
            val a = analyseSelfCalibrated(strongLegNight(seed))
            gains.add(a.calibration.gainCalG * 1000.0)
            val bar = grossBodyBarMg(a) / 1000.0
            val above = aboveEnvelope(a.truth.accelLegMovements, a.thresholdOnG)
            for (t in above) {
                val c = a.clms.filter { kotlin.math.abs(it.onsetMsRel - t.onsetMsRel) <= 1_000L }
                    .minByOrNull { kotlin.math.abs(it.onsetMsRel - t.onsetMsRel) } ?: continue
                if (c.reject != com.pendulum.algo.model.ClmRejectReason.GROSS_BODY) continue
                total++
                tilts.add(c.tiltChangeDeg.toDouble())
                when {
                    c.tiltChangeDeg > 20f -> byTilt++
                    c.durationMs > 10_000 -> byLong++
                    c.peakAmpG >= bar -> byAmp++
                    else -> byRefractory++
                }
            }
        }
        println(
            "strong legs, rejected GBM: %d ; tilt > 20 deg %d ; longer than 10 s %d ; amplitude >= bar %d ; refractory or other %d ; median gain %.0f mg ; median tilt change of the rejected %.1f deg".format(
                total, byTilt, byLong, byAmp, byRefractory, medianOf(gains), if (tilts.isEmpty()) Double.NaN else medianOf(tilts),
            ),
        )
    }

    private class Row(
        val gainMg: Double,
        val ritualGainMg: Double,
        val thetaOnMg: Double,
        val seAll: Double,
        val prAll: Double,
        val f1All: Double,
        val seAbove: Double,
        val f1Above: Double,
        val rejectedGbm: Double,
        val plmi: Double,
        val plmiTruth: Double,
        val plmiTruthAbove: Double,
        val rhythmValid: Boolean,
        val barMg: Double,
    )

    private fun measure(a: Analysis): Row {
        val truth = a.truth.accelLegMovements
        val above = aboveEnvelope(truth, a.thresholdOnG)
        val all = Scoring.match(a.retained, truth)
        val hi = Scoring.match(a.retained, above)
        return Row(
            gainMg = a.calibration.gainCalG * 1000.0,
            ritualGainMg = a.truth.gainCalG * 1000.0,
            thetaOnMg = a.thresholdOnG * 1000.0,
            seAll = all.sensitivity,
            prAll = all.precision,
            f1All = all.f1,
            seAbove = hi.sensitivity,
            f1Above = hi.f1,
            rejectedGbm = rejectedAsGrossBody(a.clms, above),
            plmi = a.result(SeriesRule.AASM_V3).plmi,
            plmiTruth = a.truthResult(SeriesRule.AASM_V3).plmi,
            plmiTruthAbove = a.truthResult(SeriesRule.AASM_V3, above).plmi,
            rhythmValid = a.rhythm().valid,
            barMg = grossBodyBarMg(a),
        )
    }

    private fun summarise(name: String, rows: List<Row>): String {
        fun med(f: (Row) -> Double) = medianOf(rows.map(f))
        return "%s | %.0f (%.0f) | %.1f | %.0f | %.3f | %.3f | %.3f | %.3f | %.3f | %.3f | %.1f | %.1f | %.1f | %d/%d".format(
            name, med { it.gainMg }, med { it.ritualGainMg }, med { it.thetaOnMg }, med { it.barMg },
            med { it.seAll }, med { it.prAll }, med { it.f1All }, med { it.seAbove }, med { it.f1Above },
            med { it.rejectedGbm }, med { it.plmi }, med { it.plmiTruth }, med { it.plmiTruthAbove },
            rows.count { it.rhythmValid }, rows.size,
        )
    }
}

/**
 * Median over the night of the gross-body bar the detector applies: `grossBodyFactor x Theta_on / k_on`
 * (`ClmDetector.kt`), that is `0.6 x gainCal` wherever the calibration term sets `Theta_on`.
 */
private fun grossBodyBarMg(a: Analysis): Double =
    REGRESSION_CLM_CFG.grossBodyFactor * a.thresholdOnG / a.kOn * 1000.0

private val SCENARIOS: List<Pair<String, (Long) -> SynthNight>> = listOf(
    "nominal" to { s -> nominalNight(s) },
    "strong legs" to { s -> strongLegNight(s) },
    "negative" to { s -> negativeNight(s) },
)

private val OFF_BODY_SCENARIOS: List<Pair<String, (Long) -> SynthNight>> = listOf(
    "nominal (wander 0.8 deg)" to { s -> nominalNight(s) },
    "quiet sleeper, wander 0.3 deg, no respiration" to { s -> quietSleeperNight(s, 0.3) },
    "quiet sleeper, wander 0.15 deg, no respiration" to { s -> quietSleeperNight(s, 0.15) },
    "quiet sleeper, wander 0.05 deg, no respiration" to { s -> quietSleeperNight(s, 0.05) },
)
