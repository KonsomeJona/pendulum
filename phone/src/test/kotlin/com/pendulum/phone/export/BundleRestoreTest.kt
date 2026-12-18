package com.pendulum.phone.export

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/**
 * What a restored night gets back from its bundle beyond the chunks (revue Neon, constat 21).
 */
class BundleRestoreTest {

    private val previousZone: TimeZone = TimeZone.getDefault()

    @AfterEach
    fun restoreZone() = TimeZone.setDefault(previousZone)

    @Test
    fun `a Health Connect window with no stages is restored`() {
        // A night Health Connect gave a session for but no stage span: the analysis uses the
        // window (`AnalysisRunner.loadHypnogram`), and the export writes it to the manifest. The
        // import used to drop it because the CSV was empty, and the restored night was scored
        // without its denominator.
        val manifest = mapOf(
            "hcFetchedAtMs" to "1757000000000",
            "hcPackage" to "com.example.sleep",
            "hcSessionStartMs" to "1756930000000",
            "hcSessionEndMs" to "1756958000000",
            "hcStageCount" to "0",
        )

        val snapshot = NightExporter.importedSnapshot("aa", manifest, hypnogramCsv = "")

        assertThat(snapshot).isNotNull
        assertThat(snapshot!!.sessionStartMs).isEqualTo(1_756_930_000_000L)
        assertThat(snapshot.sessionEndMs).isEqualTo(1_756_958_000_000L)
        assertThat(snapshot.selectedStagesCsv).isEmpty()
    }

    @Test
    fun `a bundle with no Health Connect reading restores none`() {
        assertThat(NightExporter.importedSnapshot("aa", mapOf("hcStageCount" to "0"), hypnogramCsv = "")).isNull()
    }

    @Test
    fun `the night key of a restored night is taken in the night's own time zone`() {
        // 23:00 in Tokyo on 3 September is 10:00 the same day in New York: before noon, so a
        // phone restoring there in its own zone filed the night under the evening of 2 September,
        // apart from its sealed context. Live ingestion uses the zone the watch announced.
        val start = ZonedDateTime.of(2026, 9, 3, 23, 0, 0, 0, ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))

        val key = NightExporter.restoredNightKey(mapOf("startWallMs" to "$start", "zoneId" to "Asia/Tokyo"))

        assertThat(key).isEqualTo("2026-09-03")
    }

    @Test
    fun `a zone the phone does not know falls back to its own, as ingestion does`() {
        val start = ZonedDateTime.of(2026, 9, 3, 23, 0, 0, 0, ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))

        assertThat(NightExporter.restoredNightKey(mapOf("startWallMs" to "$start", "zoneId" to "Mars/Olympus")))
            .isEqualTo("2026-09-03")
        assertThat(NightExporter.restoredNightKey(mapOf("startWallMs" to "$start")))
            .isEqualTo("2026-09-03")
    }

    @Test
    fun `a note with a carriage return comes back whole`() {
        // `lineSequence` also splits on '\r': a pasted note was cut there, and the rest of it
        // was read as a key of its own.
        val context = mapOf("notes" to "first line\r\nsecond\rleg=RIGHT", "leg" to "LEFT")

        assertThat(NightBundle.decodeMap(NightBundle.encodeMap(context))).isEqualTo(context)
    }
}
