package com.pendulum.algo.regression

import com.pendulum.algo.detect.ClmConfig
import com.pendulum.algo.dsp.Calibration
import com.pendulum.algo.dsp.TimelineBuilder
import com.pendulum.algo.model.Clm
import com.pendulum.algo.model.NightCalibration
import com.pendulum.algo.model.SeriesRule
import com.pendulum.algo.model.Stage
import com.pendulum.algo.synth.DistractorSpec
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
 * The gross-body rule is measured in three forms, all selectable from the repository: the rule of
 * 2026-12-17 (bar `40 x Theta_on / k_on`, gain from every gross body movement), the bar at
 * `1.6 x gain` alone ([ClmConfig.grossBodyGainFactor]), and that bar with the gain taken from turns
 * only (`Calibration.fromGrossBodyMovements(minTurnDeg = 20)`). One test method per rule, so that
 * each can be replayed alone with `--tests`.
 *
 * `@Disabled` for its duration; replayed with `-Palgo.runDisabled`. Its product is the printed
 * table, copied into `docs/07-validation.md` §4.6.
 */
class SelfCalibrationBenchTest {

    @Test
    @Disabled("Decision measurement, not an assertion. ~25 min: 100 nights of 8 h, three passes each.")
    @DisplayName("Self-calibrated chain, rule of 2026-12-17: five scenarios, and the ritual-gain harness")
    fun rule20261217() {
        val out = StringBuilder(HEADER)
        for ((name, factory) in SCENARIOS) out.append(row("$name / app chain", RULE_20261217, factory, selfCalibrated = true))
        // The harness the rest of the suite uses, on the same nights: the gap between the rows is
        // what the self-calibration costs or buys against the generator's ritual gain.
        for ((name, factory) in SCENARIOS.take(2)) out.append(row("$name / ritual gain", RULE_20261217, factory, selfCalibrated = false))
        println(out)
    }

    @Test
    @Disabled("Decision measurement, not an assertion. ~25 min.")
    @DisplayName("Self-calibrated chain, bar at 1.6 x gain, gain from every gross body movement")
    fun ruleGainBar() {
        val out = StringBuilder(HEADER)
        for ((name, factory) in SCENARIOS) out.append(row("$name / app chain", RULE_GAIN_BAR, factory, selfCalibrated = true))
        for ((name, factory) in SCENARIOS.take(2)) out.append(row("$name / ritual gain", RULE_GAIN_BAR, factory, selfCalibrated = false))
        println(out)
    }

    @Test
    @Disabled("Decision measurement, not an assertion. ~25 min.")
    @DisplayName("Self-calibrated chain, bar at 1.6 x gain, gain from turns only")
    fun ruleTurnsGainBar() {
        val out = StringBuilder(HEADER)
        for ((name, factory) in SCENARIOS) out.append(row("$name / app chain", RULE_TURNS_GAIN_BAR, factory, selfCalibrated = true))
        for ((name, factory) in SCENARIOS.take(2)) out.append(row("$name / ritual gain", RULE_TURNS_GAIN_BAR, factory, selfCalibrated = false))
        println(out)
    }

