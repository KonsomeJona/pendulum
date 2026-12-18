package com.pendulum.phone.ingest

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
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
 *
 * ### Only within the erasure's boot (revue finale, constat 1)
 *
 * `elapsedRealtime` restarts from zero at every boot. Telling a reboot by "the elapsed time is
 * below the erasure's" only held for the first hours: once the new uptime passed the erasure's,
 * "now minus the time elapsed" landed as many days after the real erasure as separated the two
 * boots, was written back, and refused — and deleted the chunks of — the legitimate nights before
 * it. So the boot is identified by `Settings.Global.BOOT_COUNT`, kept with the instant, and the
 * correction applies only when it is the same now; with no count, at the erasure or now, there is
 * no correction. An identifier derived from the wall clock minus the uptime would move with the
 * very clock this correction distrusts.
 *
 * And the correction only ever moves the instant earlier. A later instant refuses more nights and
 * deletes their raw chunks, which nothing can bring back; an earlier one at worst admits a night
 * started shortly before the erasure that the phone did not hold, which the watch disowns on its
 * side and the user can erase again. The case the correction is for — a clock ahead at the
 * erasure — always moves it earlier; a clock behind is left as it was stored.
 */
object ErasureGuard {

    private const val PREFS = "pendulum_erasure"
    private const val KEY = "erased_before_ms"
    private const val KEY_HEXES = "erased_hexes"
    private const val KEY_ELAPSED = "erased_at_elapsed_ms"
    private const val KEY_BOOT = "erased_at_boot_count"

    /**
     * The last erasure: its instant on the phone's clock, the nights refused by identifier, and
     * `elapsedRealtime` and the boot count at the erasure (null when not kept: an erasure made by
     * an earlier version, or a phone that does not count its boots).
     */
    data class Erased(
        val beforeMs: Long,
        val hexes: Set<String>,
        val elapsedAtMs: Long? = null,
        val bootCount: Int? = null,
    )

    /**
     * [erased] with its instant taken again from the time elapsed since it: "now minus that time",
     * which does not depend on how the wall clock was set at the erasure. Unchanged when the
     * elapsed time or a boot count is unknown, or when the phone has booted again since
     * ([nowBootCount] differs): the elapsed clock then says nothing about the erasure. Never later
     * than the instant stored (see the class).
     */
    fun effective(erased: Erased?, nowWallMs: Long, nowElapsedMs: Long, nowBootCount: Int?): Erased? {
        if (erased == null) return null
        val at = erased.elapsedAtMs ?: return erased
        val boot = erased.bootCount ?: return erased
        if (nowBootCount == null || nowBootCount != boot) return erased
        // Same boot, so the elapsed clock cannot be below the erasure's; kept as a guard.
        if (nowElapsedMs < at) return erased
        return erased.copy(beforeMs = minOf(erased.beforeMs, nowWallMs - (nowElapsedMs - at)))
    }

    /**
     * What [load] writes back: the corrected instant when [effective] moved it earlier by more
     * than the margin, so that it outlives the next reboot; null otherwise. Pure, so that it is
     * tested.
     */
    fun toPersist(stored: Erased, nowWallMs: Long, nowElapsedMs: Long, nowBootCount: Int?): Long? {
        val now = effective(stored, nowWallMs, nowElapsedMs, nowBootCount) ?: return null
        return if (stored.beforeMs - now.beforeMs > Durations.ACTIVE.erasureClockMarginMs) now.beforeMs else null
    }

    /**
     * The nights refused after an erasure: those held at it, and every night an earlier erasure
     * refused (revue finale, constat 2). Replacing the set forgot the first erasure's nights, and
     * their chunks still in flight were admitted after the second.
     */
    fun nextHexes(previous: Set<String>, held: Set<String>): Set<String> = previous + held

    /**
     * The nights refused once [hex] is imported: all the others (revue Neon, constat 1). An import
     * is the user's explicit act and wins over a past erasure; left among the identifiers, the
     * night was deleted by the next purge (`ChunkStore.purgeErased`, which every ingestion runs)
     * seconds after the import said it had succeeded. Decision of 2026-12-18, open to review: the
     * other reading — an erased night never comes back — would refuse the import with a message
     * instead.
     */
    fun forgetting(hexes: Set<String>, hex: String): Set<String> = hexes - hex

