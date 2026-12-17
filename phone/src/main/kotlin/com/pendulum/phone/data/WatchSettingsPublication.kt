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
 * The watch reads the item when a night starts, not when it changes: a value put before the watch
 * application was installed, or while it was reinstalled, would never reach a listener. Putting
 * the same payload again is deduplicated by the Data Layer, so this is called on every change and
 * every time the settings screen opens — the second call catches a put that failed the first time.
 */
object WatchSettingsPublication {

    private const val TAG = "PendulumSettings"

    /** Same as `ContextPublication`: a remote wait, not compressed by any bench scale. */
    private const val TIMEOUT_S = 20L

    /** @return true if the item entered the local replicated store. */
    fun put(context: Context, settings: WatchSettings): Boolean = try {
        val request = PutDataRequest.create(WirePaths.SETTINGS).setData(settings.encode())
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
