package com.pendulum.phone.ui

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Figures and sentences the screens and the physician report showed, and that the code or the
 * measurements contradicted (revue Neon n°25).
 *
 * - The report quoted the test harness (6 % of the true index, 2 rhythm fits out of 20) as if it
 *   were the application, while the store listing, the site and the README quote the chain the
 *   application runs (48 %, 9 out of 20, `docs/07-validation.md` §4.6). A physician holding both
 *   documents read two figures for the same thing.
 * - A night scored on the accelerometer mask was said to "count towards the trend";
 *   `TrendDao.trendPoints` admits only nights whose sleep comes from Health Connect.
 * - The night detail showed a series count that `AnalysisRunner` never fills (`inSeriesAasm` is
 *   always `false`), so it read 0 on every night.
 * - "See the trend" went back one screen, which from the home screen is the home screen.
 *
 * Read from the sources: the report constants are private and need a database, the navigation
 * needs a running activity.
 */
class NightFiguresTruthTest {

    private fun flat(s: String) = s.replace("&rsquo;", "'").replace(Regex("\\s+"), " ")

    private val report = flat(textOf("phone/src/main/kotlin/com/pendulum/phone/export/ReportExporter.kt"))
    private val strings = flat(textOf("phone/src/main/res/values/strings.xml"))

    @Test
    fun `the physician report quotes the chain the application runs`() {
        assertThat(report).doesNotContain("6 % of the true count")
        assertThat(report).doesNotContain("only **0.06 of the published index remains**")
        assertThat(report).doesNotContain("2 fits out of 20 are accepted")
        assertThat(report).contains("48 %")
        assertThat(report).contains("9 fits out of 20 are accepted")
    }

    @Test
    fun `the README and the site name the chain their rhythm figure comes from`() {
        val readme = flat(textOf("README.md"))
        val site = flat(textOf("docs-site/index.html"))
        assertThat(site).doesNotContain("on 18 simulated nights out of 20")
        assertThat(site).contains("11 simulated nights out of 20")
        assertThat(readme).contains("9 out of 20 with the chain the application runs")
    }

    @Test
    fun `a night on the accelerometer mask is not said to enter the trend`() {
        assertThat(strings).doesNotContain("counts towards the trend")
        assertThat(strings).contains("it does not enter the trend")
        assertThat(strings).doesNotContain("The night remains eligible and keeps the “accelerometer mask” flag for good.")
    }

    @Test
    fun `the night detail no longer shows a series count that is never computed`() {
        val screen = textOf("phone/src/main/kotlin/com/pendulum/phone/ui/nights/NightDetailScreen.kt")
        assertThat(screen).doesNotContain("R.string.night_detail_series")
        assertThat(strings).doesNotContain("name=\"night_detail_series\"")
        // The movements kept in a series are still shown: that is `plmsCount`, which `:algo` fills.
        assertThat(screen).contains("R.string.night_detail_of_which_sleep")
    }

    @Test
    fun `See the trend opens the trend`() {
        val main = flat(textOf("phone/src/main/kotlin/com/pendulum/phone/ui/MainActivity.kt"))
        assertThat(main).doesNotContain("onSeeTrend = { nav.popBackStack() }")
        assertThat(main).contains("onSeeTrend = { nav.navigate(Destination.TREND.route)")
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
