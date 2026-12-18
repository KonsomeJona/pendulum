package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors

/**
 * The bench's key in the debug build, the one the bench installs (revue lot refonte, constat 5).
 * In `src/testDebug/`: the release build ignores it, see `ReleaseBenchKeyTest`.
 */
class DebugBenchKeyTest {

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
    @DisplayName("the bench's key wins over the phone's setting, and the phone never writes it")
    fun `the bench key`() {
        map[StopTimeSetting.KEY_BENCH] = 1439

        assertThat(StopTimeSetting.resolve({ 450 }, store, executor, timeoutS = 1)).isEqualTo(1439)
        assertThat(map[StopTimeSetting.KEY_BENCH]).isEqualTo(1439)
        map.remove(StopTimeSetting.KEY_BENCH)
        assertThat(StopTimeSetting.resolve({ 450 }, store, executor, timeoutS = 1)).isEqualTo(450)
    }
}
