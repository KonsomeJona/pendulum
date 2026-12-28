package com.pendulum.phone.ingest

import com.pendulum.format.wire.ChunkMeta
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The chunks the Data Layer delivered and the phone failed to keep.
 *
 * The watch never puts an index twice while its item is in the store, so a write that failed in
 * `onDataChanged` lost that quarter of an hour for good and held one of the 24 in-flight slots.
 */
class ChunkCatchUpTest {

    @TempDir
    lateinit var root: File

    private val hex = "000102030405060708090a0b0c0d0e0f"

    private fun payload(idx: Int, corrupt: Boolean = false): ByteArray {
        val bytes = ErasureChunks.bytes(idx, startWallMs = 1_000_000L)
        val meta = ChunkMeta(
            sessionHex = hex, idx = idx, size = bytes.size, crc32 = ChunkStore.crc32(bytes),
            sampleCount = 16, tFirstNs = 1_000_000_000L, tLastNs = 1_300_000_000L, flagsOr = 0,
        )
        if (corrupt) bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        return ChunkEnvelope.encode(meta, bytes)
    }

    @Test
    fun `the chunks left in the store become files, the ones already held are not touched`() {
        val store = ChunkStore(root)
        val held = ErasureChunks.write(root, hex, 1, startWallMs = 1_000_000L)
        held.setLastModified(5_000L)

        val kept = ChunkCatchUp.keepMissing(hex, sequenceOf(payload(0), payload(1), payload(2)), store) { true }

        assertThat(kept).isEqualTo(2)
        assertThat(store.listChunkFiles(hex).map { it.name })
            .containsExactly("00000.pendulum", "00001.pendulum", "00002.pendulum")
        assertThat(held.lastModified()).isEqualTo(5_000L)
        assertThat(store.fileFor(hex, 2).readBytes()).isEqualTo(ErasureChunks.bytes(2, 1_000_000L))
    }

    @Test
    fun `a corrupt or failing chunk does not prevent the next one`() {
        val store = ChunkStore(root)
        var admitted = 0

        val kept = ChunkCatchUp.keepMissing(
            hex, sequenceOf(payload(0, corrupt = true), byteArrayOf(1), payload(1), payload(2)), store,
        ) { if (++admitted == 1) error("index 1 fails") else true }

        assertThat(kept).isEqualTo(1)
        assertThat(store.listChunkFiles(hex).map { it.name }).containsExactly("00002.pendulum")
    }

    /** The service and the catch-up can write the same chunk at once; one shared `.tmp` made one fail. */
    @Test
    fun `two writers of the same chunk both succeed and leave one whole file`() {
        val store = ChunkStore(root)
        val bytes = ErasureChunks.bytes(3, 1_000_000L)
        repeat(50) { round ->
            val start = java.util.concurrent.CountDownLatch(1)
            val writers = List(4) {
                java.util.concurrent.CompletableFuture.supplyAsync({ start.await(); store.write(hex, round, bytes) }) { r -> Thread(r).start() }
            }
            start.countDown()
            writers.forEach { it.get() }
            assertThat(store.fileFor(hex, round).readBytes()).isEqualTo(bytes)
        }
        assertThat(File(root, hex).list()).hasSize(50)
    }

    @Test
    fun `an erased night is not written back`() {
        val store = ChunkStore(root)

        val kept = ChunkCatchUp.keepMissing(hex, sequenceOf(payload(0), payload(1)), store) { false }

        assertThat(kept).isZero()
        assertThat(store.listChunkFiles(hex)).isEmpty()
    }

    /** The worker every road goes through (close, retry button, late chunk) must call it first. */
    @Test
    fun `the ingest worker reads the store back before the disk`() {
        val source = File("src/main/kotlin/com/pendulum/phone/work/Workers.kt").readText()
        val worker = source.substringAfter("class IngestWorker").substringBefore("class AnalyzeWorker")
        assertThat(worker).contains("ChunkCatchUp.pull(", "ChunkIngestor.reconcileDisk(")
        assertThat(worker.indexOf("ChunkCatchUp.pull(")).isLessThan(worker.indexOf("ChunkIngestor.reconcileDisk("))
    }
}
