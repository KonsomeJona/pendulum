package com.pendulum.phone.privacy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The Play listings and the public pages, read for the promises they make.
 *
 * A listing is the one text a reviewer compares with the manifest, the Data safety form and the
 * privacy policy, and it is also the one nobody re-reads after a change in the code. Each sentence
 * removed here was wrong in a way the policy already said; each assertion on an absence is paired
 * with one on the sentence that replaced it, so that an emptied file cannot pass.
 */
class StoreListingTest {

    private val locales = listOf("en-US", "fr-FR")

    @Test
    fun `the titles name the condition and what is measured, never a detector`() {
        assertThat(listing("en-US", "title.txt").trim()).isEqualTo("Pendulum — RLS & leg movements")
        assertThat(listing("fr-FR", "title.txt").trim()).isEqualTo("Pendulum — SJSR et mouvements")
    }

    @Test
    fun `every listing text fits the Play limits`() {
        for (locale in locales) {
            assertThat(length(listing(locale, "title.txt").trim())).describedAs("$locale title").isLessThanOrEqualTo(30)
            assertThat(length(listing(locale, "short_description.txt").trim())).describedAs("$locale short").isLessThanOrEqualTo(80)
            assertThat(length(listing(locale, "full_description.txt"))).describedAs("$locale full").isLessThanOrEqualTo(4000)
            assertThat(length(listing(locale, "changelogs/default.txt"))).describedAs("$locale changelog").isLessThanOrEqualTo(500)
        }
    }

    @Test
    fun `the listings describe the Data Layer instead of denying it`() {
        val en = flat(listing("en-US", "full_description.txt"))
        val fr = flat(listing("fr-FR", "full_description.txt"))
        assertThat(en).doesNotContain("Your data leaves the device only through an export")
        assertThat(fr).doesNotContain("Vos données ne quittent l'appareil que par un export")
        assertThat(en).contains("Google Play services").contains("end-to-end encrypted")
        assertThat(fr).contains("services Google Play").contains("chiffrées de bout en bout")
    }

    @Test
    fun `the rhythm claim says what the application itself returns`() {
        assertThat(flat(listing("en-US", "full_description.txt"))).contains("9 synthetic nights out of 20")
        assertThat(flat(listing("fr-FR", "full_description.txt"))).contains("9 nuits synthétiques sur 20")
    }

    @Test
    fun `the 11 percent and the 9 nights are not read as one figure`() {
        // 11 % is the bench's error under its own gain; 9 of 20 is the chain the application runs.
        // Joined by "and" in one clause, they read as "11 % error on those 9 nights".
        assertThat(flat(listing("en-US", "full_description.txt")))
            .doesNotContain("in the test harness, and the application returns")
            .contains("In the test harness the estimate is off by a median of 11%; the chain the application runs")
        assertThat(flat(listing("fr-FR", "full_description.txt")))
            .doesNotContain("dans le banc de test, et l'application")
            .contains("Dans le banc de test, l'estimation s'en écarte de 11 % en médiane ; la chaîne de l'application")
    }

    @Test
    fun `the changelog is the default one, read for every versionCode`() {
        // `supply` reads `changelogs/<versionCode>.txt`, else `default.txt`. The published codes come
        // from the tag (300 for v0.3.0) and the watch's are offset by 1 000 000: a `1.txt` is read by
        // no upload.
        for (locale in locales) {
            assertThat(fileOrNull("fastlane/metadata/android/$locale/changelogs/1.txt")).describedAs(locale).isNull()
        }
    }

    @Test
    fun `the French listing says the application is in English and carries the same figures`() {
        val fr = flat(listing("fr-FR", "full_description.txt"))
        assertThat(fr).contains("L'application elle-même est en anglais")
        assertThat(fr).contains("48 %").contains("15 %")
    }

    @Test
    fun `the sleep source is described as the code treats it`() {
        // `NightAnalyzer` scores every night on the watch's own immobility mask when Health Connect
        // has nothing; the listing used to call the second device mandatory.
        assertThat(flat(listing("en-US", "full_description.txt"))).contains("immobility")
        assertThat(flat(listing("fr-FR", "full_description.txt"))).contains("immobilité")
    }

    @Test
    fun `the changelogs carry no test count`() {
        // Both counts were stale the day they were checked; a number nobody recounts is wrong.
        for (locale in locales) {
            assertThat(listing(locale, "changelogs/default.txt")).doesNotContainPattern("\\d+\\s+(unit\\s+)?tests")
            assertThat(listing(locale, "changelogs/default.txt")).containsPattern("tests")
        }
    }

    @Test
    fun `the site and the README name the INTERNET permission and the Data Layer`() {
        val site = flat(textOf("docs-site/index.html"))
        assertThat(site).doesNotContain("no network permission at all")
        assertThat(site).doesNotContain("leaves the device only through an export")
        assertThat(site).contains("declares no INTERNET permission")
        val readme = flat(textOf("README.md"))
        assertThat(readme).doesNotContain("Nothing you record leaves your phone over the network")
        assertThat(readme).contains("send nothing to the developer")
    }

    @Test
    fun `the install guide gives the APK route and the Play one, both applications each time`() {
        val install = flat(textOf("docs-site/index.html")).substringAfter("id=\"install\"")
        assertThat(install).doesNotContain("Pendulum is not on the Play Store")
        assertThat(install).contains("https://play.google.com/store/apps/details?id=me.takohi.pendulum")
        assertThat(install).contains("both are needed").contains("when the listing is live")
        assertThat(install).contains("adb -s")
        assertThat(textOf("phone/src/main/res/values/strings.xml")).doesNotContain("Pendulum is not on the Play Store")
    }

    private fun length(s: String) = s.codePointCount(0, s.length)

    private fun flat(s: String) = s.replace("&rsquo;", "'").replace(Regex("\\s+"), " ")

    private fun listing(locale: String, name: String) = textOf("fastlane/metadata/android/$locale/$name")

    private fun fileOrNull(path: String): File? {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, path)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        return null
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
