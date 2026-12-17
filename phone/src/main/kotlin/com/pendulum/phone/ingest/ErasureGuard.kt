package com.pendulum.phone.ingest

import android.content.Context
import com.pendulum.phone.time.Durations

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
 */
object ErasureGuard {

    private const val PREFS = "pendulum_erasure"
    private const val KEY = "erased_before_ms"
    private const val KEY_HEXES = "erased_hexes"

    /** The last erasure: its instant on the phone's clock, and the nights refused by identifier. */
    data class Erased(val beforeMs: Long, val hexes: Set<String>)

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
     */
    fun remember(context: Context, erasedBeforeMs: Long, hexes: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY, erasedBeforeMs)
            .putStringSet(KEY_HEXES, hexes)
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

    fun load(context: Context): Erased? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY)) return null
        // A copy: the set `getStringSet` returns must not be modified nor kept.
        return Erased(prefs.getLong(KEY, 0L), prefs.getStringSet(KEY_HEXES, emptySet()).orEmpty().toSet())
    }
}
