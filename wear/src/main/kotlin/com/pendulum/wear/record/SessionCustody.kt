package com.pendulum.wear.record

import android.util.Log
import com.pendulum.format.ChunkFileName
import com.pendulum.format.ChunkHeader
import com.pendulum.format.ChunkReader
import com.pendulum.format.wire.StopReason
import com.pendulum.wear.time.Durations
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Who may move a night from one [NightState] to another, decided in one place.
 *
 * ### The states (refonte, décision 4)
 *
 * Each night has its own `nights/<hex>.json` ([SessionStore]):
 *
 * ```
 *            beginNew                 beginClose (service) / closeCrashed (no writer)
 *   (none) ───────────▶ OPEN ─────────────────────────────────────────────▶ CLOSING
 *                        │  ▲ claimResume (latest night, not stopped)           │ announceClose
 *                        │  └──────────┘                                       ▼
 *                        │                                                    CLOSED
 *                        └── disown (any state, started before T or held by the phone) ──▶ ERASED
 * ```
 *
 * A night that is not `OPEN` is never resumed. `CLOSING` holds what its announcement says (the
 * total, the end, the reason), so a failed announcement is retried from it and says the same
 * thing every time. `ERASED` is a tombstone, kept after the files are gone: every announcement
 * re-reads it just before and just after its `putDataItem`, and the close never writes `CLOSED`
 * over it.
 *
 * ### The writer
 *
 * The night a live `RecordingService` instance writes into, as the pair (night, instance token) —
 * not the night alone (revue lot 1d, constat 1): two instances of the service can be after the
 * same night at once (the one being destroyed still finishing its start, the next one already
 * resuming it), and comparing by night let the dead one let go of the live one's claim. It lives
 * in memory on purpose: a token means nothing once the process that made it is gone, and a
 * process that starts has no writer.
 *
 * ### The lock
 *
 * Every transition on disk is made **under one lock, after re-reading the night on disk**: the
 * resume, the new night, the service's updates of the marker, the decision of a close, the
 * erasure. `RecordingService`, `SyncWorker`, `WatchdogWorker` and the GMS callbacks live in the
 * same process, so a plain monitor is enough — there is no second process to exclude. It also
 * keeps two [UnfinishedChunks.settle] on the same directory apart (revue lot 1, constat 1).
 *
 * **The announcements are made outside the lock**: `putDataItem` can wait on GMS for 60 s, and
 * `onDestroy` (main thread, ANR) and the start of a night (recording thread) must not wait behind
 * it (revue lot 1b, constat 1). That leaves a window between the last check under the lock and
 * the item reaching the phone, which no re-read can close on the watch alone; it is narrowed on
 * both sides of the `putDataItem` (`DataLayerTransfer.guardedPut`, which also withdraws an item
 * put just as the night was erased) and closed on the phone, which refuses a header whose night
 * started before its last erasure.
 */
object SessionCustody {

    private const val TAG = "PendulumCustody"

    @PublishedApi
    internal val lock = Any()

    /** A live instance's claim on a night. [token] is compared by identity. */
    class Owner(val hex: String, val token: Any)

    private val writer = AtomicReference<Owner?>(null)

    /** The night a live `RecordingService` writes into; null when none. */
    val writerHex: String? get() = writer.get()?.hex

    /** True when the instance [token] is the writer of [hex]. */
    fun isWriter(hex: String, token: Any): Boolean =
        writer.get()?.let { it.hex == hex && it.token === token } == true

    inline fun <T> locked(block: () -> T): T = synchronized(lock) { block() }

    /** Where the night states live. [SessionStore.nights] on the watch, a map in the tests. */
    interface Nights {
        /**
         * Null when there is no state for [hex], or when its file could not be understood (set
         * aside). Throws when the file is there and cannot be read: a passing I/O error is
         * never taken for an absent night (revue lot 1d, constat 3).
         */
        fun read(hex: String): NightRecord?

        /** Atomic and durable; throws when the state did not reach the disk. */
        fun write(r: NightRecord)

        /** Throws when the file is still there afterwards. */
        fun remove(hex: String)

        fun hexes(): List<String>
    }

