package com.pendulum.wear.record

import android.content.Context
import android.util.Log
import com.pendulum.format.wire.StopReason
import com.pendulum.format.wire.sessionHexToBytes
import com.pendulum.format.wire.toSessionHex
import com.pendulum.wear.time.Durations
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.TimeZone
import java.util.UUID

/**
 * The state of each night, and the metrics sidecar.
 *
 * `nights/<hex>.json` is the **only** trace of a night that survives a kill of the process: one
 * file per night, holding its [SessionMarker] and its [NightState] (`OPEN`, `CLOSING`, `CLOSED`,
 * `ERASED`). Without it, a watch that reboots at 3 a.m. does not know a night was in progress, and
 * the phone does not know it should wait for the rest. Every write is atomic and durable (`tmp` +
 * `fsync` + `rename` + `fsync` of the directory): a half-written state would be worse than none,
 * since it would make the resume fail after having made it look possible.
 *
 * **One file per night, not one marker for "the" night** (refonte, décision 4). A single
 * `active_session.json` was shared by every path that touched a night, so a new night overwrote
 * the marker of a crashed one that was never closed (it stayed OPEN on the phone for good), the
 * crash close had to keep its own copy in `pending_crash_closes/`, and an erasure could only
 * delete the marker — leaving nothing to tell an announcement already on its way that the night
 * was gone. Each night now carries its own state, and the erasure leaves an `ERASED` tombstone
 * that every announcement re-reads. Who may write which transition, and under which lock, is
 * [SessionCustody]'s.
 *
 * The sidecar, for its part, is not critical: it carries what explains the night after the fact
 * (gaps, battery minute by minute, off-body, the `fs` actually measured). It is rewritten in full
 * at every update — a few kilobytes every minute, which is negligible next to the 300 B/s of the
 * signal.
 *
 * @param readFile reads a state file. A parameter so that the tests can remove the file between
 *   the check and the read, as the catch-up's sweep can.
 * @param syncDir makes a directory's entries durable after a rename or a delete. A parameter so
 *   that the tests can see it called; the default is [fsyncDir]. Last, so that a test can pass it
 *   as a trailing lambda.
 */
