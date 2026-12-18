package com.pendulum.wear.record

import com.pendulum.format.ChunkHeader
import com.pendulum.format.ChunkReader
import com.pendulum.format.ChunkWriter
import com.pendulum.format.wire.StopReason
import com.pendulum.wear.Watchdog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.TimeZone

/**
 * A night that crashed at 3 a.m. and that nothing resumed, the watch put on its charger in the
 * morning and no START after (revue lot refonte-2, constat 2): the watchdog hands its close over
 * once the night is past its time, the close seals the chunk being written at the crash, counts it
 * and announces the night CRASH, ending at its last block.
 */
class CrashedNightOnChargerTest {

    @TempDir
    lateinit var dir: File

    private val nights = MemoryNights()

    @AfterEach
    fun clean() = SessionCustody.forgetStops()

    private fun at(day: Int, h: Int, m: Int = 0) =
        LocalDateTime.of(2026, 12, day, h, m).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test
    @DisplayName("crashed at 03:00, on the charger at 07:00, no START: closed CRASH at 03:00, its last chunk sealed and counted")
    fun `the watchdog closes a crashed night`() {
        val start = at(17, 23)
        val marker = SessionMarker(
            sessionHex = "aa",
            startWallMs = start,
            plannedStopWallMs = StopConditions.plannedStopWallMs(start, 600, TimeZone.getTimeZone("UTC")),
            lastChunkIndex = 46,
            modeFlags = 0,
            nominalRateHz = 50,
            zoneId = "UTC",
            stopAtLocalMinutes = 600,
        )
        nights.open(marker)
        // The chunk being written at 03:00: four blocks, no end marker. Its last block ends at
        // 03:00:00.000 exactly (first sample + 11.54 s).
        val chunk = chunkBeingWritten(File(dir, "aa"), idx = 47, startWallMs = at(18, 3) - 11_540L)

        // 07:00 off the charger, the night still within its time: the watchdog tries a resume.
        assertThat(Watchdog.decide(marker, running = false, nowMs = at(18, 7), charging = false)).isEqualTo(Watchdog.Decision.Resume)
        // 07:00 on the charger for a minute: the night is over, as the resume after a reboot already
        // says, and its close is handed over rather than retried until 10:00 (revue finale,
        // constat 6).
        assertThat(Watchdog.decide(marker, running = false, nowMs = at(18, 7), charging = true, chargingForMs = 60_000L)).isEqualTo(Watchdog.Decision.Close("aa"))
        // 09:15, past the ten hours, off the charger: the close is handed over too.
        val now = at(18, 9, 15)
        assertThat(Watchdog.decide(marker, running = false, nowMs = now, charging = false)).isEqualTo(Watchdog.Decision.Close("aa"))
        assertThat(
            SessionCustody.sweep(nights, dirExists = { true }, nowMs = now, resumable = { BootReceiver.resumeAllowed(it, now, isCharging = true) }),
        ).containsExactly("aa")

        val announced = ArrayList<NightRecord>()
        val outcome = SessionCustody.closeCrashed("aa", File(dir, "aa"), nights, put = { announced += it }, nowMs = { now })

        assertThat(outcome).isEqualTo(SessionCustody.CrashClose.CLOSED)
        assertThat(announced.single().close).isEqualTo(NightClose(48, at(18, 3), StopReason.CRASH))
        assertThat(nights.state("aa")).isEqualTo(NightState.CLOSED)
        // Sealed in place: the catch-up that the close enqueues can push it.
        assertThat(chunk.inputStream().use { ChunkReader.forEachBlock(it) {}.complete }).isTrue()
    }

    private fun chunkBeingWritten(d: File, idx: Int, startWallMs: Long): File {
        val n = 128
        val out = ByteArrayOutputStream()
        val w = ChunkWriter(
            out,
            ChunkHeader(
                sessionUuid = ByteArray(16), chunkIndex = idx, nominalRateHz = 50,
                startWallMs = startWallMs, startElapsedRealtimeNs = 0L, firstEventTimestampNs = 0L,
                sensorResolution = 0.0023956f, sensorMaxRange = 78.4532f, fifoMaxEventCount = 3000,
                modeFlags = 0, tzOffsetMin = 0,
            ),
        )
        repeat(4) { k ->
            val t0 = k * 3_000_000_000L
            w.writeBlock(FloatArray(n), FloatArray(n), FloatArray(n), n, t0, t0 + (n - 1) * 20_000_000L, 0)
        }
        return File(d.apply { mkdirs() }, "%05d.pendulum".format(idx)).apply { writeBytes(out.toByteArray()) }
    }
}
