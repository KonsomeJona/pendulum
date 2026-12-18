package com.pendulum.phone.privacy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The public privacy policy is read for what it must say and for the sentences that were wrong.
 *
 * Each assertion on absence is paired with one on presence, so that a page that was emptied or a
 * file that moved cannot pass: the page is also required to contain the sentence that replaced
 * the wrong one.
 */
class PrivacyPolicyPageTest {

    private val page = textOf("docs-site/privacy.html").replace("&rsquo;", "'").replace(Regex("\\s+"), " ")
    private val fastlane = textOf("fastlane/README.md").replace(Regex("\\s+"), " ")

    @Test
    fun `the page names the controller and a private contact`() {
        assertThat(page).contains("Takohi - タコ火")
        assertThat(page).contains("mailto:contact@takohi.me")
        assertThat(page).contains("issues")
    }

    @Test
    fun `the page says how long each kind of data is kept`() {
        assertThat(page).contains("How long it is kept")
        assertThat(page).contains("until you erase it or uninstall")
        assertThat(page).contains("as soon as the phone has acknowledged")
    }

    @Test
    fun `the watch-to-phone path is described as Google describes it`() {
        assertThat(page).contains("Bluetooth")
        assertThat(page).contains("Google's servers")
        assertThat(page).contains("end-to-end encrypted")
        assertThat(page).doesNotContain("stays on your watch and your phone")
        assertThat(fastlane).doesNotContain("because the application cannot transmit anything")
        assertThat(fastlane).contains("end-to-end encrypted")
    }

    @Test
    fun `the evening form is not said to travel`() {
        assertThat(page).doesNotContain("Recordings and the evening form travel")
        assertThat(page).contains("not its content")
    }

    @Test
    fun `what crosses the Data Layer is listed as the code sends it`() {
        // Read from `WirePaths`: the phone also sends the stop time (`SETTINGS`), acknowledgements
        // (`ACK_PREFIX`, with the phone's clock), resend requests (`SWEEP_REQUEST`) and, with an
        // erasure, the identifiers of the nights erased (`Erasure.hexes`); the watch also sends the
        // night's times and time zone (`SessionHeader`) and a live preview (`LivePreview`).
        for (item in listOf(
            "the stop time you set", "acknowledgements", "to resend", "identifiers of the nights erased",
            "time zone", "live preview",
        )) assertThat(page).contains(item)
    }

    @Test
    fun `the page has a security section`() {
        assertThat(page).contains("<h2>Security</h2>")
        assertThat(page).contains("other applications cannot read")
    }

    @Test
    fun `what survives an erasure includes the erasure record`() {
        assertThat(page).contains("the time of the last erasure")
    }

    @Test
    fun `exports are not attributed to a single screen`() {
        assertThat(page).doesNotContain("The export screen writes")
        assertThat(page).contains("The export screens write")
    }

    @Test
    fun `the list of processed data covers what the code handles`() {
        for (item in listOf(
            "screening questionnaire", "bedtime", "temperature", "off-wrist", "battery",
            "package name", "import", "CSV",
        )) assertThat(page).contains(item)
    }

    @Test
    fun `the backup statement covers both applications`() {
        assertThat(page).contains("for both applications")
        assertThat(page).doesNotContain("switched off for the phone application")
    }

    @Test
    fun `Health Connect data is declared limited in use`() {
        assertThat(page).contains("Health Connect")
        assertThat(page).contains("never used for advertising")
        assertThat(page).contains("never sold")
    }

    @Test
    fun `the network claim names the permission, and the leftovers are explained`() {
        assertThat(page).doesNotContain("Without the network permission")
        assertThat(page).contains("Without the INTERNET permission")
        assertThat(page).contains("ACCESS_NETWORK_STATE")
    }

    @Test
    fun `erase all data says what it does not erase`() {
        assertThat(page).contains("are not erased")
    }

    @Test
    fun `the page does not carry the notification claim for the phone alone`() {
        assertThat(page).doesNotContain("The application asks for permission to post two")
        assertThat(page).contains("on the watch")
    }

    @Test
    fun `no other personal data than the Takohi identity is on the page`() {
        val emails = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+").findAll(page).map { it.value }.toSet()
        assertThat(emails).containsExactly("contact@takohi.me")
    }

    @Test
    fun `the Play declarations list is complete in the fastlane README`() {
        for (item in listOf(
            "Data safety", "No data collected or shared", "Health apps", "READ_SLEEP",
            "READ_HEALTH_DATA_IN_BACKGROUND", "FOREGROUND_SERVICE_HEALTH",
            "--track wear", "ACCESS_NETWORK_STATE", "--package_name me.takohi.pendulum",
            "pendulum-watch-<version>.aab", "video",
        )) assertThat(fastlane).contains(item)
        assertThat(fastlane).doesNotContain("pendulum-wear-<version>.aab")
    }

    /**
     * Revue Neon n°4. The history permission was declared, requested and justified by a re-read of
     * Health Connect that no code performs: the only reads are bounded to 36 h after the night
     * (`SleepFetchWorker`) and to 7 days (`recentSources`), well inside the 30 days Health Connect
     * grants from the first permission. A permission that is asked for and never used, with a
     * justification that is false, is what the Console declaration must not contain.
     */
    @Test
    fun `the history permission is neither declared, requested nor justified`() {
        val manifest = textOf("phone/src/main/AndroidManifest.xml")
        assertThat(manifest).doesNotContain("android.permission.health.READ_HEALTH_DATA_HISTORY")
        assertThat(manifest).contains("android.permission.health.READ_SLEEP")
        assertThat(textOf("phone/src/main/kotlin/com/pendulum/phone/health/SleepReader.kt"))
            .doesNotContain("PERMISSION_READ_HEALTH_DATA_HISTORY")
        assertThat(fastlane).doesNotContain("READ_HEALTH_DATA_HISTORY")
        assertThat(fastlane).contains("READ_HEALTH_DATA_IN_BACKGROUND")
        assertThat(page).doesNotContain("beyond 30 days")
        assertThat(page).contains("background reading")
    }

    @Test
    fun `no document still says the notice comes in the morning`() {
        assertThat(textOf("README.md")).doesNotContain("in the morning, once per night")
        assertThat(textOf("docs/06-interface.md")).doesNotContain("in the morning, once per night")
    }

    @Test
    fun `the phone manifest comment no longer says ACCESS_NETWORK_STATE is not declared`() {
        val manifest = textOf("phone/src/main/AndroidManifest.xml").replace(Regex("\\s+"), " ")
        assertThat(manifest).doesNotContain("`ACCESS_NETWORK_STATE` is not declared either")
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
