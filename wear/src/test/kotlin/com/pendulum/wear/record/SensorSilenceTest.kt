package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SensorSilenceTest {

    private val t0 = 5_000_000L

    @Test
    fun `a sensor that never delivers is registered again after five minutes, then every five`() {
        val s = SensorSilence(t0)
        val restarts = (1..12).filter { minute -> s.due(t0 + minute * 60_000L) }
        assertThat(restarts).containsExactly(5, 10)
    }

    @Test
    fun `batches thirty seconds apart are not a silence`() {
        val s = SensorSilence(t0)
        for (burst in 1..240) {
            val now = t0 + burst * 30_000L
            assertThat(s.due(now)).isFalse()
            s.onSample(now)
        }
    }
}
