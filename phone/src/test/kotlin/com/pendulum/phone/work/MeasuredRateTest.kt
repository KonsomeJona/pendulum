package com.pendulum.phone.work

import com.pendulum.algo.model.SampleBlock
import com.pendulum.algo.model.SimpleBlock
import kotlin.random.Random
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test

/**
 * `fsMeasuredHz` is what the sensor delivered. It used to receive the rate of the resampling grid,
 * which is a constant: every night read "50.0 Hz", and the frequency row of the P1 gate could only
 * pass.
 */
class MeasuredRateTest {

    @Test
    fun `the rate recorded is the sensor's, and the grid keeps its own`() {
        val r = analyse(blocks(hz = 51.7, nominal = 50, count = 40))
        assertThat(r.fsMeasuredHz).isCloseTo(51.7, Offset.offset(0.01))
        assertThat(r.fsHz).isEqualTo(50.0)
    }

    @Test
    fun `a night that fell back to 25 Hz for most of its samples is measured at 25`() {
        val before = blocks(hz = 50.0, nominal = 50, count = 10)
        val after = blocks(hz = 25.1, nominal = 25, count = 40, fromNs = before.last().tLastNs + 1_000_000_000L)
        assertThat(analyse(before + after).fsMeasuredHz).isCloseTo(25.1, Offset.offset(0.01))
    }

    @Test
    fun `no block kept is no rate measured, and not the nominal one`() {
        // Asked for 50, delivered 25: rejected by the integrity check, every one of them.
        assertThat(analyse(blocks(hz = 25.0, nominal = 50, count = 10)).fsMeasuredHz).isNull()
    }

    private fun analyse(blocks: List<SampleBlock>) = NightAnalyzer.analyze(
        blocks = blocks,
        nominalRateHz = 50,
        sessionClosedCleanly = true,
        hcWindows = null,
        diary = null,
        baselineGainG = null,
    )

    private fun blocks(hz: Double, nominal: Int, count: Int, fromNs: Long = 1_000_000_000L): List<SampleBlock> {
        val rnd = Random(7)
        val stepNs = 1e9 / hz
        return List(count) { b ->
            val first = fromNs + Math.round(b * SAMPLES * stepNs)
            SimpleBlock(
                tFirstNs = first,
                tLastNs = first + Math.round((SAMPLES - 1) * stepNs),
                x = FloatArray(SAMPLES) { rnd.nextFloat() * 0.002f },
                y = FloatArray(SAMPLES) { rnd.nextFloat() * 0.002f },
                z = FloatArray(SAMPLES) { 1f + rnd.nextFloat() * 0.002f },
                flags = 0,
                nominalHz = nominal.toDouble(),
            )
        }
    }

    private companion object {
        const val SAMPLES = 512
    }
}
