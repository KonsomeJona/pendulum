package com.pendulum.wear.record

import com.pendulum.format.ChunkHeader
import com.pendulum.format.ChunkWriter
import com.pendulum.format.wire.StopReason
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
 * The night states and who moves them (refonte, décision 4). The resume and the crash close
 * exclude each other (revue lot 1, constat 2): never a night announced CRASH to the phone and then
 * recorded into again; and since the refonte, each night keeps its own state, the writer is an
 * instance and not a night, and an erased night stays erased.
 */
class SessionCustodyTest {

    @TempDir
    lateinit var dir: File

    private val nights = MemoryNights()

    /** Two instances of `RecordingService`. */
    private val instanceA = Any()
    private val instanceB = Any()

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

    private val announced = ArrayList<Pair<String, Int>>()
    private val record: (NightRecord) -> Unit = { announced += it.marker.sessionHex to it.close!!.totalChunks }

    @AfterEach
    fun noWriterLeft() {
        SessionCustody.detach(SessionCustody.writerHex, instanceA)
        SessionCustody.detach(SessionCustody.writerHex, instanceB)
        SessionCustody.forgetStops()
    }

    private fun resume(hex: String, token: Any, giveUp: Boolean = false) =
        SessionCustody.claimResume(hex, token, dir, nights, giveUp = { giveUp }) { it }

