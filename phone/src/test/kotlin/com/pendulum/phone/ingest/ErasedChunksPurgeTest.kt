package com.pendulum.phone.ingest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * What `IngestWorker` may remove from the phone's chunk directories (revue lot refonte-2,
 * constat 1): the raw data is never deleted automatically, so only the chunks of a night the
 * erasure refused go, however old the others are and whatever the database holds.
 */
class ErasedChunksPurgeTest {

    @TempDir
    lateinit var dir: File

    private val day = 24 * 3_600_000L

    private fun oldChunkDir(hex: String): File =
        File(dir, "$hex/00000.pendulum").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(32)) }
            .parentFile!!.also { it.setLastModified(System.currentTimeMillis() - 20 * day) }

    @Test
    @DisplayName("an empty database and chunk directories older than seven days: nothing is removed")
    fun `nothing is removed when no night was refused`() {
        val store = ChunkStore(dir)
        oldChunkDir("aa")
        oldChunkDir("bb")

        val purged = store.purgeErased(erased = null, nowMs = NOW, rows = emptySet())

        assertThat(purged).isEmpty()
        assertThat(store.listSessions()).containsExactly("aa", "bb")
    }

    @Test
    @DisplayName("only the directory of a night the erasure refused is removed")
    fun `only a refused night goes`() {
        val store = ChunkStore(dir)
        oldChunkDir("aa")
        oldChunkDir("cc")

        val purged = store.purgeErased(ErasureGuard.Erased(ERASED_AT, setOf("cc", "dd")), nowMs = NOW, rows = emptySet())

        assertThat(purged).containsExactly("cc")
        assertThat(store.listSessions()).containsExactly("aa")
    }

    @Test
    @DisplayName("a directory with no row whose chunk opened before the erasure is removed; its night was erased (revue finale, constat 2)")
    fun `a night dated before the erasure goes`() {
        val store = ChunkStore(dir)
        ErasureChunks.write(dir, "ee", 3, startWallMs = ERASED_AT - 5 * HOUR)
        ErasureChunks.write(dir, "ee", 4, startWallMs = ERASED_AT - 4 * HOUR)

        val purged = store.purgeErased(ErasureGuard.Erased(ERASED_AT, emptySet()), nowMs = NOW, rows = emptySet())

        assertThat(purged).containsExactly("ee")
        assertThat(store.listSessions()).isEmpty()
    }

    @Test
    @DisplayName("kept: a directory with a row, one opened after the erasure, one whose chunks cannot be read, and anything when nothing was erased")
    fun `nothing unproven goes`() {
        val store = ChunkStore(dir)
        ErasureChunks.write(dir, "a1", 0, startWallMs = ERASED_AT - 5 * HOUR)
        ErasureChunks.write(dir, "a2", 0, startWallMs = ERASED_AT + HOUR)
        oldChunkDir("a3")
        val erased = ErasureGuard.Erased(ERASED_AT, emptySet())

        assertThat(store.purgeErased(erased, nowMs = NOW, rows = setOf("a1"))).isEmpty()
        assertThat(store.purgeErased(null, nowMs = NOW, rows = emptySet())).isEmpty()
        assertThat(store.listSessions()).containsExactlyInAnyOrder("a1", "a2", "a3")
    }

    @Test
    @DisplayName("erase everything, reimport the night's bundle, run the purge: its chunks stay (revue Neon, constat 1)")
    fun `a night reimported after the erasure keeps its chunks`() {
        val store = ChunkStore(dir)
        // "Erase everything" held the night: it is among the identifiers, with another one.
        val erased = ErasureGuard.Erased(ERASED_AT, setOf("cc", "dd"))

        // The import: the night is withdrawn from the refused identifiers first, then its chunk
        // is written and its row inserted. The chunk opened before the erasure, as a backup's do.
        val afterImport = erased.copy(hexes = ErasureGuard.forgetting(erased.hexes, "cc"))
        ErasureChunks.write(dir, "cc", 0, startWallMs = ERASED_AT - 5 * HOUR)

        // The ingestion the import enqueues runs the purge over every directory.
        val purged = store.purgeErased(afterImport, nowMs = NOW, rows = setOf("cc"))

        assertThat(purged).isEmpty()
        assertThat(store.listChunkFiles("cc")).hasSize(1)
        // The other night the erasure held is still refused.
        assertThat(afterImport.hexes).containsExactly("dd")
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val ERASED_AT = 1_757_000_000_000L
        const val NOW = ERASED_AT + 30 * HOUR
    }
}
