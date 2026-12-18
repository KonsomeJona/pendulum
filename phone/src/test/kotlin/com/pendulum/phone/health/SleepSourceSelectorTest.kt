package com.pendulum.phone.health

import com.pendulum.phone.health.SleepSourceSelector.Candidate
import com.pendulum.phone.health.SleepSourceSelector.StageSpan
import com.pendulum.algo.model.Stage
import com.pendulum.phone.ingest.TimeAnchor
import com.pendulum.phone.work.AnalysisParams
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Deduplication is the most counter-intuitive point of the Health Connect integration:
 * `readRecords()` deduplicates nothing. If two applications have written the night, we receive two
 * overlapping sessions, and concatenating them roughly doubles the sleep time — hence halves the
 * index, without the slightest warning.
 */
class SleepSourceSelectorTest {

    private val nightStart = 1_000_000_000L
    private val nightEnd = nightStart + 8 * 3_600_000L

    private fun stages(from: Long, count: Int, types: List<Int>): List<StageSpan> =
        (0 until count).map {
            StageSpan(from + it * 600_000L, from + (it + 1) * 600_000L, types[it % types.size])
        }

    private fun candidate(
        pkg: String,
        start: Long = nightStart,
        end: Long = nightEnd,
        stageTypes: List<Int> = listOf(4, 5, 6, 1),
        stageCount: Int = 40,
        lastModified: Long = 0L,
    ) = Candidate(
        recordId = "$pkg-rec",
        packageName = pkg,
        startMs = start,
        endMs = end,
        lastModifiedMs = lastModified,
        stages = if (stageCount == 0) emptyList() else stages(start, stageCount, stageTypes),
    )

    @Test
    fun `a single source is kept when two applications write the same night`() {
        val samsung = candidate("com.sec.android.app.shealth")
        val sleepAsAndroid = candidate("com.urbandroid.sleep")

        val s = SleepSourceSelector.select(
            listOf(samsung, sleepAsAndroid), nightStart, nightEnd, preferredPackage = null,
        )

        assertThat(s.chosen).isNotNull()
        assertThat(s.rejected).hasSize(1)
        // We never merge: the kept set plus the rejected set must cover the input exactly.
        assertThat(listOfNotNull(s.chosen) + s.rejected)
            .containsExactlyInAnyOrder(samsung, sleepAsAndroid)
    }

    @Test
    fun `the preferred source wins as soon as it covers half the window`() {
        val preferred = candidate("com.pref", start = nightStart, end = nightStart + 5 * 3_600_000L)
        val other = candidate("com.other")

        val s = SleepSourceSelector.select(
            listOf(other, preferred), nightStart, nightEnd, preferredPackage = "com.pref",
        )

        assertThat(s.chosen?.packageName).isEqualTo("com.pref")
        assertThat(s.reason).isEqualTo("PREFERRED_SOURCE")
    }

    @Test
    fun `the preferred source does not win if it covers almost nothing`() {
        // A 30 min session over an 8 h night: the preferred provider has plainly not synchronised.
        // Giving it priority would make a 30 min denominator and an index sixteen times too big.
        val preferredTooShort = candidate("com.pref", start = nightStart, end = nightStart + 1_800_000L)
        val complete = candidate("com.other")

        val s = SleepSourceSelector.select(
            listOf(preferredTooShort, complete), nightStart, nightEnd, preferredPackage = "com.pref",
        )

        assertThat(s.chosen?.packageName).isEqualTo("com.other")
    }

    @Test
    fun `a real hypnogram beats a duration disguised as a hypnogram`() {
        val durationOnly = candidate("com.duration", stageTypes = listOf(2), stageCount = 40)
        val realHypnogram = candidate("com.stages", stageTypes = listOf(4, 5, 6, 1), stageCount = 40)

        val s = SleepSourceSelector.select(
            listOf(durationOnly, realHypnogram), nightStart, nightEnd, preferredPackage = null,
        )

        assertThat(s.chosen?.packageName).isEqualTo("com.stages")
        assertThat(s.reason).isEqualTo("MORE_STAGES")
    }

    @Test
    fun `STAGE_TYPE_UNKNOWN does not count as a stage`() {
        // A source that fills the field without filling it in must not pass for a hypnogram: this
        // is the "distinctStageTypes = [0]" trap.
        val unknown = candidate("com.unknown", stageTypes = listOf(0), stageCount = 40)
        assertThat(unknown.distinctStageTypes).isEqualTo(0)
    }

