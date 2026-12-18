package com.pendulum.phone.notify

import com.pendulum.format.wire.SessionState
import com.pendulum.format.wire.StopReason
import com.pendulum.phone.time.Durations

/**
 * Whether the arrival of a `/pendulum/session` item deserves the morning notification, and which.
 *
 * Isolated from Android so that the three rules that matter can be tested on the JVM:
 *
 * 1. **Only the closure.** `OPEN` items are re-put all night; a notification per item would be a
 *    notification per hour.
 * 2. **Once per night.** The closure item can arrive twice — the watch re-puts it, and the Data
 *    Layer redelivers it after a phone restart. The test is on the state the phone had stored
 *    **before** this item: if it already read `CLOSED`, this night has already been announced. The
 *    database is the memory, so a restart of the process does not reset it, and nothing else needs
 *    to be persisted.
 * 3. **Not for an old night.** A reinstalled or restored phone receives again every closure item
 *    the watch still holds. Announcing "your night has arrived" for a night of last week would be
 *    false in the only sense that counts: it is not the night that just ended.
 *
 * What the notification says is decided here too, between two cases only: a normal stop, and a
 * recording that ended without one ([StopReason.CRASH] — the watch restarted or the recorder was
 * killed, and the session was closed when it came back up). The second deserves its own wording, because
 * "recording finished" would describe a night that stopped at 2 am as if it had run its course.
 */
enum class MorningNotice {
    /** The watch closed the night through a stop condition. */
    CLOSED,

    /** The night was closed when it came back up, not by a stop condition. */
    CRASH,
    ;

    companion object {

        /**
         * Beyond this delay after the end of the night, the closure is no longer news. Long enough
         * for a phone left off all night and turned on in the afternoon; short enough that a
         * resynchronised history stays silent. 24 h, in the catalogue of `Durations`.
         */
        val MAX_AGE_MS: Long get() = Durations.ACTIVE.morningNoticeMaxAgeMs

        /**
         * @param storedState `night_session.state` **before** this item was written, `null` if
         *   the phone had no row for this session yet.
         * @param itemState the state carried by the item.
         * @param stopReason the stop cause carried by the item, `null` if absent.
         * @param endedAtMs the end of the night on the watch's clock, or its start when the item
         *   carries no end.
         * @param nowMs the phone's clock.
         * @param erasedAtMs when the user last chose "erase everything", `null` if never. That
         *   erasure deletes the row this function reads [storedState] from, so a closure item the
         *   watch still holds would come back as a night with no stored state and be announced a
         *   second time. A night that ended before the erasure is one the user has deleted.
         * @return the notification to post, or `null` for none.
         */
        fun decide(
            storedState: String?,
            itemState: SessionState,
            stopReason: StopReason?,
            endedAtMs: Long,
            nowMs: Long,
            erasedAtMs: Long? = null,
        ): MorningNotice? {
            if (itemState != SessionState.CLOSED) return null
            if (erasedAtMs != null && endedAtMs <= erasedAtMs) return null
            if (storedState == SessionState.CLOSED.name) return null
            if (nowMs - endedAtMs > MAX_AGE_MS) return null
            return if (stopReason == StopReason.CRASH) CRASH else CLOSED
        }
    }
}
