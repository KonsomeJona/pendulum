package com.pendulum.wear.transfer

import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker.Result
import com.pendulum.wear.record.MemoryNights
import com.pendulum.wear.record.NightState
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
    @DisplayName("a close that carries a stop's reason replaces a close without one waiting for the same night (revue finale, constat 8)")
    fun `the stop's close replaces`() {
        assertThat(SyncWorker.uniqueWork("0123abcd", carriesStop = true))
            .isEqualTo(SyncWorker.uniqueWork("0123abcd").first to ExistingWorkPolicy.REPLACE)
        assertThat(SyncWorker.uniqueWork("0123abcd", carriesStop = false).second).isEqualTo(ExistingWorkPolicy.KEEP)
    }

    @Test
    @DisplayName("the plain catch-up keeps replacing the one waiting")
    fun `the catch-up still replaces`() {
        assertThat(SyncWorker.uniqueWork(null))
            .isEqualTo(SyncWorker.UNIQUE_NAME to ExistingWorkPolicy.REPLACE)
    }

    @TempDir
    lateinit var dir: File

    private val nights = MemoryNights()

    @Test
    @DisplayName("a close that throws is retried, not consumed (revue lot 1, constat 5)")
    fun `a failed close is retried`() {
        nights.open(SessionMarker("aa", 1_000L, 2_000L, 2, 0, 50, "UTC", 600))
        val outcome = SessionCustody.closeCrashed(
            hex = "aa",
            dir = dir,
            nights = nights,
            put = { throw IllegalStateException("Data Layer timeout") },
        )

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.FAILED)
        // The night stays CLOSING, so the retry has something to announce (revue lot 1b,
        // constat 1: it can no longer be resumed either).
        assertThat(nights.state("aa")).isEqualTo(NightState.CLOSING)
        assertThat(SyncWorker.finalizeResult(outcome).javaClass).isEqualTo(Result.retry().javaClass)
    }

    @Test
    @DisplayName("a close done or not needed ends the work (revue lot 1, constat 5)")
    fun `the other outcomes end the work`() {
        for (o in listOf(
            SessionCustody.CrashClose.CLOSED,
            SessionCustody.CrashClose.NOTHING,
        )) {
            assertThat(SyncWorker.finalizeResult(o).javaClass).`as`(o.name).isEqualTo(Result.success().javaClass)
        }
    }

    @Test
    @DisplayName("a close that found a live writer is retried, not consumed: the writer may stop without closing (revue lot refonte, constat 2)")
    fun `a live writer does not consume the close`() {
        assertThat(SyncWorker.finalizeResult(SessionCustody.CrashClose.WRITER_ALIVE).javaClass)
            .isEqualTo(Result.retry().javaClass)
    }
}
