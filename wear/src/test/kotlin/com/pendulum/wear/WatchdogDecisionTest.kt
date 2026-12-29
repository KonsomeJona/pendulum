package com.pendulum.wear

import com.pendulum.wear.record.OpenNight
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
        assertThat(Watchdog.decide(marker, running = false, nowMs = 2_500_000L, charging = false)).isEqualTo(Watchdog.Decision.Close("aa"))
    }

    @Test
    @DisplayName("a night still within its time with no service is resumed; with a service, or no night, nothing")
    fun `the other cases`() {
        assertThat(Watchdog.decide(marker, running = false, nowMs = 1_500_000L, charging = false)).isEqualTo(Watchdog.Decision.Resume)
        assertThat(Watchdog.decide(marker, running = true, nowMs = 2_500_000L, charging = false)).isEqualTo(Watchdog.Decision.Nothing)
    }

    @Test
    @DisplayName("no night open and no service: the watchdog has nothing left to watch and may cancel itself")
    fun `no night left`() {
        assertThat(Watchdog.decide(null, running = false, nowMs = 2_500_000L, charging = false)).isEqualTo(Watchdog.Decision.Idle)
        assertThat(Watchdog.mayStop(null, markerNow = null, running = false)).isTrue()
        // A START that came in between the two reads keeps its watchdog.
        assertThat(Watchdog.mayStop(null, markerNow = marker, running = false)).isFalse()
        assertThat(Watchdog.mayStop(null, markerNow = null, running = true)).isFalse()
        // A service running before its marker is read is not an idle watch.
        assertThat(Watchdog.decide(null, running = true, nowMs = 2_500_000L, charging = false)).isEqualTo(Watchdog.Decision.Nothing)
    }

    @Test
    @DisplayName("a night within its time with no service, the watch on its charger: closed, not resumed (revue finale, constat 6)")
    fun `on the charger the night is closed`() {
        assertThat(Watchdog.decide(marker, running = false, nowMs = 1_500_000L, charging = true, chargingForMs = 60_000L)).isEqualTo(Watchdog.Decision.Close("aa"))
        // A service running is left alone, charger or not: it stops itself on the charger.
        assertThat(Watchdog.decide(marker, running = true, nowMs = 1_500_000L, charging = true)).isEqualTo(Watchdog.Decision.Nothing)
    }

    @Test
    @DisplayName("on the charger for less than the service's minute: the watchdog reads the charger again before closing (revue finaux, constat 7)")
    fun `the charger is confirmed over the same minute as the service`() {
        assertThat(Watchdog.decide(marker, running = false, nowMs = 1_500_000L, charging = true)).isEqualTo(Watchdog.Decision.RecheckCharging)
        assertThat(Watchdog.decide(marker, running = false, nowMs = 1_500_000L, charging = true, chargingForMs = 59_999L)).isEqualTo(Watchdog.Decision.RecheckCharging)
        // Past its time, the night is closed whatever the charger says: no minute to wait.
        assertThat(Watchdog.decide(marker, running = false, nowMs = 2_500_000L, charging = true)).isEqualTo(Watchdog.Decision.Close("aa"))
    }

    @Test
    @DisplayName("after handing a close over, the watchdog is not cancelled when a new night has started meanwhile (revue finale, constat 7)")
    fun `a new night keeps its watchdog`() {
        val newer = marker.copy(sessionHex = "bb", startWallMs = 2_600_000L, plannedStopWallMs = 9_000_000L)
        assertThat(Watchdog.mayStop("aa", markerNow = newer, running = false)).isFalse()
        assertThat(Watchdog.mayStop("aa", markerNow = null, running = true)).isFalse()
        assertThat(Watchdog.mayStop("aa", markerNow = marker, running = false)).isTrue()
        assertThat(Watchdog.mayStop("aa", markerNow = null, running = false)).isTrue()
    }

    @Test
    @DisplayName("night states that could not be read are not an absent night: the watchdog keeps watching")
    fun `unreadable states`() {
        assertThat(Watchdog.decide(null, running = false, nowMs = 2_500_000L, charging = false, statesRead = false))
            .isEqualTo(Watchdog.Decision.Nothing)
        assertThat(Watchdog.mayStop(null, markerNow = null, running = false, statesRead = false)).isFalse()
        assertThat(Watchdog.mayStop("aa", markerNow = null, running = false, statesRead = false)).isFalse()
    }

    /** What [Watchdog.stopUnlessNight] did, with the states read [first] then [second]. */
    private fun stop(first: OpenNight, second: OpenNight, runningAfter: Boolean = false): List<String> {
        val done = ArrayList<String>()
        Watchdog.stopUnlessNight(
            closedHex = "aa",
            read = { if ("cancel" in done) second else first },
            running = { "cancel" in done && runningAfter },
            cancel = { done += "cancel" },
            restart = { done += "restart" },
        )
        return done
    }

    @Test
    @DisplayName("a START that comes in while the watchdog cancels itself gets its watchdog back")
    fun `a start during the cancel`() {
        val none = OpenNight(null, readable = true)
        val newer = OpenNight(marker.copy(sessionHex = "bb", startWallMs = 2_600_000L), readable = true)
        assertThat(stop(none, none)).containsExactly("cancel")
        assertThat(stop(OpenNight(marker, readable = true), OpenNight(marker, readable = true))).containsExactly("cancel")
        assertThat(stop(none, newer)).containsExactly("cancel", "restart")
        assertThat(stop(none, none, runningAfter = true)).containsExactly("cancel", "restart")
        // Unknown after the cancel: a watchdog for nothing costs less than a night without one.
        assertThat(stop(none, OpenNight(null, readable = false))).containsExactly("cancel", "restart")
        assertThat(stop(newer, newer)).isEmpty()
        assertThat(stop(OpenNight(null, readable = false), none)).isEmpty()
    }
}
