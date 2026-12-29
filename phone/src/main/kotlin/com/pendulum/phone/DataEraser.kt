package com.pendulum.phone

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.WorkManager
import com.pendulum.phone.data.PendulumPreferences
import com.pendulum.phone.data.WatchCommands
import com.pendulum.phone.db.PendulumDatabase
import com.pendulum.phone.db.eraseEverything
import com.pendulum.phone.ingest.ChunkStore
import com.pendulum.phone.ingest.ErasureGuard
import com.pendulum.phone.notify.Notifications
import com.pendulum.phone.work.AnalysisRunner
import com.pendulum.phone.work.WorkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The total deletion.
 *
 * What is erased, and the order, which is not a matter of indifference:
 *
 * 1. **the scheduled work** — otherwise a `SleepFetchWorker` already queued would recreate an
 *    `hc_snapshot` row a few minutes after the erasure, and the user would watch a night they
 *    have just deleted reappear; and a `ContextPublicationWorker` still waiting would put the
 *    evening's context item back into the store right after step 2 removed it;
 * 2. **the Data Layer** — the erase order for the watch, then every item either device wrote:
 *    acknowledgements, sealed contexts, sessions, chunks, previews. This step used not to exist,
 *    and what it leaves out comes back — see `WirePaths.ERASE` for the three ways it did: chunks
 *    stuck in flight on the watch for good, a night being recorded that reappeared at its close,
 *    and erased chunks written back to `filesDir` by an ingestion that no longer had a row to
 *    attach them to. It runs **before** the local erasure: if the sequence is cut between the
 *    two, the phone still holds data the user can erase again, whereas the other order would
 *    leave a watch pushing erased nights back into an empty database. And it never blocks the
 *    local erasure: a watch that cannot be told is a watch that cannot be told, not a reason to
 *    keep the user's data;
 * 3. **the chunk files** — this is the bulk of it, ~8.7 MB of raw signal per night. Forgetting
 *    them is the classic mistake: the database is empty, the screen is empty, and eight hours of
 *    accelerometry per night are still asleep in `filesDir`;
 * 4. **the database**, with the append-only triggers temporarily removed, then `VACUUM` —
 *    without it the freed pages stay readable inside the database file and "erase everything"
 *    leaves the content recoverable.
 *
 * Files before database, and not the reverse: an interruption between the two leaves a database
 * pointing at files that are gone, a state that is detectable and repairable. The reverse order
 * would leave orphaned files whose existence nothing knows about any more — that is, health data
 * the user believes they have erased.
 */
object DataEraser {

    /**
     * A watch that could not be reached — the order not put, or a deletion failed — is logged and
     * nothing more: the phone's own data is gone either way, and what may remain is on the watch,
     * from where it may come back.
     */
    suspend fun eraseEverything(context: Context) {
        val erasedBeforeMs = System.currentTimeMillis()
        val elapsedAtMs = SystemClock.elapsedRealtime()
        // Remembered first: a header of an erased night that is already on its way is refused
        // from this instant, whatever the watch manages to do (`ErasureGuard`). With the nights
        // held now, rows and chunk directories alike, so that they are refused by identifier and
        // not only by a comparison of two clocks.
        val held = runCatching { PendulumDatabase.get(context).nightDao().allHexOldestFirst() }
            .onFailure { Log.w(TAG, "nights not listed before the erasure; the instant alone guards", it) }
            .getOrDefault(emptyList())
        val hexes = (held + ChunkStore(context).listSessions()).toSet()
        val watchTold = ErasureOrder.execute(
            remember = {
                ErasureGuard.remember(context, erasedBeforeMs, hexes, elapsedAtMs, ErasureGuard.bootCount(context))
            },
            // Waited for: the cancellation is itself a queued operation, and it used to be sent
            // without knowing whether it had taken place.
            cancelWork = { withContext(Dispatchers.IO) { WorkManager.getInstance(context).cancelAllWork().result.get() } },
            cancelNotifications = { Notifications.cancelMorning(context) },
            markErased = { PendulumPreferences(context).markErased(System.currentTimeMillis()) },
            // The same nights to the watch: it disowns them by identifier as the phone refuses
            // them, whatever the two clocks say (revue lot refonte-2, constat 3).
            disownWatch = { WatchCommands.disown(context, erasedBeforeMs, hexes) },
            deleteFiles = { ChunkStore(context).deleteAll() },
            eraseDatabase = { PendulumDatabase.get(context).eraseEverything() },
            // `cancelWork` takes **all** the work, and that is intended: a `SleepFetchWorker`
            // already queued would recreate a row a few minutes after the erasure. The watchdog,
            // on the other hand, recreates nothing — it observes that no session is open — and
            // without it the application stays unsupervised until the next start.
            ensureWatchdog = { WorkScheduler.ensureWatchdog(context) },
        )
        if (!watchTold) Log.w(TAG, "erased locally; the watch was not told")
    }

