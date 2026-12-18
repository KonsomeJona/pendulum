package com.pendulum.phone.data

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The stop time set on the phone reaches the watch before the next night, and the Settings note
 * says no more than that (revue lot refonte, constat 4). Read from the sources: `PutDataRequest`
 * and `Application` do not run on the JVM.
 */
class WatchSettingsPublicationTest {

    @Test
    @DisplayName("the settings item is put urgent: a non-urgent item can wait 30 minutes, past the start of the night")
    fun `the item is urgent`() {
        val src = walkUpTo("src/main/kotlin/com/pendulum/phone/data/WatchSettingsPublication.kt")!!.readText()
        assertThat(src.substringAfter("fun put(")).contains(".setUrgent()")
    }

    @Test
    @DisplayName("the setting is put again at every start of the app, not only when Settings is opened")
    fun `republished at start`() {
        val app = walkUpTo("src/main/kotlin/com/pendulum/phone/PendulumApp.kt")!!.readText()
        assertThat(app.substringAfter("override fun onCreate()")).contains("WatchSettingsPublication.put(")
    }

    @Test
    @DisplayName("the note says the time applies from the next night the watch starts after receiving it")
    fun `the note is exact`() {
        val strings = walkUpTo("src/main/res/values/strings.xml")!!.readText()
        val note = Regex("""<string name="settings_stop_time_note">([^<]*)</string>""").find(strings)!!.groupValues[1]
        assertThat(note).contains("after receiving it")
        assertThat(note).doesNotContain("Applies from the next night;")
    }

    private fun walkUpTo(relative: String): File? {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) {
            for (candidate in listOf(File(d, relative), File(d, "phone/$relative"))) {
                if (candidate.isFile) return candidate
            }
            d = d.parentFile
        }
        return null
    }
}
