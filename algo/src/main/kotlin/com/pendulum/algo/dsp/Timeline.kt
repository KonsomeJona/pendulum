package com.pendulum.algo.dsp

import com.pendulum.algo.model.FsEstimate
import com.pendulum.algo.model.Gap
import com.pendulum.algo.model.GapKind
import com.pendulum.algo.model.IntegrityConfig
import com.pendulum.algo.model.IntegrityReport
import com.pendulum.algo.model.SampleBlock
import com.pendulum.algo.model.Segment
import com.pendulum.algo.model.Timeline
import com.pendulum.algo.model.TriAxial
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Estimation of the real sampling frequency and of the clock drift (§3.4).
 *
 * Rule number one: **never trust `nominalRateHz`**. The field exists in the header for
 * traceability, not for computation. `fs` is recomputed from `(tFirstNs, tLastNs, N)` of each
 * block — after revalidation by step −1, since those fields are not covered by the CRC.
 *
 * The stake in figures: an `fs` wrong by 5.2 % (50 -> 52.6 Hz) only moves the high-pass corner
 * from 0.500 to 0.526 Hz, with no audible effect — but it falsifies **all the durations by
 * 5.2 %**. A CLM measured at 10.0 s really lasts 9.5 s, an IMI of 90 s is worth 85.5 s: the events
 * at class boundaries switch en masse.
 */
object Rate {

    /**
     * @param outlierTol rejection tolerance around the median (§6.1, `fsOutlierTol = 0.05`).
     *   An aberrant block `fs` is a **symptom of corrupted timestamps**, not of drift: the drift of
     *   a quartz is measured in ppm, not in percent.
     */
    fun estimate(blocks: List<SampleBlock>, nominalHz: Double, outlierTol: Double = 0.05): FsEstimate {
        val fsList = ArrayList<Double>(blocks.size)
        val wList = ArrayList<Double>(blocks.size)
        for (b in blocks) {
            val n = b.x.size
            if (n < 2) continue
            val span = (b.tLastNs - b.tFirstNs).toDouble()
            if (span <= 0.0) continue
            fsList.add((n - 1) * 1e9 / span)
            wList.add(n.toDouble())
        }
        if (fsList.isEmpty()) {
            return FsEstimate(nominalHz, nominalHz, 0, 0.0, false)
        }
        val fsArr = fsList.toDoubleArray()
        val wArr = wList.toDoubleArray()
        // First median weighted by N: a block of 512 samples constrains `fs` much better than a
        // block of 30, and the weighting prevents a burst of short blocks at the end of the
        // session from pulling the estimate.
        val med0 = Numeric.weightedMedian(fsArr, wArr)
        var rejected = 0
        val keptFs = ArrayList<Double>(fsArr.size)
        val keptW = ArrayList<Double>(fsArr.size)
        for (i in fsArr.indices) {
            if (med0 > 0.0 && abs(fsArr[i] - med0) / med0 > outlierTol) {
                rejected++
            } else {
                keptFs.add(fsArr[i]); keptW.add(wArr[i])
            }
        }
        val fsSession = if (keptFs.isEmpty()) med0
        else Numeric.weightedMedian(keptFs.toDoubleArray(), keptW.toDoubleArray())
        return FsEstimate(
            fsSessionHz = fsSession,
            fsNominalHz = nominalHz,
            blocksRejected = rejected,
            clockDriftPpm = 0.0,
            clockDriftSuspect = false,
        )
    }

    /**
     * Drift between the `SensorEvent.timestamp` scale and the wall clock, in **ppm** (§3.4).
     *
     * Some OEMs exclude suspend time from `SensorEvent.timestamp`: the two scales then diverge
     * slowly. The consequence is not cosmetic — the merge with the Health Connect hypnogram
     * shifts, which moves CLMs from one stage to another and falsifies the PLMS / PLMW split.
     *
     * @param wallMs `startWallMs` of each chunk.
     * @param eventNs `firstEventTimestampNs` of the same chunk.
     * @return `(slope - 1) x 1e6`. `NaN` if fewer than two usable anchors.
     */
    fun clockDrift(wallMs: LongArray, eventNs: LongArray): Double {
        require(wallMs.size == eventNs.size) { "different sizes" }
        if (wallMs.size < 2) return Double.NaN
        val x = DoubleArray(wallMs.size) { (eventNs[it] - eventNs[0]).toDouble() }
        val y = DoubleArray(wallMs.size) { (wallMs[it] - wallMs[0]).toDouble() * 1e6 } // ms -> ns
        val slope = Numeric.slope(x, y)
        return if (slope.isNaN()) Double.NaN else (slope - 1.0) * 1e6
    }

