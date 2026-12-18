package com.pendulum.phone.health

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * What `SleepReader.availability()` answers from the two facts it reads, and what the interface
 * then asks for (revue Neon n°22).
 *
 * The feature check came first and returned `BACKGROUND_READ_UNAVAILABLE` before looking at any
 * permission. On a phone without background reading, the onboarding and the home screen then
 * offered no permission request at all — the button exists only for `PERMISSIONS_MISSING` — so
 * `READ_SLEEP` was never asked for and no night ever had an independent denominator. The request
 * itself could not have succeeded either: it asked for `READ_HEALTH_DATA_IN_BACKGROUND`, which does
 * not exist on such a phone.
 *
 * Literal permission names: the expected values must not be read from the code under test.
 */
class SleepReaderAvailabilityTest {

    private val sleep = "android.permission.health.READ_SLEEP"
    private val background = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

    @Test
    fun `without background reading and without READ_SLEEP, the permission is missing`() {
        assertThat(SleepReader.classify(backgroundFeature = false, granted = emptySet()))
            .isEqualTo(SleepReader.Availability.PERMISSIONS_MISSING)
    }

    @Test
    fun `without background reading, READ_SLEEP alone is enough for a foreground read`() {
        assertThat(SleepReader.classify(backgroundFeature = false, granted = setOf(sleep)))
            .isEqualTo(SleepReader.Availability.BACKGROUND_READ_UNAVAILABLE)
    }

    @Test
    fun `with background reading, both permissions make it ready and one alone does not`() {
        assertThat(SleepReader.classify(backgroundFeature = true, granted = setOf(sleep, background)))
            .isEqualTo(SleepReader.Availability.READY)
        assertThat(SleepReader.classify(backgroundFeature = true, granted = setOf(sleep)))
            .isEqualTo(SleepReader.Availability.PERMISSIONS_MISSING)
        assertThat(SleepReader.classify(backgroundFeature = true, granted = emptySet()))
            .isEqualTo(SleepReader.Availability.PERMISSIONS_MISSING)
    }

    @Test
    fun `the request asks only for what the phone can grant`() {
        assertThat(SleepReader.requestable(backgroundFeature = false)).containsExactly(sleep)
        assertThat(SleepReader.requestable(backgroundFeature = true))
            .containsExactlyInAnyOrder(sleep, background)
    }
}
