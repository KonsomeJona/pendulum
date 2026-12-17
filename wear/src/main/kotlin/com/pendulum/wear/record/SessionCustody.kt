package com.pendulum.wear.record

import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Who may touch a session directory from outside its writer, decided in one place.
 *
 * **The lock** (revue lot 1, constat 1). `RecordingService`, `SyncWorker` and `WatchdogWorker`
 * live in the same process. Two [UnfinishedChunks.settle] on the same directory — two catch-ups,
 * a catch-up and a crash close, a crash close and a resume — used to race on the same temporary
 * file name: one deleted or renamed the other's temporary, its own `rename` failed, and the
 * fallback deleted the chunk it was sealing. Up to five minutes of signal gone, and nothing
 * logged. A plain monitor and not a file lock: there is no second process to exclude.
 *
 * **The writer** (constat 2). `RecordingService.isRunning` is only set at the very end of a
 * start, after the resume has settled the directory and rewritten the marker. In that window
 * the crash close saw "nobody is recording", sealed in parallel, announced the session to the
 * phone as CRASH and cleared the marker — and the service went on recording into a session the
 * phone believed closed. [writerHex] is set **under the lock, in the same step** that rewrites
 * the marker, and the crash close decides under the same lock: one of the two wins, the other
 * sees it.
 */
object SessionCustody {

    private const val TAG = "PendulumCustody"

    private val lock = Any()

    private val writer = AtomicReference<String?>(null)

    /** The session a live `RecordingService` writes into; null when none. */
    val writerHex: String? get() = writer.get()

    fun <T> locked(block: () -> T): T = synchronized(lock) { block() }

    /** A new night: its marker is written and its writer declared in one step. */
    fun beginNew(marker: SessionMarker, begin: (SessionMarker) -> Unit) = locked {
        begin(marker)
        writer.set(marker.sessionHex)
    }

    /**
     * Every exit of the service: lets go of [hex], and only of [hex] (revue lot 1c, constat 1).
     *
     * **Without the lock** (revue lot 1b, constat 1): it must never wait behind a crash close.
     * Clearing the writer while someone holds the lock changes nothing they have decided: the
     * crash close already chose under the lock, and the resume and the new night set it
     * themselves.
     *
     * **Compare-and-clear**: an instance of the service that is being destroyed lets go of its
     * session later, on its own recording thread. By then the next instance may have declared
     * itself the writer of another night; an unconditional clear erased that, and the catch-up's
     * and the crash close's only sign of a live writer went with it.
     */
    fun detach(hex: String?) {
        if (hex == null) return
        while (true) {
            val current = writer.get()
            if (current != hex) return
            if (writer.compareAndSet(current, null)) return
        }
    }

    /**
     * A new night abandoned before it opened anything (revue lot 1c, constat 4): `onDestroy` came
     * in during its start. Its marker names a session the phone has never seen; left there, the
     * next boot resumed a recording the user never got, or announced a night of zero chunks as
     * CRASH. Cleared under the lock, and only if it is still this night's. A **resume** abandoned
     * the same way keeps its marker: that night exists, and the resume or the crash close takes
     * it.
     */
    fun abandonNew(hex: String, readMarker: () -> SessionMarker?, clearActive: () -> Unit) {
        locked { if (readMarker()?.sessionHex == hex) clearActive() }
        detach(hex)
    }

    /**
     * A crash close decided under the lock but not yet announced to the phone: the session's
     * marker as it was, the total sealed, and the end of the night, fixed when the close is
     * decided — not at each attempt, which gave two announcements of one night two different ends
     * (revue lot 1c, constat 8). Kept durably (`SessionStore` on the watch) from the
     * moment the marker is cleared until the phone has been told, so that a failed announcement
     * is retried from it and never reopens the door to a resume.
     */
    data class PendingClose(val marker: SessionMarker, val totalChunks: Int, val endWallMs: Long)

    interface PendingCloses {
        fun read(hex: String): PendingClose?
        fun write(p: PendingClose)
        fun remove(hex: String)

        /** The sessions that have a pending close on disk, readable or not. */
        fun hexes(): List<String>
    }

    data class Resumed(val marker: SessionMarker, val settled: UnfinishedChunks.Settled)

    /**
     * The resume's claim on [hex]: under the lock, the marker is re-read — a crash close that got
     * there first has cleared it, and the resume must then give up rather than resurrect a
     * session the phone was told is over (null) — then the directory is settled, the marker
     * rewritten and the writer declared, all before anyone else may look.
     *
     * A session with a [PendingClose] is never resumed either, even if its marker is still there
     * (the close failed between writing the pending close and clearing the marker): it is being
     * announced as CRASH.
     *
     * @param adapt what the resume changes in the marker (mode, rate), [SessionMarker.lastChunkIndex]
     *   excepted, which is decided here.
     */
    fun claimResume(
        hex: String,
        dir: File,
        readMarker: () -> SessionMarker?,
        closing: (hex: String) -> Boolean,
        begin: (SessionMarker) -> Unit,
        adapt: (SessionMarker) -> SessionMarker,
    ): Resumed? = locked {
        val m = readMarker()
        if (m == null || m.sessionHex != hex || closing(hex)) return@locked null
        val settled = UnfinishedChunks.settle(dir)
        // The highest chunk on disk, as the crash close counts it (revue lot 1, constat 6), and
        // not only the ones sealed here: a kill between the close of chunk N (end marker
        // written) and `onChunkClosed` leaves N complete and the marker at N - 1, and the total
        // announced at the end of the night was then one short.
        val current = adapt(m).copy(
            lastChunkIndex = maxOf(m.lastChunkIndex, ChunkStore.highestIndexOnDisk(dir)),
        )
        begin(current)
        writer.set(hex)
        Resumed(current, settled)
    }

