package com.pendulum.wear.record

import com.pendulum.format.ChunkFile
import com.pendulum.format.ChunkFormat
import com.pendulum.format.ChunkReader
import com.pendulum.format.TelemetryPoint
import com.pendulum.format.wire.StopReason
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * What one refused write costs the night: the chunk it hit, and no more. The service used to close
 * the night, as `DISK_FULL`, at the first `IOException` whatever its cause.
 */
class WriteFailureTest {

    @TempDir
    lateinit var dir: File

    private val stepNs = 20_000_000L
    private val session get() = File(dir, "session")

    /** Writes of the night so far, all files together, and the ones the disk refuses. */
    private var writes = 0
    private var refuse: (Int) -> Boolean = { false }

    /** Openings refused, by order of opening. */
    private var openings = 0
    private var refuseOpening: (Int) -> Boolean = { false }

    private val closed = ArrayList<Int>()

    private inner class FaultyFile(f: File) : FileOutputStream(f) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (refuse(++writes)) throw IOException("write $writes refused")
            super.write(b, off, len)
        }
    }

    private fun store(rotationMs: Long = 300_000L) = ChunkStore(
        sessionDir = session,
        sessionUuid = ByteArray(16),
        sensorResolution = 0.0023956f,
        sensorMaxRange = 78.4532f,
        fifoReserved = 3000,
        startIndex = 0,
        rateHz = 50,
        modeFlags = 0,
        rotationMs = rotationMs,
        wallClockMs = { 1_700_000_000_000L },
        elapsedNs = { 0L },
        openFile = { f ->
            if (refuseOpening(++openings)) throw IOException("opening $openings refused")
            FaultyFile(f)
        },
    )

    private fun pipeline(cs: ChunkStore) = SensorPipeline(
        store = cs,
        gaps = GapMonitor(50),
        envelope = PreviewEnvelope(50),
        rateHz = 50,
        onChunkClosed = { closed += it },
        offBody = { false },
    )

    /** One second of signal, second [n] of the night, delivered in one piece. */
    private fun SensorPipeline.second(n: Int, nowMs: Long = n * 1_000L) {
        val from = 1_000_000_000L + n * 1_000_000_000L
        for (i in 0 until 50) onEvent(0f, 0f, 9.81f, from + i * stepNs, from + i * stepNs, nowMs)
        flushBlock(nowMs)
    }

    private fun indices(): List<Int> =
        session.listFiles()!!.mapNotNull { it.nameWithoutExtension.toIntOrNull() }.sorted()

    private fun read(idx: Int): ChunkFile = ChunkReader.read(File(session, "%05d.pendulum".format(idx)).inputStream())

    private fun point() = TelemetryPoint(
        elapsedRealtimeNs = 1L, sensorTsNs = 1L, batteryChargeUah = 0, maxIntervalUs = 0, fsyncTotalUs = 0,
        fsyncMaxUs = 0, temperatureDeciC = 250, measuredRateCentiHz = 5000, jitterStdUs = 0, clippedSamples = 0,
        fsyncCount = 0, batteryPct = 80, offBody = TelemetryPoint.OFF_BODY_WORN, charging = false,
    )

    @Test
    @DisplayName("one refused write: the night goes on in a new chunk, no sample of the block lost, the hole marked")
    fun `one refused write`() {
        val cs = store()
        val p = pipeline(cs)
        // Write 1 is the header of chunk 0; the blocks stay in the buffer until `sync`.
        for (n in 0 until 5) p.second(n)
        cs.sync()
        val written = writes
        refuse = { it == written + 1 }
        var n = 5
        // Fills the 8 KB buffer until the disk is asked for something, and refuses.
        while (writes == written) p.second(n++)
        for (k in 0 until 3) p.second(n++)
        cs.close()

        assertThat(indices()).containsExactly(0, 1)
        val second = read(1)
        assertThat(second.header.chunkIndex).isEqualTo(1)
        assertThat(second.scan.complete).isTrue()
        // The block the disk refused, then the three that followed.
        assertThat(second.blocks).hasSize(4)
        assertThat(second.blocks[0].flags and ChunkFormat.FLAG_GAP_BEFORE).isNotZero()
        assertThat(second.blocks[1].flags and ChunkFormat.FLAG_GAP_BEFORE).isZero()

        // The chunk left without its end is what a crash leaves, and is settled the same way.
        val settled = UnfinishedChunks.settle(session)
        assertThat(settled.sealed).containsExactly(0)
        assertThat(read(0).blocks).hasSizeGreaterThanOrEqualTo(5)
        assertThat(indices()).containsExactly(0, 1)
    }

    @Test
    @DisplayName("a rotation the disk refuses: the chunk is abandoned, the night goes on")
    fun `a refused close`() {
        val cs = store(rotationMs = 10_000L)
        val p = pipeline(cs)
        for (n in 0 until 5) p.second(n)
        cs.sync()
        val written = writes
        refuse = { it == written + 1 }
        // Past the rotation: the close of chunk 0 writes its end marker, and fails.
        p.second(11)
        p.second(12)
        cs.close()
        assertThat(indices()).containsExactly(0, 1)
        assertThat(read(1).blocks).hasSize(2)
        assertThat(read(1).blocks[0].flags and ChunkFormat.FLAG_GAP_BEFORE).isNotZero()
    }

    @Test
    @DisplayName("the new attempt fails too: the failure goes out, once, and nothing is tried a third time")
    fun `the second failure is given up on`() {
        val cs = store()
        val p = pipeline(cs)
        p.second(0)
        refuseOpening = { true }
        refuse = { true }
        assertThatThrownBy { for (n in 1 until 60) p.second(n) }.isInstanceOf(IOException::class.java)
        assertThat(openings).isEqualTo(2)
    }

    @Test
    @DisplayName("a chunk that could not be finished does not earn another attempt; one that was closed does")
    fun `the attempt is earned back by a closed chunk`() {
        val cs = store(rotationMs = 10_000L)
        val p = pipeline(cs)
        refuseOpening = { it == 1 }
        p.second(0)
        assertThat(openings).isEqualTo(2)
        // The new chunk, closed by the rotation: the next failure is again a first one.
        p.second(11)
        assertThat(closed).containsExactly(0)
        cs.sync()
        val w = writes
        refuse = { it == w + 1 }
        assertThatCode { p.second(30) }.doesNotThrowAnyException()
        // Nothing closed since: this one ends the night.
        val o = openings
        refuse = { true }
        assertThatThrownBy { p.second(60) }.isInstanceOf(IOException::class.java)
        assertThat(openings).isLessThanOrEqualTo(o + 1)
    }

    @Test
    @DisplayName("a chunk that never got a block to the disk leaves no file and no hole in the numbering")
    fun `a chunk with no signal is removed`() {
        val cs = store()
        val p = pipeline(cs)
        // The opening goes through, the header is refused.
        refuse = { it == 1 }
        p.second(0)
        cs.close()
        assertThat(indices()).containsExactly(0)
        assertThat(read(0).blocks).hasSize(1)
        assertThat(read(0).scan.complete).isTrue()
    }

    @Test
    @DisplayName("the index of an abandoned chunk that holds signal is never given to another")
    fun `no index is reused`() {
        val cs = store()
        val p = pipeline(cs)
        for (n in 0 until 3) p.second(n)
        cs.sync()
        cs.abandon()
        assertThat(cs.chunkOpen).isFalse()
        val before = File(session, "00000.pendulum").readBytes()
        p.second(3)
        cs.close()
        assertThat(File(session, "00000.pendulum").readBytes()).isEqualTo(before)
        assertThat(read(1).header.chunkIndex).isEqualTo(1)
    }

    @Test
    @DisplayName("a refused telemetry point costs the point and the chunk, not the night")
    fun `telemetry refused`() {
        val cs = store()
        val p = pipeline(cs)
        for (n in 0 until 3) p.second(n)
        cs.sync()
        val w = writes
        refuse = { it == w + 1 }
        // Points alone, until the buffer is full and the disk refuses.
        assertThatCode { for (i in 0 until 400) p.writeTelemetry(point()) }.doesNotThrowAnyException()
        assertThat(cs.chunkOpen).isFalse()
        p.second(3)
        cs.close()
        assertThat(read(1).blocks.single().flags and ChunkFormat.FLAG_GAP_BEFORE).isNotZero()
    }

    @Test
    @DisplayName("a rotation forced by a change of mode takes the new mode even when the old chunk cannot be closed")
    fun `change of mode over a refused close`() {
        val cs = store()
        val p = pipeline(cs)
        for (n in 0 until 3) p.second(n)
        cs.sync()
        val w = writes
        refuse = { it == w + 1 }
        p.rotate(50, ChunkFormat.MODE_WAKE_LOCK, 3_000L)
        p.second(3)
        cs.close()
        assertThat(read(1).header.modeFlags).isEqualTo(ChunkFormat.MODE_WAKE_LOCK)
    }

    @Test
    @DisplayName("the last chunk cannot be closed: it is counted all the same in the total announced")
    fun `total with an unclosed last chunk`() {
        val cs = store()
        val p = pipeline(cs)
        for (n in 0 until 3) p.second(n)
        cs.sync()
        val w = writes
        refuse = { it == w + 1 }
        assertThatThrownBy { cs.close() }.isInstanceOf(IOException::class.java)
        cs.abandon()
        // No chunk closed this night: 0 used to be announced, with chunk 0 sent right after.
        assertThat(ChunkStore.chunkTotal(-1, session)).isEqualTo(1)
        // Chunks acknowledged and deleted: the last one closed still counts.
        assertThat(ChunkStore.chunkTotal(7, session)).isEqualTo(8)
        assertThat(ChunkStore.chunkTotal(-1, File(dir, "absent"))).isZero()
    }

    @Test
    @DisplayName("\"disk full\" is only said when the space is measured short")
    fun `the reason of a night closed on a refused write`() {
        assertThat(StopConditions.writeFailureReason(0L)).isEqualTo(StopReason.DISK_FULL)
        assertThat(StopConditions.writeFailureReason(StopConditions.MIN_FREE_BYTES - 1)).isEqualTo(StopReason.DISK_FULL)
        assertThat(StopConditions.writeFailureReason(StopConditions.MIN_FREE_BYTES)).isEqualTo(StopReason.UNKNOWN)
        // The volume itself does not answer: nothing was measured, nothing is claimed.
        assertThat(StopConditions.writeFailureReason(null)).isEqualTo(StopReason.UNKNOWN)
    }
}
