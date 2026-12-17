package com.pendulum.wear.record

import com.pendulum.format.ChunkFormat
import com.pendulum.format.ChunkHeader
import com.pendulum.format.ChunkReader
import com.pendulum.format.ChunkWriter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The chunks a dead writer left without their end marker (A3): sealed when they hold signal,
 * removed when they hold none, never left to block the backlog for ever.
 */
class UnfinishedChunksTest {

    @TempDir
    lateinit var dir: File

    private val n = 128
    private val stepNs = 20_000_000L

    private fun header(idx: Int) = ChunkHeader(
        sessionUuid = ByteArray(16) { it.toByte() },
        chunkIndex = idx,
        nominalRateHz = 50,
        startWallMs = 1_700_000_000_000L,
        startElapsedRealtimeNs = 0L,
        firstEventTimestampNs = 0L,
        sensorResolution = 0.0023956f,
        sensorMaxRange = 78.4532f,
        fifoMaxEventCount = 3000,
        modeFlags = 0,
        tzOffsetMin = 60,
    )

    private fun chunk(idx: Int, blocks: Int, finish: Boolean, cutBytes: Int = 0): File {
        val out = ByteArrayOutputStream()
        val w = ChunkWriter(out, header(idx))
        repeat(blocks) { k ->
            val t0 = k * 3_000_000_000L
            w.writeBlock(FloatArray(n), FloatArray(n), FloatArray(n), n, t0, t0 + (n - 1) * stepNs, 0)
        }
        if (finish) w.finish()
        val bytes = out.toByteArray()
        return File(dir, "%05d.pendulum".format(idx)).apply { writeBytes(bytes.copyOf(bytes.size - cutBytes)) }
    }

    private fun scan(f: File) = f.inputStream().use { ChunkReader.forEachBlock(it) {} }

    @Test
    @DisplayName("complete chunks are untouched, a cut chunk is sealed, an empty one is removed")
    fun `settle a crashed session directory`() {
        val complete = chunk(0, blocks = 3, finish = true)
        val completeBytes = complete.readBytes()
        val cut = chunk(1, blocks = 4, finish = false, cutBytes = 200)
        val empty = chunk(2, blocks = 0, finish = false)
        File(dir, "sidecar.json").writeText("{}")

        val settled = UnfinishedChunks.settle(dir)

        assertThat(settled.sealed).containsExactly(1)
        assertThat(settled.discarded).containsExactly(2)
        assertThat(complete.readBytes()).isEqualTo(completeBytes)
        val s = scan(cut)
        assertThat(s.complete).isTrue()
        assertThat(s.blockCount).isEqualTo(3)
        assertThat(s.decodedSampleCount).isEqualTo(3L * 128)
        assertThat(empty).doesNotExist()
        assertThat(File(dir, "sidecar.json")).exists()
        assertThat(dir.listFiles()!!.map { it.name }).noneMatch { it.endsWith(".tmp") }
        // The phone's acceptance rule, applied to what is left: every chunk is now complete.
        assertThat(dir.listFiles { f -> f.name.endsWith(".pendulum") }!!.map { scan(it).complete })
            .containsOnly(true)
        assertThat(ChunkFormat.FOOTER_SIZE).isPositive()
    }

    @Test
    @DisplayName("a directory with nothing unfinished is left exactly as it is")
    fun `nothing to settle`() {
        chunk(0, blocks = 2, finish = true)
        assertThat(UnfinishedChunks.settle(dir)).isEqualTo(UnfinishedChunks.Settled(emptyList(), emptyList()))
        assertThat(UnfinishedChunks.settle(File(dir, "absent")).sealed).isEmpty()
    }
}