    enum class CrashClose {
        /** No marker, or the marker names another session: nothing to close. */
        NOTHING,

        /** A service writes (or is resuming): the night is alive. */
        WRITER_ALIVE,
        CLOSED,

        /**
         * Sealing or announcing failed and the close must be retried: either nothing was decided
         * (the marker is still there) or the announcement failed (the [PendingClose] is).
         */
        FAILED,
    }

    /**
     * The close of a crashed session (revue lot 1b, constat 1).
     *
     * **Under the lock**, the decision and everything on disk: the marker is re-read, the writer
     * checked, the directory settled, the total counted, a [PendingClose] written and the marker
     * cleared. From that instant the session can no longer be resumed — no marker, and
     * [claimResume] refuses a session with a pending close — and a resume waiting on the lock
     * finds nothing and stops.
     *
     * **Outside the lock**, the announcement to the phone. It used to be made under the lock, and
     * `putDataItem` can wait on GMS for up to 60 s: for that long `onDestroy` (main thread, ANR)
     * and the start of a night (recording thread) waited behind it. A failed announcement leaves
     * the [PendingClose] in place and answers [CrashClose.FAILED]; the retry announces from it,
     * whether or not the marker is still there.
     */
    fun closeCrashed(
        hex: String,
        dir: File,
        readMarker: () -> SessionMarker?,
        serviceRunning: () -> Boolean,
        pending: PendingCloses,
        close: (marker: SessionMarker, totalChunks: Int, endWallMs: Long) -> Unit,
        clearActive: () -> Unit,
        nowMs: () -> Long = System::currentTimeMillis,
    ): CrashClose {
        var early: CrashClose? = null
        val toAnnounce: PendingClose? = try {
            locked {
                pending.read(hex)?.let { already ->
                    // A previous attempt decided and sealed; only the announcement is left. Its
                    // marker is cleared again in case that is what failed.
                    if (readMarker()?.sessionHex == hex) clearActive()
                    return@locked already
                }
                val m = readMarker()
                if (m == null || m.sessionHex != hex) {
                    early = CrashClose.NOTHING
                    return@locked null
                }
                if (writerHex != null || serviceRunning()) {
                    early = CrashClose.WRITER_ALIVE
                    return@locked null
                }
                // The chunk being written at the crash is sealed before the total is announced,
                // and counted in it: `lastChunkIndex` only covers the chunks closed before the crash.
                UnfinishedChunks.settle(dir)
                val last = maxOf(m.lastChunkIndex, ChunkStore.highestIndexOnDisk(dir))
                PendingClose(m, last + 1, nowMs()).also {
                    pending.write(it)
                    clearActive()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not close session $hex", e)
            return CrashClose.FAILED
        }
        if (toAnnounce == null) return early ?: CrashClose.NOTHING
        // An erasure from the phone between the decision and here takes the pending close with
        // it (`DataLayerTransfer.disownSessions`, under the same lock): the night is then not
        // announced, or the phone would recreate the row it has just erased (revue lot 1c,
        // constat 2). The window left is this check to `putDataItem`; see the report.
        val stillPending = try {
            locked { pending.read(hex) != null }
        } catch (e: Exception) {
            Log.w(TAG, "could not re-read the pending close of $hex", e)
            return CrashClose.FAILED
        }
        if (!stillPending) return CrashClose.NOTHING
        return try {
            close(toAnnounce.marker, toAnnounce.totalChunks, toAnnounce.endWallMs)
            pending.remove(hex)
            CrashClose.CLOSED
        } catch (e: Exception) {
            Log.w(TAG, "could not announce the close of session $hex, will retry", e)
            CrashClose.FAILED
        }
    }

    /**
     * The catch-up's seal of [dir], decided under the lock: a directory is settled only when no
     * writer can be attached to it (revue lot 1, constat 3).
     *
     * "Not the marker's session" used to be enough. But `readMarker()` answers null on any
     * failure — an I/O error, or the instant inside `SessionStore.writeAtomically`'s fallback
     * between `delete` and `rename` — and a null marker then made **every** directory fair game,
     * the one being written included: an end marker in the middle of the live chunk, the reader
     * stopping there, the phone acknowledging, the watch deleting while the writer kept
     * appending. So when a writer is alive and the marker cannot name its session, nothing is
     * sealed at all; the next catch-up will.
     *
     * @return what was settled, or null when the directory was left alone.
     */
    fun settleOrphan(
        dir: File,
        readMarkerHex: () -> String?,
        serviceRunning: () -> Boolean,
    ): UnfinishedChunks.Settled? = locked {
        val markerHex = readMarkerHex()
        val writer = writerHex
        if (markerHex == null && (writer != null || serviceRunning())) return@locked null
        if (dir.name == markerHex || dir.name == writer) return@locked null
        UnfinishedChunks.settle(dir)
    }
}
