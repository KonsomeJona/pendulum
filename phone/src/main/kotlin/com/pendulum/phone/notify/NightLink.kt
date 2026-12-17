package com.pendulum.phone.notify

/**
 * The address of a night's screen, `pendulum://night/<session>`, and the only reading of it that
 * `MainActivity` acts on.
 *
 * `MainActivity` is **exported** — it is the launcher activity — so the notification's explicit
 * intent does not keep this address private: any application can send the activity an intent with
 * the same data. What bounds it is here: a navigation happens only for an address of exactly this
 * shape, with a hexadecimal session identifier in it. Whatever else arrives in `intent.data` is
 * left alone. The screen it reaches still keeps the result masked until the user asks for it
 * (guard rail 2), so following the address reveals nothing.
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

    private val HEX = Regex("[0-9a-fA-F]+")
}
