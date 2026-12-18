package com.pendulum.phone.privacy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The questionnaire is named for what it asks, not as a screening (revue Neon n°3).
 *
 * "Screening" is the vocabulary of detecting a disease, which this application says it does not
 * do (`fastlane/README.md`: the regulator judges the claimed purpose, not the small print), and
 * "makes restless legs syndrome less likely" put a probability of disease on a single answer. The
 * wording seen by the user, by the physician and on the privacy page says "questionnaire" and
 * reports the answer.
 *
 * The stored identifier `screening-single` (`KIND` in `ui/ViewModels.kt`) is not wording: it is
 * written in the database and in exported bundles, and renaming it would orphan the answers
 * already given.
 */
class QuestionnaireWordingTest {

    private fun flat(s: String) = s.replace("&rsquo;", "'").replace(Regex("\\s+"), " ")

    /** The user-visible values only: the comments of `strings.xml` may name what was removed. */
    private val stringValues = Regex("""<string name="[^"]+"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        .findAll(textOf("phone/src/main/res/values/strings.xml"))
        .joinToString("\n") { it.groupValues[1] }

    @Test
    fun `no visible string calls the questionnaire a screening or weighs the syndrome`() {
        assertThat(stringValues.lowercase()).doesNotContain("screening")
        assertThat(stringValues).doesNotContain("less likely")
        assertThat(stringValues).contains("does not rule out restless legs syndrome")
    }

    @Test
    fun `the physician report and the privacy page do not call it a screening`() {
        val report = flat(textOf("phone/src/main/kotlin/com/pendulum/phone/export/ReportExporter.kt"))
        assertThat(report).doesNotContain("## Screening questionnaire")
        assertThat(report).doesNotContain("is a screening tool")
        assertThat(report).contains("## Symptom questionnaire")
        // The stored kind is mapped to a label, not printed raw into the physician's document.
        assertThat(report).doesNotContain("`${'$'}{q.kind}`")
        assertThat(report).contains("\"screening-single\" -> \"single question\"")
        val page = flat(textOf("docs-site/privacy.html"))
        assertThat(page.lowercase()).doesNotContain("screening")
        assertThat(page).contains("The symptom questionnaire")
    }

    @Test
    fun `the stored identifier is unchanged`() {
        assertThat(textOf("phone/src/main/kotlin/com/pendulum/phone/ui/ViewModels.kt"))
            .contains("const val KIND = \"screening-single\"")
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
