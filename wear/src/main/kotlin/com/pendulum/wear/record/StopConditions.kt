package com.pendulum.wear.record

import com.pendulum.format.wire.StopReason
import com.pendulum.format.wire.StopTime
import com.pendulum.wear.time.Bench
import com.pendulum.wear.time.Durations
import java.util.Calendar
import java.util.TimeZone

/**
 * Automatic stop conditions. **Pure**: the state is passed in, nothing is read from the system
 * here, so the six branches and their debounces are testable on the JVM.
 *
 * The first condition to present itself wins, and its `stopReason` goes into the sidecar and into
 * `/pendulum/session`. Each one closes the night **cleanly**: the current file is closed, the
 * final burst is urgent. That is the difference between "the watch died at 3 a.m." and "the watch
 * closed at 3 a.m. and sent everything".
 *
 * **Off-body never stops anything** and therefore does not appear here. Off-body detection relies
 * on the PPG and on wrist capacitance; at the ankle its behaviour is undocumented and it very
 * probably reads "not worn" permanently. Trusting it would cut every night at its first minute.
 * It is logged (sidecar, `FLAG_OFF_BODY`) and never acted upon. The real "watch removed" detector
 * is [wakeRatio], which measures locomotion — that is, the event that actually matters ("the
 * person has got up"), not an invalid proxy.
 */
class StopConditions(
    private val startWallMs: Long,
    /**
     * The cut-off as an **absolute instant**, see [cutoffWallMs]. It used to be minutes since
     * local midnight, compared with the local minutes of the moment: that comparison does not
     * know about midnight, so a night started at 22:00 read 23:01 (1381) as "past 10:00 (600)"
     * and closed as `TIME_LIMIT` an hour after it began.
     */
    private val cutoffWallMs: Long,
    /**
     * The three durations, as parameters rather than read from the catalogue deep inside
     * [evaluate].
     *
     * This class is pure and so are its tests: they assert bounds to the millisecond ("59,999 ms
     * of charging carries on, 60,000 stops"). Making them depend on the compiled variant's
     * divisor would make a business-logic test fail because a bench has been configured
     * differently — that is, for a reason that has nothing to do with what it checks.
     */
    private val chargingDebounceMs: Long = CHARGING_DEBOUNCE_MS,
    private val maxDurationMs: Long = MAX_DURATION_MS,
    private val minDelayBeforeCutoffMs: Long = MIN_DELAY_BEFORE_CUTOFF_MS,
    /**
     * Bench override: do not stop the night when the watch is on the charger. See
     * [com.pendulum.wear.time.Bench.IGNORE_CHARGER] — `false` in release, where the constant is
     * known at compile time and the branch disappears.
     *
     * A parameter and not a direct read, like the three durations above and for the same reason:
     * this class's tests assert bounds to the millisecond and must not depend on the compiled
     * variant.
     */
    private val ignoreCharger: Boolean = Bench.IGNORE_CHARGER,
) {

    companion object {
        /** A magnetic charger produces brief false contacts: 60 s of sustained charging. */
        val CHARGING_DEBOUNCE_MS = Durations.ACTIVE.chargingDebounceMs

        val MAX_DURATION_MS = Durations.ACTIVE.sessionMaxDurationMs

        /** See [evaluate]: the cut-off time only counts past this delay since the start. */
        val MIN_DELAY_BEFORE_CUTOFF_MS = Durations.ACTIVE.minDelayBeforeCutoffMs

        /** A clean close *before* the system kills anything. */
        const val LOW_BATTERY_PCT = 5

        const val MIN_FREE_BYTES = 50L * 1024 * 1024

        /**
         * The reason of a night closed because the disk refused the signal, twice.
         *
         * [StopReason.DISK_FULL] only when the space is short, by the bound that stops a night in
         * [evaluate]: a write can fail with gigabytes free, and "disk full" then sent the user
         * looking for something to delete. Otherwise [StopReason.UNKNOWN]: the format has no code
         * for a refused write, adding one would break a phone that does not know it, and `CRASH`
         * makes the phone announce that the watch restarted, which is false.
         *
         * @param freeBytes `usableSpace`, null when the volume does not answer.
         */
        fun writeFailureReason(freeBytes: Long?): StopReason =
            if (freeBytes != null && freeBytes < MIN_FREE_BYTES) StopReason.DISK_FULL else StopReason.UNKNOWN

        /**
         * The first occurrence of the local time `stopAtLocalMinutes` (minutes since midnight)
         * **after** the start's minute, in [zone]: the same day if the start is before it, the
         * next day otherwise. Computed by the calendar, so a change of time during the night
         * lands the cut-off on the right wall-clock time.
         */
        fun cutoffWallMs(startWallMs: Long, stopAtLocalMinutes: Int, zone: TimeZone): Long {
            val cal = Calendar.getInstance(zone).apply { timeInMillis = startWallMs }
            val startMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            cal.set(Calendar.HOUR_OF_DAY, stopAtLocalMinutes / 60)
            cal.set(Calendar.MINUTE, stopAtLocalMinutes % 60)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            if (startMinutes >= stopAtLocalMinutes) cal.add(Calendar.DAY_OF_YEAR, 1)
            return cal.timeInMillis
        }

        /**
         * The stop time of a new night, in minutes since local midnight: the bench's key when it
         * is set, else the phone's setting when there is a valid one, else the last valid value
         * the watch kept, else 10:00.
         *
         * The phone's value and the kept one are held to [StopTime] (05:00–12:00 by quarters of an
         * hour), as the phone holds them. Only the bench's key (`bench_stop_at_minutes`,
         * `-e minutes 1439`) is a plain time of day: it must be able to push the cut-off aside,
         * and the phone never writes it (revue lot refonte, constat 5).
         */
        fun stopAtMinutes(fromPhone: Int?, stored: Int?, bench: Int? = null): Int =
            bench?.takeIf { it in 0 until 24 * 60 }
                ?: fromPhone?.takeIf(StopTime::isValid)
                ?: stored?.takeIf(StopTime::isValid)
                ?: StopTime.DEFAULT_MINUTES

        /**
         * The `plannedStopWallMs` of a new night's marker: the nearer of "ten hours of night"
         * and the cut-off, the cut-off never counting before an hour of night, as in [evaluate].
         * Without that hour, a night started at 09:30 for 10:00 was announced to the phone as
         * ending at 10:00, and a restart at 10:05 closed it as past its time. Here rather than
         * private to `RecordingService`, so that the resume tests check the value the
         * service writes and not a copy of its formula.
         */
        fun plannedStopWallMs(startWallMs: Long, stopAtLocalMinutes: Int, zone: TimeZone): Long = minOf(
            startWallMs + MAX_DURATION_MS,
            maxOf(
                cutoffWallMs(startWallMs, stopAtLocalMinutes, zone),
                startWallMs + MIN_DELAY_BEFORE_CUTOFF_MS,
            ),
        )
    }

    private var chargingSinceMs: Long? = null

    /**
     * @param wakeRatio fraction of the 30 s epochs above the locomotion threshold over the last
     *   ten minutes, within `0..1`.
     * @param elapsedMs the boot clock, for the charger's minute alone: a wall clock set forward by
     *   the network during a false contact would close the night at once.
     */
    fun evaluate(
        nowMs: Long,
        isCharging: Boolean,
        batteryPct: Int,
        freeBytes: Long,
        wakeRatio: Double,
        elapsedMs: Long = nowMs,
    ): StopReason? {
        // The bench override applies **here only**: the debounce counter keeps running, only the
        // stop is withheld. A bench that did not count charging would no longer be testing the
        // same code as a real night.
        if (isCharging) {
            val since = chargingSinceMs ?: elapsedMs.also { chargingSinceMs = it }
            if (elapsedMs - since >= chargingDebounceMs && !ignoreCharger) {
                return StopReason.CHARGING
            }
        } else {
            chargingSinceMs = null
        }

        if (batteryPct in 0..LOW_BATTERY_PCT) return StopReason.LOW_BATTERY
        if (nowMs - startWallMs >= maxDurationMs) return StopReason.MAX_DURATION
        // The cut-off is the instant computed at the start, never "the local minutes are past
        // 10:00", which is true from 10:00 to midnight. The one-hour guard rail stays for the
        // start just before the cut-off (09:30 runs until 10:30): a night must never stop at
        // the very next millisecond.
        if (nowMs >= cutoffWallMs && nowMs - startWallMs > minDelayBeforeCutoffMs) {
            return StopReason.TIME_LIMIT
        }
        if (wakeRatio > 0.80) return StopReason.WAKE_DETECTED
        if (freeBytes in 0 until MIN_FREE_BYTES) return StopReason.DISK_FULL
        return null
    }
}

