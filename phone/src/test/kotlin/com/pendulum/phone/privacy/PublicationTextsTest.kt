package com.pendulum.phone.privacy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * What the publication on Google Play changes in the texts around it (revue publication, revue
 * finaux, 2026-12-18): the Console declarations, the two signatures, the users of the old package,
 * the questionnaire's outcome, the privacy rights and the release workflow's own manifest check.
 *
 * Every assertion on an absence is paired with one on the sentence that replaced it, so that an
 * emptied file cannot pass.
 */
class PublicationTextsTest {

    private fun flat(s: String) = s.replace("&rsquo;", "'").replace(Regex("\\s+"), " ")

    @Test
    fun `the questionnaire outcome reports the answer, not a verdict on the syndrome`() {
        val strings = flat(textOf("phone/src/main/res/values/strings.xml"))
        assertThat(strings).doesNotContain("consistent with restless legs syndrome")
        assertThat(strings).contains("<string name=\"quiz_outcome_consistent\">You answered yes to the question</string>")
        assertThat(strings).contains("<string name=\"quiz_outcome_not_consistent\">You answered no to the question</string>")
    }

    @Test
    fun `a sleep permission never granted is not called revoked`() {
        // E-HC-02 shows on a fresh install too, before any grant: "revoked" and "withdrawn" were false there.
        val strings = flat(textOf("phone/src/main/res/values/strings.xml"))
        assertThat(strings).doesNotContain("Sleep access revoked")
        assertThat(strings).doesNotContain("has been withdrawn from Pendulum")
        assertThat(strings).contains("<string name=\"error_hc_02_title\">No access to sleep</string>")
        assertThat(strings).contains("<string name=\"error_hc_02_cause\">Pendulum does not have the permission to read sleep: it was never granted, or it was withdrawn.</string>")
        // The action and the button serve both cases: nothing to "restore" on a fresh install, and
        // nothing "already analysed" to promise either.
        // (A comment in the file still quotes the old button, so the check is on the elements.)
        assertThat(strings).doesNotContain("<string name=\"error_hc_02_button\">Restore the permission")
        assertThat(strings).doesNotContain("<string name=\"error_hc_02_action\">The nights already analysed")
        assertThat(strings).contains("<string name=\"error_hc_02_button\">Grant the permission</string>")
        assertThat(strings).doesNotContain("<string name=\"error_hc_02_action\">Nights already analysed")
        assertThat(strings).contains("<string name=\"error_hc_02_action\">Until it is granted, new nights use the accelerometer mask alone.</string>")
        assertThat(flat(textOf("docs/06-interface.md"))).contains("| `E-HC-02` | No access to sleep |")
        val ux = flat(textOf("docs/workings/UX.md"))
        assertThat(ux).doesNotContain("Sleep access revoked").doesNotContain("Restore the permission")
        assertThat(ux).contains("**`E-HC-02` — No access to sleep**")
    }

    @Test
    fun `the GitHub release page offers the free APKs, the Play listing and the licence`() {
        val workflow = flat(textOf(".github/workflows/release.yml"))
        assertThat(workflow).contains("https://play.google.com/store/apps/details?id=me.takohi.pendulum")
        assertThat(workflow).contains("PolyForm Noncommercial 1.0.0")
        assertThat(workflow).contains("signed with a different key")
        assertThat(workflow).doesNotContainIgnoringCase("open source")
    }

    @Test
    fun `the fastlane README lists every App content declaration`() {
        val readme = flat(textOf("fastlane/README.md"))
        for (item in listOf(
            "Content rating", "App access", "Advertising ID", "Target audience", "18 and over",
            "Health & Fitness", "Medical", "closed testing", "Financial features",
        )) assertThat(readme).describedAs(item).contains(item)
        assertThat(readme).doesNotContain("the maintainer's choice; the application is not aimed at children")
    }

    @Test
    fun `the two sources carry two signatures, and the texts say so`() {
        val site = flat(textOf("docs-site/index.html"))
        assertThat(site).doesNotContain("need not be signed with the same key")
        assertThat(site).contains("Google Play signs its copies with a key of its own")
        val release = flat(textOf("docs/09-release.md"))
        assertThat(release).doesNotContain("Play may sign with its own key")
        assertThat(release).contains("Google Play signs its copies with a key of its own")
    }

    @Test
    fun `the users of the old package are told how to move`() {
        for (path in listOf("docs/09-release.md", "docs-site/index.html", ".github/workflows/release.yml")) {
            val text = flat(textOf(path))
            assertThat(text).describedAs(path).contains("com.pendulum")
            assertThat(text).describedAs(path).contains("me.takohi.pendulum")
            assertThat(text).describedAs(path).containsIgnoringCase("uninstall")
            assertThat(text).describedAs(path).containsIgnoringCase("export")
        }
        assertThat(flat(textOf("docs/09-release.md"))).doesNotContain("distributed by sideloading rather than through a store")
    }

    @Test
    fun `the privacy page states the rights and who exercises them`() {
        val page = flat(textOf("docs-site/privacy.html"))
        for (item in listOf("access", "rectification", "erasure", "supervisory authority")) {
            assertThat(page).describedAs(item).contains(item)
        }
        assertThat(page).contains("you exercise them yourself")
    }

    @Test
    fun `the release workflow checks the release manifests before signing`() {
        val workflow = textOf(".github/workflows/release.yml")
        assertThat(workflow).contains("tools/ci/verifier-manifestes.py")
        assertThat(workflow.indexOf("tools/ci/verifier-manifestes.py"))
            .isLessThan(workflow.indexOf("- name: Build signed artifacts"))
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