class SessionStore(
    private val filesDir: File,
    private val readFile: (File) -> String = { it.readText() },
    private val syncDir: (File) -> Unit = ::fsyncDir,
) {

    constructor(context: Context) : this(context.filesDir)

    private val nightsDir = File(filesDir, "nights")

    /** Root of the chunks: one subdirectory per session. */
    val chunksRoot: File = File(filesDir, "chunks")

    fun sessionDir(sessionHex: String): File = File(chunksRoot, sessionHex)

    fun sidecarFile(sessionHex: String): File = File(sessionDir(sessionHex), "sidecar.json")

    // --- the state of each night ---

    val nights: SessionCustody.Nights = object : SessionCustody.Nights {
        override fun read(hex: String): NightRecord? {
            val f = nightFile(hex)
            if (!f.exists()) return null
            // An I/O error is thrown, never taken for an absent night (revue lot 1d, constat
            // 3): a passing failure to read used to delete the file and lose the close it held.
            // A file removed between `exists()` and the read — the sweep retiring an old state,
            // under the lock, while BootReceiver lists without it — is an absent night, nothing
            // else (revue lot refonte, constat 6): thrown, it made `readMarker` answer "no night"
            // and the night being recorded was not resumed after the reboot.
            val text = try {
                readFile(f)
            } catch (e: FileNotFoundException) {
                if (!f.exists()) return null
                throw e
            }
            return try {
                recordFromJson(JSONObject(text))
            } catch (e: Exception) {
                // Read, and not understood: set aside, not deleted, so that what it held can
                // still be looked at; and out of the listing, so that nothing waits on it.
                Log.w(TAG, "unreadable state of night $hex, set aside", e)
                setAside(f)
                null
            }
        }

        override fun write(r: NightRecord) {
            writeAtomically(nightFile(r.marker.sessionHex), recordToJson(r).toString())
        }

        override fun remove(hex: String) {
            val f = nightFile(hex)
            if (f.exists() && !f.delete()) throw IOException("could not delete $f")
            syncDir(nightsDir)
        }

        override fun hexes(): List<String> =
            nightsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                ?.map { it.name.removeSuffix(".json") }
                ?: emptyList()
    }

    private fun nightFile(hex: String) = File(nightsDir, "$hex.json")

    /**
     * The night a resume would take up: the most recent `OPEN` one. Null when there is none, and
     * also when a state cannot be read — a night is not resumed on the strength of a file we
     * could not read, and picking the next most recent instead could resume the wrong one.
     */
    fun readMarker(): SessionMarker? = readOpenNight().marker

    /**
     * [readMarker], telling "no night is open" from "the states could not be read": the watchdog
     * may cancel itself on the first answer, never on the second.
     */
    fun readOpenNight(): OpenNight = try {
        OpenNight(SessionCustody.latestOpen(nights)?.marker, readable = true)
    } catch (e: Exception) {
        Log.w(TAG, "night states unreadable", e)
        OpenNight(null, readable = false)
    }

    /**
     * True when the night has been erased by the phone. Read by every announcement just before
     * and just after its `putDataItem`. Throws on an I/O error: an announcement that cannot tell
     * fails and is retried, rather than guessing either way.
     */
    fun isErased(hex: String): Boolean = nights.read(hex)?.state == NightState.ERASED

    /**
     * [isErased] for the recording thread, where nothing is announced: a state that cannot be read
     * is not an erased night. The recording goes on, and the next chunk asks again.
     */
    fun isKnownErased(hex: String): Boolean = try {
        isErased(hex)
    } catch (e: Exception) {
        Log.w(TAG, "state of night $hex unreadable, taken for not erased", e)
        false
    }

    private fun recordToJson(r: NightRecord): JSONObject = markerToJson(r.marker).apply {
        put("state", r.state.name)
        r.close?.let {
            put("totalChunks", it.totalChunks)
            put("endWallMs", it.endWallMs)
            put("stopReason", it.reason.name)
        }
    }

    private fun recordFromJson(o: JSONObject): NightRecord = NightRecord(
        marker = markerFromJson(o),
        state = NightState.valueOf(o.getString("state")),
        close = if (o.has("totalChunks")) {
            NightClose(o.getInt("totalChunks"), o.getLong("endWallMs"), StopReason.valueOf(o.getString("stopReason")))
        } else {
            null
        },
    )

    private fun markerToJson(m: SessionMarker): JSONObject = JSONObject()
        .put("sessionHex", m.sessionHex)
        .put("startWallMs", m.startWallMs)
        .put("plannedStopWallMs", m.plannedStopWallMs)
        .put("lastChunkIndex", m.lastChunkIndex)
        .put("modeFlags", m.modeFlags)
        .put("nominalRateHz", m.nominalRateHz)
        .put("zoneId", m.zoneId)
        .put("stopAtLocalMinutes", m.stopAtLocalMinutes)
        .put("lastWriteWallMs", m.lastWriteWallMs)

    private fun markerFromJson(o: JSONObject) = SessionMarker(
        sessionHex = o.getString("sessionHex"),
        startWallMs = o.getLong("startWallMs"),
        plannedStopWallMs = o.getLong("plannedStopWallMs"),
        lastChunkIndex = o.getInt("lastChunkIndex"),
        modeFlags = o.getInt("modeFlags"),
        nominalRateHz = o.getInt("nominalRateHz"),
        zoneId = o.getString("zoneId"),
        stopAtLocalMinutes = o.getInt("stopAtLocalMinutes"),
        // Absent from a state written before it existed: unknown, and the crash close then
        // reads the end from the chunks alone.
        lastWriteWallMs = o.optLong("lastWriteWallMs", 0L),
    )

    // --- migration from the single marker ---

    private val legacyMarker = File(filesDir, "active_session.json")
    private val legacyPendingDir = File(filesDir, "pending_crash_closes")

    init {
        // Two `exists()` per construction once migrated: nothing worth a flag.
        if (legacyMarker.exists() || legacyPendingDir.exists()) {
            try {
                SessionCustody.locked { migrateLegacy() }
            } catch (e: Exception) {
                // The old files stay where they are, and the next construction tries again.
                Log.w(TAG, "migration of the old marker failed, retried later", e)
            }
        }
    }

    /**
     * The first start after the update: `active_session.json` becomes an `OPEN` night, each
     * `pending_crash_closes/<hex>.json` a `CLOSING` one (a crash close decided and not yet
     * announced). New file first, old file deleted after: a kill between the two runs this
     * again, finds the new file and only deletes the old one. A pending close wins over the
     * marker of the same night, as `claimResume` made it win before.
     */
    private fun migrateLegacy() {
        legacyPendingDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { f ->
            val hex = f.name.removeSuffix(".json")
            if (!nightFile(hex).exists()) {
                val text = f.readText()
                val record = try {
                    val o = JSONObject(text)
                    NightRecord(
                        marker = markerFromJson(o.getJSONObject("marker")),
                        state = NightState.CLOSING,
                        close = NightClose(
                            totalChunks = o.getInt("totalChunks"),
                            // Files written before the end was fixed have none: the moment the
                            // close was written down is the nearest thing to it.
                            endWallMs = o.optLong("endWallMs", f.lastModified()),
                            reason = StopReason.CRASH,
                        ),
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "unreadable pending close $hex, set aside", e)
                    null
                }
                if (record == null) {
                    // Out of the old directory, so that it can be removed: left inside, it kept
                    // the directory alive and every construction of this class ran the migration
                    // again, global lock and `fsync` included (revue lot refonte, constat 7).
                    // Into `nights/`, where the listing skips anything not ending in `.json`.
                    if (!nightsDir.isDirectory && !nightsDir.mkdirs()) throw IOException("could not create $nightsDir")
                    if (!f.renameTo(File(nightsDir, "legacy-pending-${f.name}.unreadable"))) {
                        throw IOException("could not set $f aside")
                    }
                    return@forEach
                }
                nights.write(record)
            }
            if (!f.delete()) throw IOException("could not delete $f")
        }
        legacyPendingDir.listFiles()?.forEach { if (it.name.endsWith(".tmp")) it.delete() }
        // Anything else left there — a pending close an earlier build of this branch set aside in
        // place, `<hex>.json.unreadable` — goes out the same way (revue lot refonte-2, constat 8):
        // the directory must end up empty, or the migration runs again at every construction.
        legacyPendingDir.listFiles { f -> f.isFile }?.forEach { f ->
            if (!nightsDir.isDirectory && !nightsDir.mkdirs()) throw IOException("could not create $nightsDir")
            val name = "legacy-pending-${f.name}" + if (f.name.endsWith(".unreadable")) "" else ".unreadable"
            if (!f.renameTo(File(nightsDir, name))) throw IOException("could not set $f aside")
        }
        if (legacyPendingDir.list()?.isEmpty() != false) legacyPendingDir.delete()

        if (legacyMarker.exists()) {
            val marker = try {
                markerFromJson(JSONObject(legacyMarker.readText()))
            } catch (e: org.json.JSONException) {
                null
            }
            if (marker == null) {
                Log.w(TAG, "unreadable old marker, set aside")
                setAside(legacyMarker)
            } else {
                if (!nightFile(marker.sessionHex).exists()) nights.write(NightRecord(marker, NightState.OPEN))
                if (!legacyMarker.delete()) throw IOException("could not delete $legacyMarker")
            }
        }
        File(filesDir, "active_session.json.tmp").delete()
        syncDir(filesDir)
    }

    private fun setAside(f: File) {
        f.renameTo(File(f.parentFile, f.name + ".unreadable"))
    }

    // --- metrics sidecar ---

    fun writeSidecar(sessionHex: String, s: Sidecar) {
        val dir = sessionDir(sessionHex)
        dir.mkdirs()
        val o = JSONObject()
            .put("sessionHex", sessionHex)
            .put("startWallMs", s.startWallMs)
            .put("endWallMs", s.endWallMs ?: JSONObject.NULL)
            .put("zoneId", s.zoneId)
            .put("nominalRateHz", s.nominalRateHz)
            .put("measuredRateHz", s.measuredRateHz)
            .put("modeFlags", s.modeFlags)
            .put("degradationStep", s.degradationStep)
            .put("gapCount", s.gapCount)
            .put("gapTotalMs", s.gapTotalMs)
            .put("offBodySeconds", s.offBodySeconds)
            .put("samples", s.samples)
            .put("bytes", s.bytes)
            .put("totalChunks", s.totalChunks)
            .put("stopReason", s.stopReason?.name ?: JSONObject.NULL)
            .put("batteryPct", JSONArray().apply { s.batterySeries.forEach { put(it) } })
        writeAtomically(sidecarFile(sessionHex), o.toString())
    }

    /**
     * Atomic and durable write: temporary file, `fsync`, `rename`, then `fsync` of the directory.
     * The `rename` is atomic on ext4/f2fs, so the file seen by the next start is either the old
     * one complete or the new one complete, never a mixture of the two; the directory's `fsync`
     * is what makes the rename itself survive a power cut (revue lot 1d, "pas de fsync du
     * dossier") — without it a state written just before the cut could come back as the one
     * before it.
     *
     * **Throws when the file could not be put in place** (revue lot 1d, "clearActive ignore
     * l'échec de delete"): a transition that did not reach the disk must not be reported as
     * made.
     */
    private fun writeAtomically(target: File, content: String) {
        val dir = target.parentFile ?: throw IOException("no parent for $target")
        if (!dir.isDirectory) {
            if (!dir.mkdirs()) throw IOException("could not create $dir")
            // The new directory's own entry, in its parent (revue lot refonte, constat 9): the
            // first state written lands in a `nights/` that a power cut could otherwise take
            // away with it.
            dir.parentFile?.let(syncDir)
        }
        val tmp = File(dir, target.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(content.toByteArray(Charsets.UTF_8))
            it.flush()
            it.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            // No fallback that deletes the target first (revue lot refonte, constat 9): it left
            // a moment with no state at all, which a kill would have made permanent. `rename`
            // replaces the target atomically on Linux; when it refuses, the old state stays and
            // the transition is reported as not made.
            tmp.delete()
            throw IOException("could not put $target in place")
        }
        syncDir(dir)
    }

    companion object {
        private const val TAG = "PendulumStore"

        fun newSessionHex(): String {
            val uuid = UUID.randomUUID()
            val b = ByteArray(16)
            var hi = uuid.mostSignificantBits
            var lo = uuid.leastSignificantBits
            for (i in 7 downTo 0) {
                b[i] = (hi and 0xFF).toByte(); hi = hi shr 8
                b[i + 8] = (lo and 0xFF).toByte(); lo = lo shr 8
            }
            return b.toSessionHex()
        }

        fun uuidBytes(sessionHex: String): ByteArray = sessionHexToBytes(sessionHex)

        fun currentZoneId(): String = TimeZone.getDefault().id
    }
}

