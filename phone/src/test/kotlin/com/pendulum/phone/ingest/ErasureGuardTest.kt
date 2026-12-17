package com.pendulum.phone.ingest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * A session header announced after "erase everything" for a night that started before it: the
 * window the watch's tombstone cannot close alone (refonte, décision 4). And what the refusal
 * leaves behind on the phone (revue lot refonte, constat 3).
 */
class ErasureGuardTest {

    @TempDir
    lateinit var dir: File

    private val erasedAt = 1_757_000_000_000L
    private val minute = 60_000L
    private val hour = 3_600_000L

    private val erased = ErasureGuard.Erased(erasedAt, setOf("aa"))

    @Test
    fun `a night started before the erasure is refused`() {
        assertThat(ErasureGuard.refuses("cc", erasedAt - 6 * hour, erased, nowMs = erasedAt + hour)).isTrue()
    }

    @Test
    fun `a night started after the erasure, or with no erasure at all, is accepted`() {
        assertThat(ErasureGuard.refuses("cc", erasedAt + 1, erased, nowMs = erasedAt + hour)).isFalse()
        assertThat(ErasureGuard.refuses("cc", erasedAt, erased, nowMs = erasedAt + hour)).isFalse()
        assertThat(ErasureGuard.refuses("cc", erasedAt - 1, null, nowMs = erasedAt + hour)).isFalse()
    }

    @Test
    @DisplayName("a night started just after the erasure on a watch whose clock is a few minutes behind is accepted (revue lot refonte, constat 3)")
    fun `a watch clock a few minutes behind`() {
        // Started one minute after the erasure, on a watch three minutes behind the phone.
        assertThat(ErasureGuard.refuses("cc", erasedAt - 2 * minute, erased, nowMs = erasedAt + hour)).isFalse()
    }

    @Test
    @DisplayName("a night the phone held when it erased is refused whatever the clocks say (revue lot refonte, constat 3)")
    fun `an erased night is refused by its identifier`() {
        assertThat(ErasureGuard.refuses("aa", erasedAt + hour, erased, nowMs = erasedAt + 2 * hour)).isTrue()
    }

    @Test
    @DisplayName("an erasure dated in the future of the phone's clock refuses no unknown night for ever (revue lot refonte, constat 3)")
    fun `an erasure instant in the future`() {
        // The phone's clock was a day ahead when the user erased, then was put right.
        val future = ErasureGuard.Erased(erasedAt + 24 * hour, emptySet())
        assertThat(ErasureGuard.refuses("cc", erasedAt - hour, future, nowMs = erasedAt)).isFalse()
    }

