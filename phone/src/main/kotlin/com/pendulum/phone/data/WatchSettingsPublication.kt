package com.pendulum.phone.data

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.pendulum.format.wire.WatchSettings
import com.pendulum.format.wire.WirePaths
import java.util.concurrent.TimeUnit

/**
 * Puts the watch's settings into the replicated store, under [WirePaths.SETTINGS].
 *
 * The watch keeps the item as it arrives (a listener), and also reads it, briefly, when a night
 * starts: a value put before the watch application was installed, or while it was reinstalled,
 * never reaches a listener. Putting the same payload again is deduplicated by the Data Layer, so
 * this is called on every change, every time the settings screen opens, and at every start of the
 * app — the later calls catch a put that failed, and a phone whose data was erased puts its
 * default back rather than letting the watch keep a value the phone no longer shows (revue lot
 * refonte, constat 4).
 *
 * **Urgent**: a non-urgent item may wait up to 30 minutes before it is synchronised, and a time
 * changed at 22:00 for a night started at 22:05 then arrived after the night had fixed its own.
 */
object WatchSettingsPublication {

    private const val TAG = "PendulumSettings"

    /** Same as `ContextPublication`: a remote wait, not compressed by any bench scale. */
    private const val TIMEOUT_S = 20L

    /** @return true if the item entered the local replicated store. */
    fun put(context: Context, settings: WatchSettings): Boolean = try {
        val request = PutDataRequest.create(WirePaths.SETTINGS).setData(settings.encode()).setUrgent()
        Tasks.await(
            Wearable.getDataClient(context.applicationContext).putDataItem(request),
            TIMEOUT_S,
            TimeUnit.SECONDS,
        )
        true
    } catch (e: Exception) {
        // The setting is saved on the phone; the watch keeps its previous value until the next
        // put goes through.
        Log.w(TAG, "watch settings not published", e)
        false
    }
}
