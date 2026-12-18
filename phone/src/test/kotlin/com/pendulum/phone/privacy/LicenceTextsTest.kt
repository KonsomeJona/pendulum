package com.pendulum.phone.privacy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest

/**
 * The licence, and what the public texts say about it (decision of 2026-12-19: the code moves from
 * AGPL-3.0 to PolyForm Noncommercial 1.0.0, commercial use reserved to the author).
 *
 * "Open source" has a precise meaning a noncommercial licence does not meet; a listing or a page
 * that still says it would promise a right the licence no longer grants. Every assertion on an
 * absence is paired with one on the sentence that replaced it, so that an emptied file cannot pass.
 */
class LicenceTextsTest {

    private val notice = "Required Notice: Copyright 2026 Jonathan Odul (https://github.com/KonsomeJona/pendulum)"

    /** SHA-256 of `PolyForm-Noncommercial-1.0.0.md`, polyformproject/polyform-licenses, branch 1.0.0. */
    private val officialSha256 = "c0ea4a896d2c8c394b29f9427589996db826cd501c512279ff0ed3ef48fabbe5"

    private val publicTexts = listOf(
        "README.md",
        "docs-site/index.html",
        "docs-site/privacy.html",
        "fastlane/metadata/android/en-US/full_description.txt",
        "fastlane/metadata/android/en-US/short_description.txt",
        "fastlane/metadata/android/fr-FR/full_description.txt",
        "fastlane/metadata/android/fr-FR/short_description.txt",
    )

    /** Sentences that use the words about something other than Pendulum. */
    private val otherSubjects = listOf(
        "No consumer application or open-source project performing this measurement was found",
    )

    @Test
    fun `LICENSE is the PolyForm Noncommercial 1_0_0 text, word for word, under its required notice`() {
        val licence = textOf("LICENSE")
        assertThat(licence.lineSequence().first()).isEqualTo(notice)
        val body = licence.substringAfter("$notice\n\n")
        assertThat(body).startsWith("# PolyForm Noncommercial License 1.0.0\n")
        assertThat(sha256(body)).isEqualTo(officialSha256)
        assertThat(licence).doesNotContain("GNU AFFERO GENERAL PUBLIC LICENSE")
    }

    @Test
    fun `no public text calls Pendulum open source`() {
        for (path in publicTexts) {
            var text = flat(textOf(path))
            for (sentence in otherSubjects) text = text.replace(sentence, "")
            assertThat(text).describedAs(path).doesNotContainPattern("(?i)open[- ]?source")
            assertThat(text).describedAs(path).doesNotContainPattern("(?i)logiciel libre")
        }
    }

    @Test
    fun `the public texts name the new licence, and the repository keeps v0_3_0 under the AGPL`() {
        for (path in listOf("README.md", "docs-site/index.html",
                "fastlane/metadata/android/en-US/full_description.txt",
                "fastlane/metadata/android/fr-FR/full_description.txt")) {
            val text = flat(textOf(path))
            assertThat(text).describedAs(path).contains("PolyForm Noncommercial 1.0.0")
        }
        // The listings have no room left under 4 000 characters; the repository and the site say it.
        // Not only the tagged releases: main was public under the AGPL up to 25d23a9, so the note names
        // that commit too (revue v0.3.1, constat 1).
        for (path in listOf("README.md", "docs-site/index.html", "docs-site/privacy.html", "LICENSE-docs",
                "CONTRIBUTING.md", ".github/workflows/release.yml")) {
            val text = flat(textOf(path))
            assertThat(text).describedAs(path).contains("25d23a9")
            assertThat(text).describedAs(path).doesNotContainPattern("(up to and including v0\\.3\\.0|jusqu'a v0\\.3\\.0 incluse|Releases up to 0\\.3\\.0|v0\\.3\\.0 and earlier remain)")
        }
        assertThat(flat(textOf("README.md"))).contains("source-available, free for non-commercial use")
        assertThat(flat(textOf("fastlane/metadata/android/en-US/full_description.txt")))
            .contains("Source-available, free for non-commercial use (PolyForm Noncommercial 1.0.0); commercial use reserved to the author.")
        assertThat(flat(textOf("fastlane/metadata/android/fr-FR/full_description.txt")))
            // Escaped: the repository writes without accents (tools/ci/verifier-traduction.py).
            .contains("Code source ouvert \u00e0 la lecture, libre pour un usage non commercial (PolyForm Noncommercial 1.0.0) ; usage commercial r\u00e9serv\u00e9 \u00e0 l'auteur.")
        assertThat(textOf("docs-site/index.html"))
            .doesNotContain("\"license\": \"https://www.gnu.org/licenses/agpl-3.0.html\"")
            .contains("\"license\": \"https://polyformproject.org/licenses/noncommercial/1.0.0/\"")
    }

    @Test
    fun `the documentation licence points at the new code licence`() {
        val docs = flat(textOf("LICENSE-docs"))
        assertThat(docs).doesNotContain("Le code source, lui, est sous licence AGPL-3.0 : voir le fichier LICENSE.")
        assertThat(docs).contains("PolyForm Noncommercial 1.0.0")
        assertThat(docs).contains("licence commerciale distincte")
    }

    @Test
    fun `CONTRIBUTING says outside code contributions are not accepted, issues are`() {
        val contributing = flat(textOf("CONTRIBUTING.md"))
        assertThat(contributing).doesNotContain("Contributions are accepted under the licence of the files they touch")
        assertThat(contributing).contains("External code contributions are not accepted for now")
        assertThat(contributing).contains("written agreement")
    }

    private fun sha256(s: String) =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun flat(s: String) = s.replace("&rsquo;", "'").replace(Regex("\\s+"), " ")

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