    /**
     * The night a resume may take up: the most recent night **of any state**, when it is `OPEN`
     * and has not been stopped by this process. Throws on an I/O error.
     *
     * Of any state, and not "the most recent `OPEN` one" (revue lot refonte, constat 2B): a night
     * left `OPEN` by a crash, whose close was still waiting (battery threshold, backoff) when the
     * next night ended, used to become the most recent `OPEN` night again, and a reboot or an
     * update before its planned stop resumed it in the middle of the morning. A night that a newer
     * one has followed is over, whatever its file says.
     */
    fun latestOpen(nights: Nights): NightRecord? =
        nights.hexes().mapNotNull { nights.read(it) }
            .maxByOrNull { it.marker.startWallMs }
            ?.takeIf { it.state == NightState.OPEN && !stops.containsKey(it.marker.sessionHex) }

    /**
     * A new night: its state written `OPEN` and its writer declared in one step.
     *
     * Every other `OPEN` night is returned, for the caller to close as CRASH. They were left
     * open by a service that died, and with one marker for all nights the new one used to
     * overwrite theirs: nothing would ever close them, and the phone kept them OPEN for good
     * (revue lot 1d, "une nouvelle nuit écrase le marqueur d'une nuit plantée").
     *
     * **Except the night that has a writer** (revue lot refonte, constat 1). An instance destroyed
     * while its start waited (the read of the phone's settings, the lock) could come out of its
     * wait after the next instance had opened its own night, hand that live night over to be
     * closed as CRASH — its chunk sealed under the writer, a truncated total announced — and then
     * take the writer from it. So [giveUp] is read here, under the lock, as `claimResume` reads
     * it: a destroyed instance opens nothing (null). The writer's night is never in the list,
     * whoever the writer is: a writer of another instance can only be one already destroyed and
     * not yet released (two instances are never alive at once), and its night is closed by the
     * catch-up once it has let go.
     *
     * @param giveUp true when the starting instance has been destroyed; `onDestroy` sets it
     *   before the next instance can exist.
     * @return the nights to close, or null when nothing was opened.
     */
    fun beginNew(marker: SessionMarker, token: Any, nights: Nights, giveUp: () -> Boolean = { false }): List<String>? = locked {
        if (giveUp()) return@locked null
        val live = writerHex
        val others = nights.hexes()
            .filter { it != marker.sessionHex && it != live }
            .filter { hex -> runCatching { nights.read(hex)?.state == NightState.OPEN }.getOrDefault(false) }
        nights.write(NightRecord(marker, NightState.OPEN))
        writer.set(Owner(marker.sessionHex, token))
        others
    }

    /**
     * Every exit of the service: the instance [token] lets go of [hex], and only if that is still
     * its own claim (revue lot 1d, constat 1).
     *
     * **Without the lock** (revue lot 1b, constat 1): it must never wait behind a crash close. It
     * changes nothing on disk, and a compare-and-set on the pair cannot erase anyone else's claim.
     */
    fun detach(hex: String?, token: Any) {
        if (hex == null) return
        while (true) {
            val current = writer.get() ?: return
            if (current.hex != hex || current.token !== token) return
            if (writer.compareAndSet(current, null)) return
        }
    }

    /**
     * A new night abandoned before it opened anything (revue lot 1c, constat 4): `onDestroy` came
     * in during its start. Its state names a night the phone has never seen; left there, the next
     * boot resumed a recording the user never got, or announced a night of zero chunks as CRASH.
     * Removed under the lock, while it is still `OPEN`:
     *  - when this instance is still its writer;
     *  - or when the writer is now another night and [dir] holds no chunk (revue lot refonte-2,
     *    constat 9): the next instance opened its own night before this one got here, and the
     *    catch-up would otherwise close this one CRASH with zero chunks, a CLOSED header for a
     *    night the phone never saw open. Nothing announced it: this instance gives up before the
     *    sensor starts and before the OPEN header is put.
     * A night another instance resumed in between is its writer, and is kept (revue lot 1d,
     * constat 1, variant).
     */
    fun abandonNew(hex: String, token: Any, nights: Nights, dir: File) {
        try {
            locked {
                if (nights.read(hex)?.state != NightState.OPEN) return@locked
                val mine = isWriter(hex, token)
                if (mine || (writerHex != hex && ChunkStore.highestIndexOnDisk(dir) < 0)) nights.remove(hex)
            }
        } catch (e: Exception) {
            // Left OPEN: the next resume or crash close takes it.
            Log.w(TAG, "could not remove the abandoned night $hex", e)
        } finally {
            detach(hex, token)
        }
    }

