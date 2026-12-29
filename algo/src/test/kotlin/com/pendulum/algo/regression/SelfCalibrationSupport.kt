package com.pendulum.algo.regression

import com.pendulum.algo.detect.ClmConfig
import com.pendulum.algo.detect.ClmDetector
import com.pendulum.algo.detect.PostureConfig
import com.pendulum.algo.detect.PostureDetector
import com.pendulum.algo.dsp.Calibration
import com.pendulum.algo.dsp.Preprocess
import com.pendulum.algo.dsp.PreprocessConfig
import com.pendulum.algo.model.Clm
import com.pendulum.algo.model.ClmRejectReason
import com.pendulum.algo.model.GainSource
import com.pendulum.algo.model.NightCalibration
import com.pendulum.algo.synth.AmplitudeSpec
import com.pendulum.algo.synth.DistractorSpec
import com.pendulum.algo.synth.NightSpec
import com.pendulum.algo.synth.NightSynth
import com.pendulum.algo.synth.NoiseSpec
import com.pendulum.algo.synth.SeriesSpec
import com.pendulum.algo.synth.SynthNight
import com.pendulum.algo.synth.TruthEvent
import kotlin.math.abs

/**
 * The production sequence of `NightAnalyzer.analyze`, steps 0 to 5, on a synthetic night.
 *
 * Pass 0 for the postures, pass 1 without calibration for a provisional detection, the gain from
 * [Calibration.fromGrossBodyMovements], then pass 2 with that gain. The sleep mask stays the
 * ground-truth one, as in [analyse], so that the measured difference belongs to detection alone.
 */
internal fun analyseSelfCalibrated(
    night: SynthNight,
    cfg: PreprocessConfig = PreprocessConfig(),
    clmCfg: ClmConfig = REGRESSION_CLM_CFG,
    postureCfg: PostureConfig = PostureConfig(),
    calibrate: (List<Clm>) -> NightCalibration = { Calibration.fromGrossBodyMovements(it) },
): Analysis {
    val effCfg = cfg.copy(thresholds = clmCfg.thresholds.toParams())
    val pass0 = Preprocess.run(night.blocks, FS, effCfg)
    val postures = PostureDetector.detect(pass0.gravity, pass0.timeline.segments, postureCfg)
    val bounds = postures.map { it.atIdx }.toIntArray()

    val pass1 = Preprocess.run(night.blocks, FS, effCfg, bounds, null)
    val none = NightCalibration(null, Float.NaN, Float.NaN, Float.NaN, GainSource.NONE, false)
    val provisional = ClmDetector.detect(
        pass1.envelope, pass1.floor, pass1.floorExtrapolated, pass1.gravity,
        pass1.timeline.segments, pass1.timeline.blindZones, pass1.timeline.offBody, postures, none, clmCfg, postureCfg,
    )
    val cal = calibrate(provisional)

    val pre = Preprocess.run(night.blocks, FS, effCfg, bounds, cal)
    val clms = ClmDetector.detect(
        pre.envelope, pre.floor, pre.floorExtrapolated, pre.gravity,
        pre.timeline.segments, pre.timeline.blindZones, pre.timeline.offBody, postures, cal, clmCfg, postureCfg,
    )
    return Analysis(night, pre, postures, clms, refinedMask(night.truth, pre.timeline), cal, clmCfg.thresholds.kOn)
}

/**
 * Fraction of [truth] whose nearest raw event (onset within 1 s) was rejected as a gross body
 * movement. Read on the **raw** list, rejected events included: [Scoring.match] only sees the
 * retained ones and cannot say why a true movement was lost.
 */
