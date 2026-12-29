package com.pendulum.phone.export

import android.content.Context
import com.pendulum.phone.db.HcSnapshotEntity
import com.pendulum.phone.db.NightContextEntity
import com.pendulum.phone.db.NightSessionEntity
import com.pendulum.phone.db.PendulumDatabase
import com.pendulum.phone.ingest.ChunkIngestor
import com.pendulum.phone.ingest.ChunkStore
import com.pendulum.phone.ingest.ErasureGuard
import com.pendulum.phone.work.AnalysisParams
import com.pendulum.format.wire.WirePaths
import com.pendulum.phone.work.WorkScheduler
import java.io.InputStream
import java.io.OutputStream

/**
 * Export and reimport of a night.
 *
 * Writing goes into an `OutputStream` supplied by the caller — in practice that of a `Uri`
 * obtained through SAF (`ACTION_CREATE_DOCUMENT`). The application therefore **never** writes
 * into a shared directory on its own initiative: the location is chosen by the user, one gesture
 * at a time. This is the only data output there is, and it is explicit — the application does not
 * declare the `INTERNET` permission and cannot send anything anywhere else.
 */
object NightExporter {

    /**
     * The bundle of a night: raw chunks, sidecar, baselines.
     *
     * What is **not** in it: the results. Including them would invite comparing an exported figure
     * with a figure recomputed by a later version, without going through a rescore — that is,
     * comparing two algorithms while believing one is comparing two nights. The bundle carries
     * what allows a recomputation, not what was computed.
     *
     * @return how many chunks are not in the file, and the screen has to say so. See [missingChunks].
     */
    suspend fun exportBundle(context: Context, sessionHex: String, out: OutputStream): Int {
        val db = PendulumDatabase.get(context)
        val store = ChunkStore(context)
        val session = db.nightDao().find(sessionHex)
            ?: error("unknown session: $sessionHex")
        val nightContext = db.contextDao().findForSession(sessionHex)
        // The last **reading**, not the last attempt. `hc_snapshot` logs every rung of the fetch
        // ladder, and the ladder carries on after a success; with `latest` here, a rung that read
        // nothing at T+4 h (Health Connect updating, permission revoked) made the bundle leave
        // without the hypnogram the database still held — the backup lost its denominator, and a
        // phone restored from it scored the night without its mask. The same row feeds the manifest
        // and the CSV, so the two stay consistent with each other.
        val snapshot = db.hcSnapshotDao().latestWithSession(sessionHex)
        val reference = db.nightDao().reference()
        val params = WorkScheduler.activeParams(context)

        val chunks = LinkedHashMap<Int, ByteArray>()
        val rows = db.chunkDao().ofSession(sessionHex)
        for (row in rows) {
            val f = store.fileFor(sessionHex, row.idx)
            if (f.exists()) chunks[row.idx] = f.readBytes()
        }

        NightBundle.write(
            out,
            NightBundle.Content(
                manifest = manifestOf(session, snapshot),
                context = contextOf(nightContext),
                baseline = baselineOf(
                    db,
                    reference?.sessionHex,
                    params,
                ),
                hypnogramCsv = snapshot?.selectedStagesCsv.orEmpty(),
                chunks = chunks,
            ),
        )
        return missingChunks(session.totalChunks, rows.size, chunks.size)
    }

    /**
     * The chunks the watch announced and that never arrived count as much as those whose file is
     * gone: someone about to erase their data reads "written" as "saved whole".
     *
     * @param declared `night_session.totalChunks`, null until the watch closes the night.
     */
    internal fun missingChunks(declared: Int?, received: Int, written: Int): Int =
        (maxOf(declared ?: 0, received) - written).coerceAtLeast(0)

