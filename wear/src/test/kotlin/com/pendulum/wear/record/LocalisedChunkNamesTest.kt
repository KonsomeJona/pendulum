package com.pendulum.wear.record

import com.pendulum.format.wire.Ack
import com.pendulum.wear.transfer.DataLayerTransfer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Locale

/**
 * Chunk file names on the watch do not follow its language (revue Neon, constat 20), and chunks
 * named under localised digits before the fix are still found.
 */
class LocalisedChunkNamesTest {

    @TempDir
    lateinit var dir: File

    private val previous: Locale = Locale.getDefault()

    @AfterEach
    fun restoreLocale() = Locale.setDefault(previous)

    @Test
    fun `a watch in Arabic names its chunks in ASCII digits`() {
        Locale.setDefault(Locale.forLanguageTag("ar-EG"))
        val store = ChunkStore(
            sessionDir = dir,
            sessionUuid = ByteArray(16),
            sensorResolution = 0.0023956f,
            sensorMaxRange = 78.4532f,
            fifoReserved = 3000,
            startIndex = 0,
            rateHz = 50,
            modeFlags = 0,
            wallClockMs = { 0L },
            elapsedNs = { 0L },
        )

        assertThat(store.chunkFile(7).name).isEqualTo("00007.pendulum")
    }

    @Test
    fun `a resend the phone asks for finds a chunk named under Arabic digits`() {
        val legacy = File(dir, ARABIC_7).apply { writeBytes(ByteArray(16)) }
        val resent = ArrayList<Pair<Int, File>>()

        DataLayerTransfer.reconcileAck(
            ack = Ack(
                sessionHex = "0123456789abcdef0123456789abcdef",
                ackedUpTo = 0,
                bitmapBase = 0,
                ackedBitmap = ByteArray(0),
                needResend = intArrayOf(7),
                phoneMs = 0L,
            ),
            dir = dir,
            inflight = { emptySet() },
            deleteItem = {},
            resendItem = { idx, f -> resent += idx to f },
        )

        assertThat(resent).containsExactly(7 to legacy)
        // The index reading the rest of the watch relies on already accepts those digits.
        assertThat(ChunkStore.highestIndexOnDisk(dir)).isEqualTo(7)
    }

    private companion object {
        const val ARABIC_7 = "٠٠٠٠٧.pendulum"
    }
}
