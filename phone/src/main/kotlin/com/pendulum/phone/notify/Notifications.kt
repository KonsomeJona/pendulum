package com.pendulum.phone.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.pendulum.phone.R
import com.pendulum.phone.ui.MainActivity

/**
 * The phone's two notifications: the evening one, and the morning one.
 *
 * ### Why a notification rather than opening the app directly
 *
 * Because Android leaves no choice. The service that receives a message from the watch runs in
 * the background — it is Google Play Services that starts it — and launching an activity from the
 * background has been blocked since Android 10, silently. The user's tap on a notification is, by
 * contrast, an explicit and reliable exemption.
 *
 * ### What they never say
 *
 * **No figure.** Guard rail 2 masks the result at waking and journals its unveiling: a
 * notification that carried the value would be an unveiling with no trace, that is, the complete
 * circumvention of the guard rail through a side channel. The morning notification therefore says
 * that the watch has finished the night, and nothing about what was measured; the night screen it
 * opens keeps the result masked until the user asks for it.
 *
 * ### History
 *
 * Until 18 December 2026 only the evening notification existed, while the onboarding, the README
 * and `docs/06-interface.md` had for a while described a morning one: a first-night user granted
 * `POST_NOTIFICATIONS` for a notification that never came. The texts were brought back to the
 * evening one alone on 17 December, and the morning one was implemented the next day
 * ([nightReceived]). Do not describe a notification here before something posts it.
 *
 * Call sites: both are posted by `PendulumListenerService`, the evening one on a message from the
 * watch, the morning one on the closure item of a night. `AnalyzeWorker` and `RescoreWorker` post
 * nothing.
 */
object Notifications {

    /**
     * "The evening form is waiting for you" — posted when the watch asks for it.
     *
     * High priority: it is triggered by an explicit gesture of the user on their watch, at the
     * very moment they are waiting for a screen to light up. It is not a solicitation, it is an
     * answer.
     */
    // `notify` is guarded by `canNotify` from the very first line, but lint does not follow a
    // guard across a function call: `PermissionDetector` only analyses the body of the calling
    // method. Inlining the `checkSelfPermission` here would satisfy lint and leave the reason for
    // the guard homeless — it is the KDoc of `canNotify` that carries it, and it is worth more
    // than the warning. Same shape, same reason in `wear/transfer/WatchNotifications.kt`.
    @android.annotation.SuppressLint("MissingPermission")
    fun eveningContextRequest(ctx: Context) {
        if (!canNotify(ctx)) return
        createChannels(ctx)

        val intent = Intent(
            Intent.ACTION_VIEW,
            EVENING_LINK.toUri(),
            ctx,
            MainActivity::class.java,
        )
        val pending = PendingIntent.getActivity(
            ctx,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        NotificationManagerCompat.from(ctx).notify(
            EVENING_CONTEXT_ID,
            NotificationCompat.Builder(ctx, ACTION_CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(CONTEXT_TITLE)
                .setContentText(CONTEXT_BODY)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build(),
        )
    }

    /**
     * "The watch has finished the night" — posted once per night, when the closure item arrives.
     *
     * Whether to post, and which wording, is [MorningNotice.decide]; this function only builds
     * it. A **separate channel** from the evening one, at default importance: the evening one is a
     * heads-up because the user is standing in front of a watch that refuses to start; this one
     * is news that can wait in the shade, and the user can silence it without losing the evening
     * reminder. Channels are created when the first notification is posted ([createChannels]), not
     * at start-up: until then the system settings list neither of them, and there is nothing to
     * silence.
     *
     * Posted whenever the watch closes a night, whatever the hour or the reason — a manual stop at
     * 23:00, a recording that ended at 2 a.m. — not only in the morning; and not at all when the
     * closure reaches the phone more than a day after the night ended ([MorningNotice.MAX_AGE_MS]).
     *
     * A single identifier: if two nights arrive together (a phone off for two days), the second
     * replaces the first rather than stacking announcements, and the night list shows both. The
     * replacement **alerts again** (no `setOnlyAlertOnce`): with it, a night that arrived while
     * yesterday's notification was still in the shade — the user opened the app from the launcher,
     * which does not dismiss it — would have been a silent update, the crash variant included.
     *
     * @param nightKey `yyyy-MM-dd`, the evening the night attaches to.
     */
    @android.annotation.SuppressLint("MissingPermission") // same reason as above
    fun nightReceived(ctx: Context, notice: MorningNotice, nightKey: String, sessionHex: String) {
        if (!canNotify(ctx)) return
        createChannels(ctx)

        // The night screen, through the address `MainActivity` follows on `night/{hex}`. The
        // intent is **explicit** (component set), so no intent filter is needed and the browser
        // cannot open it. That does not make the address private: `MainActivity` is exported, and
        // any application can send it the same data. See [NightLink].
        val intent = Intent(
            Intent.ACTION_VIEW,
            NightLink.of(sessionHex).toUri(),
            ctx,
            MainActivity::class.java,
        )
        val pending = PendingIntent.getActivity(
            ctx,
            MORNING_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val night = runCatching {
            java.time.LocalDate.parse(nightKey).format(
                java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM),
            )
        }.getOrDefault(nightKey)
        val body = ctx.getString(
            when (notice) {
                MorningNotice.CLOSED -> R.string.waking_notification
                MorningNotice.CRASH -> R.string.waking_notification_crash
            },
            night,
        )

        NotificationManagerCompat.from(ctx).notify(
            MORNING_ID,
            NotificationCompat.Builder(ctx, MORNING_CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(ctx.getString(R.string.waking_notification_title))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build(),
        )
    }

    /**
     * Withdraws the morning notification, if it is still in the shade. "Erase everything" calls
     * it: tapping it afterwards would open a night that no longer exists.
     */
    fun cancelMorning(ctx: Context) {
        NotificationManagerCompat.from(ctx).cancel(MORNING_ID)
    }

    /**
     * `POST_NOTIFICATIONS` has been a runtime permission since Android 13, and `minSdk` is 30:
     * posting without holding it does not throw, it simply does nothing. Checking at least keeps
     * us from believing we have warned somebody.
     */
    private fun canNotify(ctx: Context): Boolean =
        // The version guard is not a precaution of style: below Android 13 the permission
        // **does not exist**, and `checkSelfPermission` of a permission that no package defines
        // returns `DENIED`, not "granted". `minSdk` being 30, this test made the application
        // entirely mute on Android 11 and 12 — the evening reminder never went out there, and the
        // "allow" button of the onboarding asked for an unknown permission, hence refused without
        // even showing a dialog. The comment above stated the fact; the code did not draw the
        // consequence from it.
        android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

    private fun createChannels(ctx: Context) {
        val manager = ctx.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                ACTION_CHANNEL,
                ACTION_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = ACTION_CHANNEL_DESC },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                MORNING_CHANNEL,
                ctx.getString(R.string.waking_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = ctx.getString(R.string.waking_channel_description) },
        )
    }

    const val EVENING_LINK = "pendulum://tonight"

    private const val ACTION_CHANNEL = "pendulum.action"
    private const val ACTION_CHANNEL_NAME = "Actions needed tonight"
    private const val ACTION_CHANNEL_DESC =
        "Sent when your watch asks for something that can only be done on the phone. " +
            "At most one per evening."

    private const val EVENING_CONTEXT_ID = 1
    private const val MORNING_ID = 2
    private const val MORNING_CHANNEL = "pendulum.morning"

    private const val CONTEXT_TITLE = "Pendulum — the evening record is not sealed"
    private const val CONTEXT_BODY =
        "Your watch will not start recording until it is. Tap to fill it in."
}
