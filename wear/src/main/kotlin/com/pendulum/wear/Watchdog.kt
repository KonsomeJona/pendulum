package com.pendulum.wear

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.pendulum.wear.record.BootReceiver
import com.pendulum.wear.record.OpenNight
import com.pendulum.wear.record.RecordingService
import com.pendulum.wear.record.SessionMarker
import com.pendulum.wear.record.SessionStore
import com.pendulum.wear.record.StopConditions
import com.pendulum.wear.time.Durations
import com.pendulum.wear.transfer.SyncWorker
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

/**
 * Safety net against the memory killer.
 *
 * `START_STICKY` is not enough. It promises the service will be recreated "when resources
 * permit", which, in deep standby, can mean in the morning. A recording that dies at 2 a.m. and
 * restarts at 7 a.m. is a lost night with a file that looks normal — the worst kind of failure,
 * the one that does not show.
 *
 * The watchdog re-reads the session marker every fifteen minutes: if a night is declared active
 * and the service is not running, it restarts it. Fifteen minutes is the minimum of a
 * `PeriodicWorkRequest`, and it is also the granularity of loss already accepted elsewhere.
 *
 * **That floor makes this path incompressible.** The bench can divide the requested period
 * (`Durations.watchdogPeriodMs`), WorkManager will bring it back to fifteen real minutes. A bench
 * that wants to exercise the resume must therefore trigger the work itself, and in any case it
 * will never measure the real property at stake: that work scheduled in fifteen minutes sometimes
 * runs in forty-five.
 *
 * **Accepted limitation.** Since Android 12, an application in the background cannot always start
 * a foreground service, and an ordinary worker is not among the exemptions. The sure answer would
 * be an exact alarm, hence `SCHEDULE_EXACT_ALARM` — one more permission, for a purely defensive
 * path, in an application whose absence of permissions is a verifiable argument. The choice is
 * therefore: try, log the failure, and rely on the two other nets (`START_STICKY`, and the resume
 * on `BOOT_COMPLETED`). If measurement shows that this path really does fail in the middle of the
 * night, it is the permission that will have to be added, not the watchdog that will have to be
 * removed.
 */
object Watchdog {

    const val UNIQUE_NAME = "pendulum-watchdog"

    fun start(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            UNIQUE_NAME,
            // The intent is to **reset the period** when a night begins, otherwise the first
            // check can land fourteen minutes too late. `UPDATE` does not do that: it replaces
            // the specification while keeping the schedule of the request already pending (the
            // period not having changed, there is nothing to recompute), so here it was very
            // nearly a no-op. `CANCEL_AND_REENQUEUE` is the only policy that cancels the existing
            // instance and starts over — it is the one the comment was describing.
            ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
            PeriodicWorkRequestBuilder<WatchdogWorker>(
                Durations.ACTIVE.watchdogPeriodMs,
                TimeUnit.MILLISECONDS,
            ).build(),
        )
    }

    fun stop(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(UNIQUE_NAME)
    }

    /**
     * Restart of a **fresh** session after an `onTimeout`: the service had to stop, but the night
     * itself is not over. Thirty seconds of delay let the system finish its shutdown before a
     * foreground service is asked for again.
     */
    fun restartAfterTimeout(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            RESTART_NAME,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WatchdogWorker>()
                .setInitialDelay(Durations.ACTIVE.restartAfterTimeoutMs, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(KEY_RESTART to true))
                .build(),
        )
    }

    const val RESTART_NAME = "pendulum-restart"
    const val KEY_RESTART = "restart"

    /** What a run of the watchdog does with the night it finds. */
    sealed class Decision {
        object Nothing : Decision()

        /** No night open and no service: nothing left to watch, the watchdog cancels itself. */
        object Idle : Decision()
        object Resume : Decision()
        data class Close(val hex: String) : Decision()
        /**
         * On the charger for less than the service's minute: read the charger again after that
         * minute, then decide with [decide]'s `chargingForMs` set.
         */
        object RecheckCharging : Decision()
    }

    /**
     * Whether the watchdog may cancel itself after handing [closedHex]'s close over, read again
     * just before (revue finale, constat 7). Between the first read and the cancel, a START can
     * open a new night and enqueue its own watchdog; cancelling the unique work then took that
     * night's away, and it ran without a net. So the cancel only goes when the marker read again
     * is gone or still the closed night, and no service runs. What happens between this read and
     * the cancel itself is caught by [stopUnlessNight].
     *
     * [closedHex] is null when there was no night to begin with ([Decision.Idle]). [statesRead] is
     * false when [markerNow] is null for want of being able to read, which says nothing.
     */
    internal fun mayStop(closedHex: String?, markerNow: SessionMarker?, running: Boolean, statesRead: Boolean = true): Boolean =
        statesRead && !running && (markerNow == null || markerNow.sessionHex == closedHex)

    /**
     * Cancels the watchdog when [mayStop] allows it, then reads again and puts it back if it no
     * longer would. A START that opened its night and enqueued its watchdog between the first read
     * and the cancel lost it to that cancel. It writes the night down **before** it enqueues, so
     * whatever the cancel took away, the second read sees; a START that writes after that read
     * enqueues after the cancel. Put back for nothing, the watchdog finds no night at its next
     * run and cancels itself.
     */
    internal fun stopUnlessNight(
        closedHex: String?,
        read: () -> OpenNight,
        running: () -> Boolean,
        cancel: () -> Unit,
        restart: () -> Unit,
    ) {
        fun mayStopNow() = read().let { mayStop(closedHex, it.marker, running(), it.readable) }
        if (!mayStopNow()) return
        cancel()
        if (!mayStopNow()) restart()
    }

    /**
     * The decision of a periodic run, pure so that it is tested.
     *
     * A night past its time with no service behind it is closed, not left alone (revue lot
     * refonte-2, constat 2). It used to answer "nothing to do" and keep running every fifteen
     * minutes: a night whose resume the system refused from the background stayed `OPEN` on the
     * watch and on the phone until the next START, a reboot or a sync asked from the phone, the
     * chunk being written at the crash neither sealed nor sent — the watch put on its charger in
     * the morning changed nothing, since nothing listens to the charger. The watchdog is the one
     * thing still running at that point.
     *
     * @param statesRead false when [marker] is null because the states could not be read: not the
     *   absence of a night, so not [Decision.Idle], and the next run reads again.
     * @param chargingForMs how long the charger has been read as connected without a break; 0 on
     *   a first read. The charger only counts once it has held for the same minute the service
     *   waits (`StopConditions.CHARGING_DEBOUNCE_MS`, revue finaux, constat 7): a magnetic charger
     *   makes brief false contacts, and a watch brushed against it at 3:20 closed the night that a
     *   running service would have kept.
     */
    internal fun decide(
        marker: SessionMarker?,
        running: Boolean,
        nowMs: Long,
        charging: Boolean,
        chargingForMs: Long = 0L,
        statesRead: Boolean = true,
    ): Decision {
        if (running) return Decision.Nothing
        if (marker == null) return if (statesRead) Decision.Idle else Decision.Nothing
        val chargerHeld = charging && chargingForMs >= StopConditions.CHARGING_DEBOUNCE_MS
        // The same rule as the resume after reboot, and the same code: a recording whose time
        // has passed is never restarted just because its state says OPEN (`SessionMarker.isStale`),
        // and on the charger the night is over (revue finale, constat 6). Reading only the time,
        // a night crashed at 3 a.m. and put on its charger at 7 was resumed, refused from the
        // background, and retried every fifteen minutes until its planned stop.
        return when {
            !BootReceiver.resumeAllowed(marker, nowMs, isCharging = chargerHeld) -> Decision.Close(marker.sessionHex)
            charging -> Decision.RecheckCharging
            else -> Decision.Resume
        }
    }
}

class WatchdogWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext

        if (inputData.getBoolean(Watchdog.KEY_RESTART, false)) {
            // Refused from the background, this start is retried for hours: on the charger the
            // night it was meant to carry on is over.
            if (isCharging(ctx)) return Result.success()
            return start(ctx, RecordingService.ACTION_START)
        }

        val night = SessionStore(ctx).readOpenNight()
        var d = Watchdog.decide(
            night.marker,
            RecordingService.isRunning,
            System.currentTimeMillis(),
            charging = isCharging(ctx),
            statesRead = night.readable,
        )
        if (d == Watchdog.Decision.RecheckCharging) {
            // The service's minute, waited here: a worker may run for ten minutes. A watch taken
            // off the charger meanwhile is resumed as before.
            delay(StopConditions.CHARGING_DEBOUNCE_MS)
            val still = isCharging(ctx)
            val now = SessionStore(ctx).readOpenNight()
            d = Watchdog.decide(
                now.marker,
                RecordingService.isRunning,
                System.currentTimeMillis(),
                charging = still,
                chargingForMs = if (still) StopConditions.CHARGING_DEBOUNCE_MS else 0L,
                statesRead = now.readable,
            )
        }
        return when (d) {
            // `RecheckCharging` cannot come back with `chargingForMs` at the full minute; left
            // alone if it ever did, the next periodic run reads again.
            Watchdog.Decision.Nothing, Watchdog.Decision.RecheckCharging -> Result.success()
            // A night closed by anything but the service — at boot, by an erasure — left the
            // watchdog waking the watch every fifteen minutes until the next night.
            Watchdog.Decision.Idle -> {
                stopUnlessNight(ctx, closedHex = null)
                Result.success()
            }
            Watchdog.Decision.Resume -> start(ctx, RecordingService.ACTION_RESUME)
            is Watchdog.Decision.Close -> {
                // The close has its own unique work, retried until it goes through; the
                // watchdog has nothing left to watch.
                SyncWorker.enqueue(ctx, d.hex)
                stopUnlessNight(ctx, closedHex = d.hex)
                Result.success()
            }
        }
    }

    private fun stopUnlessNight(ctx: Context, closedHex: String?) = Watchdog.stopUnlessNight(
        closedHex = closedHex,
        read = { SessionStore(ctx).readOpenNight() },
        running = { RecordingService.isRunning },
        cancel = { Watchdog.stop(ctx) },
        restart = { Watchdog.start(ctx) },
    )

    private fun start(ctx: Context, action: String): Result = try {
        ContextCompat.startForegroundService(
            ctx,
            Intent(ctx, RecordingService::class.java).setAction(action),
        )
        Result.success()
    } catch (e: Exception) {
        Log.e(TAG, "service restart refused from the background", e)
        Result.retry()
    }

    private fun isCharging(ctx: Context): Boolean =
        ctx.getSystemService(BatteryManager::class.java)?.isCharging == true

    private companion object {
        const val TAG = "PendulumWatchdog"
    }
}