    /** `Settings.Global.BOOT_COUNT`, null when the phone does not keep it. */
    fun bootCount(context: Context): Int? =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)
            .takeIf { it >= 0 }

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
     *
     * Nor is a chunk whose own header says it opened before the erasure, outside the margin, when
     * its night has no row (revue finale, constat 2). A chunk opens after its night starts, so its
     * night started earlier still: [refuses] would refuse its header by the same comparison. That
     * header may never come — the erasure removed it from the Data Layer and the watch disowned the
     * night — and those chunks were then kept for good, with no row. A night with a row is never
     * refused here: its header was admitted, and its chunks are not deleted on a clock.
     *
     * @param chunkStartWallMs `startWallMs` of the chunk's header, null when it cannot be read:
     *   then only the identifier decides.
     */
    fun admitChunk(
        hex: String,
        chunkStartWallMs: Long?,
        hasRow: Boolean,
        erased: Erased?,
        nowMs: Long,
        store: ChunkStore,
    ): Boolean {
        if (erased == null) return true
        val refused = hex in erased.hexes ||
            (!hasRow && chunkStartWallMs != null && refuses(hex, chunkStartWallMs, erased, nowMs))
        if (!refused) return true
        store.deleteSession(hex)
        return false
    }

    /**
     * `commit()`, not `apply()`: written before the erasure goes ahead, and must be there after.
     *
     * @param hexes the nights the phone holds at this instant, rows and chunk directories. Added
     *   to the nights earlier erasures refused ([nextHexes]).
     * @param elapsedAtMs `elapsedRealtime` at the same instant as [erasedBeforeMs].
     * @param bootCount [bootCount] at the same instant; null when unknown, and then the instant is
     *   never corrected.
     *
     * `@Synchronized`, with [rememberRefused] and [load], on this object: each reads the set of
     * identifiers or the instant, changes it and commits, from two threads (the listener's and the
     * erasure's coroutine). Unlocked, a `remember` landing between the read and the commit of a
     * `rememberRefused` lost the nights the new erasure held (revue finaux, constat 5).
     */
    @Synchronized
    fun remember(context: Context, erasedBeforeMs: Long, hexes: Set<String>, elapsedAtMs: Long, bootCount: Int?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getStringSet(KEY_HEXES, emptySet()).orEmpty()
        val edit = prefs.edit()
            .putLong(KEY, erasedBeforeMs)
            .putStringSet(KEY_HEXES, nextHexes(previous, hexes))
            .putLong(KEY_ELAPSED, elapsedAtMs)
        if (bootCount != null) edit.putInt(KEY_BOOT, bootCount) else edit.remove(KEY_BOOT)
        edit.commit()
    }

    /**
     * A night refused by its start joins the identifiers, so that its chunks still in flight are
     * dropped on arrival rather than left waiting for a header that will be refused.
     */
    @Synchronized
    fun rememberRefused(context: Context, hex: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hexes = prefs.getStringSet(KEY_HEXES, emptySet()).orEmpty() + hex
        prefs.edit().putStringSet(KEY_HEXES, hexes).commit()
    }

    /**
     * Withdraws [hex] from the refused nights ([forgetting]), before an import writes anything of
     * it. The instant is kept: it still refuses the nights the erasure removed and that were not
     * imported. Synchronized and committed: see [remember].
     */
    @Synchronized
    fun forget(context: Context, hex: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hexes = prefs.getStringSet(KEY_HEXES, emptySet()).orEmpty()
        if (hex !in hexes) return
        prefs.edit().putStringSet(KEY_HEXES, forgetting(hexes, hex)).commit()
    }

    /** The last erasure, its instant corrected by [effective]. Synchronized: see [remember]. */
    @Synchronized
    fun load(context: Context): Erased? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY)) return null
        val stored = Erased(
            prefs.getLong(KEY, 0L),
            // A copy: the set `getStringSet` returns must not be modified nor kept.
            prefs.getStringSet(KEY_HEXES, emptySet()).orEmpty().toSet(),
            if (prefs.contains(KEY_ELAPSED)) prefs.getLong(KEY_ELAPSED, 0L) else null,
            if (prefs.contains(KEY_BOOT)) prefs.getInt(KEY_BOOT, 0) else null,
        )
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowBoot = bootCount(context)
        toPersist(stored, nowWall, nowElapsed, nowBoot)?.let { prefs.edit().putLong(KEY, it).commit() }
        return effective(stored, nowWall, nowElapsed, nowBoot) ?: stored
    }
}
