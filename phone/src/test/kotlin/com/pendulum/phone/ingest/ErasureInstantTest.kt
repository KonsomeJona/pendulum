package com.pendulum.phone.ingest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * The erasure instant when the phone's clock was wrong at the erasure and was put right since
 * (revue lot refonte-2, constat 10): the instant is taken again from the time elapsed since the
 * erasure, so a night started after it is not refused once the real time has caught up.
 */
class ErasureInstantTest {

    private val minute = 60_000L
    private val realErasure = 1_757_000_000_000L
    private val elapsedAtErasure = 5_000_000L

    /** The phone's clock was 30 min ahead when the user erased. */
    private val stored = ErasureGuard.Erased(realErasure + 30 * minute, emptySet(), elapsedAtErasure)

    @Test
    @DisplayName("a clock 30 min ahead at the erasure, put right since: a night started 15 min after the erasure is accepted when its header comes 90 min later")
    fun `the instant follows the elapsed time`() {
        val now = realErasure + 90 * minute
        val effective = ErasureGuard.effective(stored, nowWallMs = now, nowElapsedMs = elapsedAtErasure + 90 * minute)

        assertThat(effective!!.beforeMs).isEqualTo(realErasure)
        assertThat(ErasureGuard.refuses("cc", realErasure + 15 * minute, effective, nowMs = now)).isFalse()
        // A night that started before the real erasure is still refused.
        assertThat(ErasureGuard.refuses("cc", realErasure - 60 * minute, effective, nowMs = now)).isTrue()
    }

    @Test
    @DisplayName("after a reboot the elapsed time says nothing, and the stored instant is kept")
    fun `after a reboot`() {
        val effective = ErasureGuard.effective(stored, nowWallMs = realErasure + 90 * minute, nowElapsedMs = 1_000L)

        assertThat(effective!!.beforeMs).isEqualTo(realErasure + 30 * minute)
    }
}
