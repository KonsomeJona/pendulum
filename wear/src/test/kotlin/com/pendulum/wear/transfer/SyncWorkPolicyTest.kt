package com.pendulum.wear.transfer

import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker.Result
import com.pendulum.wear.record.SessionCustody
import com.pendulum.wear.record.SessionMarker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The close of a crashed session must survive the catch-ups enqueued after it (A5).
 *
 * Every request went to one unique work, `pendulum-transfer`, with `REPLACE`. The close of a
 * crashed session travels in the request's input data: a reboot below 30 % battery enqueues it,
 * the worker answers `retry()`, and the first acknowledgement from the phone enqueues a plain
 * catch-up that replaces it — input data included. The session then stays OPEN on the phone
 * until its watchdog calls it STALE, without `totalChunks` and without `stopReason`.
 */
class SyncWorkPolicyTest {

    @Test
    @DisplayName("a catch-up never lands on the unique work that carries a close")
    fun `the close has its own unique work`() {
        val (catchUp, _) = SyncWorker.uniqueWork(null)
        val (close, _) = SyncWorker.uniqueWork("0123abcd")
        assertThat(close).isNotEqualTo(catchUp)
    }

    @Test
    @DisplayName("a second request to close the same session does not drop the first")
    fun `the close is kept`() {
        assertThat(SyncWorker.uniqueWork("0123abcd").second).isEqualTo(ExistingWorkPolicy.KEEP)
        // Two crashed sessions are two closes, never one replacing the other.
        assertThat(SyncWorker.uniqueWork("0123abcd").first)
            .isNotEqualTo(SyncWorker.uniqueWork("4567ef01").first)
    }

    @Test
    @DisplayName("the plain catch-up keeps replacing the one waiting")
    fun `the catch-up still replaces`() {
        assertThat(SyncWorker.uniqueWork(null))
            .isEqualTo(SyncWorker.UNIQUE_NAME to ExistingWorkPolicy.REPLACE)
    }

    @TempDir
    lateinit var dir: File

    private val pending = object : SessionCustody.PendingCloses {
        val map = HashMap<String, SessionCustody.PendingClose>()
        override fun read(hex: String) = map[hex]
        override fun write(p: SessionCustody.PendingClose) { map[p.marker.sessionHex] = p }
        override fun remove(hex: String) { map.remove(hex) }
        override fun hexes() = map.keys.toList()
    }

    @Test
    @DisplayName("a close that throws is retried, not consumed (revue lot 1, constat 5)")
    fun `a failed close is retried`() {
        var marker: SessionMarker? = SessionMarker("aa", 1_000L, 2_000L, 2, 0, 50, "UTC", 600)
        val outcome = SessionCustody.closeCrashed(
            hex = "aa",
            dir = dir,
            readMarker = { marker },
            serviceRunning = { false },
            pending = pending,
            close = { _, _, _ -> throw IllegalStateException("Data Layer timeout") },
            clearActive = { marker = null },
        )

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.FAILED)
        // The pending close stays, so the retry has something to announce (revue lot 1b,
        // constat 1: the marker itself is cleared before the announcement).
        assertThat(pending.map.keys).containsExactly("aa")
        assertThat(SyncWorker.finalizeResult(outcome).javaClass).isEqualTo(Result.retry().javaClass)
    }

    @Test
    @DisplayName("a close done, not needed, or left to a live writer ends the work (revue lot 1, constat 5)")
    fun `the other outcomes end the work`() {
        for (o in listOf(
            SessionCustody.CrashClose.CLOSED,
            SessionCustody.CrashClose.NOTHING,
            SessionCustody.CrashClose.WRITER_ALIVE,
        )) {
            assertThat(SyncWorker.finalizeResult(o).javaClass).`as`(o.name).isEqualTo(Result.success().javaClass)
        }
    }
}
