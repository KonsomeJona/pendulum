package com.pendulum.wear

import com.pendulum.wear.record.SessionMarker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * What the watchdog does with the night it finds (revue lot refonte-2, constat 2): a night past
 * its time is no longer resumed, and its close is handed over rather than left to the next START.
 */
class WatchdogDecisionTest {

    private val marker = SessionMarker(
        sessionHex = "aa",
        startWallMs = 1_000_000L,
        plannedStopWallMs = 2_000_000L,
        lastChunkIndex = 4,
        modeFlags = 0,
        nominalRateHz = 50,
        zoneId = "UTC",
        stopAtLocalMinutes = 600,
    )

    @Test
    @DisplayName("a night past its planned stop with no service: its close is handed over")
    fun `a stale night is closed`() {
        assertThat(Watchdog.decide(marker, running = false, nowMs = 2_500_000L)).isEqualTo(Watchdog.Decision.Close("aa"))
    }

    @Test
    @DisplayName("a night still within its time with no service is resumed; with a service, or no night, nothing")
    fun `the other cases`() {
        assertThat(Watchdog.decide(marker, running = false, nowMs = 1_500_000L)).isEqualTo(Watchdog.Decision.Resume)
        assertThat(Watchdog.decide(marker, running = true, nowMs = 2_500_000L)).isEqualTo(Watchdog.Decision.Nothing)
        assertThat(Watchdog.decide(null, running = false, nowMs = 2_500_000L)).isEqualTo(Watchdog.Decision.Nothing)
    }
}