    @Test
    @Disabled("Decision measurement, not an assertion. ~5 min: step 0 only, 200 nights.")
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
    @DisplayName("Strong legs, bar at 1.6 x gain from turns: why the true movements lost to GROSS_BODY were rejected")
    fun strongLegRejectionReasons() {
        var total = 0
        var byTilt = 0
        var byLong = 0
        var byAmp = 0
        var byRefractory = 0
        val gains = ArrayList<Double>()
        val tilts = ArrayList<Double>()
        val rule = RULE_TURNS_GAIN_BAR
        for (seed in SEEDS) {
            val a = analyseSelfCalibrated(strongLegNight(seed), clmCfg = rule.clmCfg, calibrate = rule.calibrate)
            gains.add(a.calibration.gainCalG * 1000.0)
            val bar = grossBodyBarMg(a, rule.clmCfg) / 1000.0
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

    private class Rule(val clmCfg: ClmConfig, val calibrate: (List<Clm>) -> NightCalibration)

    private fun row(name: String, rule: Rule, factory: (Long) -> SynthNight, selfCalibrated: Boolean): String {
        val rows = SEEDS.map { seed ->
            val night = factory(seed)
            val a = if (selfCalibrated) analyseSelfCalibrated(night, clmCfg = rule.clmCfg, calibrate = rule.calibrate)
            else analyse(night, clmCfg = rule.clmCfg)
            measure(a, rule.clmCfg)
        }
        return summarise(name, rows) + "\n"
    }

    private class Row(
        val gainMg: Double,
        val ritualGainMg: Double,
        val thetaOnMg: Double,
        val barMg: Double,
        val seAll: Double,
        val prAll: Double,
        val f1All: Double,
        val f1Above: Double,
        val prAbove: Double,
        val f1Fixed: Double,
        val rejectedGbm: Double,
        val plmi: Double,
        val plmiTruth: Double,
        val rhythmValid: Boolean,
    )

    private fun measure(a: Analysis, clmCfg: ClmConfig): Row {
        val truth = a.truth.accelLegMovements
        val above = aboveEnvelope(truth, a.thresholdOnG)
        val all = Scoring.match(a.retained, truth)
        val hi = Scoring.match(a.retained, above)
        val fixed = Scoring.match(a.retained, aboveEnvelope(truth, FIXED_SUBSET_G))
        return Row(
            gainMg = a.calibration.gainCalG * 1000.0,
            ritualGainMg = a.truth.gainCalG * 1000.0,
            thetaOnMg = a.thresholdOnG * 1000.0,
            barMg = grossBodyBarMg(a, clmCfg),
            seAll = all.sensitivity,
            prAll = all.precision,
            f1All = all.f1,
            f1Above = hi.f1,
            prAbove = hi.precision,
            f1Fixed = fixed.f1,
            rejectedGbm = rejectedAsGrossBody(a.clms, above),
            plmi = a.result(SeriesRule.AASM_V3).plmi,
            plmiTruth = a.truthResult(SeriesRule.AASM_V3).plmi,
            rhythmValid = a.rhythm().valid,
        )
    }

    private fun summarise(name: String, rows: List<Row>): String {
        fun med(f: (Row) -> Double) = medianOf(rows.map(f))
        val ratios = rows.map { if (it.plmiTruth > 0.0) it.plmi / it.plmiTruth else Double.NaN }
        return ("%s | %.0f (%.0f) | %.1f | %.0f | %.3f | %.3f | %.3f | %.3f | %.3f | %.3f | %.3f | " +
            "%.1f | %.1f | %.2f [%.2f ; %.2f] | %d/%d").format(
            name, med { it.gainMg }, med { it.ritualGainMg }, med { it.thetaOnMg }, med { it.barMg },
            med { it.seAll }, med { it.prAll }, med { it.f1All }, med { it.prAbove }, med { it.f1Above },
            med { it.f1Fixed }, med { it.rejectedGbm },
            med { it.plmi }, med { it.plmiTruth }, medianOf(ratios), worstMin(ratios), worstMax(ratios),
            rows.count { it.rhythmValid }, rows.size,
        )
    }

    private companion object {
        const val HEADER = "scenario | gain mg (ritual) | Theta_on mg (own) | GBM bar mg | Se all | Pr all | F1 all | " +
            "Pr>=own Theta_on | F1>=own Theta_on | F1>=53.7 mg | true legs >= own Theta_on rejected GBM | " +
            "PLMI meas | PLMI truth | meas/truth median [min ; max] | rhythm valid\n"

        /** Fixed subset for the F1 column every row shares: the harness's `Theta_on` on the nominal night. */
        const val FIXED_SUBSET_G = 0.0537

        val RULE_20261217 = Rule(REGRESSION_CLM_CFG) { Calibration.fromGrossBodyMovements(it) }
        val RULE_GAIN_BAR = Rule(REGRESSION_CLM_CFG.copy(grossBodyGainFactor = 1.6)) { Calibration.fromGrossBodyMovements(it) }
        val RULE_TURNS_GAIN_BAR = Rule(REGRESSION_CLM_CFG.copy(grossBodyGainFactor = 1.6)) {
            Calibration.fromGrossBodyMovements(it, minTurnDeg = 20.0)
        }
    }
}

/**
 * Median over the night of the gross-body bar the detector applies. Rule of 2026-12-17:
 * `grossBodyFactor x Theta_on / k_on` (`ClmDetector.kt`), that is `0.6 x gainCal` wherever the
 * calibration term sets `Theta_on`. Gain-referenced rule: `max(grossBodyFactor x Theta_abs / k_on,
 * factor x gainCal)`, the noise-referenced term read at the absolute floor (it is the larger one
 * only on a night whose noise floor exceeds 2.5 mg).
 */
private fun grossBodyBarMg(a: Analysis, clmCfg: ClmConfig): Double {
    val factor = clmCfg.grossBodyGainFactor ?: return clmCfg.grossBodyFactor * a.thresholdOnG / a.kOn * 1000.0
    val noiseBar = clmCfg.grossBodyFactor * clmCfg.thresholds.absFloorG / a.kOn
    val gain = a.calibration.gainCalG.toDouble()
    return (if (gain.isNaN()) noiseBar else maxOf(noiseBar, factor * gain)) * 1000.0
}

private val SCENARIOS: List<Pair<String, (Long) -> SynthNight>> = listOf(
    "nominal" to { s -> nominalNight(s) },
    "strong legs" to { s -> strongLegNight(s) },
    "negative" to { s -> negativeNight(s) },
    "few turns (0-3 posture changes)" to { s -> fewTurnsNight(s) },
    "negative, worst case (80-120 short gross body movements, envelope 200-400 mg)" to { s -> negativeWorstNight(s) },
)

private val OFF_BODY_SCENARIOS: List<Pair<String, (Long) -> SynthNight>> = listOf(
    "nominal (wander 0.8 deg, tau 120 s)" to { s -> nominalNight(s) },
    "nominal, realistic table" to { s -> nominalNight(s, distractors = DistractorSpec.ALL.withRealisticTable()) },
    "quiet sleeper, wander 0.3 deg, tau 120 s" to { s -> quietSleeperNight(s, 0.3) },
    "quiet sleeper, wander 0.15 deg, tau 120 s" to { s -> quietSleeperNight(s, 0.15) },
    "quiet sleeper, wander 0.1 deg, tau 120 s" to { s -> quietSleeperNight(s, 0.1) },
    "quiet sleeper, wander 0.05 deg, tau 120 s" to { s -> quietSleeperNight(s, 0.05) },
    "quiet sleeper, wander 0.3 deg, tau 600 s" to { s -> quietSleeperNight(s, 0.3, 600.0) },
    "quiet sleeper, wander 0.1 deg, tau 600 s" to { s -> quietSleeperNight(s, 0.1, 600.0) },
    "quiet sleeper, wander 0.3 deg, tau 600 s, realistic table" to { s -> quietSleeperNight(s, 0.3, 600.0, realisticTable = true) },
    "quiet sleeper, wander 0.1 deg, tau 600 s, realistic table" to { s -> quietSleeperNight(s, 0.1, 600.0, realisticTable = true) },
)
