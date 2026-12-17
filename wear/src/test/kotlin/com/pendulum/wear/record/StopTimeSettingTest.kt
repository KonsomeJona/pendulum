package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The stop time a new night starts with, as `RecordingService` resolves it: the read of the
 * phone's setting and what the watch keeps of it (revue lot refonte, constats 1 and 10, and
 * "StopConditionsTest ne teste pas stopAtLocalMinutes"; revue lot refonte-2, constat 7). The
 * bench's key depends on the build: `DebugBenchKeyTest`, `ReleaseBenchKeyTest`.
 */
class StopTimeSettingTest {

    /** The watch's preferences, in memory. */
    private class MemoryStore : StopTimeSetting.Store {
        val map = java.util.concurrent.ConcurrentHashMap<String, Int>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: Int) {
            map[key] = value
        }
    }

    private val store = MemoryStore()
    private val executor = Executors.newSingleThreadExecutor()

    @AfterEach
    fun shutdown() {
        executor.shutdownNow()
    }

    private fun resolve(read: () -> Int?) = StopTimeSetting.resolve(read, store, executor, timeoutS = 1)

    @Test
    @DisplayName("07:30 read from the phone is the stop time, and kept for a night started out of range")
    fun `the phone's value is used and kept`() {
        assertThat(resolve { 450 }).isEqualTo(450)
        assertThat(store.map[StopTimeSetting.KEY_FROM_PHONE]).isEqualTo(450)
        assertThat(resolve { throw IllegalStateException("phone out of range") }).isEqualTo(450)
    }

    @Test
    @DisplayName("a read that does not answer does not hold up the start: the last value received is used, the late one kept for the next night (revue lot refonte, constats 1 and 10)")
    fun `a read that hangs`() {
        store.map[StopTimeSetting.KEY_FROM_PHONE] = 480
        val release = CountDownLatch(1)

        val t0 = System.nanoTime()
        val minutes = resolve {
            release.await(10, TimeUnit.SECONDS)
            465
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000

        assertThat(minutes).isEqualTo(480)
        assertThat(elapsedMs).isLessThan(3_000L)
        release.countDown()
        executor.shutdown()
        assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue()
        assertThat(store.map[StopTimeSetting.KEY_FROM_PHONE]).isEqualTo(465)
    }

    @Test
    @DisplayName("a value from the phone outside 05:00–12:00 is not kept, so it cannot come back on a later night")
    fun `an out of bounds value is not kept`() {
        store.map[StopTimeSetting.KEY_FROM_PHONE] = 480

        assertThat(resolve { 1439 }).isEqualTo(480)
        assertThat(store.map[StopTimeSetting.KEY_FROM_PHONE]).isEqualTo(480)
        // Received by the listener: same rule.
        StopTimeSetting.received(2000, store)
        assertThat(store.map[StopTimeSetting.KEY_FROM_PHONE]).isEqualTo(480)
        StopTimeSetting.received(420, store)
        assertThat(store.map[StopTimeSetting.KEY_FROM_PHONE]).isEqualTo(420)
    }

    @Test
    @DisplayName("a value the listener receives while the start's read is under way is not overwritten by that read (revue lot refonte-2, constat 7)")
    fun `the listener's value is newer than the read`() {
        store.map[StopTimeSetting.KEY_FROM_PHONE] = 480

        // The read began before the phone put 07:00, and answers with the item it had: 07:30.
        val minutes = resolve {
            StopTimeSetting.received(420, store)
            450
        }

        assertThat(minutes).isEqualTo(420)
        assertThat(store.map[StopTimeSetting.KEY_FROM_PHONE]).isEqualTo(420)
    }

    @Test
    @DisplayName("nothing received and nothing kept: 10:00")
    fun `nothing anywhere`() {
        assertThat(resolve { null }).isEqualTo(600)
    }
}
