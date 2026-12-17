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

        val purged = store.purgeErased(refused = emptySet())

        assertThat(purged).isEmpty()
        assertThat(store.listSessions()).containsExactly("aa", "bb")
    }

    @Test
    @DisplayName("only the directory of a night the erasure refused is removed")
    fun `only a refused night goes`() {
        val store = ChunkStore(dir)
        oldChunkDir("aa")
        oldChunkDir("cc")

        val purged = store.purgeErased(refused = setOf("cc", "dd"))

        assertThat(purged).containsExactly("cc")
        assertThat(store.listSessions()).containsExactly("aa")
    }
}
