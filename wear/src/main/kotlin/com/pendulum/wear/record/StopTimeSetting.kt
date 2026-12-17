package com.pendulum.wear.record

import android.content.SharedPreferences
import android.util.Log
import com.pendulum.format.wire.StopTime
import com.pendulum.wear.time.Bench
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The stop time of a new night, on the watch: the phone's setting, the last value the watch kept
 * of it, and the bench's own key.
 *
 * ### Not on the recording thread's time (revue lot refonte, constats 1 and 10)
 *
 * The phone's item used to be read on the recording thread with the Data Layer's 60 s wait,
 * before the night was opened: a START held up a minute, a STOP posted meanwhile waiting behind
 * it, and an instance destroyed during that minute coming out of it after the next instance had
 * opened its own night. The value now reaches the watch two ways, and the start waits for neither
 * longer than [READ_TIMEOUT_S]:
 *
 *  - **a listener** (`AckObserver`, `/pendulum/settings`) keeps every value the phone puts, as it
 *    arrives;
 *  - **a read at the start**, bounded, for the value a listener never sees: one put before this
 *    application was installed or reinstalled. A read that answers late is still kept, for the
 *    next night.
 *
 * ### What is kept
 *
 * Only a value within [StopTime] (05:00–12:00 by quarters of an hour), the bounds the phone
 * enforces. Kept unchecked, a value the resolution refused that night came back as "the last value
 * received" on the next night started out of range.
 *
 * ### The bench (revue lot refonte, constat 5)
 *
 * The bench pushes the cut-off aside with its own key, [KEY_BENCH], which the phone never writes
 * and which wins over everything. It used to share the phone's key, and the first setting the phone
 * published overwrote it. Read by a debug build only (`Bench.STOP_TIME_KEY`, revue lot refonte-2,
 * constat 6): a release installed over a bench build keeps the preferences, key included.
 */
object StopTimeSetting {

    /** The phone's last valid value, in the watch's preferences. */
    const val KEY_FROM_PHONE = "stop_at_minutes"

    /** The bench's lever (`tools/banc`, `heureButoir -e minutes 1439`): any time of day, debug build only. */
    const val KEY_BENCH = "bench_stop_at_minutes"

    /**
     * How long a start waits for the read of the phone's item. A remote wait, like the Data
     * Layer's own timeouts: not compressed by a bench scale. Two seconds is the order of a local
     * read of the replicated store when Play services answer at all; past that, the last value
     * received is as good as anything the read would bring.
     */
    const val READ_TIMEOUT_S = 2L

    private const val TAG = "PendulumStopTime"

    /** The watch's preferences, as far as this object is concerned. */
    interface Store {
        fun get(key: String): Int?
        fun put(key: String, value: Int)
    }

    /**
     * The watch's preferences as a [Store]. `commit()`, not `apply()`: the value must be on disk
     * before the night that reads it starts, and the listener's process can be gone right after.
     */
    fun of(prefs: SharedPreferences): Store = object : Store {
        override fun get(key: String): Int? = if (prefs.contains(key)) prefs.getInt(key, 0) else null
        override fun put(key: String, value: Int) {
            prefs.edit().putInt(key, value).commit()
        }
    }

    /** A value from the phone (the listener, or the read): kept when it is within [StopTime]. */
    fun received(minutes: Int?, store: Store) {
        if (minutes == null) return
        if (StopTime.isValid(minutes)) {
            store.put(KEY_FROM_PHONE, minutes)
        } else {
            Log.w(TAG, "stop time from the phone out of bounds, ignored: $minutes")
        }
    }

    /**
     * The stop time for a night starting now. [read] runs on [executor] and is waited for at most
     * [timeoutS] seconds; whatever it brings, now or later, goes through [received].
     *
     * @param benchKey whether [KEY_BENCH] is read: [Bench.STOP_TIME_KEY], false in a release build.
     */
    fun resolve(
        read: () -> Int?,
        store: Store,
        executor: ExecutorService,
        timeoutS: Long = READ_TIMEOUT_S,
        benchKey: Boolean = Bench.STOP_TIME_KEY,
    ): Int {
        try {
            executor.submit(Callable { received(read(), store) }).get(timeoutS, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            Log.w(TAG, "phone settings not read within ${timeoutS}s, last value kept")
        } catch (e: Exception) {
            Log.w(TAG, "phone settings unreadable, last value kept", e)
        }
        return StopConditions.stopAtMinutes(
            fromPhone = null,
            stored = store.get(KEY_FROM_PHONE),
            bench = if (benchKey) store.get(KEY_BENCH) else null,
        )
    }
}
