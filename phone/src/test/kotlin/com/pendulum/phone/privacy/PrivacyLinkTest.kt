package com.pendulum.phone.privacy

import com.pendulum.phone.health.PermissionsRationaleActivity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The privacy policy must be reachable from inside the application: from the screen Health Connect
 * opens to explain the permissions, and from Settings › About. Both read the same constant, and the
 * constant must be the address the page declares as its own.
 */
class PrivacyLinkTest {

    @Test
    fun `the in-app address is the canonical address of the published page`() {
        assertThat(PrivacyPolicy.URL).isEqualTo("https://konsomejona.github.io/pendulum/privacy.html")
        assertThat(textOf("docs-site/privacy.html"))
            .contains("<link rel=\"canonical\" href=\"${PrivacyPolicy.URL}\">")
    }

    @Test
    fun `the Health Connect rationale links the policy and justifies the history permission`() {
        val text = PermissionsRationaleActivity.RATIONALE.replace(Regex("\\s+"), " ")
        assertThat(text).contains(PrivacyPolicy.URL)
        assertThat(text).contains("older than 30 days")
    }

    @Test
    fun `Settings About has a privacy policy row`() {
        assertThat(textOf("phone/src/main/res/values/strings.xml"))
            .contains("<string name=\"settings_privacy_policy\">")
        assertThat(textOf("phone/src/main/kotlin/com/pendulum/phone/ui/settings/SettingsScreen.kt"))
            .contains("R.string.settings_privacy_policy")
    }

    private fun textOf(path: String): String {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, path)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("$path not found from ${System.getProperty("user.dir")}")
    }
}
