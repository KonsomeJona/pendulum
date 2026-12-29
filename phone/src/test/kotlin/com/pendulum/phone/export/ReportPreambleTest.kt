package com.pendulum.phone.export

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The preamble of both physician reports (revue Neon n°7).
 *
 * The report knows nothing of a treatment the user has not declared, so it must not state one: that
 * would be a false clinical statement in a document handed to a physician. The framing — this
 * device cannot measure the effect of a treatment, and no dose is adjusted from it — is worded so
 * that it holds whether or not the person is treated.
 *
 * Read from the source because the preamble is a private constant written by `exportCampaign` and
 * `exportNight` alike, and both need a database to run.
 */
class ReportPreambleTest {

    private val source = textOf("phone/src/main/kotlin/com/pendulum/phone/export/ReportExporter.kt")
        .replace(Regex("\\s+"), " ")

    @Test
    fun `the report does not assume the person is under treatment`() {
        assertThat(source).doesNotContain("is already under treatment")
        assertThat(source).doesNotContain("variability under treatment")
    }

    @Test
    fun `the report still says no dose is adjusted from it and a treatment effect is not measured`() {
        assertThat(source).contains("No dose should be adjusted from these figures.")
        assertThat(source).contains("If the person measured is under treatment")
    }

    /** Skeba et al., 2016: 12.7 % for the interval, not the 3.6 % the report used to print. */
    @Test
    fun `the variability of the interval is the published one`() {
        assertThat(source).contains("between movements is about 12.7 %")
        assertThat(source).doesNotContain("about 3.6 %")
    }

    private fun textOf(path: String): String {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, path)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("$path not found from ${System.getProperty("user.dir")}")
    }
}
