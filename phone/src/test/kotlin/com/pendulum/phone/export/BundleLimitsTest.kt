package com.pendulum.phone.export

import com.pendulum.phone.db.NightSessionEntity
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** What a file picked by hand may do to the import, and what the import must give back. */
class BundleLimitsTest {

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** A few kilobytes on disk, five megabytes once opened: refused before it fills the memory. */
    @Test
    fun `an entry that inflates beyond a chunk is refused`() {
        val bomb = zip("manifest.txt" to "bundleVersion=1\nsessionHex=ab".toByteArray(), "chunks/00000.pendulum" to ByteArray(5_000_000))
        assertThat(bomb.size).isLessThan(100_000)

        assertThatThrownBy { NightBundle.read(bomb.inputStream()) }
            .isInstanceOf(IOException::class.java).hasMessageContaining("too large")
    }

    @Test
    fun `a bundle written by a later version is refused and not read halfway`() {
        val later = zip("manifest.txt" to "bundleVersion=2\nsessionHex=ab".toByteArray())

        assertThatThrownBy { NightBundle.read(later.inputStream()) }
            .isInstanceOf(IOException::class.java).hasMessageContaining("later version")
    }

    @Test
    fun `the session comes back from the manifest as it left`() {
        val session = NightSessionEntity(
            sessionHex = "ab", nightKey = "2026-12-28", startWallMs = 1_798_466_400_000L,
            plannedStopWallMs = 1_798_495_200_000L, endWallMs = 1_798_494_000_000L, zoneId = "UTC",
            tzOffsetStartMin = 0, tzOffsetEndMin = 0, nominalRateHz = 50, modeFlags = 3, state = "CLOSED",
            stopReason = "WAKE", totalChunks = 97, lastChunkArrivalMs = 1_798_494_100_000L, batteryPctLast = 41,
        )

        val back = NightExporter.importedSession("ab", NightExporter.manifestOf(session, null))

        assertThat(back).isEqualTo(session.copy(nightKey = back.nightKey))
        assertThat(back.batteryPctLast).isEqualTo(41)
    }
}
