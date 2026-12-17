package com.pendulum.wear.transfer

import androidx.work.Data
import com.pendulum.format.wire.StopReason
import com.pendulum.wear.record.MemoryNights
import com.pendulum.wear.record.NightClose
import com.pendulum.wear.record.SessionCustody
import com.pendulum.wear.record.SessionMarker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * A stop whose close the disk refused (revue lot refonte-2, constat 5): its reason travels in the
 * close's work, which WorkManager keeps on disk, so a close that runs in a new process still says
 * USER and not CRASH.
 */
class StopReasonKeptTest {

    @TempDir
    lateinit var dir: File

    @AfterEach
    fun clean() = SessionCustody.forgetStops()

    @Test
    @DisplayName("the stop's close survives in the work's input")
    fun `in the input`() {
        val data = SyncWorker.finalizeInput("aa", NightClose(4, 3_000L, StopReason.USER))

        assertThat(data.getString(SyncWorker.KEY_FINALIZE_SESSION)).isEqualTo("aa")
        assertThat(SyncWorker.stopFromInput(data)).isEqualTo(NightClose(4, 3_000L, StopReason.USER))
        assertThat(SyncWorker.stopFromInput(SyncWorker.finalizeInput("bb"))).isNull()
        assertThat(SyncWorker.stopFromInput(Data.EMPTY)).isNull()
    }

    @Test
    @DisplayName("a new process, nothing in memory: the close says what the stop decided")
    fun `a new process`() {
        val nights = MemoryNights().open(
            SessionMarker("aa", 1_000L, 2_000L, 2, 0, 50, "UTC", 600),
        )

        val outcome = SessionCustody.closeCrashed(
            "aa", dir, nights, put = {}, nowMs = { 5_000L }, stopped = NightClose(4, 3_000L, StopReason.USER),
        )

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(nights.map["aa"]!!.close).isEqualTo(NightClose(4, 3_000L, StopReason.USER))
    }
}
