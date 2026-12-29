package com.pendulum.phone.db

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [NightDao.endedSince] and [ChunkDao.complete], on the real database. `ReadingSqlTest` reads the
 * text of these two queries on the JVM, which has no SQLite; what they select and what they write
 * is only proven here.
 *
 * Same set-up as `HcSnapshotDaoTest`.
 */
@RunWith(AndroidJUnit4::class)
class ReadingDaoTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun before() = startFromAnEmptyDatabase()

    @After
    fun after() = startFromAnEmptyDatabase()

    @Test
    fun aNightCutShortWithNoAnnouncedEnd_isAmongTheNightsThatEnded() {
        val dao = PendulumDatabase.get(ctx).nightDao()
        val found = runBlocking {
            dao.insertIfAbsent(night("closed", state = "CLOSED", endWallMs = SINCE + 1))
            dao.insertIfAbsent(night("closed-old", state = "CLOSED", endWallMs = SINCE - 1))
            dao.insertIfAbsent(night("cut", state = "TRUNCATED", plannedStopWallMs = SINCE))
            dao.insertIfAbsent(night("cut-old", state = "TRUNCATED", plannedStopWallMs = SINCE - 1))
            // Its planned stop is ahead, and it is still going on.
            dao.insertIfAbsent(night("open", state = "OPEN", plannedStopWallMs = SINCE + 1))
            dao.endedSince(SINCE).map { it.sessionHex }.toSet()
        }
        if (found != setOf("closed", "cut")) error("nights that ended since: $found")
    }

    @Test
    fun theCompleteCopyOfATruncatedChunk_completesItsRow() {
        val db = PendulumDatabase.get(ctx)
        val (changed, row) = runBlocking {
            db.nightDao().insertIfAbsent(night("a", state = "OPEN"))
            db.chunkDao().insertIfAbsent(TRUNCATED_CHUNK)
            completeWith(size = 900, sampleCount = 512) to db.chunkDao().find("a", 0)
        }
        if (changed != 1) error("$changed row(s) changed")
        val expected = TRUNCATED_CHUNK.copy(
            id = row?.id ?: error("the row is gone"), size = 900, crc32 = 7L, sampleCount = 512, tFirstNs = 10L,
            tLastNs = 20L, flagsOr = 2, complete = true, receivedAtMs = 99L,
        )
        if (row != expected) error("the row was not rewritten as a whole: $row")
    }

    @Test
    fun aChunkAlreadyComplete_isNeverRewritten() {
        val db = PendulumDatabase.get(ctx)
        val (changed, row) = runBlocking {
            db.nightDao().insertIfAbsent(night("a", state = "OPEN"))
            db.chunkDao().insertIfAbsent(TRUNCATED_CHUNK)
            completeWith(size = 900, sampleCount = 512)
            completeWith(size = 1, sampleCount = 1) to db.chunkDao().find("a", 0)
        }
        if (changed != 0) error("a complete chunk was rewritten")
        if (row?.size != 900 || row.sampleCount != 512) error("the first complete copy was lost: $row")
        val unknown = runBlocking {
            db.chunkDao().complete("a", 5, 1, 1L, 1, 1L, 1L, 0, 1L)
        }
        if (unknown != 0) error("a chunk that was never received was completed")
    }

    private suspend fun completeWith(size: Int, sampleCount: Int): Int =
        PendulumDatabase.get(ctx).chunkDao().complete(
            hex = "a", idx = 0, size = size, crc32 = 7L, sampleCount = sampleCount,
            tFirstNs = 10L, tLastNs = 20L, flagsOr = 2, receivedAtMs = 99L,
        )

    private fun startFromAnEmptyDatabase() {
        runBlocking { PendulumDatabase.get(ctx).eraseEverything() }
    }

    private companion object {

        const val SINCE = 1_754_546_400_000L

        val TRUNCATED_CHUNK = ChunkEntity(
            sessionHex = "a", idx = 0, path = "/a/00000", size = 300, crc32 = 1L, sampleCount = 100, tFirstNs = 10L,
            tLastNs = 12L, flagsOr = 0, complete = false, receivedAtMs = 5L,
        )

        fun night(
            hex: String,
            state: String,
            endWallMs: Long? = null,
            plannedStopWallMs: Long = SINCE,
        ) = NightSessionEntity(
            sessionHex = hex,
            startWallMs = SINCE - 28_800_000L,
            plannedStopWallMs = plannedStopWallMs,
            endWallMs = endWallMs,
            zoneId = "UTC",
            tzOffsetStartMin = 0,
            tzOffsetEndMin = 0,
            nominalRateHz = 50,
            modeFlags = 0,
            state = state,
        )
    }
}
