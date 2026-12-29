package com.pendulum.phone.ingest

import com.pendulum.format.ChunkFormat
import com.pendulum.format.ChunkHeader
import com.pendulum.format.ChunkWriter
import com.pendulum.format.TelemetryPoint
import com.pendulum.phone.db.ChunkEntity
import com.pendulum.phone.ui.model.BatterySlope
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * The telemetry of a night during which the watch restarted. Both of its clocks start again near
 * zero: read as they are, the second half of the night sorted before the first.
 */
class TelemetryTimelineTest {

    @TempDir
    lateinit var dir: File

    private companion object {
        const val HEX = "000102030405060708090a0b0c0d0e0f"
        const val MIN_NS = 60_000_000_000L
        const val WALL_MS = 1_700_000_000_000L
        /** Two hours of uptime before the night. */
        const val FIRST_BOOT_NS = 120 * MIN_NS
    }

    private fun chunk(idx: Int, elapsedNs: Long, wallMs: Long, minutes: IntRange, chargeAt: (Int) -> Int): File {
        val file = File(dir, "%05d.pendulum".format(idx))
        file.outputStream().buffered().use { os ->
            val w = ChunkWriter(
                os,
                ChunkHeader(
                    sessionUuid = ByteArray(16) { it.toByte() }, chunkIndex = idx, nominalRateHz = 50,
                    startWallMs = wallMs, startElapsedRealtimeNs = elapsedNs, firstEventTimestampNs = elapsedNs,
                    sensorResolution = 0.0023956f, sensorMaxRange = 78.4532f, fifoMaxEventCount = 3000,
                    modeFlags = ChunkFormat.MODE_WAKEUP_SENSOR, tzOffsetMin = 0,
                ),
            )
            for (m in minutes) w.writeTelemetry(point(elapsedNs + m * MIN_NS, chargeAt(m)))
            w.finish()
        }
        return file
    }

    private fun point(ns: Long, chargeUah: Int) = TelemetryPoint(
        elapsedRealtimeNs = ns, sensorTsNs = ns, batteryChargeUah = chargeUah, maxIntervalUs = 0, fsyncTotalUs = 0,
        fsyncMaxUs = 0, temperatureDeciC = 300, measuredRateCentiHz = 5_000, jitterStdUs = 0, clippedSamples = 0,
        fsyncCount = 0, batteryPct = (chargeUah / 4_000).coerceIn(0, 100), offBody = 0, charging = false,
    )

    @Test
    fun `without a restart the points are left where they are`() {
        val a = chunk(0, FIRST_BOOT_NS, WALL_MS, 0..14) { 400_000 }
        val b = chunk(1, FIRST_BOOT_NS + 15 * MIN_NS, WALL_MS + 15 * 60_000L, 0..14) { 390_000 }

        val points = TelemetryTimeline.bridged(HEX, listOf(a, b))

        assertThat(points.map { it.elapsedRealtimeNs })
            .isEqualTo((0..29).map { FIRST_BOOT_NS + it * MIN_NS })
    }

    @Test
    fun `after a restart the points follow, at the distance the wall clock gives`() {
        // One hour of night, then the watch comes back 62 minutes after the start of the chunk.
        val a = chunk(0, FIRST_BOOT_NS, WALL_MS, 0..59) { 400_000 - it * 300 }
        val b = chunk(1, 3_000_000_000L, WALL_MS + 62 * 60_000L, 0..59) { 400_000 - (62 + it) * 300 }

        val points = TelemetryTimeline.bridged(HEX, listOf(a, b))

        assertThat(points.map { it.elapsedRealtimeNs }).isSorted()
        assertThat(points.map { it.sensorTsNs }).isSorted()
        assertThat(points[60].elapsedRealtimeNs).isEqualTo(FIRST_BOOT_NS + 62 * MIN_NS)
        assertThat(points[60].sensorTsNs).isEqualTo(FIRST_BOOT_NS + 62 * MIN_NS)
        // 300 µAh a minute on the whole night, 18 000 an hour: the line is no longer fitted on a
        // night folded over itself.
        val slope = checkNotNull(BatterySlope.of(points, 8.0)).slopeUahPerH
        assertThat(slope).isCloseTo(-18_000.0, Offset.offset(1.0))
    }

    @Test
    fun `a restart is a sensor clock that goes back between two chunks`() {
        assertThat(TelemetryTimeline.restarted(listOf(row(1, 200L), row(0, 100L)))).isFalse()
        assertThat(TelemetryTimeline.restarted(listOf(row(0, 200L), row(1, 100L)))).isTrue()
        // A chunk with no sample has no instant, and says nothing.
        assertThat(TelemetryTimeline.restarted(listOf(row(0, 200L), row(1, 0L), row(2, 300L)))).isFalse()
    }

    private fun row(idx: Int, tFirstNs: Long) = ChunkEntity(
        sessionHex = HEX, idx = idx, path = "", size = 0, crc32 = 0, sampleCount = 0, tFirstNs = tFirstNs,
        tLastNs = tFirstNs, flagsOr = 0, complete = true, receivedAtMs = 0,
    )
}
