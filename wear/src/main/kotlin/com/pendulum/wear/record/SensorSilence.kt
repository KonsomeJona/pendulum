package com.pendulum.wear.record

/**
 * Notices an accelerometer that has stopped delivering, and says when to register it again.
 *
 * `registerListener` can return `false`, and a listener can go quiet in the middle of the night:
 * in both cases the service kept running, its notification kept saying so, and the chunk stayed
 * empty until the morning. All instants are `elapsedRealtime`.
 *
 * The check runs on the service's minute, so a suspended SoC that nothing wakes delays it to the
 * next wake-up; no alarm is set for it.
 */
class SensorSilence(private var lastMs: Long) {

    fun onSample(nowMs: Long) {
        lastMs = nowMs
    }

    /** `true` when the sensor is to be registered again; the wait then starts over. */
    fun due(nowMs: Long): Boolean {
        if (nowMs - lastMs < LIMIT_MS) return false
        lastMs = nowMs
        return true
    }

    companion object {
        /**
         * Five times the longest FIFO latency, that is five minutes, so a batch is never a silence.
         * Hardware time: derived from the sensor's latency, and not compressed by the bench.
         */
        const val LIMIT_MS = 5L * SensorStrategy.MAX_LATENCY_US / 1_000
    }
}
