package com.pendulum.phone.ingest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A session header announced after "erase everything" for a night that started before it: the
 * window the watch's tombstone cannot close alone (refonte, décision 4).
 */
class ErasureGuardTest {

    private val erasedAt = 1_757_000_000_000L

    @Test
    fun `a night started before the erasure is refused`() {
        assertThat(ErasureGuard.refuses(erasedAt - 6 * 3_600_000L, erasedAt)).isTrue()
    }

    @Test
    fun `a night started after the erasure, or with no erasure at all, is accepted`() {
        assertThat(ErasureGuard.refuses(erasedAt + 1, erasedAt)).isFalse()
        assertThat(ErasureGuard.refuses(erasedAt, erasedAt)).isFalse()
        assertThat(ErasureGuard.refuses(erasedAt - 1, null)).isFalse()
    }
}