    data class Resumed(val marker: SessionMarker, val settled: UnfinishedChunks.Settled)

    /**
     * The resume's claim on [hex], under the lock: the state is re-read, and the resume gives up
     * (null) unless the night is still `OPEN` and is the most recent `OPEN` night. Then the
     * directory is settled, the state rewritten and the writer declared, before anyone else may
     * look.
     *
     * The claim **replaces** any previous writer: there is one service, and the instance that
     * claims is the live one. What must not claim is an instance already destroyed (revue lot 1d,
     * constat 1): one that waited here for the lock while the next instance resumed the same
     * night used to take it back, then let go of it on its way out, and the live instance
     * recorded with no claim at all — a crash close could seal its chunk and announce the night
     * CRASH under it. [giveUp] is read under the lock; `onDestroy` sets it before the next
     * instance can exist.
     *
     * @param giveUp true when the claiming instance has been destroyed.
     * @param adapt what the resume changes in the marker (mode, rate), [SessionMarker.lastChunkIndex]
     *   excepted, which is decided here.
     */
    fun claimResume(
        hex: String,
        token: Any,
        dir: File,
        nights: Nights,
        giveUp: () -> Boolean = { false },
        adapt: (SessionMarker) -> SessionMarker,
    ): Resumed? = locked {
        if (giveUp() || stops.containsKey(hex)) return@locked null
        val r = nights.read(hex)
        if (r == null || r.state != NightState.OPEN) return@locked null
        if (latestOpen(nights)?.marker?.sessionHex != hex) return@locked null
        val settled = UnfinishedChunks.settle(dir)
        // The highest chunk on disk, as the crash close counts it (revue lot 1, constat 6), and
        // not only the ones sealed here: a kill between the close of chunk N (end marker
        // written) and `onChunkClosed` leaves N complete and the marker at N - 1, and the total
        // announced at the end of the night was then one short.
        val current = adapt(r.marker).copy(
            lastChunkIndex = maxOf(r.marker.lastChunkIndex, ChunkStore.highestIndexOnDisk(dir)),
        )
        nights.write(r.copy(marker = current))
        writer.set(Owner(hex, token))
        Resumed(current, settled)
    }

    /** What came of [tryResume]. */
    sealed class ResumeClaim {
        data class Claimed(val resumed: Resumed) : ResumeClaim()

        /** The night is no longer this instance's to resume. */
        object Refused : ResumeClaim()

        /** The disk refused: no writer declared, the night still `OPEN`. */
        data class Failed(val cause: Exception) : ResumeClaim()
    }

    /**
     * [claimResume] for the recording thread, which has nothing above it to catch what the disk
     * refuses: thrown there, the failure took the process down, `START_STICKY` started it again, and
     * the same resume took it down again. The writer is declared last, so a claim that failed
     * leaves none, and the night can be resumed or closed later, by the watchdog or the catch-up.
     */
    fun tryResume(
        hex: String,
        token: Any,
        dir: File,
        nights: Nights,
        giveUp: () -> Boolean = { false },
        adapt: (SessionMarker) -> SessionMarker,
    ): ResumeClaim = try {
        claimResume(hex, token, dir, nights, giveUp, adapt)?.let { ResumeClaim.Claimed(it) } ?: ResumeClaim.Refused
    } catch (e: Exception) {
        ResumeClaim.Failed(e)
    }

    /**
     * The service's own updates of its marker (the last chunk closed, a change of mode). Under
     * the lock, and only while the night is `OPEN` and this instance its writer: the erasure's
     * tombstone written a moment before must not be overwritten by an `OPEN` state carrying the
     * new chunk index.
     *
     * @return false when nothing was written.
     */
    fun update(hex: String, token: Any, nights: Nights, change: (SessionMarker) -> SessionMarker): Boolean = locked {
        if (!isWriter(hex, token)) return@locked false
        val r = nights.read(hex)
        if (r == null || r.state != NightState.OPEN) return@locked false
        nights.write(r.copy(marker = change(r.marker)))
        true
    }

    /**
     * The service's close: `OPEN` → `CLOSING`, with what the announcement will say. A night
     * already `CLOSING` is returned as it is; an `ERASED` or `CLOSED` one, or one this instance
     * no longer writes, gives null — nothing to announce.
     */
    fun beginClose(hex: String, token: Any, nights: Nights, close: NightClose): NightRecord? = locked {
        val r = nights.read(hex) ?: return@locked null
        when (r.state) {
            NightState.CLOSING -> r
            NightState.OPEN -> {
                if (!isWriter(hex, token)) return@locked null
                r.copy(state = NightState.CLOSING, close = close).also { nights.write(it) }
            }
            NightState.CLOSED, NightState.ERASED -> null
        }
    }