    @Test
    fun `on a tie in stages, the longest coverage wins`() {
        val short = candidate("com.short", stageTypes = listOf(4, 5), stageCount = 10)
        val long = candidate("com.long", stageTypes = listOf(4, 5), stageCount = 40)

        val s = SleepSourceSelector.select(
            listOf(short, long), nightStart, nightEnd, preferredPackage = null,
        )
        assertThat(s.chosen?.packageName).isEqualTo("com.long")
    }

    @Test
    fun `the selection is deterministic on a perfect tie`() {
        // Two reads of the same data must choose the same source, whatever order the API returned
        // them in — otherwise two analyses of the same night would give two figures.
        val a = candidate("com.aaa")
        val b = candidate("com.bbb")

        val s1 = SleepSourceSelector.select(listOf(a, b), nightStart, nightEnd, null)
        val s2 = SleepSourceSelector.select(listOf(b, a), nightStart, nightEnd, null)

        assertThat(s1.chosen?.packageName).isEqualTo(s2.chosen?.packageName)
        assertThat(s1.chosen?.packageName).isEqualTo("com.aaa")
    }

    @Test
    fun `an afternoon nap does not concern the night`() {
        val nap = candidate(
            "com.nap",
            start = nightEnd + 6 * 3_600_000L,
            end = nightEnd + 7 * 3_600_000L,
        )
        val s = SleepSourceSelector.select(listOf(nap), nightStart, nightEnd, null)
        assertThat(s.chosen).isNull()
        assertThat(s.reason).isEqualTo("NO_OVERLAPPING_SESSION")
    }

    @Test
    fun `the verdict tells a latency problem from a stages problem`() {
        val tooShort = candidate("com.x", start = nightStart, end = nightStart + 1_800_000L)
        assertThat(SleepSourceSelector.verdictOf(tooShort, nightStart, nightEnd)).isEqualTo("LATENCY")

        val withoutStages = candidate("com.y", stageCount = 0)
        assertThat(SleepSourceSelector.verdictOf(withoutStages, nightStart, nightEnd))
            .isEqualTo("STAGES_MISSING")

        // Stages present but covering less than 80 % of the session: gappy hypnogram.
        val gappy = candidate("com.z", stageTypes = listOf(4, 5, 6), stageCount = 10)
        assertThat(SleepSourceSelector.verdictOf(gappy, nightStart, nightEnd))
            .isEqualTo("HYPNOGRAM_GAPPY")

        val good = candidate("com.ok", stageTypes = listOf(4, 5, 6, 1), stageCount = 48)
        assertThat(SleepSourceSelector.verdictOf(good, nightStart, nightEnd)).isEqualTo("OK")
    }

    // -------------------------------------------------------------------------------------
    // Fragmented sleep (Neon review, finding 13b). A provider that loses contact in the middle
    // of the night writes two sessions for it. "One source" is a rule about applications, not
    // about records: keeping only one of the two threw away half of the night's denominator and
    // left the night short of `minTstAnyMin` for no reason the user could see.
    // -------------------------------------------------------------------------------------

    private val hour = 3_600_000L

    @Test
    fun `a night written as two sessions by the same application is kept whole`() {
        val pkg = "com.sec.android.app.shealth"
        val first = candidate(pkg, start = nightStart, end = nightStart + 4 * hour, stageCount = 24)
            .copy(recordId = "rec-a")
        val second = candidate(pkg, start = nightStart + 5 * hour, end = nightEnd, stageCount = 18)
            .copy(recordId = "rec-b")

        val s = SleepSourceSelector.select(listOf(second, first), nightStart, nightEnd, null)

        val chosen = s.chosen!!
        assertThat(chosen.packageName).isEqualTo(pkg)
        assertThat(chosen.stages).containsExactlyElementsOf(first.stages + second.stages)
        assertThat(chosen.startMs).isEqualTo(nightStart)
        assertThat(chosen.endMs).isEqualTo(nightEnd)
        assertThat(chosen.recordId).isEqualTo("rec-a+rec-b")
        assertThat(s.rejected).isEmpty()
    }

