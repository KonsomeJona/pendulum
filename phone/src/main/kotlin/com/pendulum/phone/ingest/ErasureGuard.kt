package com.pendulum.phone.ingest

import android.content.Context

/**
 * The phone's half of the erasure's tombstone: a night that started before the last "erase
 * everything" is never announced into the database again.
 *
 * The watch keeps an `ERASED` state for every night it disowns, and re-reads it just before and
 * just after it puts a session header. That leaves one window it cannot close on its own: a header
 * already on its way to the phone when the erasure lands on the watch (refonte, décision 4). The
 * phone knows the instant it erased at, and a night's start is in every header, so the last word is
 * here: the header is dropped, and `insertIfAbsent` never recreates the row the user erased.
 *
 * The comparison is the one the watch makes (`DataLayerTransfer.disownSessions`): the start of the
 * night against the erasure instant, on two clocks a few seconds apart at worst.
 */
object ErasureGuard {

    private const val PREFS = "pendulum_erasure"
    private const val KEY = "erased_before_ms"

    /** Pure: true when a night started at [startWallMs] was covered by the erasure. */
    fun refuses(startWallMs: Long, erasedBeforeMs: Long?): Boolean =
        erasedBeforeMs != null && startWallMs < erasedBeforeMs

    /** `commit()`, not `apply()`: written before the erasure goes ahead, and must be there after. */
    fun remember(context: Context, erasedBeforeMs: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY, erasedBeforeMs).commit()
    }

    fun erasedBeforeMs(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .takeIf { it.contains(KEY) }
            ?.getLong(KEY, 0L)
}
