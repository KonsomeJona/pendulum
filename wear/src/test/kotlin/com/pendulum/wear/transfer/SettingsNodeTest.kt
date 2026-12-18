package com.pendulum.wear.transfer

import com.pendulum.format.wire.WatchSettings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Which settings item a start reads (revue lot refonte-2, constat 7): the one put by the phone
 * connected now. The store can still hold the item of a phone the watch was paired to before.
 */
class SettingsNodeTest {

    private val old = WatchSettings(450).encode()
    private val current = WatchSettings(480).encode()

    @Test
    @DisplayName("two phones' items in the store: the connected phone's is read, whatever the order")
    fun `the connected phone`() {
        val items = listOf("old-phone" to old, "phone" to current)

        assertThat(DataLayerTransfer.pickSettings(items, connected = setOf("phone"))).isEqualTo(current)
        assertThat(DataLayerTransfer.pickSettings(items.reversed(), connected = setOf("phone"))).isEqualTo(current)
    }

    @Test
    @DisplayName("no phone connected: nothing is read, the value kept from the listener stands")
    fun `no phone connected`() {
        assertThat(DataLayerTransfer.pickSettings(listOf("old-phone" to old), connected = emptySet())).isNull()
    }
}
