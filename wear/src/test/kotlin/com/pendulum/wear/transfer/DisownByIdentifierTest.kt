package com.pendulum.wear.transfer

import com.pendulum.wear.record.MemoryNights
import com.pendulum.wear.record.NightState
import com.pendulum.wear.record.SessionCustody
import com.pendulum.wear.record.SessionMarker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The watch disowns by identifier as well as by start, as the phone refuses (revue lot
 * refonte-2, constat 3): a night the phone held when it erased, started a few seconds after the
 * erasure on a watch whose clock is ahead, used to stay on the watch while the phone dropped its
 * chunks without acknowledging them — kept for ever, counted as pending every evening.
 */
class DisownByIdentifierTest {

    @TempDir
    lateinit var root: File

    private val erasedAt = 1_757_000_000_000L
    private val nights = MemoryNights()
    private val instance = Any()

    @AfterEach
    fun noWriterLeft() = SessionCustody.detach(SessionCustody.writerHex, instance)

    private fun night(hex: String, start: Long): File {
        nights.open(SessionMarker(hex, start, start + 8 * 3_600_000L, 1, 0, 50, "UTC", 600))
        return File(root, hex).apply { mkdirs(); File(this, "00000.pendulum").writeBytes(ByteArray(8)) }
    }

    private fun disown(hexes: Set<String>) = DataLayerTransfer.disownSessions(
        chunksRoot = root,
        nights = nights,
        erasedBeforeMs = erasedAt,
        startOf = { null },
        deleteItems = {},
        erasedHexes = hexes,
    )

    @Test
    @DisplayName("a night the phone held, started 40 s after the erasure by the watch's clock: disowned")
    fun `held by the phone`() {
        val held = night("bb", erasedAt + 40_000L)
        val other = night("cc", erasedAt + 3_600_000L)

        val result = disown(setOf("bb"))

        assertThat(result.sessions).containsExactly("bb")
        assertThat(held).doesNotExist()
        assertThat(nights.state("bb")).isEqualTo(NightState.ERASED)
        assertThat(other).isDirectory()
        assertThat(nights.state("cc")).isEqualTo(NightState.OPEN)
    }

    @Test
    @DisplayName("the same night being recorded is tombstoned and the recording stopped")
    fun `held and recording`() {
        night("bb", erasedAt + 40_000L)
        SessionCustody.beginNew(nights.map["bb"]!!.marker, instance, nights)

        val result = disown(setOf("bb"))

        assertThat(result.stopRecording).isTrue()
        assertThat(nights.state("bb")).isEqualTo(NightState.ERASED)
    }
}
