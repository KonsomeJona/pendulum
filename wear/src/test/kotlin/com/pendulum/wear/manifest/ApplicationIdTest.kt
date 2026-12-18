package com.pendulum.wear.manifest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The watch is published on Google Play under the same package as the phone. The Data Layer only
 * pairs two applications that share it, and the phone's "install on the watch" button opens the
 * Play listing of this exact package: a watch built under another one would install, run, and
 * never be seen by the phone.
 */
class ApplicationIdTest {

    @Test
    fun `the watch carries the Play application id`() {
        assertThat(com.pendulum.wear.BuildConfig.APPLICATION_ID).isEqualTo("me.takohi.pendulum")
    }
}
