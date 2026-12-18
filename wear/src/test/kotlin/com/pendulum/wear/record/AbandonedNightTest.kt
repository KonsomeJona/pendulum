package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * A new night abandoned after the next instance opened its own (revue lot refonte-2, constat 9):
 * it was never announced and holds no chunk, so it goes, instead of being closed CRASH with zero
 * chunks for a night the phone never saw.
 */
class AbandonedNightTest {

    @TempDir
    lateinit var root: File

    private val nights = MemoryNights()
    private val first = Any()
    private val second = Any()

    private fun marker(hex: String, start: Long) = SessionMarker(hex, start, start + 1_000_000L, -1, 0, 50, "UTC", 600)

    @AfterEach
    fun noWriterLeft() {
        SessionCustody.detach(SessionCustody.writerHex, first)
        SessionCustody.detach(SessionCustody.writerHex, second)
    }

    @Test
    @DisplayName("opened by a destroyed instance, then the next instance opens its own: the first night goes")
    fun `the abandoned night goes`() {
        SessionCustody.beginNew(marker("bb", 5_000L), first, nights)
        assertThat(SessionCustody.beginNew(marker("cc", 6_000L), second, nights)).isEmpty()

        SessionCustody.abandonNew("bb", first, nights, File(root, "bb"))

        assertThat(nights.map).doesNotContainKey("bb")
        assertThat(nights.state("cc")).isEqualTo(NightState.OPEN)
        assertThat(SessionCustody.isWriter("cc", second)).isTrue()
    }

    @Test
    @DisplayName("an abandoned night that holds a chunk is kept, for the catch-up to close")
    fun `a night with a chunk stays`() {
        SessionCustody.beginNew(marker("bb", 5_000L), first, nights)
        SessionCustody.beginNew(marker("cc", 6_000L), second, nights)
        File(root, "bb/00000.pendulum").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(8)) }

        SessionCustody.abandonNew("bb", first, nights, File(root, "bb"))

        assertThat(nights.state("bb")).isEqualTo(NightState.OPEN)
    }
}
