package com.pendulum.wear.record

import com.pendulum.format.wire.StopReason
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

/**
 * `nights/` on disk, through the real [SessionStore]: the other tests use an in-memory fake, and
 * nothing else checks the JSON, the listing the catch-up works from, the failures, or the
 * migration from the single marker.
 */
class SessionStoreNightsTest {

    @TempDir
    lateinit var filesDir: File

    private val night = SessionMarker(
        sessionHex = "0123456789abcdef0123456789abcdef",
        startWallMs = 1_757_000_000_000L,
        plannedStopWallMs = 1_757_030_000_000L,
        lastChunkIndex = 41,
        modeFlags = 3,
        nominalRateHz = 50,
        zoneId = "Europe/Paris",
        stopAtLocalMinutes = 450,
    )

    private fun stateFile(hex: String) = File(filesDir, "nights/$hex.json")

    @Test
    @DisplayName("a night state survives the round trip to disk, close and stop time included")
    fun `round trip`() {
        val store = SessionStore(filesDir)
        val closing = NightRecord(night, NightState.CLOSING, NightClose(42, 1_757_020_000_000L, StopReason.USER))

        store.nights.write(NightRecord(night, NightState.OPEN))
        assertThat(SessionStore(filesDir).readMarker()).isEqualTo(night)
        store.nights.write(closing)

        assertThat(SessionStore(filesDir).nights.read(night.sessionHex)).isEqualTo(closing)
        assertThat(store.readMarker()).isNull()
        assertThat(store.isErased(night.sessionHex)).isFalse()
        store.nights.remove(night.sessionHex)
        assertThat(store.nights.read(night.sessionHex)).isNull()
    }

    @Test
    @DisplayName("the night to resume is the most recent OPEN one, and the listing skips temporaries and set-aside files")
    fun `latest open and listing`() {
        val store = SessionStore(filesDir)
        store.nights.write(NightRecord(night, NightState.OPEN))
        store.nights.write(NightRecord(night.copy(sessionHex = "bb", startWallMs = night.startWallMs + 86_400_000L), NightState.OPEN))
        // Older than "bb": a newer night of any state would make "bb" a night left behind.
        store.nights.write(NightRecord(night.copy(sessionHex = "cc", startWallMs = night.startWallMs + 43_200_000L), NightState.ERASED))
        File(filesDir, "nights/dd.json.tmp").writeText("{")
        File(filesDir, "nights/ee.json.unreadable").writeText("{")

        assertThat(store.nights.hexes()).containsExactlyInAnyOrder(night.sessionHex, "bb", "cc")
        assertThat(store.readMarker()!!.sessionHex).isEqualTo("bb")
        assertThat(store.isErased("cc")).isTrue()
    }

    @Test
    @DisplayName("a state that reads but does not parse is set aside, not deleted, and leaves the listing")
    fun `unparseable state`() {
        val store = SessionStore(filesDir)
        stateFile("aa").apply { parentFile.mkdirs() }.writeText("{\"sessionHex\"")

        assertThat(store.nights.read("aa")).isNull()

        assertThat(stateFile("aa")).doesNotExist()
        assertThat(File(filesDir, "nights/aa.json.unreadable")).hasContent("{\"sessionHex\"")
        assertThat(store.nights.hexes()).isEmpty()
    }

    @Test
    @DisplayName("an I/O error is thrown, and the state is left where it is (revue lot 1d, constat 3)")
    fun `read error`() {
        val store = SessionStore(filesDir)
        // A directory where the file should be: `readText` fails with an IOException, as a
        // passing read error would.
        stateFile("aa").mkdirs()

        assertThatThrownBy { store.nights.read("aa") }.isInstanceOf(IOException::class.java)

        assertThat(stateFile("aa")).exists()
    }

    @Test
    @DisplayName("a state that cannot be put in place is a failure, not a transition made (revue lot 1d, clearActive)")
    fun `write that does not reach the disk`() {
        val store = SessionStore(filesDir)
        // Neither renamed over nor deleted: a non-empty directory in its place.
        File(stateFile(night.sessionHex), "blocker").apply { parentFile.mkdirs() }.writeText("x")

        assertThatThrownBy { store.nights.write(NightRecord(night, NightState.CLOSING, NightClose(1, 2L, StopReason.CRASH))) }
            .isInstanceOf(IOException::class.java)
    }

    @Test
    @DisplayName("every write and every removal is followed by an fsync of the directory (revue lot 1d)")
    fun `directory fsync`() {
        val synced = ArrayList<String>()
        val store = SessionStore(filesDir) { synced += it.name }

        store.nights.write(NightRecord(night, NightState.OPEN))
        // The first write creates `nights/`: its entry in `filesDir` is made durable too
        // (revue lot refonte, constat 9).
        assertThat(synced).containsExactly(filesDir.name, "nights")
        store.nights.write(NightRecord(night, NightState.CLOSING, NightClose(1, 2L, StopReason.USER)))
        store.nights.remove(night.sessionHex)
        assertThat(synced).containsExactly(filesDir.name, "nights", "nights", "nights")
    }

    @Test
    @DisplayName("a state removed between the listing and the read is an absent night, not a failure that hides the night to resume (revue lot refonte, constat 6)")
    fun `a state removed while it is read`() {
        val writer = SessionStore(filesDir)
        writer.nights.write(NightRecord(night.copy(sessionHex = "aa", startWallMs = night.startWallMs - 86_400_000L), NightState.CLOSED))
        writer.nights.write(NightRecord(night, NightState.OPEN))
        // The catch-up's sweep removes "aa" just after `exists()` said it was there.
        val store = SessionStore(filesDir, readFile = { f ->
            if (f.name == "aa.json") f.delete()
            f.readText()
        })

        assertThat(store.nights.read("aa")).isNull()
        writer.nights.write(NightRecord(night.copy(sessionHex = "aa", startWallMs = night.startWallMs - 86_400_000L), NightState.CLOSED))
        assertThat(store.readMarker()).isEqualTo(night)
    }