/**
 * Waking detection: more than 80 % of the 30 s epochs above the locomotion threshold over a
 * sliding ten minutes. **Pure**, fed by the RMS envelope already computed for the preview — no
 * extra computation in the sensor loop.
 */
class WakeDetector {

    private companion object {
        /** 20 epochs of 30 s = the ten-minute sliding window. */
        const val WINDOW_EPOCHS = 20
    }

    /** RMS beyond which an epoch counts as locomotion, in m/s^2. */
    private val locomotionThreshold = 1.5

    private val epochs = ArrayDeque<Boolean>()
    private var epochStartNs = 0L
    private var above = 0
    private var total = 0

    /** Fraction of active epochs over the window, within `0..1`. Stays at zero until the window
     *  holds its twenty epochs. */
    var ratio: Double = 0.0
        private set

    fun onSecond(rms: Double, tsNs: Long) {
        if (epochStartNs == 0L) epochStartNs = tsNs
        total++
        if (rms > locomotionThreshold) above++
        if (tsNs - epochStartNs >= 30_000_000_000L) {
            epochs.addLast(above > total / 2)
            if (epochs.size > WINDOW_EPOCHS) epochs.removeFirst()
            // No verdict on a partial window. The ratio used to divide by the number of epochs
            // closed *so far*, bounded above by twenty but never below: the very first active
            // epoch read 1.0, and the first minute tick after START — pressed on the watch, then
            // the walk to the bed at several m/s^2 at the ankle — closed the night as
            // WAKE_DETECTED after one minute, cleanly, with nobody awake to see it. The same held
            // at 2.5 min for five active epochs (a trip to the bathroom right after START). The
            // window is sliding only once it is full: before that, the "80 % of ten minutes" the
            // KDoc promises does not exist, and neither does the verdict.
            ratio = if (epochs.size < WINDOW_EPOCHS) 0.0
            else epochs.count { it }.toDouble() / WINDOW_EPOCHS
            epochStartNs = tsNs
            above = 0
            total = 0
        }
    }
}
