package com.pendulum.phone.db

import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The queries of the review of 0.3.2, **as text**: a JVM test has no SQLite to run them on. What they
 * select and what they write is tested on a device, by `ReadingDaoTest`.
 */
class ReadingSqlTest {

    /** A chunk received again must complete a truncated row, and never rewrite a complete one. */
    @Test
    fun `the text of the completion query keeps its condition on an incomplete row`() {
        val sql = COMPLETE_CHUNK_SQL.replace(Regex("\\s+"), " ")
        assertThat(sql).contains("SET complete = 1")
        assertThat(sql).contains("WHERE sessionHex = :hex AND idx = :idx AND complete = 0")
    }

    /** A watch that dies never announces the end: its night was never read from Health Connect. */
    @Test
    fun `the text of the sweep query names the nights cut short with no announced end`() {
        val sql = ENDED_SINCE_SQL.replace(Regex("\\s+"), " ")
        assertThat(sql).contains("endWallMs IS NOT NULL AND endWallMs >= :sinceMs")
        assertThat(sql).contains("endWallMs IS NULL AND state = 'TRUNCATED' AND plannedStopWallMs >= :sinceMs")
    }

    @Test
    fun `the end of a night is the announced one, then the planned one if it was cut short`() {
        assertThat(session(state = "CLOSED", end = 500L).sleepReadEndMs()).isEqualTo(500L)
        assertThat(session(state = "TRUNCATED", end = null).sleepReadEndMs()).isEqualTo(900L)
        assertThat(session(state = "RECORDING", end = null).sleepReadEndMs()).isNull()
    }

    /**
     * A failed read leaves an empty row on top of the good one. Only the message about the last
     * attempt may look at that row; everything that scores or displays a night reads the last
     * session found.
     */
    @Test
    fun `only the last attempt reads the newest row whatever it holds`() {
        val callers = sources().flatMap { f ->
            f.readLines().filter { "hcSnapshotDao().latest(" in it }.map { it.trim() }
        }
        assertThat(callers).hasSize(1)
        assertThat(callers.single()).startsWith("val lastAttempt")
    }

    private fun session(state: String, end: Long?) = NightSessionEntity(
        sessionHex = "a", startWallMs = 100L, plannedStopWallMs = 900L, endWallMs = end, zoneId = "UTC",
        tzOffsetStartMin = 0, tzOffsetEndMin = 0, nominalRateHz = 50, modeFlags = 0, state = state,
    )

    private fun sources(): List<File> {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "phone/src/main/kotlin").isDirectory) dir = dir.parentFile
        return File(checkNotNull(dir), "phone/src/main/kotlin").walk().filter { it.extension == "kt" }.toList()
    }
}