    /** The space occupied, so that the deletion screen can announce what it is about to destroy. */
    fun bytesOnDisk(context: Context): Long {
        val chunks = ChunkStore(context).totalBytes()
        val db = context.getDatabasePath(PendulumDatabase.NAME)
        val dbBytes = if (db.exists()) db.length() else 0L
        return chunks + dbBytes
    }

    private const val TAG = "PendulumEraser"
}

/**
 * The sequence of the erasure, isolated from WorkManager, from the notification manager, from
 * the Data Layer, from the disk and from the database, so that its decisions can be exercised on
 * the JVM — the way `SealingOrder` isolates the sealing:
 *
 *  1. **the watch is told before anything local is erased**, and it is told while the phone still
 *     holds the data, so an interrupted sequence leaves something to erase again rather than a
 *     watch pushing back what is gone;
 *  2. **the morning notification is withdrawn and the erasure is dated** while the phone still
 *     holds the data. Withdrawn, because tapping it would open a night that no longer exists.
 *     Dated, because the watch can re-put a closure item it still holds: the row comes back with
 *     no stored state, which is how `MorningNotice.decide` tells a first closure from a repeat,
 *     and the erased night would be announced a second time;
 *  3. **a watch that cannot be told does not stop the local erasure.** The disown step is the one
 *     with a remote party in it; it reports, it does not veto. It reports with `false`, never by
 *     raising: `WatchCommands.disown` catches, and the sequence relies on that rather than guard
 *     it a second time.
 *  4. **once begun, it goes to its end.** The caller is a screen, and leaving it cancels the
 *     caller: between two steps, that left nights refused for good, the watch told and its
 *     notification gone, with the data still on the phone. The first step already cannot be taken
 *     back, so nothing here can be cancelled;
 *  5. **files and database go together, with no analysis in flight.** A cancelled analysis still runs
 *     its computation to the end and may be writing its results: the erasure waits for it. The
 *     next one finds neither, whereas between the two it found a night without its files.
 *     An analysis takes the same lock before it opens the database, and nothing in the erasure of
 *     either asks for it again, so neither waits for the other in a circle.
 */
object ErasureOrder {

    /** @return what [disownWatch] returned: whether the watch side was reached. */
    suspend fun execute(
        remember: suspend () -> Unit = {},
        cancelWork: suspend () -> Unit,
        cancelNotifications: suspend () -> Unit,
        markErased: suspend () -> Unit,
        disownWatch: suspend () -> Boolean,
        deleteFiles: suspend () -> Unit,
        eraseDatabase: suspend () -> Unit,
        ensureWatchdog: suspend () -> Unit = {},
    ): Boolean = withContext(NonCancellable) {
        remember()
        cancelWork()
        cancelNotifications()
        markErased()
        val watchTold = disownWatch()
        AnalysisRunner.whenIdle {
            deleteFiles()
            eraseDatabase()
        }
        ensureWatchdog()
        watchTold
    }
}
