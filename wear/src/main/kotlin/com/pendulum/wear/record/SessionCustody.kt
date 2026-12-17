package com.pendulum.wear.record

import android.util.Log
import java.io.File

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

    /** The session a live `RecordingService` writes into; null when none. */
    @Volatile
    var writerHex: String? = null
        private set

    fun <T> locked(block: () -> T): T = synchronized(lock) { block() }

    /** A new night: its marker is written and its writer declared in one step. */
    fun beginNew(marker: SessionMarker, begin: (SessionMarker) -> Unit) = locked {
        begin(marker)
        writerHex = marker.sessionHex
    }

    /** Every exit of the service. */
    fun detach() {
        locked { writerHex = null }
    }

    data class Resumed(val marker: SessionMarker, val settled: UnfinishedChunks.Settled)

    /**
     * The resume's claim on [hex]: under the lock, the marker is re-read — a crash close that got
     * there first has cleared it, and the resume must then give up rather than resurrect a
     * session the phone was told is over (null) — then the directory is settled, the marker
     * rewritten and the writer declared, all before anyone else may look.
     *
     * @param adapt what the resume changes in the marker (mode, rate), [SessionMarker.lastChunkIndex]
     *   excepted, which is decided here.
     */
    fun claimResume(
        hex: String,
        dir: File,
        readMarker: () -> SessionMarker?,
        begin: (SessionMarker) -> Unit,
        adapt: (SessionMarker) -> SessionMarker,
    ): Resumed? = locked {
        val m = readMarker()
        if (m == null || m.sessionHex != hex) return@locked null
        val settled = UnfinishedChunks.settle(dir)
        // The highest chunk on disk, as the crash close counts it (revue lot 1, constat 6), and
        // not only the ones sealed here: a kill between the close of chunk N (end marker
        // written) and `onChunkClosed` leaves N complete and the marker at N - 1, and the total
        // announced at the end of the night was then one short.
        val current = adapt(m).copy(
            lastChunkIndex = maxOf(m.lastChunkIndex, ChunkStore.highestIndexOnDisk(dir)),
        )
        begin(current)
        writerHex = hex
        Resumed(current, settled)
    }

    enum class CrashClose {
        /** No marker, or the marker names another session: nothing to close. */
        NOTHING,

        /** A service writes (or is resuming): the night is alive. */
        WRITER_ALIVE,
        CLOSED,

        /** Sealing or announcing failed; the marker is still there, the close must be retried. */
        FAILED,
    }

    /**
     * The close of a crashed session, decided and done under the lock: settle, announce
     * `CRASH` with the total, clear the marker. A resume waiting on the lock then finds no
     * marker and stops.
     */
    fun closeCrashed(
        hex: String,
        dir: File,
        readMarker: () -> SessionMarker?,
        serviceRunning: () -> Boolean,
        close: (marker: SessionMarker, totalChunks: Int) -> Unit,
        clearActive: () -> Unit,
    ): CrashClose = locked {
        val m = readMarker()
        if (m == null || m.sessionHex != hex) return@locked CrashClose.NOTHING
        if (writerHex != null || serviceRunning()) return@locked CrashClose.WRITER_ALIVE
        try {
            // The chunk being written at the crash is sealed before the total is announced, and
            // counted in it: `lastChunkIndex` only covers the chunks closed before the crash.
            UnfinishedChunks.settle(dir)
            val last = maxOf(m.lastChunkIndex, ChunkStore.highestIndexOnDisk(dir))
            close(m, last + 1)
            clearActive()
            CrashClose.CLOSED
        } catch (e: Exception) {
            Log.w(TAG, "could not close session $hex", e)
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
