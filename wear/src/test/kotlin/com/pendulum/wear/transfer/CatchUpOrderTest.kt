package com.pendulum.wear.transfer

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * The catch-up hands over the closes it finds before the energy rule (revue lot refonte-2,
 * constat 2): the sweep only enqueues work, and below 30 % off the charger it used to be skipped
 * with the rest, so a crashed night stayed OPEN on both sides until the battery came back.
 */
class CatchUpOrderTest {

    @Test
    @DisplayName("below 30 % off the charger: the sweep runs, the transfer waits")
    fun `sweep before the energy rule`() {
        var swept = 0
        assertThat(SyncWorker.mayTransfer(charging = false, pct = 20) { swept++ }).isFalse()
        assertThat(swept).isEqualTo(1)
    }

    @Test
    @DisplayName("on the charger, or above 30 %: the sweep runs and the transfer goes on")
    fun `sweep and transfer`() {
        var swept = 0
        assertThat(SyncWorker.mayTransfer(charging = true, pct = 5) { swept++ }).isTrue()
        assertThat(SyncWorker.mayTransfer(charging = false, pct = 30) { swept++ }).isTrue()
        assertThat(swept).isEqualTo(2)
    }
}
