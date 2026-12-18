package com.pendulum.phone.ingest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The three writers of the erasure's preferences hold one lock (revue finaux, constat 5).
 *
 * `rememberRefused` runs on the listener's thread and `remember` in the erasure's coroutine; each
 * reads the set of identifiers, adds to it and commits. Without a common lock, a `remember` landing
 * between the read and the commit of a `rememberRefused` lost the nights the new erasure held. The
 * race needs two threads at the right instant, which a JVM test cannot place reliably, so the lock
 * itself is what is checked, on the source as it is compiled.
 */
class ErasureGuardLockTest {

    @Test
    fun `remember, rememberRefused, forget and load are synchronized on the guard`() {
        val source = walkUpTo("src/main/kotlin/com/pendulum/phone/ingest/ErasureGuard.kt")!!.readText()
        for (name in listOf("remember", "rememberRefused", "forget", "load")) {
            assertThat(source).describedAs(name).containsPattern("@Synchronized\\s+fun $name\\(")
        }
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
