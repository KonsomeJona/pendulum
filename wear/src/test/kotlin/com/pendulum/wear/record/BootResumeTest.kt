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
        val PARIS: ZoneId = ZoneId.of("Europe/Paris")

        fun paris(d: Int, h: Int, mi: Int): Long =
            ZonedDateTime.of(2026, 12, d, h, mi, 0, 0, PARIS).toInstant().toEpochMilli()
    }

    /** Started at 22:00 with the 10:00 cut-off, the planned stop computed by the code
     *  `RecordingService` calls (revue lot 1, constat 11), not by a copy of its formula. The
     *  expected instants below are written out: 22:00 + 10 h = 08:00 the next morning. */
    private val start = paris(16, 22, 0)
    private val evening = SessionMarker(
        sessionHex = "aa",
        startWallMs = start,
        plannedStopWallMs = StopConditions.plannedStopWallMs(start, 600, TimeZone.getTimeZone(PARIS)),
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

    @Test
    @DisplayName("the planned stop is the nearer of ten hours and the cut-off")
    fun `planned stop`() {
        assertThat(evening.plannedStopWallMs).isEqualTo(paris(17, 8, 0))
        // Started at 02:00: 10:00 comes before 12:00.
        assertThat(StopConditions.plannedStopWallMs(paris(17, 2, 0), 600, TimeZone.getTimeZone(PARIS)))
            .isEqualTo(paris(17, 10, 0))
    }

    @Test
    @DisplayName("a night started at 09:30 is planned until 10:30, as it is recorded")
    fun `the cut-off does not count before an hour of night`() {
        assertThat(StopConditions.plannedStopWallMs(paris(17, 9, 30), 600, TimeZone.getTimeZone(PARIS)))
            .isEqualTo(paris(17, 10, 30))
    }
}
