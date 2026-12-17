package com.pendulum.phone.ingest

import android.content.Context
import android.os.SystemClock
import com.pendulum.phone.time.Durations
import kotlin.math.abs

/**
 * The phone's half of the erasure's tombstone: a night that started before the last "erase
 * everything" is never announced into the database again, and its chunks are not kept.
 *
 * The watch keeps an `ERASED` state for every night it disowns, and re-reads it just before and
 * just after it puts a session header. That leaves one window it cannot close on its own: a header
 * already on its way to the phone when the erasure lands on the watch (refonte, décision 4). The
 * phone knows the instant it erased at and the nights it held then, so the last word is here: the
 * header is dropped, and `insertIfAbsent` never recreates the row the user erased.
 *
 * ### Two clocks (revue lot refonte, constat 3)
 *
 * A night's start comes from the watch's clock, the erasure instant from the phone's. Compared
 * without a margin, a night started just after the erasure on a watch a little behind was refused,
 * for good and in silence. So a night is refused:
 *
 *  - **by its identifier**, when the phone held it at the erasure (a row or a chunk directory) —
 *    no clock involved, and that covers the night being recorded at that moment, whose OPEN header
 *    was put at its start;
 *  - **by its start**, when it started more than [Durations.erasureClockMarginMs] before the
 *    erasure. Ten minutes: a watch paired to a phone takes its time from it, so the two are seconds
 *    apart in the normal case, and the margin is for a clock set by hand. A night the phone never
 *    heard of before the erasure — a phone off all night, erased in the morning before the watch
 *    synced — started hours earlier, far outside the margin. What the margin lets through is a
 *    night started within it and never announced before the erasure.
 *
 * An erasure instant later than the phone's clock now by more than the margin means the clock was
 * ahead when the user erased: the instant then says nothing about the watch's nights, and it would
 * refuse every new one until the real time caught up. Only the identifiers are used then.
 *
 * ### A clock put right after the erasure (revue lot refonte-2, constat 10)
 *
 * The check above only holds while the instant is still ahead. Once the real time had passed it, a
 * night started between the real erasure and the stored instant, whose header came late, was
 * refused by its start, and then by its identifier. So the time elapsed since boot is kept with
 * the instant, and as long as the phone has not rebooted the instant is taken again as "now minus
 * the time elapsed since the erasure" ([effective]), which a clock set right since then does not
 * move. When it moves the instant by more than the margin, the corrected value is written back,
 * so that it outlives the next reboot.
 */
object ErasureGuard {

    private const val PREFS = "pendulum_erasure"
    private const val KEY = "erased_before_ms"
    private const val KEY_HEXES = "erased_hexes"
    private const val KEY_ELAPSED = "erased_at_elapsed_ms"

    /**
     * The last erasure: its instant on the phone's clock, the nights refused by identifier, and
     * `elapsedRealtime` at the erasure (null when it was not kept, an erasure made by an earlier
     * version).
     */
    data class Erased(val beforeMs: Long, val hexes: Set<String>, val elapsedAtMs: Long? = null)

    /**
     * [erased] with its instant taken again from the time elapsed since it: "now minus that time",
     * which does not depend on how the wall clock was set at the erasure. Unchanged when the
     * elapsed time is unknown or the phone has rebooted since (the elapsed clock restarted below
     * it).
     */
    fun effective(erased: Erased?, nowWallMs: Long, nowElapsedMs: Long): Erased? {
        if (erased == null) return null
        val at = erased.elapsedAtMs ?: return erased
        if (nowElapsedMs < at) return erased
        return erased.copy(beforeMs = nowWallMs - (nowElapsedMs - at))
    }

    /** Pure: true when the night [hex], started at [startWallMs] on the watch, was erased. */
    fun refuses(
        hex: String,
        startWallMs: Long,
        erased: Erased?,
        nowMs: Long,
        marginMs: Long = Durations.ACTIVE.erasureClockMarginMs,
    ): Boolean {
        if (erased == null) return false
        if (hex in erased.hexes) return true
        if (erased.beforeMs > nowMs + marginMs) return false
        return startWallMs < erased.beforeMs - marginMs
    }

    /**
     * The header's admission, before any row is written. A refused night also loses the chunks
     * that came before its header: kept, they stayed on the phone with no row to attach them to,
     * which "erase everything" had promised away.
     *
     * @return false when the header must be dropped.
     */
    fun admitSession(hex: String, startWallMs: Long, erased: Erased?, nowMs: Long, store: ChunkStore): Boolean {
        if (!refuses(hex, startWallMs, erased, nowMs)) return true
        store.deleteSession(hex)
        return false
    }

    /**
     * A chunk's admission, before it is written: a chunk of a night refused by identifier is not
     * kept, and anything written for it before is removed.
     */
    fun admitChunk(hex: String, erased: Erased?, store: ChunkStore): Boolean {
        if (erased == null || hex !in erased.hexes) return true
        store.deleteSession(hex)
        return false
    }

    /**
     * `commit()`, not `apply()`: written before the erasure goes ahead, and must be there after.
     *
     * @param hexes the nights the phone holds at this instant, rows and chunk directories.
     * @param elapsedAtMs `elapsedRealtime` at the same instant as [erasedBeforeMs].
     */
    fun remember(context: Context, erasedBeforeMs: Long, hexes: Set<String>, elapsedAtMs: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY, erasedBeforeMs)
            .putStringSet(KEY_HEXES, hexes)
            .putLong(KEY_ELAPSED, elapsedAtMs)
            .commit()
    }

    /**
     * A night refused by its start joins the identifiers, so that its chunks still in flight are
     * dropped on arrival rather than left waiting for a header that will be refused.
     */
    fun rememberRefused(context: Context, hex: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hexes = prefs.getStringSet(KEY_HEXES, emptySet()).orEmpty() + hex
        prefs.edit().putStringSet(KEY_HEXES, hexes).commit()
    }

    /** The last erasure, its instant corrected by [effective]. */
    fun load(context: Context): Erased? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY)) return null
        val stored = Erased(
            prefs.getLong(KEY, 0L),
            // A copy: the set `getStringSet` returns must not be modified nor kept.
            prefs.getStringSet(KEY_HEXES, emptySet()).orEmpty().toSet(),
            if (prefs.contains(KEY_ELAPSED)) prefs.getLong(KEY_ELAPSED, 0L) else null,
        )
        val now = effective(stored, System.currentTimeMillis(), SystemClock.elapsedRealtime()) ?: stored
        if (abs(now.beforeMs - stored.beforeMs) > Durations.ACTIVE.erasureClockMarginMs) {
            prefs.edit().putLong(KEY, now.beforeMs).commit()
        }
        return now
    }
}
