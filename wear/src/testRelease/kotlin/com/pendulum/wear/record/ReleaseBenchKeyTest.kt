package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors

/**
 * The bench's key is not read by a release build (revue lot refonte-2, constat 6): a release
 * installed over a bench build keeps its preferences, and a key left at 23:59 stopped every night
 * at that time while the phone showed 10:00. In `src/testRelease/`, against the release twin of
 * `Bench`.
 */
class ReleaseBenchKeyTest {

    private val map = HashMap<String, Int>()
    private val store = object : StopTimeSetting.Store {
        override fun get(key: String) = map[key]
        override fun put(key: String, value: Int) {
            map[key] = value
        }
    }
    private val executor = Executors.newSingleThreadExecutor()

    @AfterEach
    fun shutdown() {
        executor.shutdownNow()
    }

    @Test
    @DisplayName("a bench key left at 23:59 by a bench build: the release uses the phone's 07:30")
    fun `the bench key is ignored`() {
        map[StopTimeSetting.KEY_BENCH] = 1439

        assertThat(StopTimeSetting.resolve({ 450 }, store, executor, timeoutS = 1)).isEqualTo(450)
    }
}
