package com.pendulum.format

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Sealing a chunk whose end marker was never written (A3).
 *
 * A process killed in the middle of a chunk leaves a file without its end marker. The phone
 * never acknowledges such a file (F-13/F-37), so the watch never sends it and never deletes it:
 * the signal it holds is lost and the file counts against the backlog cap for ever. Sealing keeps
 * every block the reader can decode, drops the partial tail, and writes the end marker the writer
 * would have written for exactly those blocks.
 */
class ChunkRepairTest {

    private val stepNs = 20_000_000L
    private val n = 128

    private fun header() = ChunkHeader(
        sessionUuid = ByteArray(16) { it.toByte() },
        chunkIndex = 3,
        nominalRateHz = 50,
        startWallMs = 1_753_600_000_000L,
        startElapsedRealtimeNs = 123_456_789_000L,
        firstEventTimestampNs = 987_654_321_000L,
        sensorResolution = 0.0023956f,
        sensorMaxRange = 78.4532f,
        fifoMaxEventCount = 3000,
        modeFlags = 0,
        tzOffsetMin = 60,
    )

    private fun marker(k: Int): Float = ChunkFormat.toMs2(k.toShort())

    private fun point() = TelemetryPoint(
        elapsedRealtimeNs = 1L,
        sensorTsNs = 2L,
        batteryChargeUah = 3,
        maxIntervalUs = 4L,
        fsyncTotalUs = 5L,
        fsyncMaxUs = 6L,
        temperatureDeciC = 300,
        measuredRateCentiHz = 5000,
        jitterStdUs = 7,
        clippedSamples = 0,
        fsyncCount = 1,
        batteryPct = 80,
        offBody = TelemetryPoint.OFF_BODY_WORN,
        charging = false,
    )

    private fun ChunkWriter.flat(k: Int) {
        val t0 = k * 3_000_000_000L
        writeBlock(
            FloatArray(n) { marker(k + 1) }, FloatArray(n), FloatArray(n),
            n, t0, t0 + (n - 1) * stepNs, 0,
        )
    }

    private val blockSize = ChunkFormat.BLOCK_HEADER_SIZE + n * ChunkFormat.BYTES_PER_SAMPLE
    private val pointSize = ChunkFormat.TELEMETRY_HEADER_SIZE + ChunkFormat.TELEMETRY_POINT_SIZE

    /** Header, two blocks, one telemetry point, two more blocks; no end marker. */
    private fun unfinished(): ByteArray {
        val out = ByteArrayOutputStream()
        val w = ChunkWriter(out, header())
        w.flat(0); w.flat(1)
        w.writeTelemetry(point())
        w.flat(2); w.flat(3)
        return out.toByteArray()
    }

    private fun read(bytes: ByteArray) = ChunkReader.read(ByteArrayInputStream(bytes))

    @Test
    @DisplayName("a chunk cut in the middle of its fourth block is sealed with the three whole ones")
    fun `truncated in the middle of a block`() {
        val cut = unfinished().let { it.copyOf(it.size - 200) }
        assertThat(read(cut).scan.complete).isFalse()

        val sealed = ChunkRepair.seal(cut)!!

        val r = read(sealed)
        assertThat(r.scan.complete).isTrue()
        assertThat(r.scan.damagedRanges).isEmpty()
        assertThat(r.scan.blockCount).isEqualTo(3)
        assertThat(r.scan.declaredBlockCount).isEqualTo(3)
        assertThat(r.scan.decodedSampleCount).isEqualTo(3L * 128)
        assertThat(r.scan.declaredSampleCount).isEqualTo(3L * 128)
        assertThat(r.scan.telemetryPointCount).isEqualTo(1)
        assertThat(r.scan.declaredTelemetryPointCount).isEqualTo(1)
        assertThat(r.scan.lostBlocks).isEqualTo(0)
        assertThat(r.blocks.map { it.x[0] }).containsExactly(marker(1), marker(2), marker(3))
        assertThat(r.header.chunkIndex).isEqualTo(3)
        // The valid prefix, unchanged, then the end marker: nothing is re-encoded.
        val prefix = ChunkFormat.HEADER_SIZE + 3 * blockSize + pointSize
        assertThat(sealed.size).isEqualTo(prefix + ChunkFormat.FOOTER_SIZE)
        assertThat(sealed.copyOf(prefix)).isEqualTo(cut.copyOf(prefix))
    }

    @Test
    @DisplayName("a chunk cut exactly between two blocks keeps all of them")
    fun `truncated on a block boundary`() {
        val whole = unfinished()
        val sealed = ChunkRepair.seal(whole)!!
        val r = read(sealed)
        assertThat(r.scan.complete).isTrue()
        assertThat(r.scan.blockCount).isEqualTo(4)
        assertThat(r.scan.declaredBlockCount).isEqualTo(4)
        assertThat(sealed.size).isEqualTo(whole.size + ChunkFormat.FOOTER_SIZE)
    }

    @Test
    @DisplayName("a kill in the middle of the end marker: the marker is written again")
    fun `truncated inside the end marker`() {
        val out = ByteArrayOutputStream()
        val w = ChunkWriter(out, header())
        w.flat(0); w.flat(1)
        w.finish()
        val cut = out.toByteArray().let { it.copyOf(it.size - 10) }
        assertThat(read(cut).scan.complete).isFalse()

        val r = read(ChunkRepair.seal(cut)!!)
        assertThat(r.scan.complete).isTrue()
        assertThat(r.scan.blockCount).isEqualTo(2)
        assertThat(r.scan.declaredBlockCount).isEqualTo(2)
    }

    @Test
    @DisplayName("a complete chunk is left alone")
    fun `complete chunk`() {
        val out = ByteArrayOutputStream()
        val w = ChunkWriter(out, header())
        w.flat(0)
        w.finish()
        assertThat(ChunkRepair.seal(out.toByteArray())).isNull()
    }

    @Test
    @DisplayName("nothing to save: header only, or an unreadable header")
    fun `nothing to save`() {
        val out = ByteArrayOutputStream()
        ChunkWriter(out, header())
        assertThat(ChunkRepair.seal(out.toByteArray())).isNull()
        assertThat(ChunkRepair.seal(ByteArray(40))).isNull()
    }

    @Test
    @DisplayName("the end marker is recognised from the last 32 bytes alone (revue lot 1, constat 4)")
    fun `end marker from the tail`() {
        val out = ByteArrayOutputStream()
        val w = ChunkWriter(out, header())
        w.flat(0)
        w.finish()
        val complete = out.toByteArray()
        val tail = complete.copyOfRange(complete.size - 32, complete.size)
        assertThat(ChunkRepair.isEndMarker(tail)).isTrue()

        // A sealed chunk carries the same marker.
        val sealed = ChunkRepair.seal(unfinished())!!
        assertThat(ChunkRepair.isEndMarker(sealed.copyOfRange(sealed.size - 32, sealed.size))).isTrue()

        val cut = unfinished()
        assertThat(ChunkRepair.isEndMarker(cut.copyOfRange(cut.size - 32, cut.size))).isFalse()
        // One bit flipped in the counts: the CRC no longer matches.
        assertThat(ChunkRepair.isEndMarker(tail.copyOf().also { it[9] = (it[9].toInt() xor 1).toByte() })).isFalse()
        assertThat(ChunkRepair.isEndMarker(tail.copyOf(31))).isFalse()
    }
}
