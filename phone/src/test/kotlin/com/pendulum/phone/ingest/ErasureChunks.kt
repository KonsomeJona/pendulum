package com.pendulum.phone.ingest

import com.pendulum.format.ChunkFormat
import com.pendulum.format.ChunkHeader
import com.pendulum.format.ChunkWriter
import java.io.ByteArrayOutputStream
import java.io.File

/** Real chunk files for the erasure tests: a header that dates the chunk, and one block. */
internal object ErasureChunks {

    fun bytes(idx: Int, startWallMs: Long, sensorResolution: Float = 0.0023956f): ByteArray {
        val out = ByteArrayOutputStream()
        val w = ChunkWriter(
            out,
            ChunkHeader(
                sessionUuid = ByteArray(16) { it.toByte() },
                chunkIndex = idx,
                nominalRateHz = 50,
                startWallMs = startWallMs,
                startElapsedRealtimeNs = 1_000_000_000L,
                firstEventTimestampNs = 1_000_000_000L,
                sensorResolution = sensorResolution,
                sensorMaxRange = 78.4532f,
                fifoMaxEventCount = 3000,
                modeFlags = ChunkFormat.MODE_WAKEUP_SENSOR,
                tzOffsetMin = 0,
            ),
        )
        val n = 16
        w.writeBlock(
            FloatArray(n), FloatArray(n), FloatArray(n) { ChunkFormat.G_IN_MS2.toFloat() },
            n, 1_000_000_000L, 1_000_000_000L + (n - 1) * 20_000_000L, 0,
        )
        w.finish()
        return out.toByteArray()
    }

    fun write(root: File, hex: String, idx: Int, startWallMs: Long, sensorResolution: Float = 0.0023956f): File =
        File(root, "$hex/%05d.pendulum".format(idx)).apply {
            parentFile!!.mkdirs()
            writeBytes(bytes(idx, startWallMs, sensorResolution))
        }
}
