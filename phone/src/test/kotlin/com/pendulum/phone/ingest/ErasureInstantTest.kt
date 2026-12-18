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
    private val day = 24 * 60 * minute
    private val realErasure = 1_757_000_000_000L
    private val elapsedAtErasure = 5_000_000L

    /** The phone's clock was 30 min ahead when the user erased. */
    private val stored = ErasureGuard.Erased(realErasure + 30 * minute, emptySet(), elapsedAtErasure, bootCount = BOOT)

    @Test
    @DisplayName("a clock 30 min ahead at the erasure, put right since: a night started 15 min after the erasure is accepted when its header comes 90 min later")
    fun `the instant follows the elapsed time`() {
        val now = realErasure + 90 * minute
        val effective = ErasureGuard.effective(stored, nowWallMs = now, nowElapsedMs = elapsedAtErasure + 90 * minute, nowBootCount = BOOT)

        assertThat(effective!!.beforeMs).isEqualTo(realErasure)
        assertThat(ErasureGuard.refuses("cc", realErasure + 15 * minute, effective, nowMs = now)).isFalse()
        // A night that started before the real erasure is still refused.
        assertThat(ErasureGuard.refuses("cc", realErasure - 60 * minute, effective, nowMs = now)).isTrue()
    }

    @Test
    @DisplayName("after a reboot the elapsed time says nothing, and the stored instant is kept")
    fun `after a reboot`() {
        val effective = ErasureGuard.effective(stored, nowWallMs = realErasure + 90 * minute, nowElapsedMs = 1_000L, nowBootCount = BOOT + 1)

        assertThat(effective!!.beforeMs).isEqualTo(realErasure + 30 * minute)
    }

    /** The phone's clock right at the erasure: the stored instant is the real one. */
    private val exact = ErasureGuard.Erased(realErasure, emptySet(), elapsedAtErasure, bootCount = BOOT)

    @Test
    @DisplayName("another boot, its uptime past the erasure's: the stored instant is kept, not moved ten days later (revue finale, constat 1)")
    fun `another boot whose uptime passed the erasure's`() {
        // Rebooted nine days after the erasure; one day of uptime more than at the erasure.
        val nowWall = realErasure + 10 * day
        val nowElapsed = elapsedAtErasure + day

        val effective = ErasureGuard.effective(exact, nowWallMs = nowWall, nowElapsedMs = nowElapsed, nowBootCount = BOOT + 1)

        assertThat(effective!!.beforeMs).isEqualTo(realErasure)
        // The night of the ninth to the tenth is not refused by its start.
        assertThat(ErasureGuard.refuses("dd", realErasure + 9 * day, effective, nowMs = nowWall)).isFalse()
    }

    @Test
    @DisplayName("the same boot: the instant is taken again from the time elapsed since the erasure")
    fun `the same boot`() {
        val effective = ErasureGuard.effective(stored, nowWallMs = realErasure + 10 * day, nowElapsedMs = elapsedAtErasure + 10 * day, nowBootCount = BOOT)

        assertThat(effective!!.beforeMs).isEqualTo(realErasure)
    }

    @Test
    @DisplayName("a boot count unknown, now or at the erasure: no correction")
    fun `an unknown boot count`() {
        val now = realErasure + 90 * minute
        val elapsed = elapsedAtErasure + 90 * minute
        assertThat(ErasureGuard.effective(stored, now, elapsed, nowBootCount = null)!!.beforeMs).isEqualTo(realErasure + 30 * minute)
        assertThat(ErasureGuard.effective(stored.copy(bootCount = null), now, elapsed, nowBootCount = BOOT)!!.beforeMs)
            .isEqualTo(realErasure + 30 * minute)
    }

    @Test
    @DisplayName("the correction never moves the instant later than the one stored: later would refuse nights, and delete their chunks")
    fun `never later`() {
        // The phone's clock 30 min behind at the erasure, put right since.
        val behind = ErasureGuard.Erased(realErasure - 30 * minute, emptySet(), elapsedAtErasure, bootCount = BOOT)
        val effective = ErasureGuard.effective(behind, realErasure + 90 * minute, elapsedAtErasure + 90 * minute, nowBootCount = BOOT)

        assertThat(effective!!.beforeMs).isEqualTo(realErasure - 30 * minute)
    }

    @Test
    @DisplayName("load() writes back nothing after a reboot, and writes back the earlier instant within the erasure's boot (revue finale, constat 1)")
    fun `what load writes back`() {
        assertThat(ErasureGuard.toPersist(exact, realErasure + 10 * day, elapsedAtErasure + day, nowBootCount = BOOT + 1)).isNull()
        assertThat(ErasureGuard.toPersist(stored, realErasure + 90 * minute, elapsedAtErasure + 90 * minute, nowBootCount = BOOT))
            .isEqualTo(realErasure)
        // Within the margin: nothing to write.
        assertThat(ErasureGuard.toPersist(exact, realErasure + 90 * minute, elapsedAtErasure + 90 * minute, nowBootCount = BOOT)).isNull()
    }

    private companion object {
        const val BOOT = 41
    }
}
