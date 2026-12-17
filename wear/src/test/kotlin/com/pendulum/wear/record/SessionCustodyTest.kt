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

    /** `pending_crash_closes/`, in memory. */
    private class Pending : SessionCustody.PendingCloses {
        val map = java.util.concurrent.ConcurrentHashMap<String, SessionCustody.PendingClose>()
        override fun read(hex: String) = map[hex]
        override fun write(p: SessionCustody.PendingClose) { map[p.marker.sessionHex] = p }
        override fun remove(hex: String) { map.remove(hex) }
        override fun hexes() = map.keys.toList()
    }

    private val pending = Pending()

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
    fun noWriterLeft() = SessionCustody.detach(SessionCustody.writerHex)

    @Test
    @DisplayName("once the resume has claimed the session, the crash close leaves it alone, before isRunning is set")
    fun `resume first`() {
        val marker = Marker(crashed)
        val resumed = SessionCustody.claimResume("aa", dir, marker::read, pending.map::containsKey, marker::begin) { it }
        assertThat(resumed).isNotNull

        var announced = false
        // `RecordingService.isRunning` is still false here: it is only set at the end of the start.
        val outcome = SessionCustody.closeCrashed(
            "aa", dir, marker::read, serviceRunning = { false }, pending = pending,
            close = { _, _, _ -> announced = true }, clearActive = marker::clear,
        )

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.WRITER_ALIVE)
        assertThat(announced).isFalse()
        assertThat(marker.m).isNotNull
    }

    @Test
    @DisplayName("a crash close under way: the resume does not wait for the announcement, it gives up at once (revue lot 1b, constat 1)")
    fun `close first`() {
        val marker = Marker(crashed)
        val announcing = CountDownLatch(1)
        val release = CountDownLatch(1)
        var outcome: SessionCustody.CrashClose? = null
        var announcedTotal = -1
        val closer = thread {
            outcome = SessionCustody.closeCrashed(
                "aa", dir, marker::read, serviceRunning = { false }, pending = pending,
                close = { _, total, _ ->
                    announcedTotal = total
                    announcing.countDown()
                    release.await(10, TimeUnit.SECONDS)
                },
                clearActive = marker::clear,
            )
        }
        try {
            assertThat(announcing.await(5, TimeUnit.SECONDS)).isTrue()
            // Decided before the announcement: the marker is gone, the close is on record.
            assertThat(marker.m).isNull()
            assertThat(pending.map.keys).containsExactly("aa")

            var resumed: SessionCustody.Resumed? = SessionCustody.Resumed(crashed, UnfinishedChunks.Settled(emptyList(), emptyList()))
            val resumeDone = CountDownLatch(1)
            thread {
                resumed = SessionCustody.claimResume("aa", dir, marker::read, pending.map::containsKey, marker::begin) { it }
                resumeDone.countDown()
            }
            assertThat(resumeDone.await(500, TimeUnit.MILLISECONDS)).`as`("resume while announcing").isTrue()
            assertThat(resumed).isNull()
            assertThat(marker.m).isNull()
        } finally {
            release.countDown()
            closer.join()
        }

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(announcedTotal).isEqualTo(3)
        assertThat(pending.map).isEmpty()
    }

    @Test
    @DisplayName("a failed announcement is retried from the pending close, and the session is never resumed meanwhile (revue lot 1b, constat 1)")
    fun `failed announcement`() {
        val marker = Marker(crashed)
        val first = SessionCustody.closeCrashed(
            "aa", dir, marker::read, serviceRunning = { false }, pending = pending,
            close = { _, _, _ -> throw IllegalStateException("Data Layer timeout") },
            clearActive = marker::clear,
        )
        assertThat(first).isEqualTo(SessionCustody.CrashClose.FAILED)
        assertThat(marker.m).isNull()
        assertThat(pending.map["aa"]!!.marker).isEqualTo(crashed)
        assertThat(pending.map["aa"]!!.totalChunks).isEqualTo(3)

        // Not resumed, with the marker gone…
        assertThat(SessionCustody.claimResume("aa", dir, marker::read, pending.map::containsKey, marker::begin) { it }).isNull()
        // …nor with a marker still there (the clear is what failed).
        marker.m = crashed
        assertThat(SessionCustody.claimResume("aa", dir, marker::read, pending.map::containsKey, marker::begin) { it }).isNull()

        val announced = ArrayList<Pair<String, Int>>()
        val retry = SessionCustody.closeCrashed(
            "aa", dir, marker::read, serviceRunning = { false }, pending = pending,
            close = { m, total, _ -> announced += m.sessionHex to total },
            clearActive = marker::clear,
        )
        assertThat(retry).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(announced).containsExactly("aa" to 3)
        assertThat(marker.m).isNull()
        assertThat(pending.map).isEmpty()
    }

    @Test
    @DisplayName("while a crash close announces to the phone, detach and a new night do not wait for it (revue lot 1b, constat 1)")
    fun `the announcement is made outside the lock`() {
        val marker = Marker(crashed)
        val announcing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closer = thread {
            SessionCustody.closeCrashed(
                "aa", dir, marker::read, serviceRunning = { false }, pending = pending,
                close = { _, _, _ ->
                    // `putDataItem` waiting on GMS: up to 60 s on a watch.
                    announcing.countDown()
                    release.await(10, TimeUnit.SECONDS)
                },
                clearActive = marker::clear,
            )
        }
        try {
            assertThat(announcing.await(5, TimeUnit.SECONDS)).isTrue()

            // `onDestroy`, on the main thread.
            val detached = CountDownLatch(1)
            thread { SessionCustody.detach("aa"); detached.countDown() }
            assertThat(detached.await(500, TimeUnit.MILLISECONDS)).`as`("detach() while announcing").isTrue()

            // A new night, on the recording thread.
            val began = CountDownLatch(1)
            val next = crashed.copy(sessionHex = "bb", lastChunkIndex = -1)
            thread { SessionCustody.beginNew(next) {}; began.countDown() }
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
        val d = File(dir, "aa")
        for (i in 0..3) chunkBeingWritten(d, idx = i, finish = true)
        val marker = Marker(crashed)

        val resumed = SessionCustody.claimResume("aa", d, marker::read, pending.map::containsKey, marker::begin) { it }

        assertThat(resumed!!.settled.sealed).isEmpty()
        assertThat(resumed.marker.lastChunkIndex).isEqualTo(3)
        assertThat(marker.m!!.lastChunkIndex).isEqualTo(3)
    }

    @Test
    @DisplayName("a dead instance's detach leaves the writer the next instance declared (revue lot 1c, constat 1)")
    fun `detach only lets go of its own session`() {
        // Instance 1 claimed "aa"; it is destroyed, and before its recording thread gets to
        // `releaseOnDestroy`, instance 2 starts the night "bb".
        SessionCustody.beginNew(crashed) {}
        SessionCustody.beginNew(crashed.copy(sessionHex = "bb", lastChunkIndex = -1)) {}

        SessionCustody.detach("aa")

        assertThat(SessionCustody.writerHex).isEqualTo("bb")
        SessionCustody.detach("bb")
        assertThat(SessionCustody.writerHex).isNull()
    }

    @Test
    @DisplayName("the end of a crashed night is fixed when the close is decided, not at each attempt (revue lot 1c, constat 8)")
    fun `end fixed at the decision`() {
        val marker = Marker(crashed)
        var clock = 10_000L
        val first = SessionCustody.closeCrashed(
            "aa", dir, marker::read, serviceRunning = { false }, pending = pending,
            close = { _, _, _ -> throw IllegalStateException("Data Layer timeout") },
            clearActive = marker::clear,
            nowMs = { clock },
        )
        assertThat(first).isEqualTo(SessionCustody.CrashClose.FAILED)

        clock = 50_000L // the retry, hours of backoff later
        val announcedEnd = ArrayList<Long>()
        val retry = SessionCustody.closeCrashed(
            "aa", dir, marker::read, serviceRunning = { false }, pending = pending,
            close = { _, _, end -> announcedEnd += end },
            clearActive = marker::clear,
            nowMs = { clock },
        )
        assertThat(retry).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(announcedEnd).containsExactly(10_000L)
    }

    @Test
    @DisplayName("a new night abandoned on destroy takes its marker with it (revue lot 1c, constat 4)")
    fun `abandoned new night`() {
        val fresh = crashed.copy(sessionHex = "bb", lastChunkIndex = -1)
        val marker = Marker(null)
        SessionCustody.beginNew(fresh, marker::begin)

        SessionCustody.abandonNew("bb", marker::read, marker::clear)

        assertThat(marker.m).isNull()
        assertThat(SessionCustody.writerHex).isNull()
    }

    @Test
    @DisplayName("abandoning a new night never clears another session's marker (revue lot 1c, constat 4)")
    fun `abandon leaves another marker alone`() {
        val marker = Marker(crashed)

        SessionCustody.abandonNew("bb", marker::read, marker::clear)

        assertThat(marker.m).isEqualTo(crashed)
    }
}