internal fun rejectedAsGrossBody(raw: List<Clm>, truth: List<TruthEvent>): Double {
    if (truth.isEmpty()) return Double.NaN
    val sorted = raw.sortedBy { it.onsetMsRel }
    var rejected = 0
    for (t in truth) {
        var best: Clm? = null
        var bestD = Long.MAX_VALUE
        for (c in sorted) {
            val d = abs(c.onsetMsRel - t.onsetMsRel)
            if (d <= 1_000L && d < bestD) { bestD = d; best = c }
            if (c.onsetMsRel > t.onsetMsRel + 1_000L) break
        }
        if (best != null && best.reject == ClmRejectReason.GROSS_BODY) rejected++
    }
    return rejected.toDouble() / truth.size
}

/**
 * The nominal night with leg movements four times larger: median peak 0.32 g instead of 0.08 g,
 * which puts the median coarse-envelope peak near 150 mg. The scenario of finding S1 (a severely
 * affected sleeper, triple flexion with knee flexion): the generator's own law never reaches it,
 * its median envelope peak is 38.7 mg. Its frequency in real nights is not known; the repository
 * cites 184 mg and 985 mg for a medium and a large ankle movement (`docs/02-science.md`).
 */
internal fun strongLegNight(seed: Long): SynthNight = NightSynth.generate(
    NightSpec(
        durationH = 8.0,
        trueSeries = listOf(SeriesSpec(nSeries = 34, clmPerSeries = 9, imiMeanSec = 22.0, imiCvPct = 22.0)),
        isolatedClmPerHour = 6.0,
        amplitude = AmplitudeSpec(medianG = 0.32, maxG = 1.5),
        distractors = DistractorSpec.ALL,
    ),
    seed,
)

/**
 * Nominal night of a sleeper whose leg holds still: slow drift reduced to [wanderDeg] RMS with a
 * time constant of [tauSec], no respiratory artefact; the 12 minutes off-body on a realistic table
 * when [realisticTable] (`DistractorSpec.withRealisticTable`).
 */
internal fun quietSleeperNight(
    seed: Long,
    wanderDeg: Double,
    tauSec: Double = 120.0,
    realisticTable: Boolean = false,
): SynthNight = NightSynth.generate(
    NightSpec(
        durationH = 8.0,
        trueSeries = listOf(SeriesSpec(nSeries = 34, clmPerSeries = 9, imiMeanSec = 22.0, imiCvPct = 22.0)),
        isolatedClmPerHour = 6.0,
        distractors = DistractorSpec.ALL.copy(respiratory = false).let { if (realisticTable) it.withRealisticTable() else it },
        noise = NoiseSpec(wanderDeg = wanderDeg, wanderTauSec = tauSec),
    ),
    seed,
)

/**
 * The nominal night with almost no turns: 0 to 3 posture changes instead of 15 to 40. A gain taken
 * from turns only has next to nothing to stand on there (review finding R7: what does it fall back
 * to?). The gross body movements without reorientation stay.
 */
internal fun fewTurnsNight(seed: Long): SynthNight =
    nominalNight(seed, distractors = DistractorSpec.ALL.copy(postureCountMin = 0, postureCountMax = 3))

/**
 * The negative night (true index ~2/h) under a worst case for a high gross-body bar: 80 to 120
 * short gross body movements (2 to 5 s) of 0.29 to 0.57 g, that is 200 to 400 mg on the coarse
 * envelope (the generator puts the envelope peak at 0.7 x the peak), the range where leg movements
 * and gross body movements overlap. Bounds what a bar raised above them would count as legs.
 */
internal fun negativeWorstNight(seed: Long): SynthNight = NightSynth.generate(
    NightSpec(
        durationH = 8.0,
        trueSeries = listOf(SeriesSpec(nSeries = 4, clmPerSeries = 5, imiMeanSec = 24.0, imiCvPct = 25.0)),
        isolatedClmPerHour = 1.0,
        distractors = DistractorSpec.ALL.copy(
            grossBodyCountMin = 80, grossBodyCountMax = 120,
            grossBodyDurMinSec = 2.0, grossBodyDurMaxSec = 5.0,
            grossBodyAmpMinG = 0.29, grossBodyAmpMaxG = 0.57,
        ),
    ),
    seed,
)
