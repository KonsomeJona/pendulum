package com.pendulum.wear.transfer

import com.pendulum.format.wire.StopReason
import com.pendulum.wear.record.MemoryNights
import com.pendulum.wear.record.NightClose
import com.pendulum.wear.record.NightRecord
import com.pendulum.wear.record.NightState
import com.pendulum.wear.record.SessionCustody
import com.pendulum.wear.record.SessionMarker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * What the phone's erase order does to the watch's disk, and what it leaves alone.
 *
 * The defect these tests keep out: "erase everything" on the phone never reached the watch. Its
 * unacknowledged files stayed for good — counted as pending every evening, never re-pushed, never
 * acknowledged — and a night being recorded came back at its close, when the service re-put the
 * CLOSED header and the phone recreated the row from it.
 *
 * The night states, the clock, the sidecar reader and the store are injected, as in
 * `AckReconciliationTest`: what is asserted is the policy, not Google Play Services.
 */
class DisownTest {

    @TempDir
    lateinit var root: File

    private val erasedAt = 1_757_000_000_000L
    private val hour = 3_600_000L

    private fun session(hex: String, vararg indices: Int): File {
        val dir = File(root, hex).apply { mkdirs() }
        indices.forEach { File(dir, "%05d.pendulum".format(it)).writeBytes(ByteArray(8)) }
        File(dir, "sidecar.json").writeText("{}")
        return dir
    }

    private fun marker(hex: String, startWallMs: Long) = SessionMarker(
        sessionHex = hex,
        startWallMs = startWallMs,
        plannedStopWallMs = startWallMs + 8 * hour,
        lastChunkIndex = 2,
        modeFlags = 0,
        nominalRateHz = 50,
        zoneId = "Europe/Paris",
        stopAtLocalMinutes = 600,
    )

    private val nights = MemoryNights()

    /** A `RecordingService` instance. */
    private val instance = Any()

    @AfterEach
    fun noWriterLeft() = SessionCustody.detach(SessionCustody.writerHex, instance)

    private fun disown(
        starts: Map<String, Long?> = emptyMap(),
        deleteItems: (String) -> Unit = {},
    ) = DataLayerTransfer.disownSessions(
        chunksRoot = root,
        nights = nights,
        erasedBeforeMs = erasedAt,
        startOf = { dir -> starts[dir.name] },
        deleteItems = deleteItems,
    )

    @Test
    fun `a session started before the erasure loses its files and its items`() {
        // The night whose chunks were in flight when the user typed the confirmation. Before:
        // three files nobody would ever push or acknowledge again, "3 chunks pending" for good.
        val dir = session("aa", 0, 1, 2)
        val itemsDeleted = ArrayList<String>()

        val result = disown(starts = mapOf("aa" to erasedAt - 6 * hour), deleteItems = { itemsDeleted += it })

        assertThat(result.sessions).containsExactly("aa")
        assertThat(result.stopRecording).isFalse()
        assertThat(dir).doesNotExist()
        assertThat(itemsDeleted).containsExactly("aa")
    }

    @Test
    fun `a session started after the erasure is not the phone's to disown`() {
        // The order reaches a watch that was out of range, hours later, and a new night has begun
        // in the meantime. Disowning it would throw away a night the phone never erased.
        val old = session("aa", 0, 1)
        val new = session("bb", 0, 1, 2)
        val itemsDeleted = ArrayList<String>()

        val result = disown(
            starts = mapOf("aa" to erasedAt - 6 * hour, "bb" to erasedAt + 2 * hour),
            deleteItems = { itemsDeleted += it },
        )

        assertThat(result.sessions).containsExactly("aa")
        assertThat(old).doesNotExist()
        assertThat(new).isDirectory()
        assertThat(new.listFiles { f -> f.name.endsWith(".pendulum") }).hasSize(3)
        assertThat(itemsDeleted).containsExactly("aa")
    }