    /**
     * Reimport. Rebuilds the night **identically**: same chunk bytes, same context, same retained
     * hypnogram.
     *
     * `BundleRoundTripTest` proves the half that runs on the JVM — bundle bytes in, identical
     * analysis out. It does **not** call this function, and this KDoc used to say it did: what
     * happens here, the writing of the database rows, is covered by `BundleImportTest`
     * (androidTest), which needs Room. The distinction cost a real loss — see the chunk loop
     * below — that the round-trip test could not see, because the rows it never wrote were the
     * ones that were wrong.
     *
     * @return the identifier of the imported night.
     */
    suspend fun importBundle(context: Context, input: InputStream): String {
        val content = NightBundle.read(input)
        val db = PendulumDatabase.get(context)
        val store = ChunkStore(context)
        val hex = content.sessionHex
        val m = content.manifest

        // Before anything of the night is written: "erase everything" left its identifier among
        // the refused ones for good, and the purge every ingestion runs — the one this import
        // enqueues, or one running for another night — deleted its chunks again (revue Neon,
        // constat 1). The import is the user's explicit act and wins over the past erasure.
        ErasureGuard.forget(context, hex)

        db.nightDao().insertIfAbsent(
            importedSession(hex, m)
        )

        for ((idx, bytes) in content.chunks) {
            store.write(hex, idx, bytes)

            // This loop used to walk the file for `complete` alone: the telemetry was decoded,
            // CRC-checked, and dropped, and the chunk row was written with `sampleCount = 0,
            // tFirstNs = 0, tLastNs = 0, flagsOr = 0`. A campaign carried to a new phone therefore
            // arrived with `telemetry_point` empty on every night — no metrology band on the night
            // detail, an empty `Metrology.summary` in the "why" block, and the P1 battery criterion
            // `UNDETERMINED` for the whole campaign, so that the P1 report exported from the new
            // phone contradicted the one from the old phone on the same nights. `Entities.kt` says
            // the table cannot be reconstituted from the database; it can from the chunk bytes,
            // which is exactly what the bundle carries — and `ChunkIngestor.scan` is the one
            // function that turns them back into the row and the points, the same way for a live
            // arrival, a recovery from disk and an import.
            val scanned = ChunkIngestor.scan(hex, idx, store.fileFor(hex, idx), System.currentTimeMillis())

            // Written **before** the chunk row, in the same order as ingestion. A v1 chunk carries
            // no `TLM!` block: the list is empty and the night has no metrology band, which is the
            // truth of that night and not a failure of the import.
            if (scanned.telemetry.isNotEmpty()) {
                db.telemetryDao().insertAllIfAbsent(scanned.telemetry)
            }
            db.chunkDao().insertIfAbsent(scanned.row)
        }

        // The context is sealed on import as it was originally — `sealedAtMs` is copied across,
        // never regenerated: a sealing date reset to the instant of the import would destroy the
        // only evidence that the context precedes the measurement.
        val c = content.context
        if (c.isNotEmpty() && db.contextDao().findForSession(hex) == null) {
            db.contextDao().seal(
                NightContextEntity(
                    // The night key is **derived from the start of the imported session**, with
                    // the same rollover at noon as the original sealing. Recomputing it rather
                    // than reading it from the bundle guarantees that the reimported night is
                    // attached to its context by the same rule as every other one.
                    nightKey = restoredNightKey(m),
                    sealedAtMs = c.long("sealedAtMs"),
                    leg = c["leg"].orEmpty(),
                    strapId = c["strapId"].orEmpty(),
                    aloneInBed = c["aloneInBed"] == "true",
                    bedTimeLocalMs = c["bedTimeLocalMs"]?.toLongOrNull(),
                    riseTimeLocalMs = c["riseTimeLocalMs"]?.toLongOrNull(),
                    medicationJson = c["medicationJson"].orEmpty(),
                    caffeineAfter16h = c["caffeineAfter16h"] == "true",
                    alcoholUnits = c["alcoholUnits"]?.toDoubleOrNull() ?: 0.0,
                    unusualExercise = c["unusualExercise"] == "true",
                    notes = c["notes"],
                )
            )
        }

        importedSnapshot(hex, m, content.hypnogramCsv)?.let { db.hcSnapshotDao().append(it) }
        return hex
    }

    /** The session row of an imported night: what [manifestOf] wrote, field for field. */
    internal fun importedSession(hex: String, m: Map<String, String>): NightSessionEntity =
        NightSessionEntity(
            sessionHex = hex,
            nightKey = restoredNightKey(m),
            startWallMs = m.long("startWallMs"),
            plannedStopWallMs = m.long("plannedStopWallMs"),
            endWallMs = m["endWallMs"]?.toLongOrNull(),
            zoneId = m["zoneId"].orEmpty(),
            tzOffsetStartMin = m.int("tzOffsetStartMin"),
            tzOffsetEndMin = m.int("tzOffsetEndMin"),
            nominalRateHz = m.int("nominalRateHz"),
            modeFlags = m.int("modeFlags"),
            state = m["state"] ?: "CLOSED",
            stopReason = m["stopReason"],
            totalChunks = m["totalChunks"]?.toIntOrNull(),
            lastChunkArrivalMs = m.long("lastChunkArrivalMs"),
            batteryPctLast = m["batteryPctLast"]?.toIntOrNull(),
        )

    /**
     * The night key of an imported night, in the night's own time zone (`zoneId` of the manifest)
     * as live ingestion does it (`PendulumListenerService`), not the restoring phone's (revue
     * Neon, constat 21). Restored in a zone far enough away, the start crossed noon and the night
     * was filed under the evening before, apart from its sealed context. A zone this phone does
     * not know, or none, falls back to the phone's, as ingestion does.
     */
    internal fun restoredNightKey(m: Map<String, String>): String = WirePaths.nightKey(
        m.long("startWallMs"),
        m["zoneId"]?.let { runCatching { java.time.ZoneId.of(it) }.getOrNull() } ?: java.time.ZoneId.systemDefault(),
    )