    @Test
    fun `the preferred source is judged on its whole night, not on its longest fragment`() {
        // 3 h + 3.5 h out of 8 h: neither fragment reaches half the window, the night does.
        val first = candidate("com.pref", start = nightStart, end = nightStart + 3 * hour, stageCount = 18)
            .copy(recordId = "pref-a")
        val second = candidate(
            "com.pref", start = nightStart + 4 * hour, end = nightStart + 7 * hour + hour / 2, stageCount = 21,
        ).copy(recordId = "pref-b")
        val other = candidate("com.other")

        val s = SleepSourceSelector.select(listOf(other, first, second), nightStart, nightEnd, "com.pref")

        assertThat(s.reason).isEqualTo("PREFERRED_SOURCE")
        assertThat(s.chosen?.recordId).isEqualTo("pref-a+pref-b")
        assertThat(s.rejected).containsExactly(other)
    }

    @Test
    fun `two applications are still never merged, even when their sessions do not overlap`() {
        val evening = candidate("com.aaa", start = nightStart, end = nightStart + 4 * hour, stageCount = 24)
        val morning = candidate("com.bbb", start = nightStart + 5 * hour, end = nightEnd, stageCount = 18)

        val s = SleepSourceSelector.select(listOf(evening, morning), nightStart, nightEnd, null)

        assertThat(listOfNotNull(s.chosen) + s.rejected).containsExactlyInAnyOrder(evening, morning)
    }

    @Test
    fun `two overlapping sessions of the same application are not merged`() {
        // A provider that rewrote a night without deleting the first version: concatenating the two
        // would count the overlap twice. The better one is kept, as between two applications.
        val pkg = "com.rewrite"
        val draft = candidate(pkg, stageTypes = listOf(4, 5), stageCount = 40).copy(recordId = "draft")
        val final = candidate(pkg, stageTypes = listOf(4, 5, 6, 1), stageCount = 40).copy(recordId = "final")

        val s = SleepSourceSelector.select(listOf(draft, final), nightStart, nightEnd, null)

        assertThat(s.chosen).isEqualTo(final)
        assertThat(s.rejected).containsExactly(draft)
    }

    // -------------------------------------------------------------------------------------
    // Neon integration review, findings 1 and 5: the time between two fragments must not turn
    // into sleep, and must not count as coverage.
    // -------------------------------------------------------------------------------------

    /** Sleep time the algorithm will see for the chosen night, exactly as the rescore builds it. */
    private fun sleepMinutes(chosen: Candidate): Double {
        val anchor = TimeAnchor(
            startWallMs = nightStart, firstEventTimestampNs = 0L, timelineT0Ns = 0L,
            startElapsedRealtimeNs = 0L,
        )
        return Hypnogram.toWindows(
            chosen.stages, chosen.startMs, chosen.endMs, anchor, AnalysisParams.HolePolicy.EXCLUDE,
        ).filter { it.stage in setOf(Stage.SLEEP, Stage.LIGHT, Stage.DEEP, Stage.REM) }
            .sumOf { it.durationMin }
    }

    @Test
    fun `two fragments without stages do not count the gap between them as sleep`() {
        val pkg = "com.durationonly"
        // 23:00-02:00 and 03:30-07:00: 3 h + 3.5 h of sleep, a 1.5 h gap.
        val first = candidate(pkg, start = nightStart, end = nightStart + 3 * hour, stageCount = 0)
            .copy(recordId = "a")
        val second = candidate(pkg, start = nightStart + 4 * hour + hour / 2, end = nightStart + 8 * hour, stageCount = 0)
            .copy(recordId = "b")

        val chosen = SleepSourceSelector.select(listOf(first, second), nightStart, nightEnd, null).chosen!!

        // 6 h 30 min = 390 min; the buggy join gave the whole 8 h extent, 480 min.
        assertThat(sleepMinutes(chosen)).isEqualTo(390.0)
    }

    @Test
    fun `a fragment without stages still counts as sleep next to a fragment with stages`() {
        val pkg = "com.mixed"
        val withStages = candidate(
            pkg, start = nightStart, end = nightStart + 3 * hour, stageTypes = listOf(4, 5, 6), stageCount = 18,
        ).copy(recordId = "a")
        val without = candidate(pkg, start = nightStart + 4 * hour, end = nightStart + 7 * hour, stageCount = 0)
            .copy(recordId = "b")

        val chosen = SleepSourceSelector.select(listOf(withStages, without), nightStart, nightEnd, null).chosen!!

        // 3 h of staged sleep + 3 h declared by the fragment without stages = 360 min. The buggy
        // join dropped the second fragment into an UNKNOWN window: 180 min.
        assertThat(sleepMinutes(chosen)).isEqualTo(360.0)
    }