    @Test
    fun `the session being recorded is tombstoned and reported, not deleted`() {
        // The service holds an open stream in that directory and rotates new chunks into it until
        // its close: a deleted directory would only come back at the next rotation, without the
        // tombstone. The files go now; the tombstone catches the rest; the caller stops the
        // service.
        val dir = session("cc", 0, 1, 2)
        nights.open(marker("cc", erasedAt - 3 * hour))
        SessionCustody.beginNew(marker("cc", erasedAt - 3 * hour), instance, nights)

        val result = disown()

        assertThat(result.sessions).containsExactly("cc")
        assertThat(result.stopRecording).isTrue()
        assertThat(dir).isDirectory()
        assertThat(dir.listFiles { f -> f.name.endsWith(".pendulum") }).isEmpty()
        assertThat(DataLayerTransfer.isDisowned(dir)).isTrue()
        // The tombstone: the service's close will find nothing to announce.
        assertThat(nights.state("cc")).isEqualTo(NightState.ERASED)
    }

    @Test
    fun `the recording started after the erasure carries on`() {
        val dir = session("cc", 0)
        SessionCustody.beginNew(marker("cc", erasedAt + hour), instance, nights)

        val result = disown()

        assertThat(result.sessions).isEmpty()
        assertThat(result.stopRecording).isFalse()
        assertThat(DataLayerTransfer.isDisowned(dir)).isFalse()
        assertThat(dir.listFiles { f -> f.name.endsWith(".pendulum") }).hasSize(1)
    }

    @Test
    fun `a marker with no service behind it is a crashed session, deleted marker included`() {
        // Otherwise the next resume path — boot, watchdog, START_STICKY — would bring the night
        // back and record it to its planned end, and the close would announce it to the phone.
        val dir = session("dd", 0, 1)
        nights.open(marker("dd", erasedAt - 2 * hour))

        val result = disown()

        assertThat(result.sessions).containsExactly("dd")
        assertThat(result.stopRecording).isFalse()
        assertThat(dir).doesNotExist()
        assertThat(nights.state("dd")).isEqualTo(NightState.ERASED)
        assertThat(SessionCustody.claimResume("dd", instance, File(root, "dd"), nights) { it }).isNull()
    }

    @Test
    fun `a directory that cannot be dated is disowned`() {
        // No sidecar: a session killed inside its first five minutes and never finalised. Keeping
        // it would keep, for ever, a file nothing will ever date.
        val dir = session("ee", 0)
        File(dir, "sidecar.json").delete()

        val result = disown(starts = mapOf("ee" to null))

        assertThat(result.sessions).containsExactly("ee")
        assertThat(dir).doesNotExist()
    }

    @Test
    fun `the store is left alone after its first failure, the files are not`() {
        // A GMS callback, like `reconcileAck`: one timeout, and the remaining item deletions wait
        // — the phone deleted the items on its side at the instant of the erasure anyway. The
        // files are the point of the order and go regardless.
        val a = session("aa", 0)
        val b = session("bb", 0)
        var storeCalls = 0

        val result = disown(
            starts = mapOf("aa" to erasedAt - hour, "bb" to erasedAt - hour),
            deleteItems = { storeCalls++; throw java.util.concurrent.TimeoutException("store unreachable") },
        )

        assertThat(result.sessions).containsExactly("aa", "bb")
        assertThat(storeCalls).isEqualTo(1)
        assertThat(a).doesNotExist()
        assertThat(b).doesNotExist()
    }

    @Test
    fun `a tombstoned directory pushes nothing and sheds what the service wrote since`() {
        // The burst after the tombstone: the service has rotated two more chunks into the
        // directory. They are erased here, and nothing goes to the store — this is the one place
        // a file is deleted without its acknowledgement bit, because the phone asked for it.
        val dir = session("cc", 3, 4)
        File(dir, DataLayerTransfer.DISOWNED_MARKER).writeBytes(ByteArray(0))

        assertThat(DataLayerTransfer.discardIfDisowned(dir)).isTrue()
        assertThat(dir.listFiles { f -> f.name.endsWith(".pendulum") }).isEmpty()
        assertThat(File(dir, DataLayerTransfer.DISOWNED_MARKER)).exists()

        // And a directory without the tombstone is not touched: the ordinary push follows.
        val live = session("ff", 0, 1)
        assertThat(DataLayerTransfer.discardIfDisowned(live)).isFalse()
        assertThat(live.listFiles { f -> f.name.endsWith(".pendulum") }).hasSize(2)
    }

