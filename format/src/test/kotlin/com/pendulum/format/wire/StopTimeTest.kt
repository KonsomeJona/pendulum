package com.pendulum.format.wire

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The stop time the phone offers and the watch applies (December 2026): 10:00 by default, 05:00 to
 * 12:00 by quarters of an hour, and the same refusals on both sides.
 */
class StopTimeTest {

    @Test
    fun `the default stays 10 00`() {
        assertThat(StopTime.DEFAULT_MINUTES).isEqualTo(600)
        assertThat(StopTime.label(StopTime.DEFAULT_MINUTES)).isEqualTo("10:00")
    }

    @Test
    fun `07 30 is a valid stop time and travels to the watch as it is`() {
        assertThat(StopTime.isValid(450)).isTrue()
        assertThat(WatchSettings.decode(WatchSettings(450).encode())).isEqualTo(WatchSettings(450))
        assertThat(StopTime.label(450)).isEqualTo("07:30")
    }

    @Test
    fun `values outside 05 00 to 12 00, or off the quarter hour, are refused`() {
        for (m in listOf(285, 735, 455, 0, 1439, -15)) {
            assertThat(StopTime.isValid(m)).`as`("$m").isFalse()
        }
        assertThat(StopTime.isValid(300)).isTrue()
        assertThat(StopTime.isValid(720)).isTrue()
        assertThatThrownBy { WatchSettings(735) }.isInstanceOf(IllegalArgumentException::class.java)
        // A payload carrying 13:00, as an older or a broken phone could put it.
        val bad = WireWriter(8).u8(WireProtocol.VERSION).i32(780).toByteArray()
        assertThatThrownBy { WatchSettings.decode(bad) }.isInstanceOf(WireFormatException::class.java)
    }

    @Test
    fun `the buttons move by a quarter of an hour and stop at the bounds`() {
        assertThat(StopTime.step(600, -1)).isEqualTo(585)
        assertThat(StopTime.step(600, 1)).isEqualTo(615)
        assertThat(StopTime.step(300, -1)).isEqualTo(300)
        assertThat(StopTime.step(720, 1)).isEqualTo(720)
        // A stored value the bounds refuse starts again from the default.
        assertThat(StopTime.step(1439, 1)).isEqualTo(615)
    }
}
