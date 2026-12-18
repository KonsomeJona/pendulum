package com.pendulum.wear

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The watch's versionCode never equals the phone's.
 *
 * Both applications are one package on Google Play, and Play requires a version code unique across
 * form factors: a watch AAB carrying the phone's code is refused at upload. The watch is offset by
 * 1 000 000 and the phone stays below it (`VersionCodeTest` in `:phone`, and a `require` in the root
 * build): the two ranges are disjoint, so the two codes cannot be equal whatever the tag.
 */
class WatchVersionCodeTest {

    @Test
    fun `the watch versionCode sits in the range above the phone's`() {
        // The tests build without `-Ppendulum.versionCode`: the shared code is 1.
        assertThat(BuildConfig.VERSION_CODE).isEqualTo(1_000_001)
        assertThat(BuildConfig.VERSION_CODE).isGreaterThanOrEqualTo(1_000_000)
    }
}
