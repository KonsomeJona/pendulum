package com.pendulum.wear.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.pendulum.format.wire.WirePaths
import java.util.concurrent.TimeUnit

/**
 * **debug** variant: puts the sealed evening context into the watch's own Data Layer store, as the
 * phone would have.
 *
 * Why it exists: `Preflight` refuses the start as long as `/pendulum/context/<night key>` is
 * absent, and that item is only ever written by the phone (`ContextPublication.put`). Between two
 * emulators no Data Layer byte crosses, so a watch recorded next to a phone emulator stays on
 * "Not ready" however the evening form was filled in. This receiver closes that gap for a
 * screen recording, and for nothing else: the start itself is still a tap on the watch's own
 * button, and `Preflight` still runs its other checks (battery, space, refusals).
 *
 * The format is the phone's, not a new one: same path ([WirePaths.context] of
 * [WirePaths.nightKey]), same payload (the sealing instant in milliseconds, as decimal ASCII), same
 * urgency. The two helpers below build exactly what `ContextPublication` builds, so a change of
 * format on the phone side that is not followed here fails `SealContextReceiverTest`.
 *
 * Driven from the shell:
 * `adb shell am broadcast -n me.takohi.pendulum/com.pendulum.wear.debug.SealContextReceiver`
 *
 * It lives in `src/debug/` and is declared in `src/debug/AndroidManifest.xml`: the release
 * variant does not compile it and its merged manifest does not name it.
 */
class SealContextReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val now = System.currentTimeMillis()
        val request = PutDataRequest.create(contextPath(now))
            .setData(payload(now))
            .setUrgent()
        // `goAsync` keeps the process alive for the length of the put; a broadcast receiver that
        // returns right away may see its process reclaimed before the task completes.
        val pending = goAsync()
        Thread {
            try {
                Tasks.await(
                    Wearable.getDataClient(context.applicationContext).putDataItem(request),
                    TIMEOUT_S,
                    TimeUnit.SECONDS,
                )
                Log.i(TAG, "context sealed locally: ${request.uri.path}")
            } catch (e: Exception) {
                Log.w(TAG, "context not put", e)
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        private const val TAG = "PendulumDebugSeal"
        private const val TIMEOUT_S = 20L

        /** `/pendulum/context/<night key>`, the key `Preflight` reads at the same instant. */
        internal fun contextPath(
            nowMs: Long,
            zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
        ): String = WirePaths.context(WirePaths.nightKey(nowMs, zone))

        /** The sealing instant, as `ContextPublication.put` writes it. */
        internal fun payload(sealedAtMs: Long): ByteArray = sealedAtMs.toString().toByteArray()
    }
}
