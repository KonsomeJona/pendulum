package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/**
 * The resume decision after a reboot (A1, second half): a night started in the evening must
 * survive a reboot that happens before midnight. It used to compare the local minutes with the
 * cut-off minute, true from 10:00 to midnight: a reboot at 23:30 finalised the night as CRASH.
 */
class BootResumeTest {

    private companion object {
        const val HOUR = 3_600_000L
        val PARIS: ZoneId = ZoneId.of("Europe/Paris")

        fun paris(d: Int, h: Int, mi: Int): Long =
            ZonedDateTime.of(2026, 12, d, h, mi, 0, 0, PARIS).toInstant().toEpochMilli()
    }

    /** Started at 22:00 with the 10:00 cut-off, the marker built the way `RecordingService`
     *  builds it: the nearer of ten hours and the next 10:00. */
    private val start = paris(16, 22, 0)
    private val evening = SessionMarker(
        sessionHex = "aa",
        startWallMs = start,
        plannedStopWallMs = minOf(
            start + 10 * HOUR,
            StopConditions.cutoffWallMs(start, 600, TimeZone.getTimeZone(PARIS)),
        ),
        lastChunkIndex = 3,
        modeFlags = 0,
        nominalRateHz = 50,
        zoneId = "Europe/Paris",
        stopAtLocalMinutes = 600,
    )

    @Test
    @DisplayName("a reboot at 23:30 resumes a night started at 22:00")
    fun `evening reboot resumes`() {
        assertThat(BootReceiver.resumeAllowed(evening, paris(16, 23, 30), isCharging = false)).isTrue()
        assertThat(BootReceiver.resumeAllowed(evening, paris(17, 3, 0), isCharging = false)).isTrue()
    }

    @Test
    @DisplayName("a reboot once the planned stop has passed does not resume")
    fun `reboot after the planned stop`() {
        assertThat(BootReceiver.resumeAllowed(evening, paris(17, 8, 0) - 1, isCharging = false)).isTrue()
        assertThat(BootReceiver.resumeAllowed(evening, paris(17, 8, 0), isCharging = false)).isFalse()
    }

    @Test
    @DisplayName("a reboot on the charger does not resume")
    fun `reboot on the charger`() {
        assertThat(BootReceiver.resumeAllowed(evening, paris(16, 23, 30), isCharging = true)).isFalse()
    }
}
