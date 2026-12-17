package com.pendulum.wear.record

import com.pendulum.format.ChunkHeader
import com.pendulum.format.ChunkWriter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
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

    /** A chunk with four blocks and no end marker: what a live writer has on disk. */
    private fun chunkBeingWritten(d: File, idx: Int = 0, finish: Boolean = false): File {
        val n = 128
        val out = ByteArrayOutputStream()
        val w = ChunkWriter(
            out,
            ChunkHeader(
                sessionUuid = ByteArray(16), chunkIndex = idx, nominalRateHz = 50,
                startWallMs = 1_700_000_000_000L, startElapsedRealtimeNs = 0L, firstEventTimestampNs = 0L,
                sensorResolution = 0.0023956f, sensorMaxRange = 78.4532f, fifoMaxEventCount = 3000,
                modeFlags = 0, tzOffsetMin = 0,
            ),
        )
        repeat(4) { k ->
            val t0 = k * 3_000_000_000L
            w.writeBlock(FloatArray(n), FloatArray(n), FloatArray(n), n, t0, t0 + (n - 1) * 20_000_000L, 0)
        }
        if (finish) w.finish()
        return File(d.apply { mkdirs() }, "%05d.pendulum".format(idx)).apply { writeBytes(out.toByteArray()) }
    }

    @Test
    @DisplayName("marker unreadable while the service runs: the catch-up seals no directory at all (revue lot 1, constat 3)")
    fun `unreadable marker with a live writer`() {
        val live = chunkBeingWritten(File(dir, "bb"))
        val before = live.readBytes()

        val settled = SessionCustody.settleOrphan(
            File(dir, "bb"),
            readMarkerHex = { null },
            serviceRunning = { true },
        )

        assertThat(settled).isNull()
        assertThat(live.readBytes()).isEqualTo(before)
    }

    @Test
    @DisplayName("the catch-up still seals a dead session's directory, never the marker's or the writer's (revue lot 1, constat 3)")
    fun `orphans only`() {
        val dead = chunkBeingWritten(File(dir, "cc"))
        val active = chunkBeingWritten(File(dir, "aa"))
        val activeBytes = active.readBytes()

        assertThat(SessionCustody.settleOrphan(File(dir, "aa"), { "aa" }, { true })).isNull()
        assertThat(active.readBytes()).isEqualTo(activeBytes)
        assertThat(SessionCustody.settleOrphan(File(dir, "cc"), { "aa" }, { true })!!.sealed).containsExactly(0)
        assertThat(dead.length()).isLessThan(activeBytes.size.toLong() + 64)
        // No service, no marker: the morning catch-up seals everything left.
        assertThat(SessionCustody.settleOrphan(File(dir, "aa"), { null }, { false })!!.sealed).containsExactly(0)
    }

    @Test
    @DisplayName("a resume counts the highest chunk on disk, not only the ones it sealed (revue lot 1, constat 6)")
    fun `resume counts what is on disk`() {
        // Killed between the close of chunk 3 (end marker written) and `onChunkClosed`: chunk 3
        // is complete, the marker still says 2.
        val d = File(dir, "aa")
        for (i in 0..3) chunkBeingWritten(d, idx = i, finish = true)
        val marker = Marker(crashed)

        val resumed = SessionCustody.claimResume("aa", d, marker::read, marker::begin) { it }

        assertThat(resumed!!.settled.sealed).isEmpty()
        assertThat(resumed.marker.lastChunkIndex).isEqualTo(3)
        assertThat(marker.m!!.lastChunkIndex).isEqualTo(3)
    }
}
