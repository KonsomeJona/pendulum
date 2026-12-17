package com.pendulum.wear.record

/**
 * The one lock of the process around everything that rewrites a session directory from outside
 * its writer (revue lot 1, constat 1).
 *
 * `RecordingService`, `SyncWorker` and `WatchdogWorker` live in the same process. Two
 * [UnfinishedChunks.settle] on the same directory — two catch-ups, a catch-up and a crash close,
 * a crash close and a resume — used to race on the same temporary file name: one deleted or
 * renamed the other's temporary, its own `rename` failed, and the fallback deleted the chunk it
 * was sealing. Up to five minutes of signal gone, and nothing logged.
 *
 * A plain monitor and not a file lock: there is no second process to exclude.
 */
object SessionCustody {

    private val lock = Any()

    fun <T> locked(block: () -> T): T = synchronized(lock) { block() }
}
