package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * A resume never overwrites a chunk already on disk (A2).
 *
 * The marker's `lastChunkIndex` only moves when a chunk is **closed**. A process killed while
 * chunk N was being written leaves `lastChunkIndex = N - 1` and a partial file N on disk; the
 * resume used to open N again with a plain `FileOutputStream`, which truncates it — up to five
 * minutes of signal already written, and readable, gone.
 */
class ChunkStoreResumeTest {

    @TempDir
    lateinit var dir: File

    private companion object {
        const val STEP_NS = 20_000_000L // 50 Hz
    }

    private val sessionDir get() = File(dir, "session")

    private fun store(startIndex: Int) = ChunkStore(
        sessionDir = sessionDir,
        sessionUuid = ByteArray(16) { it.toByte() },
        sensorResolution = 0.0023956f,
        sensorMaxRange = 78.4532f,
        fifoReserved = 3000,
        startIndex = startIndex,
        rateHz = 50,
        modeFlags = 0,
        wallClockMs = { 1_700_000_000_000L },
        elapsedNs = { 0L },
    )

    private fun ChunkStore.block(tFirstNs: Long, nowMs: Long = 0L): Int? {
        val n = 64
        return writeBlock(
            FloatArray(n), FloatArray(n), FloatArray(n),
            n, tFirstNs, tFirstNs + (n - 1) * STEP_NS, 0, nowMs,
        )
    }

    @Test
    @DisplayName("the partial chunk left by a kill survives the resume byte for byte")
    fun `a resume does not truncate the partial chunk`() {
        // The night before the kill: chunks 0 to 2 closed, chunk 3 being written.
        sessionDir.mkdirs()
        val partial = File(sessionDir, "00003.pendulum")
        val bytes = ByteArray(5_000) { (it % 251).toByte() }
        partial.writeBytes(bytes)

        // The resume, as RecordingService builds it: lastChunkIndex (2) + 1.
        val cs = store(startIndex = 3)
        cs.block(tFirstNs = 1_000_000_000L)
        cs.close()

        assertThat(partial.readBytes()).isEqualTo(bytes)
        assertThat(File(sessionDir, "00004.pendulum")).exists()
        assertThat(cs.nextIndex).isEqualTo(5)
    }

    @Test
    @DisplayName("the index carries on after the highest chunk present, whatever the marker says")
    fun `the next index skips every file present`() {
        sessionDir.mkdirs()
        File(sessionDir, "00003.pendulum").writeBytes(ByteArray(10))
        File(sessionDir, "00007.pendulum").writeBytes(ByteArray(10))
        File(sessionDir, "sidecar.json").writeText("{}")

        assertThat(store(startIndex = 3).nextIndex).isEqualTo(8)
        // A marker ahead of the disk (files already acknowledged and erased) keeps its index.
        assertThat(store(startIndex = 12).nextIndex).isEqualTo(12)
    }
}
