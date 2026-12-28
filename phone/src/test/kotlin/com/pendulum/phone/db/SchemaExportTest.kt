package com.pendulum.phone.db

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The schema of the database the first installations create is in the repository (revue finaux,
 * constat 4).
 *
 * `exportSchema = true` only writes a file; it is the committed file that makes the first migration
 * verifiable, and it cannot be produced after the fact for a version already installed. The export
 * used to go through a raw KSP argument, which no Gradle task declared as an output: the debug and
 * release processors wrote the same file, and a build restored from the cache wrote none.
 */
class SchemaExportTest {

    @Test
    fun `the v1 schema is committed and the Room plugin declares where it goes`() {
        val module = moduleDir()
        val schemas = File(module, "schemas").walkTopDown()
            .filter { it.isFile && it.name == "1.json" && it.parentFile.name.endsWith("PendulumDatabase") }
            .toList()
        assertThat(schemas).describedAs("phone/schemas/**/PendulumDatabase/1.json").hasSize(1)
        assertThat(schemas.single().readText()).contains("\"version\": 1").contains("\"night_session\"")

        val build = File(module, "build.gradle.kts").readText()
        assertThat(build).contains("schemaDirectory(\"\$projectDir/schemas\")")
        assertThat(build).doesNotContain("room.schemaLocation")
    }

    /** A view that differs by one space makes every installed database impossible to open. */
    @Test
    fun `the migration recreates the view exactly as Room exports it`() {
        val exported = File(moduleDir(), "schemas/com.pendulum.phone.db.PendulumDatabase/${PendulumDatabase.VERSION}.json")
            .readText().lines().single { it.contains("CREATE VIEW") }
            .substringAfter("\"createSql\": \"").substringBeforeLast('"')
            .replace("\\n", "\n").replace("\${VIEW_NAME}", "comparable_night")
        assertThat(PendulumDatabase.CREATE_COMPARABLE_NIGHT).isEqualTo(exported)
    }

    private fun moduleDir(): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) {
            for (candidate in listOf(d, File(d, "phone"))) {
                if (File(candidate, "src/main/kotlin/com/pendulum/phone/db/PendulumDatabase.kt").isFile) return candidate
            }
            d = d.parentFile
        }
        error("phone module not found from ${System.getProperty("user.dir")}")
    }
}
