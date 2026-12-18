package com.pendulum.format

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Locale

class ChunkFileNameTest {

    @TempDir
    lateinit var dir: File

    private val previous: Locale = Locale.getDefault()

    @AfterEach
    fun restoreLocale() = Locale.setDefault(previous)

    @Test
    fun `names are ASCII whatever the default locale`() {
        for (tag in listOf("ar-EG", "fa-IR", "bn-BD", "en-US")) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            assertThat(ChunkFileName.of(7)).describedAs(tag).isEqualTo("00007.pendulum")
        }
    }

    @Test
    fun `an index is read from ASCII and from localised digits`() {
        assertThat(ChunkFileName.indexOf("00007.pendulum")).isEqualTo(7)
        assertThat(ChunkFileName.indexOf("٠٠٠١٢.pendulum")).isEqualTo(12)
        assertThat(ChunkFileName.indexOf("۰۰۰۰۷.pendulum")).isEqualTo(7)
        assertThat(ChunkFileName.indexOf("00007.pendulum.tmp")).isNull()
        assertThat(ChunkFileName.indexOf("notes.pendulum")).isNull()
    }

    @Test
    fun `find prefers the ASCII name, falls back to a localised one, and never invents one`() {
        File(dir, "٠٠٠٠٣.pendulum").writeBytes(ByteArray(1))
        File(dir, "00004.pendulum").writeBytes(ByteArray(1))

        assertThat(ChunkFileName.find(dir, 3).name).isEqualTo("٠٠٠٠٣.pendulum")
        assertThat(ChunkFileName.find(dir, 4).name).isEqualTo("00004.pendulum")
        assertThat(ChunkFileName.find(dir, 5).name).isEqualTo("00005.pendulum")
        assertThat(ChunkFileName.find(dir, 5)).doesNotExist()
    }

    @Test
    fun `files sort by index, not by code point`() {
        val files = listOf("00010.pendulum", "٠٠٠٠٢.pendulum", "00001.pendulum", "x.pendulum")
            .map { File(dir, it) }

        assertThat(ChunkFileName.byIndex(files).map { it.name })
            .containsExactly("00001.pendulum", "٠٠٠٠٢.pendulum", "00010.pendulum", "x.pendulum")
    }
}
