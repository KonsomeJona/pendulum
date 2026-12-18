package com.pendulum.phone.data

import com.pendulum.phone.BuildConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The phone's versionCode stays below the watch's range (`WatchVersionCodeTest` in `:wear`): Play
 * refuses a second AAB of the same package carrying a version code already used by the other form
 * factor.
 */
class VersionCodeTest {

    @Test
    fun `the phone versionCode is the shared code, below the watch range`() {
        assertThat(BuildConfig.VERSION_CODE).isEqualTo(1)
        assertThat(BuildConfig.VERSION_CODE).isLessThan(1_000_000)
    }
}
