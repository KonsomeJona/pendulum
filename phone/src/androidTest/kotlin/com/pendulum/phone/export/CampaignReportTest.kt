package com.pendulum.phone.export

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pendulum.phone.data.TrendState
import com.pendulum.phone.db.ComparabilityRule
import com.pendulum.phone.db.ComparableNight
import com.pendulum.phone.ui.model.Aggregate
import com.pendulum.phone.ui.model.Mapping
import com.pendulum.phone.ui.model.NightState
import com.pendulum.phone.ui.model.NightUi
import com.pendulum.phone.ui.text.UiText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * The physician's report of a campaign whose last night has not been looked at yet, the ordinary
 * case. The medians are those of the trend screen, that night included; its own row stays masked.
 */
@RunWith(AndroidJUnit4::class)
class CampaignReportTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun oneNightNotLookedAt_keepsTheMedians_andMasksItsRow() {
        val rhythms = listOf(20.0, 21.0, 23.0, 24.75)
        val counts = listOf(10.0, 12.0, 14.0, 77.25)
        val nights = rhythms.indices.map { night(it, rhythms[it], counts[it], revealed = it != 3) }
        val report = export(
            TrendState(
                nights = rhythms.indices.map { row(it, rhythms[it], counts[it], revealed = it != 3) },
                aggregatableNights = nights,
                nightsWithFittedRhythm = 4,
                rhythm = Mapping.aggregate(Aggregate.Quantity.RHYTHM_SECONDS, nights) { it.fundamentalSec },
                count = Mapping.aggregate(Aggregate.Quantity.HOURLY_COUNT, nights) { it.plmi },
                customProfile = null,
                mixedHashes = false,
            )
        )

        // Medians of the four nights: (21 + 23) / 2 and (12 + 14) / 2.
        assertTrue(report, section(report, "## Follow-up metric").contains("22.00"))
        assertTrue(report, section(report, "## Hourly count").contains("13.00"))
        val quality = section(report, "## Estimated miss rate")
        assertTrue(report, quality.contains("Estimated miss rate: median 0.05"))
        assertTrue(report, quality.contains("Periodicity index: median 0.58"))

        assertEquals(2, report.split("— (not revealed)").size - 1)
        // In the table only: over four nights the interval of a median can end on the highest one.
        val table = report.lines().filter { it.startsWith("|") }
        assertFalse(report, table.any { it.contains("24.75") || it.contains("77.25") })
    }

    private fun export(state: TrendState): String = ByteArrayOutputStream().also {
        runBlocking {
            ReportExporter.exportCampaign(ctx, state, includeQuestionnaire = false, includeExcluded = true, out = it)
        }
    }.toString("UTF-8")

    private fun section(report: String, title: String): String =
        report.substringAfter(title, "").substringBefore("\n## ")

    private fun row(i: Int, rhythm: Double, count: Double, revealed: Boolean) = NightUi(
        sessionHex = "n$i", readableDate = "$i Aug", shortDay = "$i", start = "23:12", end = "07:01",
        readableSleep = "5 h 12", sleepSource = UiText.Raw("x"), state = NightState.ELIGIBLE, reason = null,
        rhythmSec = rhythm, plmiCount = count, flags = emptyList(), startWallMs = i * DAY_MS,
        revealedAtMs = if (revealed) 1L else null,
    )

    private fun night(i: Int, rhythm: Double, count: Double, revealed: Boolean) = ComparableNight(
        sessionHex = "n$i", startWallMs = i * DAY_MS, zoneId = "Europe/Paris", paramsHash = "h", rule = "AASM_V3",
        maskSource = "HEALTH_CONNECT", gate = Mapping.GATE_FULL, independence = "INDEPENDENT_HC", plmi = count,
        plmiSpt = count, fundamentalSec = rhythm, rhythmValid = true, periodicityIndex = 0.58,
        periodicityValid = true, missRate = 0.05, analysableTstMin = 312.0, analysableMin = 420.0,
        truncated = false, revealedAtMs = if (revealed) 1L else null, comparable = true,
        exclusionReason = ComparabilityRule.OK,
    )

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