    /**
     * Stops this process decided whose `CLOSING` could not be written: the night, and the close
     * the service had decided. In memory, because the disk has just refused it; see [closeOnStop].
     */
    private val stops = ConcurrentHashMap<String, NightClose>()

    sealed class StopClose {
        /** The night is `CLOSING`: announce [record]. */
        data class Closing(val record: NightRecord) : StopClose()

        /** Erased, already closed, or no longer this instance's: nothing to announce. */
        object NothingToAnnounce : StopClose()

        /** The close never reached the disk: the caller enqueues it. */
        object Unwritten : StopClose()
    }

    /**
     * The service's stop (STOP, a stop condition, the erasure): [beginClose], retried.
     *
     * The stop must never leave a night that can be resumed (revue lot refonte, constat 2A).
     * When `beginClose` threw, the service used to enqueue the close while it was **still the
     * writer** — it only let go at `stopSelfClean`, after waiting up to 90 s for the last burst —
     * so the work, run meanwhile, found the night alive and ended; the night stayed `OPEN`, the
     * most recent one, never swept, and a reboot before its planned stop resumed a night the user
     * had stopped.
     *
     * Now: [attempts] tries (a passing I/O error). When none reaches the disk, the close is kept
     * in memory and the writer let go, under the lock, before the caller enqueues the close. From
     * then on, in this process, the night is neither resumed ([claimResume], [latestOpen]) nor
     * taken for alive, the catch-up's [sweep] hands it over, and [closeCrashed] closes it with the
     * reason and total the stop decided, not CRASH. The caller also puts that close in the work's
     * input (`SyncWorker.finalizeInput`), which WorkManager keeps on disk: a close that runs in a
     * new process says the same (revue lot refonte-2, constat 5). What neither carries is a
     * resume after a reboot that comes first: if the disk refuses every write until then, the
     * night's file still says `OPEN`, and that file is what `BootReceiver` reads.
     */
    fun closeOnStop(hex: String, token: Any, nights: Nights, close: NightClose, attempts: Int = 3): StopClose {
        var failure: Exception? = null
        repeat(attempts) {
            try {
                val r = beginClose(hex, token, nights, close)
                return if (r != null) StopClose.Closing(r) else StopClose.NothingToAnnounce
            } catch (e: Exception) {
                failure = e
            }
        }
        Log.w(TAG, "the close of $hex could not be written down after $attempts attempts", failure)
        locked {
            if (isWriter(hex, token)) stops[hex] = close
            Unit
        }
        detach(hex, token)
        return StopClose.Unwritten
    }

    /** Tests only: the stops are process-wide, as the writer is. */
    internal fun forgetStops() = stops.clear()

    enum class CrashClose {
        /** No state, or a state that is no longer to be announced (closed, erased). */
        NOTHING,

        /** A service writes (or is resuming) this night: it is alive. */
        WRITER_ALIVE,
        CLOSED,

        /**
         * Sealing, announcing or recording the announcement failed, and the close must be
         * retried: the night is still `OPEN` or `CLOSING` on disk.
         */
        FAILED,
    }