    /**
     * Threshold of §3.4: a slope departing from 1 by more than 1e-4 (i.e. more than 2.9 s over
     * 8 h) must raise `CLOCK_DRIFT`.
     */
    fun driftSuspect(ppm: Double): Boolean = !ppm.isNaN() && abs(ppm) > 100.0
}

/**
 * Step 0 parameters. Default values = table §6.1, to the unit.
 *
 * The last three fields (off-body detection) appear in no table of the specification: §5.2 only
 * describes test scenario T8 ("watch on the table for 10 min, constant gravity + noise only,
 * exclusion from the numerator **and** from the denominator"). The values retained transcribe that
 * scenario and are flagged as **interpretation**.
 */
data class TimelineConfig(
    val targetFsHz: Double = 50.0,
    val gapMicroSec: Double = 0.10,
    val gapSegmentSec: Double = 2.0,
    val settleSec: Double = 2.0,
    val warmupSec: Double = 5.0,
    val fsOutlierTol: Double = 0.05,
    val integrity: IntegrityConfig = IntegrityConfig(),
    /** INTERPRETATION — analysis window for absolute immobility for the off-body. */
    val offBodyWinSec: Double = 60.0,
    /**
     * INTERPRETATION — below this deviation on the three axes, nothing moves at all. Read once the
     * `offBodyTrimFraction` of samples farthest from the window's median are set aside.
     */
    val offBodySdG: Float = 0.005f,
    /** INTERPRETATION — minimum duration of an off-body stretch, modelled on test T8. */
    val offBodyMinSec: Double = 600.0,
    /**
     * Share of each window set aside before its deviation is compared to `offBodySdG`: 2 %, that
     * is 1.2 s per minute. A knock on the table (a few tenths of a second) or a phone notification
     * buzzing beside the watch (two pulses, under a second) is set aside; a series of leg
     * movements, which fills several seconds of every minute, is not. Choice argued, not published.
     */
    val offBodyTrimFraction: Double = 0.02,
    /**
     * Number of equal parts of a window whose medians must agree to within `offBodyDriftG`: three
     * parts of 20 s. Twenty seconds hold four to six periods of a 0.2-0.3 Hz sway of the support,
     * which the median averages out, and 1 000 samples, which pin the median to a few hundredths
     * of a milli-g. Choice argued, not published.
     */
    val offBodyParts: Int = 3,
    /**
     * Largest change of orientation, on each axis, that a case at rest may show: between the
     * medians of the parts of a window, and between the medians of two consecutive still windows.
     * One quantisation step of the format, 1/2048 g = 0.49 mg, a tilt of 0.028 degree.
     *
     * Why that size. The median of 1 000 samples of 0.75-1.5 mg sensor noise is known to within
     * 0.03-0.06 mg, so one step leaves the case at rest a margin of about ten times its own
     * statistical noise; it also absorbs the residue of a slow sway of the support and a case that
     * cools after leaving the ankle, provided its offset moves less than about 0.5 mg per minute
     * (a hypothesis on the thermal coefficient of the MEMS). A leg drifting by 0.1
     * degree RMS — whether its time constant is 2 or 10 minutes — moves farther than that within a
     * minute or two most of the time. Measured on the generator in `docs/07-validation.md` §4.6;
     * the ankle drift there is the generator's model. Choice argued, not published.
     */
    val offBodyDriftG: Double = 1.0 / BlockFlags.LSB_PER_G,
) {
    /**
     * This configuration with `offBodyDriftG` widened to one native step of the sensor that
     * recorded the night, rounded up to the format's step, and never below one format step
     * (revue finale, constat 4).
     *
     * The bound of one format step assumes the sensor's noise spans that step, so that the median
     * of a third of a window moves smoothly. A sensor whose own step is coarser (± 16 g on 14 bits
     * is about 2 mg) and whose noise is smaller than it puts a case at rest between two of its
     * levels: the median jumps by a whole native step from one third to the next, and the table
     * was never found — table time counted as worn, a diluted index. The step is the sensor's
     * resolution, which the watch writes into every chunk header. A coarser bound also lets a
     * stiller leg pass for a table; that is the price of a coarser sensor, not of this rule.
     *
     * The resolution is the manufacturer's declaration, and nothing checks it. Above
     * [MAX_PLAUSIBLE_STEP_G] it is read as an error, not a step, and the configuration stays as it
     * is (revue finaux, constat 3): a header carrying the range, or a unit slip, set the bound at
     * tens of milli-g, and every still minute of sleep became a table.
     *
     * @param resolutionMs2 `Sensor.getResolution()` in m/s², as the chunk header carries it;
     *   null, zero, not finite or above [MAX_PLAUSIBLE_STEP_G] leaves the configuration as it is.
     */
    fun forSensorResolution(resolutionMs2: Float?): TimelineConfig {
        if (resolutionMs2 == null || !resolutionMs2.isFinite() || resolutionMs2 <= 0f) return this
        val stepG = resolutionMs2 / G_IN_MS2
        if (stepG > MAX_PLAUSIBLE_STEP_G) return this
        val lsb = 1.0 / BlockFlags.LSB_PER_G
        val steps = kotlin.math.ceil(stepG / lsb - 1e-6)
        return copy(offBodyDriftG = max(offBodyDriftG, steps * lsb))
    }

    companion object {
        /** Standard gravity, the unit `Sensor.getResolution()` is divided by to give g. */
        private const val G_IN_MS2 = 9.80665

        /**
         * INTERPRETATION — the coarsest native step read as a step: 8 mg. The coarsest setting of
         * the accelerometers found in watches, ± 16 g on 12 bits, has a step of 7.8 mg; the common
         * ones (± 8 g or ± 16 g on 14 to 16 bits) are 0.24 to 2 mg. A coarser declared resolution is
         * more likely the range or a unit error than a step, and at that size the bound would
         * already swallow the still leg it must tell from a table. Choice argued, not published.
         */
        const val MAX_PLAUSIBLE_STEP_G = 0.008
    }
}

