package com.pendulum.phone.health

/**
 * Deduplication of the Health Connect sleep sessions.
 *
 * ### The counter-intuitive fact everything follows from
 *
 * `readRecords()` **deduplicates nothing**: it returns every record from every source. If Samsung
 * Health and Sleep as Android have both written the night, we get two overlapping sessions.
 * Naively concatenating their stages gives an incoherent hypnogram and a roughly doubled TST —
 * hence an aPLM-i divided by two, **without the slightest warning**. Nothing in the API flags the
 * problem.
 *
 * `aggregate()`, for its part, does deduplicate, according to the application priority set by the
 * user. But all it can return is `SLEEP_DURATION_TOTAL`: **no aggregation returns the stages.** It
 * therefore serves as a cross-check (§6, step 1) and not as a source.
 *
 * ### The golden rule
 *
 * **One source and one only for a given night. We never merge the stages of two sources.** Two
 * hypnograms that contradict each other are not averaged: one of them is chosen. The selection
 * order is the one in `docs/workings/SLEEP-SOURCES.md` §6:
 *
 *  1. the preferred source set by the user, if it covers >= 50 % of the window;
 *  2. otherwise the one with the most **distinct stage types** — a real hypnogram beats a duration
 *     disguised as a hypnogram;
 *  3. on a tie, the longest coverage by the stages.
 *
 * "Source" means **application**, not record. A provider that loses contact in the middle of the
 * night writes it as two sessions; those fragments are joined before the selection
 * ([joinFragments]), so that the night is judged and kept whole. Keeping only one of them threw
 * away part of the denominator and could leave the night short of the minimum sleep time for no
 * reason the user could see (Neon review, finding 13b). Two records of one application that
 * overlap are never joined: that is a rewrite, and the better one is chosen as between two
 * applications.
 *
 * The Health Connect system priority is **not** a safety net: Google states that reading
 * applications remain free to read everything and to merge it their own way. So this is Pendulum's
 * job, not the platform's.
 */
object SleepSourceSelector {

    /**
     * One stage, as Health Connect returns it. Gaps between stages are allowed.
     *
     * @param declared `false` for a span Pendulum made up to stand for a fragment that published no
     *   stage ([joinFragments]). It keeps the hypnogram honest about where the sleep is, but it is
     *   not something the provider said: it must not count as a stage type, as stage coverage, or
     *   be reported as a provider stage.
     */
    data class StageSpan(
        val startMs: Long,
        val endMs: Long,
        val stageType: Int,
        val declared: Boolean = true,
    )