/**
 * `fsync` of a directory, which makes the creation, rename or deletion of its entries durable.
 *
 * **Its failure is logged, not thrown** (revue lot refonte, constat 9: the choice is stated here
 * and in `docs/04-architecture.md` §2.8). Linux lets a directory be opened read-only and forced;
 * opening a directory through `FileChannel` is not part of the documented Android API, so a
 * runtime may refuse it. Thrown, a refusal there would fail every transition — no night could
 * start or close — for a guarantee that only matters on a power cut. Logged, the write stands:
 * atomic (the `rename` is), and only not guaranteed to survive a power cut that follows within the
 * next seconds.
 */
internal fun fsyncDir(dir: File) {
    try {
        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    } catch (e: Exception) {
        Log.w("PendulumStore", "fsync of $dir failed", e)
    }
}

/** What [SessionStore.readOpenNight] found: no night, a night, or states it could not read. */
data class OpenNight(val marker: SessionMarker?, val readable: Boolean)

/** Where a night stands. See [SessionCustody] for who moves it, and when. */
enum class NightState {
    /** Being recorded, or waiting for a resume or a crash close. */
    OPEN,

    /** Its close is decided and fixed in [NightRecord.close], not yet announced to the phone. */
    CLOSING,

    /** Announced closed to the phone. */
    CLOSED,