    @Test
    @DisplayName("once the resume has claimed the session, the crash close leaves it alone, before isRunning is set")
    fun `resume first`() {
        nights.open(crashed)
        assertThat(resume("aa", instanceA)).isNotNull

        // `RecordingService.isRunning` is still false here: it is only set at the end of the start.
        val outcome = SessionCustody.closeCrashed("aa", dir, nights, put = record)

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.WRITER_ALIVE)
        assertThat(announced).isEmpty()
        assertThat(nights.state("aa")).isEqualTo(NightState.OPEN)
    }

    @Test
    @DisplayName("a crash close under way: the resume does not wait for the announcement, it gives up at once (revue lot 1b, constat 1)")
    fun `close first`() {
        nights.open(crashed)
        val announcing = CountDownLatch(1)
        val release = CountDownLatch(1)
        var outcome: SessionCustody.CrashClose? = null
        var announcedTotal = -1
        val closer = thread {
            outcome = SessionCustody.closeCrashed(
                "aa", dir, nights,
                put = { r ->
                    announcedTotal = r.close!!.totalChunks
                    announcing.countDown()
                    release.await(10, TimeUnit.SECONDS)
                },
            )
        }
        try {
            assertThat(announcing.await(5, TimeUnit.SECONDS)).isTrue()
            // Decided before the announcement: the night is CLOSING, its close on record.
            assertThat(nights.state("aa")).isEqualTo(NightState.CLOSING)

            var resumed: SessionCustody.Resumed? = SessionCustody.Resumed(crashed, UnfinishedChunks.Settled(emptyList(), emptyList()))
            val resumeDone = CountDownLatch(1)
            thread {
                resumed = resume("aa", instanceA)
                resumeDone.countDown()
            }
            assertThat(resumeDone.await(500, TimeUnit.MILLISECONDS)).`as`("resume while announcing").isTrue()
            assertThat(resumed).isNull()
        } finally {
            release.countDown()
            closer.join()
        }

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(announcedTotal).isEqualTo(3)
        assertThat(nights.state("aa")).isEqualTo(NightState.CLOSED)
    }

    @Test
    @DisplayName("a failed announcement is retried from the CLOSING state, and the night is never resumed meanwhile (revue lot 1b, constat 1)")
    fun `failed announcement`() {
        nights.open(crashed)
        val first = SessionCustody.closeCrashed(
            "aa", dir, nights, put = { throw IllegalStateException("Data Layer timeout") },
        )
        assertThat(first).isEqualTo(SessionCustody.CrashClose.FAILED)
        assertThat(nights.state("aa")).isEqualTo(NightState.CLOSING)
        assertThat(nights.map["aa"]!!.close).isEqualTo(NightClose(3, nights.map["aa"]!!.close!!.endWallMs, StopReason.CRASH))

        assertThat(resume("aa", instanceA)).isNull()

        val retry = SessionCustody.closeCrashed("aa", dir, nights, put = record)
        assertThat(retry).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(announced).containsExactly("aa" to 3)
        assertThat(nights.state("aa")).isEqualTo(NightState.CLOSED)

        // A third attempt (a work relaunched late) announces nothing more.
        assertThat(SessionCustody.closeCrashed("aa", dir, nights, put = record)).isEqualTo(SessionCustody.CrashClose.NOTHING)
        assertThat(announced).hasSize(1)
    }

    @Test
    @DisplayName("while a crash close announces to the phone, detach and a new night do not wait for it (revue lot 1b, constat 1)")
    fun `the announcement is made outside the lock`() {
        nights.open(crashed)
        val announcing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closer = thread {
            SessionCustody.closeCrashed(
                "aa", dir, nights,
                put = {
                    // `putDataItem` waiting on GMS: up to 60 s on a watch.
                    announcing.countDown()
                    release.await(10, TimeUnit.SECONDS)
                },
            )
        }
        try {
            assertThat(announcing.await(5, TimeUnit.SECONDS)).isTrue()

            // `onDestroy`, on the main thread.
            val detached = CountDownLatch(1)
            thread { SessionCustody.detach("aa", instanceA); detached.countDown() }
            assertThat(detached.await(500, TimeUnit.MILLISECONDS)).`as`("detach() while announcing").isTrue()

            // A new night, on the recording thread.
            val began = CountDownLatch(1)
            val next = crashed.copy(sessionHex = "bb", startWallMs = 5_000L, lastChunkIndex = -1)
            thread { SessionCustody.beginNew(next, instanceB, nights); began.countDown() }
            assertThat(began.await(500, TimeUnit.MILLISECONDS)).`as`("beginNew() while announcing").isTrue()
        } finally {
            release.countDown()
            closer.join()
        }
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
        for (i in 0..3) chunkBeingWritten(dir, idx = i, finish = true)
        nights.open(crashed)

        val resumed = resume("aa", instanceA)

        assertThat(resumed!!.settled.sealed).isEmpty()
        assertThat(resumed.marker.lastChunkIndex).isEqualTo(3)
        assertThat(nights.map["aa"]!!.marker.lastChunkIndex).isEqualTo(3)
    }

    @Test
    @DisplayName("a dead instance's detach leaves the writer the next instance declared (revue lot 1c, constat 1)")
    fun `detach only lets go of its own session`() {
        // Instance A claimed "aa"; it is destroyed, and before its recording thread gets to
        // `releaseOnDestroy`, instance B starts the night "bb".
        SessionCustody.beginNew(crashed, instanceA, nights)
        SessionCustody.beginNew(crashed.copy(sessionHex = "bb", startWallMs = 5_000L, lastChunkIndex = -1), instanceB, nights)

        SessionCustody.detach("aa", instanceA)

        assertThat(SessionCustody.writerHex).isEqualTo("bb")
        SessionCustody.detach("bb", instanceB)
        assertThat(SessionCustody.writerHex).isNull()
    }

    @Test
    @DisplayName("the same night: a dead instance's detach leaves the claim of the instance that resumed it (revue lot 1d, constat 1)")
    fun `detach compares the instance, not only the night`() {
        nights.open(crashed)
        // A resumed "aa" and was destroyed; B, recreated by START_STICKY, resumed "aa" in turn.
        assertThat(resume("aa", instanceA)).isNotNull
        assertThat(resume("aa", instanceB)).isNotNull

        // A's recording thread finally runs `releaseOnDestroy`.
        SessionCustody.detach("aa", instanceA)

        assertThat(SessionCustody.isWriter("aa", instanceB)).isTrue()
        // So the crash close still sees a live writer, before B's isRunning is set.
        assertThat(SessionCustody.closeCrashed("aa", dir, nights, put = record))
            .isEqualTo(SessionCustody.CrashClose.WRITER_ALIVE)
        assertThat(announced).isEmpty()
    }

    @Test
    @DisplayName("an instance destroyed while it waited for the lock does not take back the night the next one resumed (revue lot 1d, constat 1)")
    fun `a destroyed instance gives up its claim`() {
        nights.open(crashed)
        assertThat(resume("aa", instanceB)).isNotNull

        // A gets the lock last; `onDestroy` has set its `destroyed`.
        assertThat(resume("aa", instanceA, giveUp = true)).isNull()

        assertThat(SessionCustody.isWriter("aa", instanceB)).isTrue()
    }

    @Test
    @DisplayName("an abandoned new night that another instance has resumed keeps its state (revue lot 1d, constat 1, variant)")
    fun `abandon only what is still this instance's`() {
        val fresh = crashed.copy(sessionHex = "bb", startWallMs = 5_000L, lastChunkIndex = -1)
        SessionCustody.beginNew(fresh, instanceA, nights)
        // A is destroyed during its start; B reads "bb" as the night to resume and claims it.
        assertThat(resume("bb", instanceB)).isNotNull

        SessionCustody.abandonNew("bb", instanceA, nights, File(dir, "bb"))

        assertThat(nights.state("bb")).isEqualTo(NightState.OPEN)
        assertThat(SessionCustody.isWriter("bb", instanceB)).isTrue()
    }

    @Test
    @DisplayName("the end of a crashed night is fixed when the close is decided, not at each attempt (revue lot 1c, constat 8)")
    fun `end fixed at the decision`() {
        nights.open(crashed)
        var clock = 10_000L
        val first = SessionCustody.closeCrashed(
            "aa", dir, nights, put = { throw IllegalStateException("Data Layer timeout") }, nowMs = { clock },
        )
        assertThat(first).isEqualTo(SessionCustody.CrashClose.FAILED)

        clock = 50_000L // the retry, hours of backoff later
        val announcedEnd = ArrayList<Long>()
        val retry = SessionCustody.closeCrashed(
            "aa", dir, nights, put = { announcedEnd += it.close!!.endWallMs }, nowMs = { clock },
        )
        assertThat(retry).isEqualTo(SessionCustody.CrashClose.CLOSED)
        // No chunk in the directory and no chunk closed: the end falls back on the start (revue lot
        // refonte, constat 8). The other cases are in `CrashEndTest`.
        assertThat(announcedEnd).containsExactly(1_000L)
    }

    @Test
    @DisplayName("a new night abandoned on destroy takes its state with it (revue lot 1c, constat 4)")
    fun `abandoned new night`() {
        val fresh = crashed.copy(sessionHex = "bb", lastChunkIndex = -1)
        SessionCustody.beginNew(fresh, instanceA, nights)

        SessionCustody.abandonNew("bb", instanceA, nights, File(dir, "bb"))

        assertThat(nights.map).doesNotContainKey("bb")
        assertThat(SessionCustody.writerHex).isNull()
    }

    @Test
    @DisplayName("abandoning a new night never touches another night (revue lot 1c, constat 4)")
    fun `abandon leaves another marker alone`() {
        nights.open(crashed)

        SessionCustody.abandonNew("bb", instanceA, nights, File(dir, "bb"))

        assertThat(nights.map["aa"]).isEqualTo(NightRecord(crashed, NightState.OPEN))
    }

    @Test
    @DisplayName("a new night leaves a crashed night OPEN and hands it over to be closed, it no longer overwrites it (revue lot 1d)")
    fun `a new night does not overwrite a crashed one`() {
        nights.open(crashed)
        val tonight = crashed.copy(sessionHex = "bb", startWallMs = 5_000L, lastChunkIndex = -1)

        val left = SessionCustody.beginNew(tonight, instanceB, nights)

        assertThat(left).containsExactly("aa")
        assertThat(nights.map["aa"]).isEqualTo(NightRecord(crashed, NightState.OPEN))
        assertThat(SessionCustody.latestOpen(nights)!!.marker.sessionHex).isEqualTo("bb")
        // "aa" has no writer, "bb" has one: the close of "aa" goes through while "bb" records.
        assertThat(SessionCustody.closeCrashed("aa", dir, nights, put = record)).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(announced).containsExactly("aa" to 3)
        // And "aa" can no longer be taken for the night to resume.
        assertThat(resume("aa", instanceA)).isNull()
    }

    @Test
    @DisplayName("the catch-up relaunches every CLOSING night and every OPEN night left behind, and drops old finished states")
    fun `sweep of the night states`() {
        val day = 24 * 3_600_000L
        nights.open(crashed) // left behind by "dd"
        nights.map["bb"] = NightRecord(crashed.copy(sessionHex = "bb"), NightState.CLOSING, NightClose(3, 2_000L, StopReason.CRASH))
        nights.map["cc"] = NightRecord(crashed.copy(sessionHex = "cc"), NightState.CLOSED)
        nights.map["ee"] = NightRecord(crashed.copy(sessionHex = "ee"), NightState.ERASED)
        nights.open(crashed.copy(sessionHex = "dd", startWallMs = 40 * day))

        val toClose = SessionCustody.sweep(nights, dirExists = { it == "ee" }, nowMs = 40 * day, retentionMs = 30 * day)

        assertThat(toClose).containsExactlyInAnyOrder("aa", "bb")
        // "cc" is 40 days old and has no directory left; "ee" still has its directory.
        assertThat(nights.map.keys).containsExactlyInAnyOrder("aa", "bb", "dd", "ee")
    }

    @Test
    @DisplayName("an ERASED night is never resumed, never closed again, and the service's updates do not overwrite the tombstone")
    fun `the tombstone stands`() {
        nights.open(crashed)
        assertThat(resume("aa", instanceA)).isNotNull
        // The erasure, under the lock, while A records.
        SessionCustody.locked { nights.write(nights.map["aa"]!!.copy(state = NightState.ERASED)) }

        // The next chunk closes: its index must not bring the night back OPEN.
        assertThat(SessionCustody.update("aa", instanceA, nights) { it.copy(lastChunkIndex = 9) }).isFalse()
        assertThat(nights.state("aa")).isEqualTo(NightState.ERASED)
        // The stop: nothing to announce.
        assertThat(SessionCustody.beginClose("aa", instanceA, nights, NightClose(10, 3_000L, StopReason.USER))).isNull()
        SessionCustody.detach("aa", instanceA)
        assertThat(resume("aa", instanceB)).isNull()
        assertThat(SessionCustody.closeCrashed("aa", dir, nights, put = record)).isEqualTo(SessionCustody.CrashClose.NOTHING)
        assertThat(announced).isEmpty()
    }

    @Test
    @DisplayName("an erasure during the announcement: the close is not recorded CLOSED over the tombstone (revue lot 1d, fenêtre résiduelle)")
    fun `erased while announcing`() {
        nights.open(crashed)
        val outcome = SessionCustody.closeCrashed(
            "aa", dir, nights,
            put = {
                // The erasure comes in while `putDataItem` waits on GMS.
                SessionCustody.locked { nights.write(nights.map["aa"]!!.copy(state = NightState.ERASED)) }
            },
        )

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.NOTHING)
        assertThat(nights.state("aa")).isEqualTo(NightState.ERASED)
    }

    @Test
    @DisplayName("announced but not recorded CLOSED: the work is retried with its backoff, not ended (revue lot 1d, constat 4)")
    fun `the CLOSED state that does not reach the disk`() {
        nights.open(crashed)
        nights.failWriteOf = { it.state == NightState.CLOSED }

        val outcome = SessionCustody.closeCrashed("aa", dir, nights, put = record)

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.FAILED)
        assertThat(nights.state("aa")).isEqualTo(NightState.CLOSING)
        assertThat(announced).containsExactly("aa" to 3)
    }

    @Test
    @DisplayName("a close that cannot be written down is a failure, not a night left announced and still OPEN (revue lot 1d, clearActive)")
    fun `the decision that does not reach the disk`() {
        nights.open(crashed)
        nights.failWrites = true

        val outcome = SessionCustody.closeCrashed("aa", dir, nights, put = record)

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.FAILED)
        assertThat(announced).isEmpty()
        assertThat(nights.state("aa")).isEqualTo(NightState.OPEN)
    }

    // --- revue lot refonte, constat 1: START, destroyed, START around beginNew ---

    @Test
    @DisplayName("an instance destroyed during its start gives up its new night under the lock, and never closes the night the next instance records (revue lot refonte, constat 1)")
    fun `a destroyed instance's new night`() {
        // Instance A (destroyed while it waited) and instance B (live): B has opened "cc" and
        // records into it.
        val cc = crashed.copy(sessionHex = "cc", startWallMs = 5_000L, lastChunkIndex = -1)
        assertThat(SessionCustody.beginNew(cc, instanceB, nights)).isEmpty()

        // A comes out of its wait: `destroyed` is already true.
        val bb = crashed.copy(sessionHex = "bb", startWallMs = 4_000L, lastChunkIndex = -1)
        val left = SessionCustody.beginNew(bb, instanceA, nights, giveUp = { true })

        assertThat(left).isNull()
        assertThat(nights.map).doesNotContainKey("bb")
        assertThat(SessionCustody.isWriter("cc", instanceB)).isTrue()
        // B keeps writing, and a close of "cc" sees it alive.
        assertThat(SessionCustody.update("cc", instanceB, nights) { it.copy(lastChunkIndex = 0) }).isTrue()
        assertThat(SessionCustody.closeCrashed("cc", dir, nights, put = record)).isEqualTo(SessionCustody.CrashClose.WRITER_ALIVE)
        assertThat(announced).isEmpty()
        assertThat(nights.state("cc")).isEqualTo(NightState.OPEN)
    }

    @Test
    @DisplayName("a new night never hands over for a crash close the night that has a live writer (revue lot refonte, constat 1)")
    fun `the writer's night is not left behind`() {
        val cc = crashed.copy(sessionHex = "cc", startWallMs = 5_000L, lastChunkIndex = -1)
        SessionCustody.beginNew(cc, instanceB, nights)
        nights.open(crashed) // "aa", a crashed night with no writer

        val bb = crashed.copy(sessionHex = "bb", startWallMs = 6_000L, lastChunkIndex = -1)
        val left = SessionCustody.beginNew(bb, instanceA, nights)

        assertThat(left).containsExactly("aa")
    }

    // --- revue lot refonte, constat 2: a STOP never leaves a night that can be resumed ---

    @Test
    @DisplayName("a close that fails once is retried before the stop returns (revue lot refonte, constat 2)")
    fun `the stop retries its close`() {
        nights.open(crashed)
        assertThat(resume("aa", instanceA)).isNotNull
        var refusals = 1
        nights.failWriteOf = { it.state == NightState.CLOSING && refusals-- > 0 }

        val stopped = SessionCustody.closeOnStop("aa", instanceA, nights, NightClose(4, 3_000L, StopReason.USER))

        assertThat(stopped).isInstanceOf(SessionCustody.StopClose.Closing::class.java)
        assertThat(nights.state("aa")).isEqualTo(NightState.CLOSING)
    }

    @Test
    @DisplayName("a stop whose close never reaches the disk: the night is let go, never resumed, and closed later with the stop's reason (revue lot refonte, constat 2)")
    fun `the stop that cannot write its close`() {
        nights.open(crashed)
        assertThat(resume("aa", instanceA)).isNotNull
        nights.failWrites = true

        val stopped = SessionCustody.closeOnStop("aa", instanceA, nights, NightClose(4, 3_000L, StopReason.USER))

        assertThat(stopped).isEqualTo(SessionCustody.StopClose.Unwritten)
        // Let go before the close is enqueued: the work must not find it alive.
        assertThat(SessionCustody.writerHex).isNull()
        nights.failWrites = false
        // A START_STICKY restart or the watchdog: the night stays stopped.
        assertThat(resume("aa", instanceB)).isNull()
        // The catch-up hands it over even though it is the most recent OPEN night and the clock
        // would allow a resume.
        assertThat(SessionCustody.sweep(nights, dirExists = { true }, nowMs = 2_000L, resumable = { true }))
            .containsExactly("aa")
        // And the close says what the stop decided, not CRASH.
        assertThat(SessionCustody.closeCrashed("aa", dir, nights, put = record)).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(nights.map["aa"]!!.close).isEqualTo(NightClose(4, 3_000L, StopReason.USER))
    }

    @Test
    @DisplayName("a night older than a newer one, whatever the newer one's state, is never resumed and is handed over to be closed (revue lot refonte, constat 2B)")
    fun `an older night is never resumed`() {
        nights.open(crashed) // "aa", left OPEN by a crash, start 1 000
        nights.map["bb"] = NightRecord(crashed.copy(sessionHex = "bb", startWallMs = 5_000L), NightState.CLOSED)

        assertThat(SessionCustody.latestOpen(nights)).isNull()
        assertThat(resume("aa", instanceA)).isNull()
        assertThat(SessionCustody.sweep(nights, dirExists = { true }, nowMs = 6_000L)).containsExactly("aa")
    }

    @Test
    @DisplayName("the catch-up closes the most recent OPEN night when nothing writes it and it can no longer be resumed, and leaves it when it can (revue lot refonte, constat 2)")
    fun `the latest night is swept when it cannot be resumed`() {
        nights.open(crashed)

        assertThat(SessionCustody.sweep(nights, dirExists = { true }, nowMs = 3_000L, resumable = { false }))
            .containsExactly("aa")
        assertThat(SessionCustody.sweep(nights, dirExists = { true }, nowMs = 1_500L, resumable = { true }))
            .isEmpty()
        // Written by a live service: never, whatever the clock says.
        assertThat(resume("aa", instanceA)).isNotNull
        assertThat(SessionCustody.sweep(nights, dirExists = { true }, nowMs = 3_000L, resumable = { false }))
            .isEmpty()
    }

    @Test
    @DisplayName("a disk that refuses the resume's state: no exception on the recording thread, no writer, and the night still there")
    fun `a resume the disk refuses`() {
        nights.open(crashed)
        nights.failWrites = true

        val claim = SessionCustody.tryResume("aa", instanceA, dir, nights) { it }

        assertThat(claim).isInstanceOf(SessionCustody.ResumeClaim.Failed::class.java)
        assertThat(SessionCustody.writerHex).isNull()
        assertThat(nights.state("aa")).isEqualTo(NightState.OPEN)
        // The disk answers again: the night can be resumed, or closed.
        nights.failWrites = false
        assertThat(SessionCustody.tryResume("aa", instanceB, dir, nights) { it })
            .isInstanceOf(SessionCustody.ResumeClaim.Claimed::class.java)
        SessionCustody.detach("aa", instanceB)
        assertThat(SessionCustody.closeCrashed("aa", dir, nights, put = record)).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(SessionCustody.tryResume("aa", instanceB, dir, nights) { it }).isEqualTo(SessionCustody.ResumeClaim.Refused)
    }
}
