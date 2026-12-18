package com.pendulum.phone.export

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * A bundle imported after "erase everything" keeps its night (revue Neon, constat 1).
 *
 * The erasure keeps the identifiers of the nights it held for good, and the purge that every
 * ingestion runs deletes the chunk directory of any of them, row or not. The import enqueues that
 * ingestion, so a night restored from its backup lost its raw chunks seconds after the import said
 * it had succeeded. An import is the user's explicit act, and it now wins over the past erasure:
 * the night leaves the refused identifiers before anything of it is written.
 *
 * `importBundle` needs Room and a `Context`, which this JVM suite does not have (the full sequence is
 * in `BundleImportTest`, androidTest). What is checked here is the order, on the source as it is
 * compiled: the guard forgets the night before the first chunk is written and before the row is
 * inserted — a purge running for another night between the two would otherwise still delete it.
 */
class ImportAfterErasureTest {

    @Test
    fun `the import withdraws the night from the erased ones before writing anything`() {
        val source = walkUpTo("src/main/kotlin/com/pendulum/phone/export/NightExporter.kt")!!.readText()
        val body = source.substringAfter("suspend fun importBundle(").substringBefore("\n    }\n")
        val forget = body.indexOf("ErasureGuard.forget(context, hex)")
        assertThat(forget).describedAs("ErasureGuard.forget(context, hex) in importBundle").isGreaterThan(0)
        // Witnesses that the body read is the import's.
        assertThat(body.indexOf("store.write(")).isGreaterThan(forget)
        assertThat(body.indexOf("insertIfAbsent(")).isGreaterThan(forget)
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