    /** Erased by the phone: never resumed, never announced again. */
    ERASED,
}

/** What a close announces: fixed when the close is decided, not at each attempt. */
data class NightClose(val totalChunks: Int, val endWallMs: Long, val reason: StopReason)

/** The contents of `nights/<hex>.json`. [close] is set from `CLOSING` on. */
data class NightRecord(
    val marker: SessionMarker,
    val state: NightState,
    val close: NightClose? = null,
)

/**
 * The night's identity and resume data, in `nights/<hex>.json`. Everything needed to resume a night without guessing
 * anything — including `lastChunkIndex`, whose continuity is what founds the `(sessionId, idx)`
 * uniqueness on the phone side.
 */
data class SessionMarker(
    val sessionHex: String,
    val startWallMs: Long,
    val plannedStopWallMs: Long,
    val lastChunkIndex: Int,
    val modeFlags: Int,
    val nominalRateHz: Int,
    val zoneId: String,
    val stopAtLocalMinutes: Int,
    /**
     * The wall clock when the writer closed its last chunk, 0 when it has closed none. What a
     * crash close falls back on for the night's end once the chunks are gone: acknowledged and
     * deleted, the directory released (revue lot refonte-2, constat 4). Written with
     * [lastChunkIndex], in the same state write.
     */
    val lastWriteWallMs: Long = 0L,
) {

    /**
     * "This night is over, whatever the marker says."
     *
     * The three resume paths — `BOOT_COMPLETED`, the watchdog, and the `START_STICKY` restart of
     * the service — asked the same question with the same pair of conditions copied out by hand,
     * the second of which was written `14 * 3_600_000L` in all three places. Three copies of a
     * resume predicate are three chances to fix only two of them; and a stale marker resumed by
     * just one of the three paths produces a broad-daylight recording with nothing to say it
     * should never have existed.
     *
     * The clock is a parameter, as in `HomeMachine` and `EveningViewModel`: the function is
     * pure, so the three paths now share a predicate that has tests.
     *
     * @param ageMaxMs safety bound for the case where `plannedStopWallMs` would itself be wrong.
     */
    fun isStale(nowMs: Long, ageMaxMs: Long = Durations.ACTIVE.sessionMaxAgeMs): Boolean =
        nowMs >= plannedStopWallMs || nowMs >= startWallMs + ageMaxMs
}

/** Metrics for the night. None is needed to read the chunks back: they explain. */
data class Sidecar(
    val startWallMs: Long,
    val endWallMs: Long?,
    val zoneId: String,
    val nominalRateHz: Int,
    val measuredRateHz: Double,
    val modeFlags: Int,
    val degradationStep: Int,
    val gapCount: Int,
    val gapTotalMs: Long,
    val offBodySeconds: Long,
    val samples: Long,
    val bytes: Long,
    val totalChunks: Int,
    val stopReason: StopReason?,
    val batterySeries: List<Int>,
)
