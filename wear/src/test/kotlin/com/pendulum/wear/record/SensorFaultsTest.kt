package com.pendulum.wear.record

import com.pendulum.format.ChunkFormat
import com.pendulum.format.ChunkReader
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** What one bad sample, or one interruption of our own making, is allowed to change. */
class SensorFaultsTest {

    @TempDir
    lateinit var dir: File

    private val stepNs = 20_000_000L

    @Test
    @DisplayName("one unreadable sample does not silence the waking detector for the rest of the night")
    fun `a NaN does not stay in the envelope`() {
        val seconds = ArrayList<Double>()
        val env = PreviewEnvelope(50) { rms, _ -> seconds += rms }
        for (i in 0 until 500) {
            val x = if (i == 60) Float.NaN else if (i % 2 == 0) 3f else -3f
            env.onSample(x, 0f, 9.81f, i * stepNs)
        }
        assertThat(seconds).hasSizeGreaterThanOrEqualTo(9)
        assertThat(seconds).allSatisfy { assertThat(it.isFinite()).isTrue() }
        assertThat(seconds.last()).isGreaterThan(1.0)
    }

    private fun pipeline(store: ChunkStore, gaps: GapMonitor) = SensorPipeline(
        store = store,
        gaps = gaps,
        envelope = PreviewEnvelope(50),
        rateHz = 50,
        onChunkClosed = {},
        offBody = { false },
    )

    private fun store() = ChunkStore(
        sessionDir = File(dir, "session"),
        sessionUuid = ByteArray(16),
        sensorResolution = 0.0023956f,
        sensorMaxRange = 78.4532f,
        fifoReserved = 3000,
        startIndex = 0,
        rateHz = 50,
        modeFlags = 0,
        rotationMs = 300_000L,
        elapsedNs = { 0L },
    )

    /** One second of signal, then the block is written. */
    private fun SensorPipeline.second(fromNs: Long) {
        for (i in 0 until 50) onEvent(0f, 0f, 9.81f, fromNs + i * stepNs, fromNs + i * stepNs, 0L)
        flushBlock(0L)
    }

    @Test
    @DisplayName("a gap that falls just after a block was written is still marked on the next one")
    fun `a gap at a block boundary is flagged`() {
        val cs = store()
        val p = pipeline(cs, GapMonitor(50))
        p.second(1_000_000_000L)
        p.second(4_000_000_000L)
        cs.close()

        val file = File(dir, "session").listFiles()!!.single()
        val blocks = ChunkReader.read(file.inputStream()).blocks
        assertThat(blocks).hasSize(2)
        assertThat(blocks[1].flags and ChunkFormat.FLAG_GAP_BEFORE).isNotZero()
    }

    @Test
    @DisplayName("registering the sensor again at the same rate is not a gap of the hardware")
    fun `our own interruption is not counted`() {
        val cs = store()
        val gaps = GapMonitor(50)
        val p = pipeline(cs, gaps)
        p.second(1_000_000_000L)
        p.onSensorRestarted(50, 0L)
        p.second(6_000_000_000L)
        assertThat(gaps.gapCount).isZero()
        assertThat(gaps.gapTotalMs).isZero()
    }

    @Test
    @DisplayName("the chunks waiting on the watch are never more than those closed")
    fun `the count shown during the night`() {
        val session = File(dir, "count").apply { mkdirs() }
        fun chunk(i: Int) = File(session, "%05d.pendulum".format(i)).writeBytes(ByteArray(1))
        // The first chunk of the night has just been opened: nothing closed, nothing waiting.
        chunk(0)
        assertThat(Preflight.closedChunksPending(session, chunkOpen = true, closed = 0)).isZero()
        // Three closed, two of them received and erased, a fourth being written.
        File(session, "00000.pendulum").delete()
        chunk(2)
        chunk(3)
        assertThat(Preflight.closedChunksPending(session, chunkOpen = true, closed = 3)).isEqualTo(1)
        assertThat(Preflight.closedChunksPending(File(dir, "absent"), chunkOpen = false, closed = 3)).isZero()
    }

    @Test
    @DisplayName("the first block after the sensor is registered again carries the hole, which is not the hardware's")
    fun `our own interruption is marked`() {
        val cs = store()
        val gaps = GapMonitor(50)
        val p = pipeline(cs, gaps)
        p.second(1_000_000_000L)
        // A block still in progress when the sensor is registered again: written before, unmarked.
        for (i in 0 until 10) p.onEvent(0f, 0f, 9.81f, 2_000_000_000L + i * stepNs, 2_000_000_000L + i * stepNs, 0L)
        p.onSensorRestarted(50, 0L)
        p.second(200_000_000_000L)
        p.second(201_000_000_000L)
        cs.close()

        val blocks = ChunkReader.read(File(dir, "session").listFiles()!!.single().inputStream()).blocks
        assertThat(blocks.map { it.flags and ChunkFormat.FLAG_GAP_BEFORE != 0 }).containsExactly(false, false, true, false)
        assertThat(gaps.gapCount).isZero()
        assertThat(gaps.gapTotalMs).isZero()
    }
}