    private fun chunkOf(hex: String, idx: Int = 0): File =
        File(dir, "$hex/%05d.pendulum".format(idx)).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(32)) }

    @Test
    @DisplayName("a refused header takes with it the chunks that came before it (revue lot refonte, constat 3)")
    fun `a refused header purges its chunks`() {
        val store = ChunkStore(dir)
        chunkOf("cc")

        assertThat(ErasureGuard.admitSession("cc", erasedAt - 6 * hour, erased, erasedAt + hour, store)).isFalse()

        assertThat(File(dir, "cc")).doesNotExist()
    }

    @Test
    @DisplayName("an accepted header leaves its chunks where they are")
    fun `an accepted header keeps its chunks`() {
        val store = ChunkStore(dir)
        val chunk = chunkOf("dd")

        assertThat(ErasureGuard.admitSession("dd", erasedAt + hour, erased, erasedAt + 2 * hour, store)).isTrue()

        assertThat(chunk).exists()
    }

    @Test
    @DisplayName("a chunk of an erased night is not kept on the phone (revue lot refonte, constat 3)")
    fun `a chunk of an erased night is dropped`() {
        val store = ChunkStore(dir)
        chunkOf("aa")

        assertThat(ErasureGuard.admitChunk("aa", null, hasRow = false, erased, erasedAt + hour, store)).isFalse()
        assertThat(File(dir, "aa")).doesNotExist()
        assertThat(ErasureGuard.admitChunk("dd", null, hasRow = false, erased, erasedAt + hour, store)).isTrue()
        assertThat(ErasureGuard.admitChunk("dd", null, hasRow = false, null, erasedAt + hour, store)).isTrue()
    }

    @Test
    @DisplayName("a chunk with no header yet, of a night that opened before the erasure, is not kept (revue finale, constat 2)")
    fun `a chunk dated before the erasure is dropped`() {
        val store = ChunkStore(dir)
        chunkOf("ee")

        // Its header says it opened six hours before the erasure: the night started earlier still.
        assertThat(ErasureGuard.admitChunk("ee", erasedAt - 6 * hour, hasRow = false, erased, erasedAt + hour, store)).isFalse()
        assertThat(File(dir, "ee")).doesNotExist()
    }

    @Test
    @DisplayName("a chunk is kept when nothing proves its night was erased: opened after, undated, or its night admitted")
    fun `a chunk not proven erased is kept`() {
        val store = ChunkStore(dir)
        // Opened after the erasure, within the clock margin.
        assertThat(ErasureGuard.admitChunk("ff", erasedAt - 2 * minute, hasRow = false, erased, erasedAt + hour, store)).isTrue()
        // Its header unreadable.
        assertThat(ErasureGuard.admitChunk("ff", null, hasRow = false, erased, erasedAt + hour, store)).isTrue()
        // Its night has a row: the header was admitted, its data is never deleted on a clock.
        val chunk = chunkOf("gg")
        assertThat(ErasureGuard.admitChunk("gg", erasedAt - 6 * hour, hasRow = true, erased, erasedAt + hour, store)).isTrue()
        assertThat(chunk).exists()
    }

    @Test
    @DisplayName("a second erasure keeps the nights the first one refused (revue finale, constat 2)")
    fun `the refused nights add up`() {
        assertThat(ErasureGuard.nextHexes(previous = setOf("aa", "bb"), held = setOf("cc")))
            .containsExactlyInAnyOrder("aa", "bb", "cc")
    }

    @Test
    @DisplayName("the listener admits a header and a chunk through the guard before it writes anything, and the ingestion removes only the chunks of refused nights (revue lot refonte, constat 3; revue lot refonte-2, constat 1)")
    fun `the guard is called from the listener`() {
        val listener = walkUpTo("src/main/kotlin/com/pendulum/phone/ingest/PendulumListenerService.kt")!!.readText()
        val onSession = listener.substringAfter("private fun onSession(").substringBefore("private fun offsetAt(")
        val onChunk = listener.substringAfter("private fun onChunk(").substringBefore("val night = db.nightDao().find(meta.sessionHex)")

        assertThat(onSession).contains("ErasureGuard.admitSession(")
        assertThat(onSession.indexOf("ErasureGuard.admitSession(")).isLessThan(onSession.indexOf("insertIfAbsent("))
        assertThat(onChunk).contains("ErasureGuard.admitChunk(")
        // The chunk's own header dates it (revue finale, constat 2).
        assertThat(onChunk).contains("ChunkReader.header(")
        // The morning notice compares with the corrected instant (revue finale, constat 9).
        assertThat(onSession).contains("erasedAtMs = erased?.beforeMs")
        assertThat(onChunk.indexOf("ErasureGuard.admitChunk(")).isLessThan(onChunk.indexOf("store.write("))

        val workers = walkUpTo("src/main/kotlin/com/pendulum/phone/work/Workers.kt")!!.readText()
        assertThat(workers.substringAfter("class IngestWorker(").substringBefore("class AnalyzeWorker("))
            .contains(".purgeErased(")
            .contains("allHexOldestFirst()")
            .doesNotContain(".purgeOrphans(")
    }

    private fun walkUpTo(relative: String): File? {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) {
            for (candidate in listOf(File(d, relative), File(d, "phone/$relative"))) {
                if (candidate.isFile) return candidate
            }
            d = d.parentFile
        }
        return null
    }
}
