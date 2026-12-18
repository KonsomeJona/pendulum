package com.pendulum.phone.ingest

import com.pendulum.phone.export.NightBundle
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Chunk file names do not follow the phone's language (revue Neon, constat 20).
 *
 * `"%05d.pendulum".format(idx)` with no locale writes `٠٠٠٠٧.pendulum` on a phone in ar-EG. After a
 * change of language the same index was looked up as `00007.pendulum`: the backup left the chunk
 * out in silence, a resend wrote the index a second time under the other name. Names are now
 * written in ASCII, and the files already on disk under localised digits are still found.
 */
class LocalisedChunkNamesTest {

    @TempDir
    lateinit var dir: File

    private val previous: Locale = Locale.getDefault()

    @AfterEach
    fun restoreLocale() = Locale.setDefault(previous)

    @Test
    fun `a phone in Arabic names its chunks in ASCII digits`() {
        Locale.setDefault(Locale.forLanguageTag("ar-EG"))

        assertThat(ChunkStore(dir).fileFor("aa", 7).name).isEqualTo("00007.pendulum")
    }

    @Test
    fun `a bundle written on a phone in Arabic names its entries in ASCII digits`() {
        Locale.setDefault(Locale.forLanguageTag("ar-EG"))
        val bytes = NightBundle.toByteArray(
            NightBundle.Content(
                manifest = mapOf("sessionHex" to "aa"),
                context = emptyMap(),
                baseline = emptyMap(),
                hypnogramCsv = "",
                chunks = mapOf(7 to ByteArray(4)),
            )
        )
        val names = ArrayList<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) names += (zip.nextEntry ?: break).name
        }

        assertThat(names).contains("chunks/00007.pendulum")
    }

    @Test
    fun `a chunk written under Arabic digits before the fix is still found by its index`() {
        val legacy = File(dir, "aa/$ARABIC_7").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(32) { 1 }) }
        val store = ChunkStore(dir)

        assertThat(store.exists("aa", 7)).isTrue()
        assertThat(store.fileFor("aa", 7)).isEqualTo(legacy)
        // A resend of the same bytes does not write a second copy under the ASCII name.
        assertThat(store.write("aa", 7, ByteArray(32) { 1 })).isFalse()
        assertThat(File(dir, "aa").list()).containsExactly(ARABIC_7)
        assertThat(SessionReassembler.indexOf(legacy)).isEqualTo(7)
    }

    @Test
    fun `old localised names and new ASCII names are listed in chunk order`() {
        for (name in listOf(ARABIC_0, ARABIC_1, "00002.pendulum")) {
            File(dir, "aa/$name").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(8)) }
        }

        val names = ChunkStore(dir).listChunkFiles("aa").map { it.name }

        // By name, the ASCII file came first: '0' is U+0030, '٠' is U+0660.
        assertThat(names).containsExactly(ARABIC_0, ARABIC_1, "00002.pendulum")
    }

    private companion object {
        const val ARABIC_0 = "٠٠٠٠٠.pendulum"
        const val ARABIC_1 = "٠٠٠٠١.pendulum"
        const val ARABIC_7 = "٠٠٠٠٧.pendulum"
    }
}
