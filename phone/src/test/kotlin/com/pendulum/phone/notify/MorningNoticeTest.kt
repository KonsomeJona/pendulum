package com.pendulum.phone.notify

import com.pendulum.format.wire.SessionState
import com.pendulum.format.wire.StopReason
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The morning notification: when, how many times, and which wording.
 *
 * Until this rule existed nothing was posted in the morning at all, while the onboarding had for a
 * while promised a notification on waking. The decision is pure so that the three ways to get it
 * wrong — a notification per item, a second one for the same night, a burst of old nights after a
 * reinstall — are each pinned by a case below.
 */
class MorningNoticeTest {

    private val end = 1_766_000_000_000L
    private val minute = 60_000L

    @Test
    fun `a first normal closure announces the night`() {
        assertThat(
            MorningNotice.decide("OPEN", SessionState.CLOSED, StopReason.USER, end, end + 5 * minute),
        ).isEqualTo(MorningNotice.CLOSED)
    }

    @Test
    fun `a closure received before any other item of the night still announces it`() {
        // Phone off all night: the CLOSED item can be the very first one it sees.
        assertThat(
            MorningNotice.decide(null, SessionState.CLOSED, StopReason.CHARGING, end, end + 90 * minute),
        ).isEqualTo(MorningNotice.CLOSED)
    }

    @Test
    fun `a closure after the phone's watchdog gave up still announces it`() {
        assertThat(
            MorningNotice.decide("TRUNCATED", SessionState.CLOSED, StopReason.LOW_BATTERY, end, end + minute),
        ).isEqualTo(MorningNotice.CLOSED)
    }

    @Test
    fun `the same closure received twice is announced once`() {
        assertThat(
            MorningNotice.decide("CLOSED", SessionState.CLOSED, StopReason.USER, end, end + 6 * minute),
        ).isNull()
    }

    @Test
    fun `a night closed when it came back up gets its own wording`() {
        assertThat(
            MorningNotice.decide("OPEN", SessionState.CLOSED, StopReason.CRASH, end, end + minute),
        ).isEqualTo(MorningNotice.CRASH)
    }

    @Test
    fun `an item of a night still running announces nothing`() {
        assertThat(MorningNotice.decide(null, SessionState.OPEN, null, end, end)).isNull()
        assertThat(MorningNotice.decide("OPEN", SessionState.OPEN, null, end, end)).isNull()
    }

    @Test
    fun `an old closure resynchronised after a reinstall announces nothing`() {
        val day = 24 * 60 * minute
        assertThat(
            MorningNotice.decide(null, SessionState.CLOSED, StopReason.USER, end, end + day + minute),
        ).isNull()
        // The bound itself is still news.
        assertThat(
            MorningNotice.decide(null, SessionState.CLOSED, StopReason.USER, end, end + day),
        ).isEqualTo(MorningNotice.CLOSED)
    }

    @Test
    fun `a night that ended before the erasure is not announced again`() {
        // "Erase everything" deletes the row, which is the memory of "already announced". The
        // watch may still hold the closure item and re-put it; the row comes back with no stored
        // state, and the night would be announced as news a second time.
        assertThat(
            MorningNotice.decide(
                null, SessionState.CLOSED, StopReason.USER, end, end + 5 * minute,
                erasedAtMs = end + minute,
            ),
        ).isNull()
        // The night that ends after the erasure is a new one.
        assertThat(
            MorningNotice.decide(
                null, SessionState.CLOSED, StopReason.USER, end, end + 5 * minute,
                erasedAtMs = end - minute,
            ),
        ).isEqualTo(MorningNotice.CLOSED)
        // Never erased: unchanged.
        assertThat(
            MorningNotice.decide(
                null, SessionState.CLOSED, StopReason.USER, end, end + 5 * minute,
                erasedAtMs = null,
            ),
        ).isEqualTo(MorningNotice.CLOSED)
    }
}
