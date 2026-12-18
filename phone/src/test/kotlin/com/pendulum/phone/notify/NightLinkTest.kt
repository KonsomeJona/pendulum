package com.pendulum.phone.notify

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The address of a night's screen, and what `MainActivity` agrees to follow.
 *
 * `MainActivity` is exported — it is the launcher activity — so any application can send it an
 * explicit intent. The notification's own intent therefore cannot be what keeps the address
 * private; what limits it is that only an address of this exact shape, with a session identifier
 * in it, is turned into a navigation.
 */
class NightLinkTest {

    @Test
    fun `the link the notification builds is read back to the same session`() {
        assertThat(NightLink.of("3fa9c01b")).isEqualTo("pendulum://night/3fa9c01b")
        assertThat(NightLink.sessionOf("pendulum://night/3fa9c01b")).isEqualTo("3fa9c01b")
    }

    @Test
    fun `only the night prefix is followed`() {
        assertThat(NightLink.sessionOf("pendulum://tonight")).isNull()
        assertThat(NightLink.sessionOf("https://night/3fa9c01b")).isNull()
        assertThat(NightLink.sessionOf("https://example.org/pendulum://night/3fa9c01b")).isNull()
        assertThat(NightLink.sessionOf("content://night/3fa9c01b")).isNull()
        assertThat(NightLink.sessionOf(null)).isNull()
        assertThat(NightLink.sessionOf("")).isNull()
    }

    @Test
    fun `a link without a session identifier, or with something else in its place, is refused`() {
        assertThat(NightLink.sessionOf("pendulum://night/")).isNull()
        assertThat(NightLink.sessionOf("pendulum://night/3fa9/../../x")).isNull()
        assertThat(NightLink.sessionOf("pendulum://night/3fa9?x=1")).isNull()
        assertThat(NightLink.sessionOf("pendulum://night/not hex")).isNull()
    }

    @Test
    fun `a morning notification that is already in the shade does not silence the next one`() {
        // `setOnlyAlertOnce(true)` on a notification that is reposted under the same identifier
        // makes the repost silent. The night's notification is exactly that when yesterday's is
        // still in the shade, and the CRASH variant is the one that matters most. Notification
        // objects cannot be built on the JVM here (no Robolectric), so this reads the source:
        // the guard is on the call, not on its effect.
        val source = sourceOf("Notifications.kt")
        assertThat(source.lines().filter { it.trim().startsWith(".setOnlyAlertOnce") }).isEmpty()
        // Witness that the scan reads the right file and sees a builder call.
        assertThat(source).contains(".setAutoCancel(true)")
    }

    @Test
    fun `a night link consumed during the onboarding stays consumed after a recreation`() {
        // `intent = Intent(intent).setData(null)` changes the instance only: after a rotation or
        // an unfold the system hands the original intent back. The consumed state therefore has
        // to go through the saved instance state. `Bundle` cannot be built on the JVM here, so
        // this reads the source: the save, its restore and the key shared by both.
        val source = sourceOf("../ui/MainActivity.kt")
        assertThat(source).contains("override fun onSaveInstanceState")
        assertThat(source).contains("putBoolean(NIGHT_LINK_CONSUMED")
        assertThat(source).contains("getBoolean(NIGHT_LINK_CONSUMED")
    }

    @Test
    fun `the evening link is recognised, and only that exact address`() {
        // The evening notification and the watch's button open `pendulum://tonight` (revue Neon,
        // constat 6). Nothing recognised it: the application opened on its home screen.
        assertThat(NightLink.TONIGHT).isEqualTo("pendulum://tonight")
        assertThat(NightLink.isTonight("pendulum://tonight")).isTrue()
        assertThat(NightLink.isTonight("pendulum://tonight/x")).isFalse()
        assertThat(NightLink.isTonight("pendulum://night/3fa9c01b")).isFalse()
        assertThat(NightLink.isTonight("https://tonight")).isFalse()
        assertThat(NightLink.isTonight(null)).isFalse()
        assertThat(Notifications.EVENING_LINK).isEqualTo(NightLink.TONIGHT)
    }

    @Test
    fun `the evening link opens the evening form, at a cold start and while the activity runs`() {
        // `MainActivity` cannot be launched on the JVM here, so this reads the source, like the
        // test above: the evening destination declares the link (cold start, read by the
        // `NavHost`), the `onNewIntent` listener follows it (activity already open), and the
        // consumed link is cleared so that a recreation does not replay it.
        val source = sourceOf("../ui/MainActivity.kt")
        val evening = source.substringAfter("composable(\n                ROUTE_EVENING,", missingDelimiterValue = "")
        assertThat(evening.substringBefore(") {\n")).describedAs("deep link of ROUTE_EVENING")
            .contains("deepLinks = listOf(navDeepLink { uriPattern = NightLink.TONIGHT })")
        assertThat(source).contains("if (NightLink.isTonight(intent.data?.toString())) nav.navigate(ROUTE_EVENING)")
        assertThat(source.substringAfter("fun consumeNightLink()").substringBefore("\n    }\n"))
            .contains("NightLink.isTonight(intent?.data?.toString())")
    }

    private fun sourceOf(name: String): String {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "phone/src/main/kotlin/com/pendulum/phone/notify/$name")
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("$name not found from ${System.getProperty("user.dir")}")
    }
}
