package com.pendulum.wear.record

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * `pending_crash_closes/` on disk, through the real [SessionStore] (revue lot 1c, constats 5 and
 * 9): the other tests use an in-memory fake, and nothing checked the JSON, the listing the
 * catch-up relaunches from, or an unreadable file.
 */
class SessionStorePendingClosesTest {

    @TempDir
    lateinit var filesDir: File

    private val crashed = SessionMarker(
        sessionHex = "0123456789abcdef0123456789abcdef",
        startWallMs = 1_757_000_000_000L,
        plannedStopWallMs = 1_757_030_000_000L,
        lastChunkIndex = 41,
        modeFlags = 3,
        nominalRateHz = 50,
        zoneId = "Europe/Paris",
        stopAtLocalMinutes = 600,
    )

    @Test
    @DisplayName("a pending close survives the round trip to disk, end of night included")
    fun `round trip`() {
        val store = SessionStore(filesDir)
        val p = SessionCustody.PendingClose(crashed, 42, 1_757_020_000_000L)

        store.pendingCloses.write(p)

        assertThat(store.isClosePending(crashed.sessionHex)).isTrue()
        assertThat(SessionStore(filesDir).pendingCloses.read(crashed.sessionHex)).isEqualTo(p)
        store.pendingCloses.remove(crashed.sessionHex)
        assertThat(store.isClosePending(crashed.sessionHex)).isFalse()
        assertThat(store.pendingCloses.read(crashed.sessionHex)).isNull()
    }

    @Test
    @DisplayName("the catch-up finds every pending close on disk, and only them (revue lot 1c, constat 5)")
    fun `listed for the catch-up`() {
        val store = SessionStore(filesDir)
        store.pendingCloses.write(SessionCustody.PendingClose(crashed, 42, 1_757_020_000_000L))
        store.pendingCloses.write(SessionCustody.PendingClose(crashed.copy(sessionHex = "bb"), 1, 1L))
        // A temporary left by a write cut short is not a pending close.
        File(filesDir, "pending_crash_closes/cc.json.tmp").writeText("{")

        assertThat(store.pendingCloses.hexes()).containsExactlyInAnyOrder(crashed.sessionHex, "bb")
    }

    @Test
    @DisplayName("an unreadable pending close is dropped, not left to refuse the resume for ever (revue lot 1c, constat 5)")
    fun `unreadable file`() {
        val store = SessionStore(filesDir)
        val f = File(filesDir, "pending_crash_closes/${crashed.sessionHex}.json")
        f.parentFile.mkdirs()
        f.writeText("{\"marker\": {\"sessionHex\"")

        assertThat(store.pendingCloses.read(crashed.sessionHex)).isNull()

        assertThat(f).doesNotExist()
        assertThat(store.isClosePending(crashed.sessionHex)).isFalse()
        assertThat(store.pendingCloses.hexes()).isEmpty()
    }
}
