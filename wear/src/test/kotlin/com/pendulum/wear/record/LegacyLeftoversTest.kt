package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * What an earlier build of this branch left in `pending_crash_closes/` (revue lot refonte-2,
 * constat 8): a pending close it set aside in place. Left there, the directory stayed and every
 * construction of `SessionStore` ran the migration again.
 */
class LegacyLeftoversTest {

    @TempDir
    lateinit var filesDir: File

    @Test
    @DisplayName("a file set aside inside the old directory is moved out, and the directory goes")
    fun `set aside in place`() {
        val pending = File(filesDir, "pending_crash_closes").apply { mkdirs() }
        File(pending, "dd.json.unreadable").writeText("{ not json")

        SessionStore(filesDir)

        assertThat(pending).doesNotExist()
        assertThat(File(filesDir, "nights/legacy-pending-dd.json.unreadable")).hasContent("{ not json")
    }
}
