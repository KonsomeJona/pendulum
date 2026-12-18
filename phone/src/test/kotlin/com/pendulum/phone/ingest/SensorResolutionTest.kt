package com.pendulum.phone.ingest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The sensor's resolution, recorded in every chunk header, reaches the off-body bound (revue
 * finale, constat 4): it was written by the watch and read by nobody.
 */
class SensorResolutionTest {

    @TempDir
    lateinit var dir: File

    @Test
    @DisplayName("the reassembly carries the resolution the chunk headers record")
    fun `the reassembly reads the resolution`() {
        val files = listOf(
            ErasureChunks.write(dir, "aa", 0, startWallMs = 1_757_000_000_000L),
            ErasureChunks.write(dir, "aa", 1, startWallMs = 1_757_000_300_000L),
        )

        val night = SessionReassembler.reassemble("aa", files, sessionStateClosed = true, declaredChunks = 2)

        assertThat(night.sensorResolutionMs2).isEqualTo(0.0023956f)
    }

    @Test
    @DisplayName("one aberrant header does not decide for the night: the median of the headers is kept")
    fun `the reassembly keeps the median resolution`() {
        val files = listOf(
            ErasureChunks.write(dir, "bb", 0, startWallMs = 1_757_000_000_000L),
            ErasureChunks.write(dir, "bb", 1, startWallMs = 1_757_000_300_000L, sensorResolution = 9.8f),
            ErasureChunks.write(dir, "bb", 2, startWallMs = 1_757_000_600_000L),
        )

        val night = SessionReassembler.reassemble("bb", files, sessionStateClosed = true, declaredChunks = 3)

        assertThat(night.sensorResolutionMs2).isEqualTo(0.0023956f)
    }

    @Test
    @DisplayName("a resolution above the plausibility ceiling is dropped before the median, and the lower middle value is kept")
    fun `the aberrant half is filtered before the median`() {
        val files = listOf(
            ErasureChunks.write(dir, "cc", 0, startWallMs = 1_757_000_000_000L),
            ErasureChunks.write(dir, "cc", 1, startWallMs = 1_757_000_300_000L, sensorResolution = 9.8f),
        )

        val night = SessionReassembler.reassemble("cc", files, sessionStateClosed = true, declaredChunks = 2)

        assertThat(night.sensorResolutionMs2).isEqualTo(0.0023956f)
    }

    @Test
    @DisplayName("the analysis is handed that resolution")
    fun `the analysis receives it`() {
        val runner = walkUpTo("src/main/kotlin/com/pendulum/phone/work/AnalysisRunner.kt")!!.readText()
        assertThat(runner).contains("sensorResolutionMs2 = night.sensorResolutionMs2")
        val analyzer = walkUpTo("src/main/kotlin/com/pendulum/phone/work/NightAnalyzer.kt")!!.readText()
        assertThat(analyzer).contains(".forSensorResolution(sensorResolutionMs2)")
    }

    private fun walkUpTo(relative: String): File? {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) {
            for (candidate in listOf(File(d, relative), File(d, "phone/$relative"))) {
                if (candidate.isFile) return candidate
            }
            d = d.parentFile
        }
        return null
    }
}