    /**
     * The Health Connect reading an imported night is restored with, null when it had none.
     *
     * The test mirrors `HcSnapshotDao.latestWithSession` and `AnalysisRunner.loadHypnogram`: a
     * session with no stage span (empty CSV, start set) counts as a reading — the analysis uses its
     * window. Requiring a CSV dropped that window on import, and the restored night was scored
     * without its denominator, unlike the original (revue Neon, constat 21).
     */
    internal fun importedSnapshot(hex: String, m: Map<String, String>, hypnogramCsv: String): HcSnapshotEntity? {
        if (hypnogramCsv.isBlank() && m["hcSessionStartMs"]?.toLongOrNull() == null) return null
        return HcSnapshotEntity(
            sessionHex = hex,
            fetchedAtMs = m.long("hcFetchedAtMs"),
            attemptIndex = 0,
            selectedPackage = m["hcPackage"],
            selectedRecordId = m["hcRecordId"],
            lastModifiedTimeMs = m["hcLastModifiedMs"]?.toLongOrNull(),
            sessionStartMs = m["hcSessionStartMs"]?.toLongOrNull(),
            sessionEndMs = m["hcSessionEndMs"]?.toLongOrNull(),
            stageCount = m.int("hcStageCount"),
            distinctStageTypes = m.int("hcDistinctStageTypes"),
            selectedStagesCsv = hypnogramCsv,
            recordsJson = """{"origin":"imported bundle"}""",
            outcome = "IMPORTED",
        )
    }

    // ------------------------------------------------------------------

    internal fun manifestOf(s: NightSessionEntity, hc: HcSnapshotEntity?): Map<String, String> =
        buildMap {
            put("sessionHex", s.sessionHex)
            put("startWallMs", s.startWallMs.toString())
            put("plannedStopWallMs", s.plannedStopWallMs.toString())
            s.endWallMs?.let { put("endWallMs", it.toString()) }
            put("zoneId", s.zoneId)
            put("tzOffsetStartMin", s.tzOffsetStartMin.toString())
            put("tzOffsetEndMin", s.tzOffsetEndMin.toString())
            put("nominalRateHz", s.nominalRateHz.toString())
            put("modeFlags", s.modeFlags.toString())
            put("state", s.state)
            s.stopReason?.let { put("stopReason", it) }
            s.totalChunks?.let { put("totalChunks", it.toString()) }
            put("lastChunkArrivalMs", s.lastChunkArrivalMs.toString())
            s.batteryPctLast?.let { put("batteryPctLast", it.toString()) }
            hc?.let {
                put("hcFetchedAtMs", it.fetchedAtMs.toString())
                it.selectedPackage?.let { v -> put("hcPackage", v) }
                it.selectedRecordId?.let { v -> put("hcRecordId", v) }
                it.lastModifiedTimeMs?.let { v -> put("hcLastModifiedMs", v.toString()) }
                it.sessionStartMs?.let { v -> put("hcSessionStartMs", v.toString()) }
                it.sessionEndMs?.let { v -> put("hcSessionEndMs", v.toString()) }
                put("hcStageCount", it.stageCount.toString())
                put("hcDistinctStageTypes", it.distinctStageTypes.toString())
            }
        }

    private fun contextOf(c: NightContextEntity?): Map<String, String> = when (c) {
        null -> emptyMap()
        else -> buildMap {
            put("sealedAtMs", c.sealedAtMs.toString())
            put("leg", c.leg)
            put("strapId", c.strapId)
            put("aloneInBed", c.aloneInBed.toString())
            c.bedTimeLocalMs?.let { put("bedTimeLocalMs", it.toString()) }
            c.riseTimeLocalMs?.let { put("riseTimeLocalMs", it.toString()) }
            put("medicationJson", c.medicationJson)
            put("caffeineAfter16h", c.caffeineAfter16h.toString())
            put("alcoholUnits", c.alcoholUnits.toString())
            put("unusualExercise", c.unusualExercise.toString())
            c.notes?.let { put("notes", it) }
        }
    }

    /**
     * The "baselines": what the night cannot be recomputed identically without.
     *
     * The gain reference of the reference night is one of them, and it is the field one forgets:
     * it does not belong to the exported night but it enters its analysis (detection of a strap
     * tightened differently) and its comparability. A bundle without it reanalyses into a
     * different `outlierVsBaseline`, hence a night that changes camp.
     */
    private suspend fun baselineOf(
        db: PendulumDatabase,
        referenceHex: String?,
        params: AnalysisParams,
    ): Map<String, String> = buildMap {
        put("paramsHash", params.paramsHash)
        put("algoVersion", params.algoVersion)
        put("paramsJson", params.toJson())
        referenceHex?.let { ref ->
            put("referenceSessionHex", ref)
            db.nightDao().find(ref)?.gainCalG?.let { put("referenceGainCalG", it.toString()) }
        }
    }

    private fun Map<String, String>.long(key: String): Long = this[key]?.toLongOrNull() ?: 0L
    private fun Map<String, String>.int(key: String): Int = this[key]?.toIntOrNull() ?: 0
}
