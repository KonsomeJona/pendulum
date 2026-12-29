package com.pendulum.wear.transfer

import android.content.Context
import android.os.BatteryManager
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pendulum.format.wire.StopReason
import com.pendulum.wear.record.BootReceiver
import com.pendulum.wear.record.NightClose
import com.pendulum.wear.record.NightRecord
import com.pendulum.wear.record.RecordingService
import com.pendulum.wear.record.SessionCustody
import com.pendulum.wear.record.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Transfer catch-up **outside the service**: in the morning, after a reboot, after coming back
 * into range, or when the ceiling of items in flight has freed up.
 *
 * It does not duplicate the service: during recording it is the service that pushes, on every
 * third closed chunk. This worker exists for the moments when nobody is recording any more and
 * files are still on disk — that is to say exactly the "the phone was switched off all night"
 * scenario.
 *
 * **No network constraint**: the Data Layer is not the network, and a constraint that corresponds
 * to nothing simply keeps the worker from running. The only constraint is an energy one, and it is
 * checked here rather than declared, because `WorkManager` can only express "battery not low"
 * (15 %) where the rule is "charger **or** battery above 30 %".
 */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
        val charging = bm?.isCharging ?: false
        val store = SessionStore(ctx)
        val finalizeHex = inputData.getString(KEY_FINALIZE_SESSION)

        // The close is not held to the energy rule (revue lot refonte, constat 2B): it is one
        // small `putDataItem`, and while it waited for the battery a crashed night stayed OPEN on
        // both sides, the phone's included.
        if (finalizeHex != null) {
            // The close runs under its own unique work (see `uniqueWork`); the catch-up itself is
            // handed to the shared one rather than run here, so that the close does not run a
            // second catch-up of its own. That does not keep two catch-ups apart: `REPLACE`
            // cancels the coroutine of the one running, but its blocking loop has no suspension
            // point and runs on, so two catch-ups can push, apply acknowledgements and delete in
            // the same directories at once (revue lot 1b, constat 8). What protects the files
            // is `SessionCustody`'s lock, and only around sealing (`settle`), the one step that
            // rewrites a chunk. Pushes and deletions are not under it (see the push below).
            val outcome = finalizeCrashedSession(ctx, store, finalizeHex)
            enqueue(ctx)
            return@withContext finalizeResult(outcome)
        }

        // Every close decided and not yet announced is relaunched (revue lot 1c, constat 5), and
        // every OPEN night a newer one has left behind is closed (revue lot 1d: a new night used
        // to overwrite the marker of a crashed one, which then stayed OPEN on the phone for
        // good). Their own unique work is the only thing that retries them. KEEP: a close
        // already waiting or running is left as it is; a failed one waits out its backoff.
        val sweep: () -> Unit = {
            try {
                val now = System.currentTimeMillis()
                SessionCustody.sweep(
                    nights = store.nights,
                    dirExists = { store.sessionDir(it).exists() },
                    nowMs = now,
                    resumable = { BootReceiver.resumeAllowed(it, now, isCharging = charging) },
                ).forEach { enqueue(ctx, it) }
            } catch (e: Exception) {
                Log.w(TAG, "could not go over the night states", e)
            }
        }
        if (!mayTransfer(charging, pct, sweep)) {
            // Retry rather than fail: the catch-up is never urgent, and it will take place on the
            // morning charger in any case.
            return@withContext Result.retry()
        }

        // Listed **before** the marker is read. The service writes only into the directory of
        // the session the marker names, and writes the marker before it creates that directory;
        // so a directory in this list that is not the marker's has no writer, now or later, and
        // its unfinished chunks can be sealed.
        val dirs = store.chunksRoot.listFiles()?.filter { it.isDirectory } ?: emptyList()
        val activeHex = store.readMarker()?.sessionHex
        var storeLeft = false
        for (dir in dirs) {
            val hex = dir.name
            // The acknowledgement is re-read and applied **before** anything is pushed. Without
            // this, the worker only ever called `pushChunks`, which skips every index still in
            // the store: a file already acknowledged whose deletion had not gone through — an
            // `applyAck` cut short by a timeout, a kill of the service mid-loop — was never
            // visited again by any pass. "Sync now" then did nothing, `Preflight` counted the
            // file as pending every evening, and the directory was never released. A failure
            // here is logged and not retried: the push below is still worth doing, and the next
            // run re-reads anyway.
            try {
                DataLayerTransfer.readAck(ctx, hex)?.let { ack ->
                    DataLayerTransfer.applyAck(ctx, ack, dir)
                }
            } catch (e: Exception) {
                Log.w(TAG, "could not re-apply the ack of $hex", e)
            }
            // A chunk left without its end marker by a dead writer would otherwise never be
            // sent, never acknowledged and never deleted. See `UnfinishedChunks`; who may be
            // sealed is decided by `SessionCustody.settleOrphan`.
            try {
                SessionCustody.settleOrphan(
                    dir = dir,
                    readMarkerHex = { store.readMarker()?.sessionHex },
                    serviceRunning = { RecordingService.isRunning },
                )
            } catch (e: Exception) {
                Log.w(TAG, "could not settle the unfinished chunks of $hex", e)
            }
            val files = dir.listFiles { f: File -> f.name.endsWith(".pendulum") } ?: emptyArray()
            if (files.isEmpty()) {
                // Fully acknowledged session: the directory holds nothing but its sidecar any
                // more, so it is released. This is the quota purge, done as we go. Its state is
                // outside `chunks/` and stays.
                val released = releaseEmptied(dir, activeHex, SessionCustody.writerHex) { DataLayerTransfer.clearItems(ctx, it) }
                if (released == Release.STORE_LEFT) storeLeft = true
                continue
            }
            // Two catch-ups can run at once (see the close branch above): a push that loses its
            // file to the other one's deletion throws, and this worker answers `retry()`.
            try {
                DataLayerTransfer.pushChunks(ctx, hex, dir, urgentLast = true)
            } catch (e: Exception) {
                Log.w(TAG, "could not push $hex, will retry", e)
                return@withContext Result.retry()
            }
        }
        if (storeLeft) Result.retry() else Result.success()
    }

    /**
     * A session whose marker still exists while nothing is recording any more was not closed by a
     * stop condition: it was killed. It is therefore closed explicitly with `stopReason = CRASH` —
     * the phone must be able to tell "the night is not over" from "the watch is not answering any
     * more", and guessing is not an acceptable answer.
     */
    private fun finalizeCrashedSession(ctx: Context, store: SessionStore, hex: String): SessionCustody.CrashClose =
        // Decided under `SessionCustody`, against the resume: a resume that got there first
        // (the watchdog does not ask BootReceiver) has declared itself the writer, even before
        // `RecordingService.isRunning` is set; a resume that comes second finds the night
        // CLOSING and stops. The announcement to the phone is made after the lock is released,
        // from the CLOSING state kept on disk until it has gone through.
        SessionCustody.closeCrashed(
            hex = hex,
            dir = store.sessionDir(hex),
            nights = store.nights,
            put = { r -> announceClose(ctx, r) },
            stopped = stopFromInput(inputData),
        )

    companion object {
        private const val TAG = "PendulumSync"

        /** The CLOSED header of a CLOSING night, as its state fixed it. */
        fun announceClose(ctx: Context, r: NightRecord) {
            val close = requireNotNull(r.close) { "night ${r.marker.sessionHex} is CLOSING without a close" }
            DataLayerTransfer.closeSession(
                ctx = ctx,
                marker = r.marker,
                endWallMs = close.endWallMs,
                totalChunks = close.totalChunks,
                reason = close.reason,
            )
        }

        /** What [releaseEmptied] did with a night's directory. */
        internal enum class Release {
            /** Still open, or being written: left alone. */
            KEPT,
            RELEASED,

            /** Items left in the store: the directory stays, and the catch-up comes back. */
            STORE_LEFT,
        }

        /**
         * Releases the directory of a night whose chunks are all gone, once its items are gone from
         * the store too. The directory is what brings a later catch-up back to this night: deleted
         * while the store did not answer, it left items nothing would ever have cleared.
         *
         * @param clearItems `DataLayerTransfer.clearItems`; false when the store did not answer.
         */
        internal fun releaseEmptied(
            dir: File,
            activeHex: String?,
            writerHex: String?,
            clearItems: (String) -> Boolean,
        ): Release {
            val hex = dir.name
            if (hex == activeHex || hex == writerHex) return Release.KEPT
            if (!clearItems(hex)) return Release.STORE_LEFT
            dir.deleteRecursively()
            return Release.RELEASED
        }

        const val UNIQUE_NAME = "pendulum-transfer"

        /**
         * The sweep, then the energy rule: "charger **or** battery above 30 %" holds back the
         * transfer only (revue lot refonte-2, constat 2). The sweep only enqueues closes, each of
         * which is one small put; behind the rule, a crashed night stayed OPEN on both sides
         * until the battery came back.
         *
         * @return true when the transfer may go on.
         */
        internal fun mayTransfer(charging: Boolean, pct: Int, sweep: () -> Unit): Boolean {
            sweep()
            return charging || pct >= 30
        }
        const val KEY_FINALIZE_SESSION = "finalize_session"
        private const val KEY_STOP_TOTAL = "stop_total_chunks"
        private const val KEY_STOP_END = "stop_end_wall_ms"
        private const val KEY_STOP_REASON = "stop_reason"

        /**
         * The input of a close's work. [stopped] is the close a stop decided and could not write
         * (`SessionCustody.closeOnStop` → `Unwritten`): carried here because WorkManager keeps the
         * input on disk, so a close that runs in a new process — the service stopped, the empty
         * process killed — still announces the stop's reason, total and end, not CRASH (revue lot
         * refonte-2, constat 5). Under KEEP, a close already waiting for the same night keeps its
         * own input; none is enqueued for a night still being written.
         */
        internal fun finalizeInput(hex: String, stopped: NightClose? = null): Data =
            Data.Builder().apply {
                putString(KEY_FINALIZE_SESSION, hex)
                if (stopped != null) {
                    putInt(KEY_STOP_TOTAL, stopped.totalChunks)
                    putLong(KEY_STOP_END, stopped.endWallMs)
                    putString(KEY_STOP_REASON, stopped.reason.name)
                }
            }.build()

        /** The stop's close carried by [finalizeInput], null when there is none or it is unreadable. */
        internal fun stopFromInput(data: Data): NightClose? {
            val reason = data.getString(KEY_STOP_REASON)
                ?.let { name -> StopReason.entries.firstOrNull { it.name == name } }
                ?: return null
            val total = data.getInt(KEY_STOP_TOTAL, -1)
            val end = data.getLong(KEY_STOP_END, Long.MIN_VALUE)
            if (total < 0 || end == Long.MIN_VALUE) return null
            return NightClose(total, end, reason)
        }
        private const val FINALIZE_PREFIX = "pendulum-finalize-"

        /**
         * What the close's unique work answers WorkManager (revue lot 1, constat 5). A close that
         * failed — the seal or the announcement threw — is retried: answering `success()`
         * consumed the KEEP work, the session stayed OPEN on the phone and the marker on the
         * watch, the very loss the per-session work exists to prevent. The night is still OPEN
         * or CLOSING on disk, so the retry has everything it needs.
         *
         * A night found with a live writer is retried too (revue lot refonte, constat 2): the
         * writer usually closes it itself, and the retry then finds it closed and ends; but a
         * writer whose own close could not be written leaves it OPEN, and a work consumed here
         * was the only thing that would ever have closed it.
         */
        internal fun finalizeResult(outcome: SessionCustody.CrashClose): Result = when (outcome) {
            SessionCustody.CrashClose.FAILED, SessionCustody.CrashClose.WRITER_ALIVE -> Result.retry()
            SessionCustody.CrashClose.CLOSED, SessionCustody.CrashClose.NOTHING -> Result.success()
        }

        /** The unique work a request goes to, and what it does to the one already waiting. */
        internal fun uniqueWork(finalizeSessionHex: String?, carriesStop: Boolean = false): Pair<String, ExistingWorkPolicy> =
            if (finalizeSessionHex == null) {
                // REPLACE: a more recent catch-up carries as much as the one that was waiting,
                // and two simultaneous catch-ups make no sense.
                UNIQUE_NAME to ExistingWorkPolicy.REPLACE
            } else {
                // The close of a crashed session travels in the input data, and REPLACE drops
                // the input of the request it replaces. On the shared name, a reboot below 30 %
                // battery enqueued the close, the worker answered retry(), and the first
                // acknowledgement from the phone replaced it with a plain catch-up: the session
                // stayed OPEN on the phone until its watchdog called it STALE, with no
                // totalChunks and no stopReason. One unique work per session, and KEEP: a
                // second request for the same close adds nothing to the first.
                //
                // Except for a close that carries a stop's reason (revue finale, constat 8): a
                // catch-up's sweep can enqueue the same night's close, without it, between the
                // service letting go of the night and enqueuing its own; under KEEP the stop's was
                // dropped, and a process killed before the close ran announced CRASH. REPLACE puts
                // the stop's input in place of the one waiting. A close already running in this
                // process reads the stop `SessionCustody` holds; the replacement then finds the
                // night closed, or closes it with the stop's input.
                FINALIZE_PREFIX + finalizeSessionHex to
                    if (carriesStop) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            }

        /** @param stopped see [finalizeInput]; only with [finalizeSessionHex]. */
        fun enqueue(ctx: Context, finalizeSessionHex: String? = null, stopped: NightClose? = null) {
            val data = if (finalizeSessionHex == null) Data.EMPTY else finalizeInput(finalizeSessionHex, stopped)
            val (name, policy) = uniqueWork(finalizeSessionHex, carriesStop = stopped != null)
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                name,
                policy,
                OneTimeWorkRequestBuilder<SyncWorker>().setInputData(data).build(),
            )
        }
    }
}