    @Test
    fun `an erased night whose crash close is pending is not announced by the retry (revue lot 1c, constat 2)`() {
        // The crash close was decided (night CLOSING) and its announcement failed: the phone was
        // out of range. Then the user erased everything.
        session("aa", 0, 1, 2)
        nights.open(marker("aa", erasedAt - 6 * hour))
        val first = SessionCustody.closeCrashed(
            "aa", File(root, "aa"), nights, put = { throw IllegalStateException("Data Layer timeout") },
        )
        assertThat(first).isEqualTo(SessionCustody.CrashClose.FAILED)

        disown(starts = mapOf("aa" to erasedAt - 6 * hour))

        val announced = ArrayList<String>()
        val retry = SessionCustody.closeCrashed("aa", File(root, "aa"), nights, put = { announced += it.marker.sessionHex })
        assertThat(announced).isEmpty()
        assertThat(retry).isEqualTo(SessionCustody.CrashClose.NOTHING)
        assertThat(nights.state("aa")).isEqualTo(NightState.ERASED)
    }

    @Test
    fun `a CLOSING night is erased even once its directory is gone (revue lot 1c, constat 2)`() {
        // Every chunk was acknowledged and the catch-up released the directory; only the
        // announcement is left. The erasure must still reach it, and only it.
        nights.map["aa"] = NightRecord(marker("aa", erasedAt - 6 * hour), NightState.CLOSING, NightClose(3, erasedAt - hour, StopReason.CRASH))
        nights.map["bb"] = NightRecord(marker("bb", erasedAt + hour), NightState.CLOSING, NightClose(1, erasedAt + 2 * hour, StopReason.CRASH))

        val result = disown()

        assertThat(nights.state("aa")).isEqualTo(NightState.ERASED)
        assertThat(nights.state("bb")).isEqualTo(NightState.CLOSING)
        assertThat(result.sessions).containsExactly("aa")
        // A second erasure finds nothing left to do for it.
        assertThat(disown().sessions).isEmpty()
    }

    @Test
    fun `a resume that claims the night while the erasure waits for the lock is seen, and the night tombstoned (revue lot 1d, constat 2)`() {
        // The resume at boot and the erasure item delivered at the same moment. The resume
        // declares its writer under the lock before the interface says RECORDING; the erasure
        // used to decide "nobody records" from a reading taken before the lock, deleted the
        // directory without a tombstone, and the live service announced the erased night.
        val dir = session("aa", 0, 1)
        nights.open(marker("aa", erasedAt - 6 * hour))
        val holding = CountDownLatch(1)
        val release = CountDownLatch(1)
        val resumer = thread {
            SessionCustody.locked {
                holding.countDown()
                release.await(10, TimeUnit.SECONDS)
                assertThat(SessionCustody.claimResume("aa", instance, dir, nights) { it }).isNotNull
            }
        }
        assertThat(holding.await(5, TimeUnit.SECONDS)).isTrue()
        var result: DataLayerTransfer.Disowned? = null
        val eraser = thread { result = disown() }
        // The erasure is now waiting for the lock the resume holds.
        val deadline = System.nanoTime() + 5_000_000_000L
        while (eraser.state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.sleep(1)
        assertThat(eraser.state).isEqualTo(Thread.State.BLOCKED)
        release.countDown()
        resumer.join()
        eraser.join()

        assertThat(result!!.stopRecording).isTrue()
        assertThat(DataLayerTransfer.isDisowned(dir)).isTrue()
        assertThat(nights.state("aa")).isEqualTo(NightState.ERASED)
    }

    @Test
    fun `a put the erasure overtakes is withdrawn (revue lot 1d, fenetre residuelle)`() {
        var erased = false
        val withdrawn = ArrayList<String>()

        val left = DataLayerTransfer.guardedPut(
            erased = { erased },
            put = { erased = true }, // the erasure lands while `putDataItem` waits on GMS
            retract = { withdrawn += "aa" },
        )

        assertThat(left).isFalse()
        assertThat(withdrawn).containsExactly("aa")
    }

    @Test
    fun `a put on an erased night is not made, and an ordinary put is left alone`() {
        var puts = 0
        assertThat(DataLayerTransfer.guardedPut({ true }, { puts++ }, { error("nothing to withdraw") })).isFalse()
        assertThat(puts).isEqualTo(0)
        assertThat(DataLayerTransfer.guardedPut({ false }, { puts++ }, { error("nothing to withdraw") })).isTrue()
        assertThat(puts).isEqualTo(1)
    }
}
