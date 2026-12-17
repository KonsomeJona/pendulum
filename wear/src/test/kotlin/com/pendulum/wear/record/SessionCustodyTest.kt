package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The resume and the crash close exclude each other (revue lot 1, constat 2): never a session
 * announced CRASH to the phone and then recorded into again.
 */
class SessionCustodyTest {

    @TempDir
    lateinit var dir: File

    /** `active_session.json`, in memory. */
    private class Marker(@Volatile var m: SessionMarker?) {
        fun read() = m
        fun begin(x: SessionMarker) { m = x }
        fun clear() { m = null }
    }

    private val crashed = SessionMarker(
        sessionHex = "aa",
        startWallMs = 1_000L,
        plannedStopWallMs = 2_000L,
        lastChunkIndex = 2,
        modeFlags = 0,
        nominalRateHz = 50,
        zoneId = "UTC",
        stopAtLocalMinutes = 600,
    )

    @AfterEach
    fun noWriterLeft() = SessionCustody.detach()

    @Test
    @DisplayName("once the resume has claimed the session, the crash close leaves it alone, before isRunning is set")
    fun `resume first`() {
        val marker = Marker(crashed)
        val resumed = SessionCustody.claimResume("aa", dir, marker::read, marker::begin) { it }
        assertThat(resumed).isNotNull

        var announced = false
        // `RecordingService.isRunning` is still false here: it is only set at the end of the start.
        val outcome = SessionCustody.closeCrashed(
            "aa", dir, marker::read, serviceRunning = { false },
            close = { _, _ -> announced = true }, clearActive = marker::clear,
        )

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.WRITER_ALIVE)
        assertThat(announced).isFalse()
        assertThat(marker.m).isNotNull
    }

    @Test
    @DisplayName("a crash close under way makes the resume wait, then give up instead of resurrecting the session")
    fun `close first`() {
        val marker = Marker(crashed)
        val announcing = CountDownLatch(1)
        val release = CountDownLatch(1)
        var outcome: SessionCustody.CrashClose? = null
        val closer = thread {
            outcome = SessionCustody.closeCrashed(
                "aa", dir, marker::read, serviceRunning = { false },
                close = { _, _ ->
                    announcing.countDown()
                    release.await(5, TimeUnit.SECONDS)
                },
                clearActive = marker::clear,
            )
        }
        assertThat(announcing.await(5, TimeUnit.SECONDS)).isTrue()

        var resumed: SessionCustody.Resumed? = null
        val resumeDone = CountDownLatch(1)
        val resumer = thread {
            resumed = SessionCustody.claimResume("aa", dir, marker::read, marker::begin) { it }
            resumeDone.countDown()
        }
        try {
            // While the close is announcing CRASH to the phone, the resume does not get through.
            assertThat(resumeDone.await(300, TimeUnit.MILLISECONDS)).isFalse()
        } finally {
            release.countDown()
            closer.join()
            resumer.join()
        }

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(resumed).isNull()
        assertThat(marker.m).isNull()
    }
}
