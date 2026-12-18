package com.pendulum.wear.manifest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The watch keeps raw nights until the phone has acknowledged them, and the privacy policy says
 * neither application can be copied by the system to a backup or to another device.
 *
 * `allowBackup="false"` alone does not say that: it covers cloud backup, while device-to-device
 * transfer is governed by `dataExtractionRules` (Android 12+) and `fullBackupContent` (Android 11),
 * as the phone's own `data_extraction_rules.xml` explains. The manifest is read as text because the
 * merged manifest only exists after a build; the merged one is checked separately by the lot.
 */
class BackupExclusionTest {

    private val domains = listOf("root", "database", "sharedpref", "file", "external")

    @Test
    fun `the watch manifest points at both exclusion files and keeps allowBackup off`() {
        val manifest = fileOf("wear/src/main/AndroidManifest.xml").readText()
        assertThat(manifest).contains("""android:allowBackup="false"""")
        assertThat(manifest).contains("""android:dataExtractionRules="@xml/data_extraction_rules"""")
        assertThat(manifest).contains("""android:fullBackupContent="@xml/backup_rules"""")
    }

    @Test
    fun `the extraction rules exclude every domain from cloud backup and from device transfer`() {
        val rules = fileOf("wear/src/main/res/xml/data_extraction_rules.xml").readText()
        val cloud = rules.substringAfter("<cloud-backup").substringBefore("</cloud-backup>")
        val transfer = rules.substringAfter("<device-transfer").substringBefore("</device-transfer>")
        for (d in domains) {
            assertThat(cloud).contains("""<exclude domain="$d"""")
            assertThat(transfer).contains("""<exclude domain="$d"""")
        }
    }

    @Test
    fun `the pre-Android 12 rules exclude every domain`() {
        val rules = fileOf("wear/src/main/res/xml/backup_rules.xml").readText()
        for (d in domains) assertThat(rules).contains("""<exclude domain="$d"""")
    }

    @Test
    fun `the watch rules are the same as the phone rules`() {
        for (name in listOf("data_extraction_rules.xml", "backup_rules.xml")) {
            val phone = body(fileOf("phone/src/main/res/xml/$name"))
            val watch = body(fileOf("wear/src/main/res/xml/$name"))
            assertThat(watch).isEqualTo(phone)
        }
    }

    // The rules without their leading comment, which is allowed to differ between the modules.
    private fun body(f: File): String = f.readText().substringAfter("-->").trim()

    private fun fileOf(path: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, path)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$path not found from ${System.getProperty("user.dir")}")
    }
}
