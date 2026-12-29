package com.pendulum.phone.ui

import com.pendulum.phone.R
import com.pendulum.phone.data.PairingState
import com.pendulum.phone.data.WatchState
import com.pendulum.phone.db.ChunkEntity
import com.pendulum.phone.db.NightSessionEntity
import com.pendulum.phone.health.SleepReader
import com.pendulum.phone.ui.model.Checks
import com.pendulum.phone.ui.settings.SettingsRows
import com.pendulum.phone.ui.text.text
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test

class SettingsRowsTest {

    @Test
    fun `the watch row says what was found and not that nothing is set`() {
        assertThat(SettingsRows.watch(WatchState(PairingState.READY, "Ankle")))
            .isEqualTo(text(R.string.settings_watch_ready, text("Ankle")))
        assertThat(SettingsRows.watch(WatchState(PairingState.NO_WATCH))).isEqualTo(text(R.string.settings_watch_none))
        assertThat(SettingsRows.watch(WatchState(PairingState.APP_MISSING_OR_OUT_OF_RANGE)))
            .isEqualTo(text(R.string.settings_watch_unreachable, text(R.string.settings_watch_unnamed)))
    }

    @Test
    fun `each state of Health Connect has its own sentence`() {
        val said = SleepReader.Availability.entries.map { SettingsRows.health(it) }
        assertThat(said).doesNotHaveDuplicates()
    }

    @Test
    fun `the source goes round automatic then every application found`() {
        val sources = listOf("b", "a")
        assertThat(SettingsRows.nextSource(null, sources)).isEqualTo("a")
        assertThat(SettingsRows.nextSource("a", sources)).isEqualTo("b")
        assertThat(SettingsRows.nextSource("b", sources)).isNull()
        // An application that no longer writes anything, or none at all: back to automatic.
        assertThat(SettingsRows.nextSource("gone", sources)).isNull()
        assertThat(SettingsRows.nextSource(null, emptyList())).isNull()
    }

    /** Tapped before Health Connect had answered, the row wiped the source it was showing. */
    @Test
    fun `a list that is empty, or not read yet, changes nothing`() {
        assertThat(SettingsRows.nextSource("a", emptyList())).isEqualTo("a")
        assertThat(SettingsRows.nextSource("a", null)).isEqualTo("a")
        assertThat(SettingsRows.nextSource(null, null)).isNull()
    }

    /** A night with no announced end read "0 min recorded" beside hours of signal. */
    @Test
    fun `a night with no announced end lasts what its chunks last, whatever their rate`() {
        // Ten minutes per chunk, five hours in all: two at 50 Hz, then the fallback to 25 Hz. The
        // samples over any single rate give 3 h 30 or 7 h.
        val chunks = (0 until 30).map { i -> chunk(i, fromSec = 100.0 + i * 600, hz = if (i < 12) 50 else 25) }
        val analysed = night.copy(sampleCount = chunks.sumOf { it.sampleCount.toLong() }, fsMeasuredHz = 25.0)

        assertThat(Checks.recordedWithoutEndMin(night, chunks)).isCloseTo(300.0, Offset.offset(0.1))
        assertThat(Checks.recordedWithoutEndMin(analysed, chunks)).isCloseTo(300.0, Offset.offset(0.1))
    }

    @Test
    fun `a restart of the watch and a chunk with no sample take nothing away`() {
        val chunks = listOf(
            chunk(0, fromSec = 50_000.0), chunk(1, fromSec = 50_600.0),
            chunk(2, fromSec = 0.0).copy(sampleCount = 0, tFirstNs = 0L, tLastNs = 0L),
            // The sensor clock starts again near zero.
            chunk(3, fromSec = 40.0),
        )
        assertThat(Checks.recordedWithoutEndMin(night, chunks)).isCloseTo(30.0, Offset.offset(0.1))
    }

    @Test
    fun `without chunk rows, the samples counted by the analysis at the rate it measured`() {
        val analysed = night.copy(sampleCount = 540_000L)
        assertThat(Checks.recordedWithoutEndMin(analysed.copy(fsMeasuredHz = 50.0), emptyList())).isEqualTo(180.0)
        assertThat(Checks.recordedWithoutEndMin(analysed, emptyList())).isEqualTo(180.0)
        assertThat(Checks.recordedWithoutEndMin(analysed.copy(nominalRateHz = 0), emptyList())).isEqualTo(0.0)
    }

    private val night = NightSessionEntity(
        sessionHex = "a", startWallMs = 0L, plannedStopWallMs = 0L, zoneId = "UTC", tzOffsetStartMin = 0,
        tzOffsetEndMin = 0, nominalRateHz = 50, modeFlags = 0, state = "TRUNCATED",
    )

    /** Ten minutes of signal, as `ChunkIngestor` writes the row. */
    private fun chunk(idx: Int, fromSec: Double, hz: Int = 50): ChunkEntity {
        val first = (fromSec * 1e9).toLong()
        val n = 600 * hz
        return ChunkEntity(
            sessionHex = "a", idx = idx, path = "", size = 0, crc32 = 0, sampleCount = n, tFirstNs = first,
            tLastNs = first + (n - 1) * 1_000_000_000L / hz, flagsOr = 0, complete = true, receivedAtMs = 0,
        )
    }
}