    /**
     * A candidate session.
     *
     * @param packageName `metadata.dataOrigin.packageName`. **Recorded systematically**: without
     *   it an abnormal night is undebuggable — we do not even know which application wrote the
     *   hypnogram that was used.
     * @param lastModifiedMs `metadata.lastModifiedTime`. This is the field that gives away a
     *   rewrite after the fact: some providers update an already published session, and a night
     *   read at T+1 h can differ from the same night at T+8 h.
     */
    data class Candidate(
        val recordId: String,
        val packageName: String,
        val startMs: Long,
        val endMs: Long,
        val lastModifiedMs: Long,
        val stages: List<StageSpan>,
        /**
         * The `[start, end]` extents the night is really made of. A single record is its own
         * extent; a night joined from fragments ([joinFragments]) lists each fragment, because
         * [startMs]..[endMs] also spans the time between them, when nothing was recorded.
         */
        val extents: List<Pair<Long, Long>> = listOf(startMs to endMs),
    ) {
        /** Time actually covered by the record(s): the sum of the fragments, gaps excluded. */
        val durationMs: Long get() = extents.sumOf { (it.second - it.first).coerceAtLeast(0L) }

        /** The stages the source itself published, without the spans made up to fill a fragment. */
        val declaredStages: List<StageSpan> get() = stages.filter { it.declared }

        /** Distinct stage types, `STAGE_TYPE_UNKNOWN` (0) excluded: it tells us nothing. */
        val distinctStageTypes: Int
            get() = declaredStages.asSequence().map { it.stageType }.filter { it != STAGE_TYPE_UNKNOWN }
                .distinct().count()

        /** Duration covered by stages. Can be far below the duration of the session. */
        val stageCoverageMs: Long
            get() = declaredStages.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }
    }

    const val STAGE_TYPE_UNKNOWN = 0

    /** Overlap threshold beyond which the preferred source wins outright. */
    const val PREFERRED_MIN_OVERLAP = 0.50

    data class Selection(
        val chosen: Candidate?,
        val rejected: List<Candidate>,
        val reason: String,
    )

    /**
     * @param windowStartMs,windowEndMs the recording window of the ankle watch. It is the frame of
     *   reference: a 2 pm nap session that does not overlap it does not concern this night,
     *   whatever its quality.
     * @param preferredPackage the source chosen by the user in the settings, or `null`.
     */
    fun select(
        candidates: List<Candidate>,
        windowStartMs: Long,
        windowEndMs: Long,
        preferredPackage: String?,
    ): Selection {
        // Sessions that do not overlap the night at all are excluded from the outset: keeping them
        // would let an afternoon nap into the denominator.
        val overlapping = candidates.filter { overlapMs(it, windowStartMs, windowEndMs) > 0L }
        if (overlapping.isEmpty()) {
            return Selection(null, candidates, "NO_OVERLAPPING_SESSION")
        }

        val windowLen = (windowEndMs - windowStartMs).coerceAtLeast(1L)
        val ranking = ranking(windowStartMs, windowEndMs)
        val nights = joinFragments(overlapping, ranking)
        // What the chosen night was made of: `rejected` lists the records that were NOT used.
        fun rejectedBesides(chosen: Candidate): List<Candidate> {
            val used = nights.getValue(chosen)
            return overlapping.filter { c -> used.none { it === c } }
        }

        preferredPackage?.let { pref ->
            val best = nights.keys
                .filter { it.packageName == pref }
                .maxByOrNull { overlapMs(it, windowStartMs, windowEndMs) }
            if (best != null &&
                overlapMs(best, windowStartMs, windowEndMs).toDouble() / windowLen >= PREFERRED_MIN_OVERLAP
            ) {
                return Selection(best, rejectedBesides(best), "PREFERRED_SOURCE")
            }
        }

        val chosen = nights.keys.sortedWith(ranking).first()

        val reason = if (chosen.distinctStageTypes >= 2) "MORE_STAGES" else "DURATION_ONLY"
        return Selection(chosen, rejectedBesides(chosen), reason)
    }

    /**
     * Deterministic and total order: number of stage types, then coverage, then overlap, then
     * package name. The last three criteria only exist to break ties — without them, two successive
     * reads of the same data could choose different sources depending on the order the API
     * returned them in, and two analyses of the same night would not give the same figure.
     */
    private fun ranking(windowStartMs: Long, windowEndMs: Long): Comparator<Candidate> =
        compareByDescending<Candidate> { it.distinctStageTypes }
            .thenByDescending { it.stageCoverageMs }
            .thenByDescending { overlapMs(it, windowStartMs, windowEndMs) }
            .thenBy { it.packageName }
            .thenBy { it.recordId }

    /**
     * Joins the fragments of one application's night: per package, the records are taken in
     * [ranking] order and each one is added to the night unless it overlaps a record already in
     * it. A record that overlaps is left as a candidate of its own — a rewrite, never summed.
     *
     * The joined night spans the first start to the last end; its stages are concatenated, so the
     * time between two fragments carries no stage — a hypnogram gap, handled by the hole policy
     * like any other. A fragment with no stage of its own contributes a single `STAGE_SLEEPING`
     * span over its extent, marked as not declared so that it never counts as a stage of the
     * source. Its `recordId` lists the records in time order: a fragment synchronised later
     * changes it, and a changed record is exactly what triggers a rescore.
     *
     * @return each candidate night, mapped to the records it is made of (itself, when alone).
     */
    private fun joinFragments(
        overlapping: List<Candidate>,
        ranking: Comparator<Candidate>,
    ): Map<Candidate, List<Candidate>> {
        val out = LinkedHashMap<Candidate, List<Candidate>>()
        for ((_, records) in overlapping.groupBy { it.packageName }.toSortedMap()) {
            val night = ArrayList<Candidate>()
            for (r in records.sortedWith(ranking)) {
                if (night.none { it.startMs < r.endMs && r.startMs < it.endMs }) night += r
                else out[r] = listOf(r)
            }
            if (night.size == 1) {
                out[night[0]] = night
                continue
            }
            val parts = night.sortedBy { it.startMs }
            val joined = Candidate(
                recordId = parts.joinToString("+") { it.recordId },
                packageName = parts[0].packageName,
                startMs = parts.minOf { it.startMs },
                endMs = parts.maxOf { it.endMs },
                lastModifiedMs = parts.maxOf { it.lastModifiedMs },
                extents = parts.map { it.startMs to it.endMs },
                stages = parts.flatMap { part ->
                    // A fragment that declares no stages is a duration, not an absence: it becomes
                    // one generic "sleeping" stage over exactly its own extent. Without it the
                    // joined night would carry no stage at all, `Hypnogram.toWindows` would fall
                    // back on one SLEEP window from the first start to the last end — the gap
                    // between the fragments counted as sleep — and next to a fragment that does
                    // have stages, the one without would become an UNKNOWN hole and lose its sleep.
                    part.stages.ifEmpty {
                        listOf(
                            StageSpan(part.startMs, part.endMs, Hypnogram.STAGE_SLEEPING, declared = false)
                        )
                    }
                },
            )
            out[joined] = parts
        }
        return out
    }

    /**
     * Overlap, in milliseconds, between a session and the recording window. For a night joined
     * from fragments it is the sum over the fragments, not the overlap of the span that contains
     * them: the time between two fragments is not covered.
     */
    fun overlapMs(c: Candidate, windowStartMs: Long, windowEndMs: Long): Long =
        c.extents.sumOf { (start, end) ->
            (minOf(end, windowEndMs) - maxOf(start, windowStartMs)).coerceAtLeast(0L)
        }

    fun overlapFraction(c: Candidate, windowStartMs: Long, windowEndMs: Long): Double {
        val len = (windowEndMs - windowStartMs).coerceAtLeast(1L)
        return overlapMs(c, windowStartMs, windowEndMs).toDouble() / len
    }

    /**
     * The switching criterion of `docs/workings/SLEEP-SOURCES.md` §4, applied literally.
     *
     * A source is judged sufficient if it overlaps >= 50 % of the window, contains at least two
     * distinct stage types other than `UNKNOWN`, and if its stages cover >= 80 % of the session. A
     * failure on the overlap alone is a **latency** problem; a failure on the stages is a
     * **source** problem. The two are not repaired the same way, hence two distinct verdicts and
     * not a boolean.
     */
    fun verdictOf(c: Candidate, windowStartMs: Long, windowEndMs: Long): String {
        val overlapOk = overlapFraction(c, windowStartMs, windowEndMs) >= 0.50
        val stagesOk = c.distinctStageTypes >= 2
        val coverageOk = c.durationMs > 0 &&
            c.stageCoverageMs.toDouble() / c.durationMs >= 0.80
        return when {
            !overlapOk -> "LATENCY"
            !stagesOk -> "STAGES_MISSING"
            !coverageOk -> "HYPNOGRAM_GAPPY"
            else -> "OK"
        }
    }
}
