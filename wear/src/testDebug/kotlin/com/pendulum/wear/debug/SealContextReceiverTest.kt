package com.pendulum.wear.debug

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.ZoneId

/**
 * The debug receiver must put down what the phone puts down. The expected strings are written out
 * in full: they are the wire format, and reading them from the code under test would prove nothing.
 */
class SealContextReceiverTest {

    private val tokyo = ZoneId.of("Asia/Tokyo")

    @Test
    fun `evening before noon rollover keeps the previous date`() {
        // 2026-12-18T01:30+09:00: still the night of the evening of the 17th.
        val nowMs = 1_797_525_000_000L
        assertThat(SealContextReceiver.contextPath(nowMs, tokyo)).isEqualTo("/pendulum/context/2026-12-17")
    }

    @Test
    fun `evening after noon takes the day itself`() {
        // 2026-12-18T21:00+09:00
        val nowMs = 1_797_595_200_000L
        assertThat(SealContextReceiver.contextPath(nowMs, tokyo)).isEqualTo("/pendulum/context/2026-12-18")
    }

    @Test
    fun `payload is the sealing instant in decimal ASCII`() {
        assertThat(String(SealContextReceiver.payload(1_797_595_200_000L))).isEqualTo("1797595200000")
    }
}
