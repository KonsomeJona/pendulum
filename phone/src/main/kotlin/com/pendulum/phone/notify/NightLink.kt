package com.pendulum.phone.notify

/**
 * The address of a night's screen, `pendulum://night/<session>`, and the only reading of it that
 * `MainActivity` acts on.
 *
 * `MainActivity` is **exported** — it is the launcher activity — so the notification's explicit
 * intent does not keep this address private: any application can send the activity an intent with
 * the same data. What bounds it here is the intent that arrives while the activity exists
 * (`onNewIntent`): a navigation happens only for an address of exactly this shape, with a
 * hexadecimal session identifier in it, and whatever else arrives in `intent.data` is left alone.
 *
 * It does **not** bound the intent that starts the activity: that one is read by the `navDeepLink`
 * of the night destination, whose pattern accepts any value after the prefix. The screen it reaches
 * loads a night by that key and shows nothing for a key that names no night, and keeps the result
 * masked until the user asks for it (guard rail 2), so following the address reveals nothing.
 */
object NightLink {

    const val PREFIX = "pendulum://night/"

    /** The deep link of a night's screen. Must match the `navDeepLink` of `MainActivity`. */
    fun of(sessionHex: String): String = "$PREFIX$sessionHex"

    /** The session a link points at, or `null` if [data] is not a night link. */
    fun sessionOf(data: String?): String? {
        val rest = data?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX) ?: return null
        return rest.takeIf { HEX.matches(it) }
    }

    /**
     * The evening form's address: the evening notification (`Notifications.EVENING_LINK`) and the
     * watch's "open on the phone" button (`RemoteCommands.EVENING_LINK`) open it. Nothing read it
     * before, and the application opened on its home screen (revue Neon, constat 6).
     */
    const val TONIGHT = "pendulum://tonight"

    /** True for the evening form's address, and that exact address only. */
    fun isTonight(data: String?): Boolean = data == TONIGHT

    private val HEX = Regex("[0-9a-fA-F]+")
}