    /**
     * The close of a crashed night (revue lot 1b, constat 1).
     *
     * **Under the lock**, the decision and everything on disk: the state is re-read, the writer
     * checked, the directory settled, the total counted and the night moved to `CLOSING` with its
     * end fixed now (revue lot 1c, constat 8). From that instant it can no longer be resumed, and
     * a resume waiting on the lock finds it `CLOSING` and stops. A night already `CLOSING` (a
     * failed announcement, the service's own close) is only announced.
     *
     * **Outside the lock**, the announcement: [announceClose].
     *
     * @param put the announcement of the CLOSED header; throws on failure.
     * @param stopped the close a stop decided and could not write, carried by the work's input:
     *   used when this process holds none in memory.
     */
    fun closeCrashed(
        hex: String,
        dir: File,
        nights: Nights,
        put: (NightRecord) -> Unit,
        nowMs: () -> Long = System::currentTimeMillis,
        stopped: NightClose? = null,
    ): CrashClose {
        val decided: CrashClose? = try {
            locked {
                val r = nights.read(hex) ?: return@locked CrashClose.NOTHING
                when (r.state) {
                    NightState.CLOSED, NightState.ERASED -> CrashClose.NOTHING
                    NightState.CLOSING -> null
                    NightState.OPEN -> {
                        if (writerHex == hex) return@locked CrashClose.WRITER_ALIVE
                        // The night ends at its last block (revue lot refonte, constat 8; revue lot
                        // refonte-2, constat 4), not when this work runs — hours later, after the
                        // start of the next night — and not at a file's modification time: the
                        // catch-up's seal rewrites the chunk, and its acknowledgement can delete
                        // it. See [crashEndWallMs].
                        val end = crashEndWallMs(r.marker, dir, nights, nowMs())
                        // The chunk being written at the crash is sealed before the total is
                        // announced, and counted in it: `lastChunkIndex` only covers the chunks
                        // closed before the crash.
                        UnfinishedChunks.settle(dir)
                        val last = maxOf(r.marker.lastChunkIndex, ChunkStore.highestIndexOnDisk(dir))
                        // A stop whose own close could not be written says what it decided: from
                        // memory in the same process, from the work's input in a new one.
                        val close = stops[hex] ?: stopped ?: NightClose(last + 1, end, StopReason.CRASH)
                        nights.write(r.copy(state = NightState.CLOSING, close = close))
                        stops.remove(hex)
                        null
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not close night $hex", e)
            return CrashClose.FAILED
        }
        return decided ?: announceClose(hex, nights, put)
    }

    /**
     * The end of a crashed night: its last block, read in the chunks still in [dir], or else the
     * moment its writer closed its last chunk ([SessionMarker.lastWriteWallMs]) when the chunks
     * have been acknowledged and deleted. Never before the night's start, never after the start of
     * the next night, never after [nowMs]. The start when nothing says more.
     */
    private fun crashEndWallMs(m: SessionMarker, dir: File, nights: Nights, nowMs: Long): Long {
        val start = m.startWallMs
        val nextStart = nights.hexes()
            .mapNotNull { runCatching { nights.read(it) }.getOrNull()?.marker?.startWallMs }
            .filter { it > start }
            .minOrNull()
        val last = maxOf(lastBlockWallMs(dir) ?: 0L, m.lastWriteWallMs)
        val upper = minOf(nowMs, nextStart ?: Long.MAX_VALUE)
        return last.coerceIn(start, maxOf(start, upper))
    }

    /**
     * The wall clock of the last sample of the highest chunk in [dir] that holds a block: the
     * chunk's `startWallMs` dates its first sample, and the block timestamps are on the same
     * sensor clock as that sample. Chunks are read from the highest index down, and the first one
     * that yields a block ends the search. Null when no chunk holds one.
     */
    private fun lastBlockWallMs(dir: File): Long? {
        // By the index read, not the name: a chunk named under localised digits sorts above
        // every ASCII name (revue Neon, constat 20).
        val files = dir.listFiles { f -> f.name.endsWith(".pendulum") }
            ?.let { ChunkFileName.byIndex(it.asList()).asReversed() }
            ?: return null
        for (f in files) {
            val wall = try {
                var header: ChunkHeader? = null
                var lastNs: Long? = null
                f.inputStream().buffered().use { input ->
                    ChunkReader.forEachBlock(input, onHeader = { header = it }) { b ->
                        lastNs = maxOf(lastNs ?: b.tLastNs, b.tLastNs)
                    }
                }
                val h = header
                val ns = lastNs
                if (h == null || ns == null) null else h.startWallMs + (ns - h.firstEventTimestampNs) / 1_000_000L
            } catch (e: Exception) {
                Log.w(TAG, "could not read the last block of ${f.name}", e)
                null
            }
            if (wall != null) return wall
        }
        return null
    }

    /**
     * Announces a `CLOSING` night, then records it `CLOSED`. Idempotent: the header put is the
     * same every time (the close is fixed in the state), and a put the Data Layer already has is
     * deduplicated.
     *
     *  1. Under the lock: the state is re-read; anything but `CLOSING` is not announced.
     *  2. Outside: [put], which re-reads the tombstone just before and just after its
     *     `putDataItem`.
     *  3. Under the lock: re-read again. Still `CLOSING`: written `CLOSED`. A write that fails is
     *     [CrashClose.FAILED] and the work retries with its backoff (revue lot 1d, constat 4:
     *     a failure to record the close used to answer success, and the catch-up relaunched the
     *     close for ever, with no backoff). `ERASED` meanwhile: nothing is written over the
     *     tombstone.
     */
    fun announceClose(hex: String, nights: Nights, put: (NightRecord) -> Unit): CrashClose {
        val r = try {
            locked { nights.read(hex) }
        } catch (e: Exception) {
            Log.w(TAG, "could not re-read night $hex", e)
            return CrashClose.FAILED
        }
        if (r == null || r.state != NightState.CLOSING) return CrashClose.NOTHING
        try {
            put(r)
        } catch (e: Exception) {
            Log.w(TAG, "could not announce the close of night $hex, will retry", e)
            return CrashClose.FAILED
        }
        return try {
            locked {
                val now = nights.read(hex)
                if (now?.state == NightState.CLOSING) {
                    nights.write(now.copy(state = NightState.CLOSED))
                    CrashClose.CLOSED
                } else {
                    CrashClose.NOTHING
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "night $hex announced but not recorded CLOSED, will retry", e)
            CrashClose.FAILED
        }
    }

    /**
     * The catch-up's pass over the night states, under the lock.
     *
     * @return the nights whose close must be (re)launched: every `CLOSING` one, and every `OPEN`
     *   one that no live service writes and that no resume will take up — because a newer night
     *   has started since, because this process stopped it ([closeOnStop]), or because it is the
     *   most recent and [resumable] says the resume paths would refuse it now (revue lot
     *   refonte, constat 2: the most recent `OPEN` night was never swept, so a stop whose close
     *   could not be written left it `OPEN` for a reboot to resume).
     * @param resumable the decision `BootReceiver` takes on the most recent night: not stale and
     *   not on the charger.
     *
     * `CLOSED` and `ERASED` states older than [retentionMs] whose directory is gone are removed:
     * they are kept that long so that an announcement still under way finds the tombstone, and
     * removed after so that [latestOpen] does not read one file per night for ever.
     */
    fun sweep(
        nights: Nights,
        dirExists: (String) -> Boolean,
        nowMs: Long,
        retentionMs: Long = Durations.ACTIVE.nightStateRetentionMs,
        resumable: (SessionMarker) -> Boolean = { true },
    ): List<String> = locked {
        val records = nights.hexes().mapNotNull { hex ->
            try {
                nights.read(hex)
            } catch (e: Exception) {
                Log.w(TAG, "state of night $hex unreadable, left for the next pass", e)
                null
            }
        }
        // The most recent night of any state, as `latestOpen` decides it.
        val latest = records.maxByOrNull { it.marker.startWallMs }
        val toClose = ArrayList<String>()
        for (r in records) {
            val hex = r.marker.sessionHex
            when (r.state) {
                NightState.CLOSING -> toClose += hex
                NightState.OPEN -> if (writerHex != hex) {
                    if (r !== latest || stops.containsKey(hex) || !resumable(r.marker)) toClose += hex
                }
                NightState.CLOSED, NightState.ERASED ->
                    if (!dirExists(hex) && nowMs - r.marker.startWallMs > retentionMs) {
                        runCatching { nights.remove(hex) }
                            .onFailure { Log.w(TAG, "old state of $hex not removed", it) }
                    }
            }
        }
        toClose
    }

    /**
     * The catch-up's seal of [dir], decided under the lock: a directory is settled only when no
     * writer can be attached to it (revue lot 1, constat 3).
     *
     * "Not the marker's session" used to be enough. But `readMarker()` answers null on any
     * failure, and a null marker then made **every** directory fair game, the one being written
     * included: an end marker in the middle of the live chunk, the reader stopping there, the
     * phone acknowledging, the watch deleting while the writer kept appending. So when a writer
     * is alive and the marker cannot name its session, nothing is sealed at all; the next
     * catch-up will.
     *
     * @return what was settled, or null when the directory was left alone.
     */
    fun settleOrphan(
        dir: File,
        readMarkerHex: () -> String?,
        serviceRunning: () -> Boolean,
    ): UnfinishedChunks.Settled? = locked {
        val markerHex = readMarkerHex()
        val writer = writerHex
        if (markerHex == null && (writer != null || serviceRunning())) return@locked null
        if (dir.name == markerHex || dir.name == writer) return@locked null
        UnfinishedChunks.settle(dir)
    }
}