    @Test
    fun `the preferred source is judged on the time its fragments cover, not on their extent`() {
        // Two 1 h fragments at the two ends of an 8 h window: 25 % covered, not 100 %.
        val pref = "com.pref"
        val head = candidate(pref, start = nightStart, end = nightStart + hour, stageCount = 6)
            .copy(recordId = "p-a")
        val tail = candidate(pref, start = nightEnd - hour, end = nightEnd, stageCount = 6)
            .copy(recordId = "p-b")
        val other = candidate("com.other")

        val s = SleepSourceSelector.select(listOf(head, tail, other), nightStart, nightEnd, pref)

        assertThat(s.reason).isNotEqualTo("PREFERRED_SOURCE")
        assertThat(s.chosen).isEqualTo(other)
    }

    @Test
    fun `the verdict counts the fragments, not the extent that spans them`() {
        val pkg = "com.ends"
        val head = candidate(pkg, start = nightStart, end = nightStart + hour, stageCount = 6)
            .copy(recordId = "a")
        val tail = candidate(pkg, start = nightEnd - hour, end = nightEnd, stageCount = 6)
            .copy(recordId = "b")

        val chosen = SleepSourceSelector.select(listOf(head, tail), nightStart, nightEnd, null).chosen!!

        // 2 h of 8 h overlap the window: below the 50 % bar, a latency problem.
        assertThat(SleepSourceSelector.verdictOf(chosen, nightStart, nightEnd)).isEqualTo("LATENCY")
    }

    // -------------------------------------------------------------------------------------
    // Second review of the Neon integration, finding 1: the sleeping span made up for a fragment
    // without stages is not a stage the source published. It must not buy the night a stage type,
    // nor stage coverage, in the ranking against another application.
    // -------------------------------------------------------------------------------------

    @Test
    fun `two fragments without stages do not beat a whole night without stages from another application`() {
        // A: 23:00-01:00 and 05:00-07:00, no stage: 4 h. B: 23:00-07:00, no stage: 8 h.
        val a1 = candidate("com.a", start = nightStart, end = nightStart + 2 * hour, stageCount = 0)
            .copy(recordId = "a1")
        val a2 = candidate("com.a", start = nightStart + 6 * hour, end = nightEnd, stageCount = 0)
            .copy(recordId = "a2")
        val b = candidate("com.b", stageCount = 0)

        val s = SleepSourceSelector.select(listOf(a1, a2, b), nightStart, nightEnd, null)

        // As things stand: 0 types and 0 coverage on both sides, then the 8 h of overlap decide.
        assertThat(s.chosen).isEqualTo(b)
        assertThat(s.reason).isEqualTo("DURATION_ONLY")
        // The joined night of A declares nothing, but still keeps its 4 h of sleep and its gap.
        val joinedA = SleepSourceSelector.select(listOf(a1, a2), nightStart, nightEnd, null).chosen!!
        assertThat(joinedA.distinctStageTypes).isEqualTo(0)
        assertThat(joinedA.stageCoverageMs).isEqualTo(0L)
        assertThat(sleepMinutes(joinedA)).isEqualTo(240.0)
    }

    @Test
    fun `a fragment without stages does not turn a half-staged night into a better one`() {
        // A: 23:00-03:00 with four stage types, then 03:00-07:00 without stage. B: four stage
        // types over the whole night.
        val a1 = candidate("com.a", start = nightStart, end = nightStart + 4 * hour, stageCount = 24)
            .copy(recordId = "a1")
        val a2 = candidate("com.a", start = nightStart + 4 * hour, end = nightEnd, stageCount = 0)
            .copy(recordId = "a2")
        val b = candidate("com.b", stageCount = 48)

        val s = SleepSourceSelector.select(listOf(a1, a2, b), nightStart, nightEnd, null)

        assertThat(s.chosen).isEqualTo(b)
        // A on its own: the stages it declared cover 4 h of 8, not the whole night.
        val joinedA = SleepSourceSelector.select(listOf(a1, a2), nightStart, nightEnd, null).chosen!!
        assertThat(joinedA.distinctStageTypes).isEqualTo(4)
        assertThat(joinedA.stageCoverageMs).isEqualTo(4 * hour)
        assertThat(SleepSourceSelector.verdictOf(joinedA, nightStart, nightEnd)).isEqualTo("HYPNOGRAM_GAPPY")
    }
}
