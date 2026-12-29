package com.pendulum.phone.ingest

import android.content.Context
import com.pendulum.format.ChunkHeader
import com.pendulum.format.ChunkReader
import com.pendulum.phone.db.ChunkEntity
import com.pendulum.phone.db.PendulumDatabase
import com.pendulum.phone.db.TelemetryPointEntity
import java.io.File

/**
 * The telemetry of a night on **one** time base, whatever happened to the watch in the middle.
 *
 * Both clocks of a point — `elapsedRealtimeNs` and `sensorTsNs` — start again near zero when the
 * watch restarts, and the night carries on under the same identifier. Read as they are, the points
 * after a restart sort before the others: the battery line was fitted on a night folded over
 * itself, and the metrology band was drawn hours off its place. [SessionReassembler] bridges the
 * same restart for the signal; this does it for the telemetry.
 *
 * Nothing is written: the table stays the image of the `TLM!` blocks, and the correction is made on
 * reading, from the chunk files, which are the only place where a point is still next to the header
 * that says which boot it belongs to.
 */
object TelemetryTimeline {

    suspend fun ofNight(context: Context, db: PendulumDatabase, sessionHex: String): List<TelemetryPointEntity> {
        val points = db.telemetryDao().ofSession(sessionHex)
        if (points.isEmpty() || !restarted(db.chunkDao().ofSession(sessionHex))) return points
        // An unreadable file must not cost the screen: the points of the table are then returned.
        return runCatching { bridged(sessionHex, ChunkStore(context).listChunkFiles(sessionHex)) }
            .getOrNull()?.takeIf { it.isNotEmpty() } ?: points
    }

    /** The sensor clock only goes backwards between two chunks across a restart of the watch. */
    internal fun restarted(chunks: List<ChunkEntity>): Boolean =
        chunks.filter { it.tFirstNs > 0L }.sortedBy { it.idx }
            .zipWithNext().any { (a, b) -> b.tFirstNs < a.tFirstNs }

    /**
     * @param files the chunks in index order. The wall clock is used across a restart, and there
     *   only: the two boots share no other clock (see `SessionReassembler.bridgeEpoch`).
     */
    internal fun bridged(sessionHex: String, files: List<File>): List<TelemetryPointEntity> {
        val out = ArrayList<TelemetryPointEntity>()
        var prev: ChunkHeader? = null
        var elapsedOffset = 0L
        var sensorOffset = 0L
        for (file in files) {
            file.inputStream().buffered().use { input ->
                ChunkReader.forEachBlock(
                    input,
                    onHeader = { h ->
                        prev?.takeIf { h.startElapsedRealtimeNs < it.startElapsedRealtimeNs }?.let { p ->
                            // Never backwards, even if the watch set its clock back after starting.
                            val wallNs = ((h.startWallMs - p.startWallMs) * 1_000_000L).coerceAtLeast(0L)
                            val lastElapsed = out.lastOrNull()?.elapsedRealtimeNs ?: Long.MIN_VALUE
                            val start = maxOf(p.startElapsedRealtimeNs + elapsedOffset + wallNs, lastElapsed)
                            val moved = start - (p.startElapsedRealtimeNs + elapsedOffset)
                            sensorOffset += p.firstEventTimestampNs + moved - h.firstEventTimestampNs
                            elapsedOffset = start - h.startElapsedRealtimeNs
                        }
                        prev = h
                    },
                    onTelemetry = { point ->
                        val e = TelemetryAdapter.toEntity(sessionHex, point)
                        out += e.copy(
                            elapsedRealtimeNs = e.elapsedRealtimeNs + elapsedOffset,
                            // Zero says "no sample seen yet" and stays zero.
                            sensorTsNs = if (e.sensorTsNs > 0L) e.sensorTsNs + sensorOffset else 0L,
                        )
                    },
                ) { }
            }
        }
        return out
    }
}
