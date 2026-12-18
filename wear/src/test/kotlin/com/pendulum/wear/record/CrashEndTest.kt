package com.pendulum.wear.record

import com.pendulum.format.ChunkHeader
import com.pendulum.format.ChunkWriter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The end a crashed night is announced with (revue lot refonte-2, constat 4): the last block
 * written, read in the chunk, and not the time a file was last modified — the catch-up's seal
 * rewrites the chunk, and its acknowledgement can delete it. Never before the night's start, never
 * after the start of the next night.
 */
class CrashEndTest {

    @TempDir
    lateinit var root: File

    private val nights = MemoryNights()
    private val dir get() = File(root, "aa")

    private val crashed = SessionMarker(
        sessionHex = "aa",
        startWallMs = 1_000_000L,
        plannedStopWallMs = 2_000_000L,
        lastChunkIndex = 2,
        modeFlags = 0,
        nominalRateHz = 50,
        zoneId = "UTC",
        stopAtLocalMinutes = 600,
    )

    @AfterEach
    fun clean() = SessionCustody.forgetStops()

    private fun endOf(now: Long = 1_050_000L): Long {
        SessionCustody.closeCrashed("aa", dir, nights, put = {}, nowMs = { now })
        return nights.map["aa"]!!.close!!.endWallMs
    }

    @Test
    @DisplayName("the end is the last block of the chunk, not the chunk's modification time")
    fun `last block, not mtime`() {
        nights.open(crashed)
        // Last block: 1 002 000 + 11.54 s.
        chunk(idx = 3, startWallMs = 1_002_000L).setLastModified(1_040_000L)

        assertThat(endOf()).isEqualTo(1_013_540L)
    }

    @Test
    @DisplayName("a chunk the catch-up sealed first keeps its end: the seal gives it a new modification time, not a new last block")
    fun `sealed first`() {
        nights.open(crashed)
        chunk(idx = 3, startWallMs = 1_002_000L)
        UnfinishedChunks.settle(dir)

        assertThat(endOf()).isEqualTo(1_013_540L)
    }

    @Test
    @DisplayName("a directory the acknowledgements emptied: the end is the last chunk the writer closed, kept in the night's state")
    fun `emptied directory`() {
        nights.open(crashed.copy(lastWriteWallMs = 1_030_000L))

        assertThat(endOf()).isEqualTo(1_030_000L)
    }

    @Test
    @DisplayName("never after the start of the next night")
    fun `bounded by the next night`() {
        nights.open(crashed)
        nights.map["bb"] = NightRecord(crashed.copy(sessionHex = "bb", startWallMs = 1_010_000L), NightState.OPEN)
        chunk(idx = 3, startWallMs = 1_002_000L)

        assertThat(endOf()).isEqualTo(1_010_000L)
    }

    @Test
    @DisplayName("never before the night's start")
    fun `bounded by the start`() {
        nights.open(crashed)
        chunk(idx = 3, startWallMs = 900_000L)

        assertThat(endOf()).isEqualTo(1_000_000L)
    }

    @Test
    @DisplayName("the last chunk closed by the writer is kept in the night's state on disk")
    fun `persisted`() {
        val store = SessionStore(root)
        val r = NightRecord(crashed.copy(lastWriteWallMs = 1_030_000L), NightState.OPEN)
        store.nights.write(r)

        assertThat(SessionStore(root).nights.read("aa")).isEqualTo(r)
    }

    /** A chunk with four blocks and no end marker; its last block ends 11.54 s after its start. */
    private fun chunk(idx: Int, startWallMs: Long): File {
        val n = 128
        val out = ByteArrayOutputStream()
        val w = ChunkWriter(
            out,
            ChunkHeader(
                sessionUuid = ByteArray(16), chunkIndex = idx, nominalRateHz = 50,
                startWallMs = startWallMs, startElapsedRealtimeNs = 0L, firstEventTimestampNs = 0L,
                sensorResolution = 0.0023956f, sensorMaxRange = 78.4532f, fifoMaxEventCount = 3000,
                modeFlags = 0, tzOffsetMin = 0,
            ),
        )
        repeat(4) { k ->
            val t0 = k * 3_000_000_000L
            w.writeBlock(FloatArray(n), FloatArray(n), FloatArray(n), n, t0, t0 + (n - 1) * 20_000_000L, 0)
        }
        return File(dir.apply { mkdirs() }, "%05d.pendulum".format(idx)).apply { writeBytes(out.toByteArray()) }
    }
}
