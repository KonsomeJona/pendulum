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
import java.util.Collections
import java.util.concurrent.CyclicBarrier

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

    private fun chunk(idx: Int, blocks: Int, finish: Boolean, cutBytes: Int = 0, dir: File = this.dir): File {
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

    @Test
    @DisplayName("two settles racing on the same directory never lose a chunk (revue lot 1, constat 1)")
    fun `concurrent settles`() {
        // The catch-up and the crash close, or two catch-ups, settling the same crashed session.
        // 200 rounds of 8 cut chunks, both threads released by the same barrier.
        val lost = Collections.synchronizedList(ArrayList<String>())
        repeat(200) { round ->
            val d = File(dir, "r$round").apply { mkdirs() }
            repeat(8) { chunk(it, blocks = 4, finish = false, cutBytes = 200, dir = d) }
            val barrier = CyclicBarrier(2)
            val threads = List(2) {
                Thread {
                    try {
                        barrier.await()
                        UnfinishedChunks.settle(d)
                    } catch (e: Exception) {
                        lost += "round $round: ${e.javaClass.simpleName} ${e.message}"
                    }
                }.apply { start() }
            }
            threads.forEach { it.join() }
            for (i in 0 until 8) {
                val f = File(d, "%05d.pendulum".format(i))
                if (!f.exists()) {
                    lost += "round $round: chunk $i gone"
                    continue
                }
                val s = scan(f)
                if (!s.complete || s.blockCount != 3) {
                    lost += "round $round: chunk $i complete=${s.complete} blocks=${s.blockCount}"
                }
            }
            if (d.listFiles()!!.any { it.name.endsWith(".tmp") }) lost += "round $round: tmp left"
        }
        assertThat(lost).isEmpty()
    }

    @Test
    @DisplayName("a rename that fails keeps the original, unsealed, and reports it (revue lot 1, constat 1)")
    fun `failed rename keeps the original`() {
        val cut = chunk(0, blocks = 4, finish = false, cutBytes = 200)
        val original = cut.readBytes()

        val settled = UnfinishedChunks.settle(dir) { _, _ -> false }

        assertThat(cut).exists()
        assertThat(cut.readBytes()).isEqualTo(original)
        assertThat(settled.sealed).isEmpty()
        assertThat(settled.failed).containsExactly(0)
        assertThat(dir.listFiles()!!.map { it.name }).noneMatch { it.endsWith(".tmp") }
    }

    @Test
    @DisplayName("complete chunks are recognised by their last bytes and never read whole (revue lot 1, constat 4)")
    fun `complete chunks are not read`() {
        repeat(5) { chunk(it, blocks = 3, finish = true) }
        chunk(5, blocks = 4, finish = false, cutBytes = 200)
        val readWhole = ArrayList<String>()

        val settled = UnfinishedChunks.settle(dir, readAll = { readWhole += it.name; it.readBytes() }) { a, b -> a.renameTo(b) }

        assertThat(settled.sealed).containsExactly(5)
        assertThat(readWhole).containsExactly("00005.pendulum")
    }

    @Test
    @DisplayName("a chunk deleted by an acknowledgement between the listing and the read is skipped, the others settled (revue lot 1b, constat 5)")
    fun `a chunk deleted under the settle`() {
        val gone = chunk(0, blocks = 4, finish = false, cutBytes = 200)
        val cut = chunk(1, blocks = 4, finish = false, cutBytes = 200)

        // `applyAck` deletes chunk 0 after `listFiles` and before `readAll`.
        val settled = UnfinishedChunks.settle(
            dir,
            readAll = { f ->
                if (f.name == gone.name) {
                    f.delete()
                    throw java.io.FileNotFoundException(f.path)
                }
                f.readBytes()
            },
            rename = { from, to -> from.renameTo(to) },
        )

        assertThat(gone).doesNotExist()
        assertThat(settled.sealed).containsExactly(1)
        assertThat(settled.discarded).isEmpty()
        assertThat(settled.failed).isEmpty()
        assertThat(scan(cut).complete).isTrue()
    }
}
