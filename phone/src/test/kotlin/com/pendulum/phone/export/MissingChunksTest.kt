package com.pendulum.phone.export

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MissingChunksTest {

    @Test
    fun `the chunks the watch announced and that never arrived are counted`() {
        assertThat(NightExporter.missingChunks(declared = 100, received = 60, written = 58)).isEqualTo(42)
        assertThat(NightExporter.missingChunks(declared = 100, received = 100, written = 100)).isEqualTo(0)
    }

    @Test
    fun `a night not closed yet counts the files that are gone`() {
        assertThat(NightExporter.missingChunks(declared = null, received = 60, written = 58)).isEqualTo(2)
    }
}