    @Test
    @DisplayName("an unreadable pending close is set aside out of the old directory, so the migration is not run again at every construction (revue lot refonte, constat 7)")
    fun `migration is not replayed`() {
        val pending = File(filesDir, "pending_crash_closes").apply { mkdirs() }
        File(pending, "dd.json").writeText("{")
        SessionStore(filesDir)

        assertThat(pending).doesNotExist()
        assertThat(File(filesDir, "nights/legacy-pending-dd.json.unreadable")).hasContent("{")
        val synced = ArrayList<String>()
        SessionStore(filesDir) { synced += it.name }
        assertThat(synced).isEmpty()
    }

    @Test
    @DisplayName("first start after the update: the old marker becomes an OPEN night, each pending close a CLOSING one")
    fun `migration from the single marker`() {
        val pending = File(filesDir, "pending_crash_closes").apply { mkdirs() }
        File(filesDir, "active_session.json").writeText(
            """{"sessionHex":"aa","startWallMs":1000,"plannedStopWallMs":2000,"lastChunkIndex":2,""" +
                """"modeFlags":0,"nominalRateHz":50,"zoneId":"UTC","stopAtLocalMinutes":600}""",
        )
        File(pending, "bb.json").writeText(
            """{"marker":{"sessionHex":"bb","startWallMs":500,"plannedStopWallMs":900,"lastChunkIndex":4,""" +
                """"modeFlags":0,"nominalRateHz":50,"zoneId":"UTC","stopAtLocalMinutes":600},"totalChunks":5,"endWallMs":700}""",
        )
        // Written before the end was fixed: no `endWallMs`.
        File(pending, "cc.json").apply {
            writeText(
                """{"marker":{"sessionHex":"cc","startWallMs":100,"plannedStopWallMs":300,"lastChunkIndex":0,""" +
                    """"modeFlags":0,"nominalRateHz":50,"zoneId":"UTC","stopAtLocalMinutes":600},"totalChunks":1}""",
            )
            setLastModified(250_000L)
        }
        File(pending, "dd.json").writeText("{")

        val store = SessionStore(filesDir)

        assertThat(store.nights.read("aa")).isEqualTo(
            NightRecord(SessionMarker("aa", 1000, 2000, 2, 0, 50, "UTC", 600), NightState.OPEN),
        )
        assertThat(store.nights.read("bb")!!.state).isEqualTo(NightState.CLOSING)
        assertThat(store.nights.read("bb")!!.close).isEqualTo(NightClose(5, 700, StopReason.CRASH))
        assertThat(store.nights.read("cc")!!.close).isEqualTo(NightClose(1, 250_000L, StopReason.CRASH))
        assertThat(store.readMarker()!!.sessionHex).isEqualTo("aa")
        assertThat(File(filesDir, "active_session.json")).doesNotExist()
        assertThat(File(pending, "bb.json")).doesNotExist()
        assertThat(File(filesDir, "nights/legacy-pending-dd.json.unreadable")).exists()
        assertThat(store.nights.hexes()).containsExactlyInAnyOrder("aa", "bb", "cc")
    }

    @Test
    @DisplayName("migration: a night with a pending close is CLOSING, never resumed from its old marker")
    fun `migration, pending close wins`() {
        val pending = File(filesDir, "pending_crash_closes").apply { mkdirs() }
        val markerJson = """{"sessionHex":"aa","startWallMs":1000,"plannedStopWallMs":2000,"lastChunkIndex":2,""" +
            """"modeFlags":0,"nominalRateHz":50,"zoneId":"UTC","stopAtLocalMinutes":600}"""
        File(filesDir, "active_session.json").writeText(markerJson)
        File(pending, "aa.json").writeText("""{"marker":$markerJson,"totalChunks":3,"endWallMs":1500}""")

        val store = SessionStore(filesDir)

        assertThat(store.nights.read("aa")!!.state).isEqualTo(NightState.CLOSING)
        assertThat(store.readMarker()).isNull()
        assertThat(pending).doesNotExist()
    }

    @Test
    @DisplayName("on the recording thread, a state that cannot be read is not an erased night")
    fun `erasure unknown is not erasure`() {
        val store = SessionStore(filesDir)
        store.nights.write(NightRecord(night.copy(sessionHex = "cc"), NightState.ERASED))
        assertThat(store.isKnownErased("cc")).isTrue()
        stateFile("aa").mkdirs()
        // `isErased` keeps throwing for the announcements, which must be retried.
        assertThatThrownBy { store.isErased("aa") }.isInstanceOf(IOException::class.java)
        assertThat(store.isKnownErased("aa")).isFalse()
        // Asked again at the next chunk, once the file reads.
        stateFile("aa").delete()
        store.nights.write(NightRecord(night.copy(sessionHex = "aa"), NightState.ERASED))
        assertThat(store.isKnownErased("aa")).isTrue()
    }

    @Test
    @DisplayName("no night open and states that cannot be read are two answers")
    fun `unreadable states are not an absent night`() {
        val store = SessionStore(filesDir)
        assertThat(store.readOpenNight()).isEqualTo(OpenNight(null, readable = true))
        store.nights.write(NightRecord(night, NightState.OPEN))
        assertThat(store.readOpenNight()).isEqualTo(OpenNight(night, readable = true))
        val failing = SessionStore(filesDir, readFile = { throw IOException("read refused") })
        assertThat(failing.readOpenNight()).isEqualTo(OpenNight(null, readable = false))
    }
}