/**
 * Step 0 — timeline reconstruction.
 *
 * **This is the trickiest function of the preliminary stage.** Everything that follows (CLM
 * durations, IMI, PLMI denominator) is read as indices of the grid produced here: an offset of
 * half a hole falsifies the entire night without ever raising an exception.
 *
 * Structuring choice (§3.4, second point): we **resample onto a fixed grid** at `targetFsHz`
 * rather than adapting the filter coefficients to a varying `fs`. Adapting the filters would force
 * recomputing the biquads mid-session, which produces a transient at each recomputation — we would
 * be replacing a 5 % bias by localised artefacts, that is to say by false positives. Linear
 * interpolation costs **at most 1.8 %** of point-to-point attenuation at 3 Hz and makes everything
 * else exact.
 *
 * This comment long announced "0.2 % for a resampling ratio below 1.06". The specification
 * formally withdrew that sentence on 2026-07-31 (`ALGO-v2.md` §2 step 0, correction box): it is
 * not the resampling ratio that governs the attenuation but the **source sampling period**, and
 * even averaged over a uniform phase — the only reading that could have justified 0.2 % — it stays
 * around 1.1 %. The figure was therefore wrong by an order of magnitude, and it survived here past
 * its own retraction.
 */
object TimelineBuilder {

    /**
     * @param sessionClosedCleanly INTERPRETATION — [SampleBlock] carries no end-of-session marker
     *   (the format is append-only, there is no header patch on close). The caller — that is to
     *   say the `:phone` adapter, which has seen the file — is the only one that knows whether the
     *   night ended properly. By default we assume it did, so that a synthetic night is not
     *   wrongly flagged as truncated; `:phone` must pass `false` as soon as the last chunk is
     *   incomplete or the session has been killed.
     */
    fun build(
        blocks: List<SampleBlock>,
        nominalHz: Double,
        cfg: TimelineConfig = TimelineConfig(),
        sessionClosedCleanly: Boolean = true,
    ): Timeline {
        val (accepted, integrity) = Integrity.check(blocks, nominalHz, cfg.integrity)
        val fsEst = Rate.estimate(accepted, nominalHz, cfg.fsOutlierTol)

        if (accepted.isEmpty()) return emptyTimeline(cfg, fsEst, integrity)

        val fsTarget = cfg.targetFsHz
        // Reference rate for measuring a hole: the measured session `fs`, never the nominal one.
        // If either of the two is absurd we fall back on the nominal, for want of better.
        val fsSrc = if (fsEst.fsSessionHz.isFinite() && fsEst.fsSessionHz > 1.0) fsEst.fsSessionHz else nominalHz
        val stepSrcNs = 1e9 / fsSrc
        // The step of each block on its own, because the rate can change during the night (the
        // watch falls back from 50 to 25 Hz): against the step of the session, every interval of
        // the slower blocks would read as a hole of one sample.
        val stepNs = DoubleArray(accepted.size) { ownStepNs(accepted[it], stepSrcNs) }

        val t0Ns = sampleTimeNs(accepted[0], 0)
        val lastBlock = accepted.last()
        val tEndNs = sampleTimeNs(lastBlock, lastBlock.x.size - 1)
        val n = (((tEndNs - t0Ns).toDouble() * fsTarget / 1e9).toInt() + 1).coerceAtLeast(1)

        val gx = FloatArray(n); val gy = FloatArray(n); val gz = FloatArray(n)

        val microGapNs = cfg.gapMicroSec * 1e9
        val segmentGapNs = cfg.gapSegmentSec * 1e9

        val gaps = ArrayList<Gap>()

        // --- Filling the grid with a two-pointer cursor ----------------------------------
        // We never materialise the sequence of source samples: `(b, i)` suffices, and the
        // monotonicity guaranteed by step −1 means the cursor only moves forward.
        var cb = 0
        var ci = 0
        var nanRunStart = -1
        var nanRunPairB = -1
        var nanRunPairI = -1
        var nanRunExcessNs = 0.0

        fun closeNanRun(endExclusive: Int) {
            if (nanRunStart < 0) return
            val excessSec = nanRunExcessNs / 1e9
            val kind = if (nanRunExcessNs > segmentGapNs) GapKind.SEGMENT_BREAK else GapKind.BLIND
            gaps.add(Gap(nanRunStart, endExclusive, kind, excessSec))
            nanRunStart = -1
        }

        for (k in 0 until n) {
            val tk = t0Ns + Math.round(k * 1e9 / fsTarget)
            // Advance as long as the NEXT sample is still <= tk.
            while (true) {
                val nb: Int
                val ni: Int
                if (ci + 1 < accepted[cb].x.size) { nb = cb; ni = ci + 1 }
                else if (cb + 1 < accepted.size) { nb = cb + 1; ni = 0 }
                else break
                if (sampleTimeNs(accepted[nb], ni) <= tk) { cb = nb; ci = ni } else break
            }
            val hasNext: Boolean
            val nb: Int
            val ni: Int
            if (ci + 1 < accepted[cb].x.size) { hasNext = true; nb = cb; ni = ci + 1 }
            else if (cb + 1 < accepted.size) { hasNext = true; nb = cb + 1; ni = 0 }
            else { hasNext = false; nb = -1; ni = -1 }

            val tCur = sampleTimeNs(accepted[cb], ci)
            if (!hasNext) {
                // Last sample of the session: the grid stops on it by construction.
                if (nanRunStart >= 0) closeNanRun(k)
                gx[k] = accepted[cb].x[ci]; gy[k] = accepted[cb].y[ci]; gz[k] = accepted[cb].z[ci]
                continue
            }
            val tNext = sampleTimeNs(accepted[nb], ni)
            val localStepNs = max(stepNs[cb], stepNs[nb])
            val excessNs = (tNext - tCur).toDouble() - localStepNs

            if (excessNs <= microGapNs) {
                // Micro hole (< 0.10 s, i.e. 5 samples): silent linear interpolation. Shorter than
                // the fastest characteristic of a CLM (T_rise >= 0.15 s), therefore no detectable
                // artefact — it is the only case where we manufacture data.
                if (nanRunStart >= 0) closeNanRun(k)
                val span = (tNext - tCur).toDouble()
                val u = if (span > 0.0) ((tk - tCur).toDouble() / span).coerceIn(0.0, 1.0) else 0.0
                val a = accepted[cb]; val bnx = accepted[nb]
                gx[k] = lerp(a.x[ci], bnx.x[ni], u)
                gy[k] = lerp(a.y[ci], bnx.y[ni], u)
                gz[k] = lerp(a.z[ci], bnx.z[ni], u)
            } else if ((tk - tCur).toDouble() * 2.0 <= localStepNs) {
                // Grid point situated less than half a sample from the last valid sample BEFORE
                // the hole: we copy that sample instead of losing it. Without this case, the hole
                // would eat a real sample at its left edge and the segment boundary would fall one
                // notch too early.
                if (nanRunStart >= 0) closeNanRun(k)
                gx[k] = accepted[cb].x[ci]; gy[k] = accepted[cb].y[ci]; gz[k] = accepted[cb].z[ci]
            } else {
                // Real hole: NaN. The movement channel will treat them as zeros, the gravity
                // channel will hold the last value (step 1); the denominator removes them.
                if (nanRunStart >= 0 && (nanRunPairB != cb || nanRunPairI != ci)) closeNanRun(k)
                if (nanRunStart < 0) {
                    nanRunStart = k
                    nanRunPairB = cb; nanRunPairI = ci
                    nanRunExcessNs = excessNs
                }
                gx[k] = Float.NaN; gy[k] = Float.NaN; gz[k] = Float.NaN
            }
        }
        closeNanRun(n)

        // The MICRO holes are reported for diagnostics but exclude nothing: their index bounds are
        // computed by the direct formula, to within +/-1 sample. The BLIND and SEGMENT_BREAK
        // holes, on the other hand, come from the NaN stretches actually written, so are exact —
        // it is on them alone that segments, blind zones and the denominator rest.
        collectMicroGaps(accepted, t0Ns, fsTarget, stepNs, microGapNs, n, gaps)
        gaps.sortBy { it.fromIdx }

        val signal = TriAxial(fsTarget, t0Ns, gx, gy, gz)

        // --- Segments -------------------------------------------------------------------
        val segments = Segment.between(gaps, n)

        // --- Blind zones -----------------------------------------------------------------
        // Two origins gathered in the same list, because they have exactly the same downstream
        // effect (no CLM can begin or end there, and the time is removed from the denominator):
        //  a) the BLIND holes, widened by `settleSec` on each side — the filter rings as much
        //     after a hole as after a start;
        //  b) the first `warmupSec` seconds of EVERY segment. §2 step 1 excludes them from the
        //     analysis and from the denominator; filing them here avoids duplicating that rule in
        //     the detector, the mask and the index computation — three places where forgetting it
        //     would be silent.
        val settleSamples = Numeric.samples(cfg.settleSec, fsTarget)
        val warmupSamples = Numeric.samples(cfg.warmupSec, fsTarget)
        val blind = ArrayList<Segment>()
        for (seg in segments) {
            val head = min(seg.toIdx, seg.fromIdx + warmupSamples)
            if (head > seg.fromIdx) blind.add(Segment(seg.fromIdx, head))
        }
        for (g in gaps) {
            if (g.kind != GapKind.BLIND) continue
            val seg = segments.firstOrNull { g.fromIdx >= it.fromIdx && g.fromIdx < it.toIdx } ?: continue
            val lo = max(seg.fromIdx, g.fromIdx - settleSamples)
            val hi = min(seg.toIdx, g.toIdx + settleSamples)
            if (hi > lo) blind.add(Segment(lo, hi))
        }
        val blindZones = mergeSegments(blind)

        // --- Off-body ---------------------------------------------------------------------
        val offBody = detectOffBody(signal, segments, cfg)

        // --- Analysable time ---------------------------------------------------------------
        val analysable = BooleanArray(n)
        for (seg in segments) for (i in seg.fromIdx until seg.toIdx) analysable[i] = true
        for (z in blindZones) for (i in z.fromIdx until z.toIdx) analysable[i] = false
        for (z in offBody) for (i in z.fromIdx until z.toIdx) analysable[i] = false
        for (i in 0 until n) if (gx[i].isNaN()) analysable[i] = false
        var analysableCount = 0
        for (i in 0 until n) if (analysable[i]) analysableCount++

        // A night whose last blocks were rejected ends on a hole: it is truncated in the sense of
        // §3.7.2, even if the file was closed properly.
        val endsOnGap = gaps.lastOrNull()?.let { it.toIdx >= n } ?: false
        val truncated = !sessionClosedCleanly || endsOnGap

        return Timeline(
            signal = signal,
            gaps = gaps,
            segments = segments,
            blindZones = blindZones,
            fs = fsEst,
            offBody = offBody,
            integrity = integrity,
            analysableSec = analysableCount / fsTarget,
            truncated = truncated,
        )
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Instant of sample `i` of the block, by exact interpolation of the header:
     * `t = tFirst + round(i x (tLast - tFirst) / (N - 1))`.
     *
     * This is the formula of §2 step 0, and **not** `tFirst + i/fs`: the hardware FIFO samples
     * uniformly between the two bounds of the block, but the real rate of a block can differ from
     * the session rate by a few ppm. Using `1/fs` would accumulate that difference until the end
     * of the block.
     */
    private fun sampleTimeNs(b: SampleBlock, i: Int): Long {
        val n = b.x.size
        if (n <= 1) return b.tFirstNs
        return b.tFirstNs + Math.round(i.toDouble() * (b.tLastNs - b.tFirstNs).toDouble() / (n - 1))
    }

    private fun ownStepNs(b: SampleBlock, sessionStepNs: Double): Double {
        val n = b.x.size
        val span = (b.tLastNs - b.tFirstNs).toDouble()
        return if (n >= 2 && span > 0.0) span / (n - 1) else sessionStepNs
    }

    private fun lerp(a: Float, b: Float, u: Double): Float =
        (a.toDouble() + u * (b.toDouble() - a.toDouble())).toFloat()

    private fun collectMicroGaps(
        accepted: List<SampleBlock>,
        t0Ns: Long,
        fsTarget: Double,
        stepNs: DoubleArray,
        microGapNs: Double,
        n: Int,
        out: MutableList<Gap>,
    ) {
        var prevT = Long.MIN_VALUE
        var prevStep = 0.0
        for ((k, b) in accepted.withIndex()) {
            val cnt = b.x.size
            if (cnt < 1) continue
            val tFirst = sampleTimeNs(b, 0)
            if (prevT != Long.MIN_VALUE) {
                val step = max(prevStep, stepNs[k])
                val excess = (tFirst - prevT).toDouble() - step
                // Strictly positive: a perfect chaining is not a hole.
                if (excess > step * 0.5 && excess <= microGapNs) {
                    val from = ((prevT - t0Ns).toDouble() * fsTarget / 1e9).toInt() + 1
                    val to = ((tFirst - t0Ns).toDouble() * fsTarget / 1e9).toInt() + 1
                    if (to > from) {
                        out.add(Gap(from.coerceIn(0, n), to.coerceIn(0, n), GapKind.MICRO, excess / 1e9))
                    }
                }
            }
            prevT = sampleTimeNs(b, cnt - 1)
            prevStep = stepNs[k]
        }
    }

    /** Merges and sorts a list of intervals, absorbing the overlaps. */
    internal fun mergeSegments(src: List<Segment>): List<Segment> {
        if (src.isEmpty()) return emptyList()
        val sorted = src.sortedWith(compareBy({ it.fromIdx }, { it.toIdx }))
        val out = ArrayList<Segment>(sorted.size)
        var cur = sorted[0]
        for (i in 1 until sorted.size) {
            val s = sorted[i]
            cur = if (s.fromIdx <= cur.toIdx) Segment(cur.fromIdx, max(cur.toIdx, s.toIdx)) else {
                out.add(cur); s
            }
        }
        out.add(cur)
        return out
    }

    /**
     * Off-body — INTERPRETATION.
     *
     * The specification only defines off-body by its test scenario (T8: "watch on the table for
     * 10 min, constant gravity + noise only"). Off-body is an **absolute immobility** detection:
     * over windows of `offBodyWinSec`, each of the three axes is indistinguishable from the
     * sensor's own noise (see [isStill]), and this lasts at least `offBodyMinSec`.
     *
     * The block's `FLAG_OFF_BODY` flag is deliberately **not** read. The watch sets it from its
     * off-body sensor, which relies on optical and capacitive sensing designed for the wrist; at
     * the ankle its behaviour is undocumented and most likely reads "not worn" permanently
     * (`docs/04-architecture.md`, stop conditions). The recording side logs the flag and never
     * acts on it; trusting it here would remove a whole night from the analysable time on the
     * word of that sensor (audit finding R1, 2026-12-18). It stays in the blocks for diagnosis.
     *
     * The threshold is deliberately far lower than that of the immobility mask (§3.6): a sleeping
     * ankle is never totally immobile — breathing, micro-adjustments, tone — whereas a watch left
     * on a table produces only the MEMS noise. Confusing the two would cost dearly in both
     * directions: counting table time as sleep inflates the denominator and deflates the PLMI;
     * excluding genuinely quiet sleep raises it.
     */
    private fun detectOffBody(
        signal: TriAxial,
        segments: List<Segment>,
        cfg: TimelineConfig,
    ): List<Segment> {
        val fs = signal.fsHz
        val win = Numeric.samples(cfg.offBodyWinSec, fs)
        val minSamples = Numeric.samples(cfg.offBodyMinSec, fs)
        val candidates = ArrayList<Segment>()

        for (seg in segments) {
            var runStart = -1
            // Medians of the previous window, when it passed the within-window test: a case at
            // rest keeps its orientation from one minute to the next as well as within one.
            var prev: DoubleArray? = null
            var w = seg.fromIdx
            while (w < seg.toIdx) {
                val hi = min(seg.toIdx, w + win)
                val med = stillMedians(signal, w, hi, cfg)
                var still = med != null
                if (med != null && prev != null) {
                    for (a in 0 until 3) if (abs(med[a] - prev[a]) > cfg.offBodyDriftG) still = false
                }
                prev = med
                if (still) {
                    if (runStart < 0) runStart = w
                } else {
                    if (runStart >= 0 && w - runStart >= minSamples) candidates.add(Segment(runStart, w))
                    // A case put down in another orientation: this window breaks the previous run
                    // but is itself at rest, so the next run starts here and not one window later.
                    runStart = if (med != null) w else -1
                }
                w = hi
            }
            if (runStart >= 0 && seg.toIdx - runStart >= minSamples) candidates.add(Segment(runStart, seg.toIdx))
        }

        return mergeSegments(candidates)
    }

    /**
     * A window is "still" when, on each of the three axes, it looks like a case at rest: the
     * sensor's own noise around a fixed orientation. Two conditions, both required:
     *
     *  1. the deviation over the window, once the `offBodyTrimFraction` of samples farthest from
     *     its median are set aside, is below `offBodySdG` (5 mg) — nothing moves at all;
     *  2. the medians of its `offBodyParts` parts agree to within `offBodyDriftG` (one
     *     quantisation step) — the orientation does not drift. [detectOffBody] applies the same
     *     bound between consecutive windows.
     *
     * Condition 1 alone confused a watch on a table with a leg asleep and holding still: 5 mg is
     * a tilt drift of 0.29 degree (audit finding S2). What a leg has and a case at rest has not is
     * a slow drift of its orientation, over minutes; condition 2 reads that drift on medians,
     * which a brief transient barely moves and a sway of a few tenths of a hertz averages out.
     *
     * The previous form of condition 2 (2026-12-18, morning) compared the plain deviation over 60 s
     * with the median deviation over 1 s. It was blind to a drift whose time constant is long
     * against a minute, and a single 20 mg knock per minute or a 1 mg sway of the support was
     * enough for a watch on a table never to be found (audit findings R2 and R3, measured in
     * `docs/07-validation.md` §4.6).
     *
     * What remains: a leg that holds its orientation to within a few hundredths of a degree for
     * ten minutes is, to an accelerometer, a case on a table; and a stationary vibration of the
     * leg under 5 mg (a tremor) is not told apart from a vibrating support.
     *
     * @return the median of each axis over the window when it is still, `null` otherwise.
     */
    private fun stillMedians(s: TriAxial, from: Int, to: Int, cfg: TimelineConfig): DoubleArray? {
        val parts = cfg.offBodyParts.coerceAtLeast(1)
        if (to - from < 2 * parts) return null
        val axes = arrayOf(s.x, s.y, s.z)
        val out = DoubleArray(3)
        for ((ai, a) in axes.withIndex()) {
            val v = finiteValues(a, from, to)
            if (v.size < 2 * parts) return null
            val sorted = v.copyOf().also { it.sort() }
            val m = medianOfSorted(sorted, 0, sorted.size)
            val sd = trimmedSd(v, m, cfg.offBodyTrimFraction)
            if (sd.isNaN() || sd >= cfg.offBodySdG) return null
            var lo = Double.POSITIVE_INFINITY
            var hi = Double.NEGATIVE_INFINITY
            val len = v.size / parts
            for (p in 0 until parts) {
                val part = v.copyOfRange(p * len, if (p == parts - 1) v.size else (p + 1) * len)
                part.sort()
                val pm = medianOfSorted(part, 0, part.size)
                lo = min(lo, pm); hi = max(hi, pm)
            }
            if (hi - lo > cfg.offBodyDriftG) return null
            out[ai] = m
        }
        return out
    }

    /** The finite samples of [a] over `[from, to)`, in order; holes (NaN) are skipped. */
    private fun finiteValues(a: FloatArray, from: Int, to: Int): DoubleArray {
        var cnt = 0
        for (i in from until to) if (!a[i].isNaN()) cnt++
        val out = DoubleArray(cnt)
        var k = 0
        for (i in from until to) { val x = a[i]; if (!x.isNaN()) out[k++] = x.toDouble() }
        return out
    }

    private fun medianOfSorted(v: DoubleArray, from: Int, to: Int): Double {
        val n = to - from
        val m = from + n / 2
        return if (n % 2 == 1) v[m] else 0.5 * (v[m - 1] + v[m])
    }

    /**
     * Standard deviation of [v] once the [trim] share of samples farthest from [median] are set
     * aside. NaN below two samples kept.
     */
    private fun trimmedSd(v: DoubleArray, median: Double, trim: Double): Double {
        val dev = DoubleArray(v.size) { abs(v[it] - median) }
        dev.sort()
        val keep = ((1.0 - trim) * v.size).toInt().coerceIn(2, v.size)
        val cutoff = dev[keep - 1]
        var sum = 0.0; var sum2 = 0.0; var cnt = 0
        for (x in v) {
            if (abs(x - median) > cutoff) continue
            sum += x; sum2 += x * x; cnt++
        }
        if (cnt < 2) return Double.NaN
        val mean = sum / cnt
        return sqrt(max(0.0, sum2 / cnt - mean * mean))
    }

    private fun emptyTimeline(cfg: TimelineConfig, fs: FsEstimate, integrity: IntegrityReport) = Timeline(
        signal = TriAxial(cfg.targetFsHz, 0L, FloatArray(0), FloatArray(0), FloatArray(0)),
        gaps = emptyList(),
        segments = emptyList(),
        blindZones = emptyList(),
        fs = fs,
        offBody = emptyList(),
        integrity = integrity,
        analysableSec = 0.0,
        truncated = true,
    )
}
