package com.pendulum.phone.ui

import com.pendulum.phone.R
import com.pendulum.phone.ui.model.Aggregate
import com.pendulum.phone.ui.text.plural
import com.pendulum.phone.ui.text.text
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Counted nouns agree with their number.
 *
 * The first morning displayed "1 nights · 0 eligible": every counter was a `<string>` written in
 * the plural, and nothing could make it singular. The fix is `<plurals>`, and this file keeps it
 * from coming back. The scan reads the resource files **of both applications** — the watch has
 * counters too, and its module has no test of its own on its texts.
 */
class PluralsTest {

    /**
     * A number placeholder followed by a counted noun, with at most one word between them
     * ("%2$d eligible nights", "%4$d write freezes"), or by a `%s` that carries the noun
     * ("%3$d %4$s"): in a `<string>`, both can only ever be plural.
     */
    private val countedNoun = Regex(
        """%\d+\${'$'}[ds] (?:[a-z]+ )?(?:nights?|gaps?|minutes?|seconds?|points?|samples?|chunks?|movements?|freezes|months?)\b""" +
            """|%\d+\${'$'}d %\d+\${'$'}s""",
    )

    private fun stringsOf(file: File): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(file.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    private fun resourceFile(module: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "$module/src/main/res/values/strings.xml")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$module/src/main/res/values/strings.xml not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `no string writes a counted noun after a number`() {
        val offenders = listOf("phone", "wear").flatMap { module ->
            val strings = stringsOf(resourceFile(module))
            // Anti-empty guard: a scan that read nothing would pass.
            assertThat(strings).describedAs("strings read from $module").hasSizeGreaterThan(20)
            strings.filterValues { countedNoun.containsMatchIn(it) }.keys.map { "$module:$it" }
        }
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `the scan recognises the defect it exists for`() {
        // Positive witness: the exact string of the first morning, and its quantity-carrying form.
        assertThat(countedNoun.containsMatchIn("%1\$d nights · %2\$d eligible")).isTrue()
        assertThat(countedNoun.containsMatchIn("95%% CI: %1\$s – %2\$s · %3\$d %4\$s")).isTrue()
        assertThat(countedNoun.containsMatchIn("Step %1\$d of %2\$d")).isFalse()
    }

    // ---------------------------------------------------------------------------------
    // The forms, on 0, 1 and 2 — English: `one` for 1 only, `other` for 0 and 2
    // ---------------------------------------------------------------------------------

    @Test
    fun `the home history counter of the first morning`() {
        fun line(n: Int, eligible: Int) = Resources.resolve(plural(R.plurals.home_history_count, n, n, eligible))
        assertThat(line(0, 0)).isEqualTo("0 nights · 0 eligible")
        assertThat(line(1, 0)).isEqualTo("1 night · 0 eligible")
        assertThat(line(2, 1)).isEqualTo("2 nights · 1 eligible")
    }

    @Test
    fun `the gap flag of a night`() {
        fun flag(gaps: Int) = Resources.resolve(plural(R.plurals.nights_flag_gap, gaps, 12, gaps))
        assertThat(flag(0)).isEqualTo("0 gaps · 12 s total")
        assertThat(flag(1)).isEqualTo("1 gap · 12 s total")
        assertThat(flag(2)).isEqualTo("2 gaps · 12 s total")
    }

    @Test
    fun `the provisional position agrees with its nights`() {
        val one = Resources.resolve(Aggregate.Position.Provisional(1).sentence()!!)
        assertThat(one).startsWith("Provisional result over 1 night.")
        assertThat(Resources.resolve(Aggregate.Position.Provisional(2).sentence()!!))
            .startsWith("Provisional result over 2 nights.")
    }

    @Test
    fun `the clipping line agrees on both of its counts`() {
        fun line(samples: Int, minutes: Int) = Resources.resolve(
            text(
                R.string.night_why_clipping_value,
                plural(R.plurals.night_why_clipping_samples, samples, samples.toString()),
                plural(R.plurals.night_why_clipping_minutes, minutes, minutes),
            ),
        )
        assertThat(line(1, 1)).isEqualTo("1 sample over 1 minute")
        assertThat(line(2, 0)).isEqualTo("2 samples over 0 minutes")
    }

    @Test
    fun `the counted nouns of the aggregates carry their number`() {
        fun noun(n: Int) = Resources.resolve(plural(R.plurals.trend_nights_noun_fitted_rhythm, n, n))
        assertThat(noun(0)).isEqualTo("0 nights with an identified rhythm")
        assertThat(noun(1)).isEqualTo("1 night with an identified rhythm")
        assertThat(noun(2)).isEqualTo("2 nights with an identified rhythm")
    }

    @Test
    fun `the counters resolved on screen`() {
        // Resolved by `pluralStringResource` in composition, hence read here at the resource.
        fun form(id: Int, n: Int) = Resources.readPlural(id, n)
        assertThat(String.format(java.util.Locale.UK, form(R.plurals.waking_counter, 1), 1, 1, 0))
            .isEqualTo("1 night recorded · 1 eligible · 0 excluded (see Nights)")
        assertThat(String.format(java.util.Locale.UK, form(R.plurals.waking_counter, 0), 0, 0, 0))
            .isEqualTo("0 nights recorded · 0 eligible · 0 excluded (see Nights)")
        assertThat(String.format(java.util.Locale.UK, form(R.plurals.tonight_row_battery_value, 1), 80, 1))
            .isEqualTo("80%  ·  1 gap")
        assertThat(String.format(java.util.Locale.UK, form(R.plurals.export_eligible_nights, 2), 2))
            .isEqualTo("2 eligible nights")
        assertThat(String.format(java.util.Locale.UK, form(R.plurals.trend_nights_counter, 1), 1, 3))
            .isEqualTo("1 night out of 3")
    }

    @Test
    fun `every plural has both English forms and the same placeholders in each`() {
        val placeholder = Regex("""%\d+\${'$'}[a-z]""")
        val files = listOf("phone", "wear").map { resourceFile(it) }
        val all = files.flatMap { file ->
            Regex("""<plurals name="([^"]+)"[^>]*>(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(file.readText())
                .map { block ->
                    block.groupValues[1] to
                        Regex("""<item quantity="([a-z]+)">(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
                            .findAll(block.groupValues[2])
                            .associate { it.groupValues[1] to it.groupValues[2] }
                }
                .toList()
        }
        assertThat(all).describedAs("plurals read").hasSizeGreaterThan(20)
        all.forEach { (name, forms) ->
            assertThat(forms.keys).describedAs(name).containsExactlyInAnyOrder("one", "other")
            assertThat(placeholder.findAll(forms.getValue("one")).map { it.value }.toSet())
                .describedAs("placeholders of $name")
                .isEqualTo(placeholder.findAll(forms.getValue("other")).map { it.value }.toSet())
        }
        // The watch's one counter, read here since `:wear` has no text test of its own.
        val wear = all.toMap().getValue("pending_sync_line")
        assertThat(wear.getValue("one")).isEqualTo("%1\$d chunk awaiting sync")
    }
}
