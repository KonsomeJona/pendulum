package com.pendulum.format.wire

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * The erasure carries the nights the phone held when it erased, so that the watch disowns them by
 * identifier as the phone refuses them (revue lot refonte-2, constat 3).
 */
class ErasureWireTest {

    @Test
    @DisplayName("the identifiers survive a round trip")
    fun `identifiers round trip`() {
        val erasure = Erasure(1_757_000_000_123L, setOf("0123456789abcdef0123456789abcdef", "aa"))
        assertThat(Erasure.decode(erasure.encode())).isEqualTo(erasure)
    }

    @Test
    @DisplayName("an erasure put by the previous version, instant only, reads with no identifiers")
    fun `previous version`() {
        val old = byteArrayOf(WireProtocol.VERSION.toByte()) +
            ByteArray(8) { i -> ((1_757_000_000_123L shr (8 * i)) and 0xFF).toByte() }
        assertThat(Erasure.decode(old)).isEqualTo(Erasure(1_757_000_000_123L, emptySet()))
    }
}
