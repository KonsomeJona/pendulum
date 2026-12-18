package com.pendulum.wear.record

import android.util.Log
import com.pendulum.format.ChunkFileName
import com.pendulum.format.ChunkFormat
import com.pendulum.format.ChunkReader
import com.pendulum.format.ChunkRepair
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * The chunks a dead writer left without their end marker (A3).
 *
 * A chunk with no end marker is never published: `DataLayerTransfer.summarize` refuses it, so
 * that the phone never acknowledges — and the watch never deletes — a file still being written.
 * Once the writer is dead that refusal is permanent: the file is never sent, never acknowledged,
 * never deleted. The signal it holds never reaches the phone, and the file counts towards
 * `Preflight.CHUNK_DIR_CAP_BYTES` until the night that is refused with `BACKLOG_AT_CAP`.
 *
 * [settle] turns each such file into one the protocol knows how to carry:
 *  - **sealed** when it holds at least one signal block: `ChunkRepair.seal` keeps every record the
 *    reader decodes, byte for byte, and writes the end marker for exactly those; what is lost is
 *    the partial record at the tail, which the reader would have discarded anyway;
 *  - **removed** when it holds none (the header `open` flushes before the first block reaches the
 *    disk) or when its header is unreadable: nothing in it can ever be read, by the watch or the
 *    phone, so removing it loses nothing.
 *
 * **Only for a session no writer is attached to** — the resume before its `ChunkStore` opens, a
 * crashed session being finalised, a directory that is not the active session's. Sealing the
 * chunk being written would put an end marker in the middle of the file.
 */
object UnfinishedChunks {

    private const val TAG = "PendulumSettle"

    /**
     * Indices sealed and indices removed, in ascending order; [failed]: the chunks whose sealed
     * version could not be put in place, left exactly as they were (unsealed) for the next pass.
     */
    data class Settled(val sealed: List<Int>, val discarded: List<Int>, val failed: List<Int> = emptyList())

    /**
     * Runs under [SessionCustody]: two settles of the same directory never interleave, so the
     * temporary file of one is never the victim of the other's purge or rename.
     */
    fun settle(dir: File): Settled = settle(dir) { from, to -> from.renameTo(to) }

    internal fun settle(
        dir: File,
        readAll: (File) -> ByteArray = { it.readBytes() },
        rename: (File, File) -> Boolean,
    ): Settled = SessionCustody.locked { settleLocked(dir, readAll, rename) }

    private fun settleLocked(dir: File, readAll: (File) -> ByteArray, rename: (File, File) -> Boolean): Settled {
        val sealed = ArrayList<Int>()
        val discarded = ArrayList<Int>()
        val failed = ArrayList<Int>()
        // The leftover of a kill during a previous seal: the original file is still in place.
        // Under the lock, so no other settle is writing it now.
        dir.listFiles { f -> f.name.endsWith(".pendulum.tmp") }?.forEach { it.delete() }
        val files = dir.listFiles { f -> f.name.endsWith(".pendulum") }
            ?.let { ChunkFileName.byIndex(it.asList()) }
            ?: return Settled(sealed, discarded, failed)
        for (f in files) {
            val idx = f.nameWithoutExtension.toIntOrNull() ?: continue
            // Almost every chunk is complete: its last 32 bytes say so, and the file is not read.
            // A catch-up runs on every acknowledgement, night included, and used to read and
            // CRC-check up to the whole backlog (200 MB) twice over each time.
            if (endsWithEndMarker(f)) continue
            // A chunk can vanish between the listing and the read: an acknowledgement from the
            // phone (`applyAck`) deletes it, without the lock, while a resume settles the
            // directory. Gone is fine — the phone has it — and must not take the others down,
            // nor crash the recording thread the resume runs on (revue lot 1b, constat 5). Any
            // other read failure leaves that chunk unsealed for the next pass.
            val bytes = try {
                readAll(f)
            } catch (e: Exception) {
                if (f.exists()) {
                    Log.w(TAG, "could not read ${f.name}: left unsealed", e)
                    failed += idx
                }
                continue
            }
            val repaired = ChunkRepair.seal(bytes)
            when {
                repaired != null -> {
                    if (writeAtomically(f, repaired, rename)) {
                        sealed += idx
                    } else {
                        Log.w(TAG, "could not put the sealed ${f.name} in place: left unsealed")
                        failed += idx
                    }
                }
                !isComplete(bytes) -> {
                    f.delete()
                    discarded += idx
                }
            }
        }
        return Settled(sealed, discarded, failed)
    }

    private fun endsWithEndMarker(f: File): Boolean = try {
        RandomAccessFile(f, "r").use { raf ->
            val n = ChunkFormat.FOOTER_SIZE
            if (raf.length() < n) return@use false
            val tail = ByteArray(n)
            raf.seek(raf.length() - n)
            raf.readFully(tail)
            ChunkRepair.isEndMarker(tail)
        }
    } catch (e: Exception) {
        false
    }

    private fun isComplete(bytes: ByteArray): Boolean = try {
        ChunkReader.forEachBlock(bytes.inputStream()) {}.complete
    } catch (e: Exception) {
        false
    }

    /**
     * `tmp` + `fsync` + `rename`: a kill during the seal leaves either the unsealed file or the
     * sealed one, never half of each.
     *
     * When the `rename` fails the original is **never** deleted to make room (the fallback
     * `SessionStore` uses for its marker): here the target is the only copy of the signal. The
     * temporary is dropped and the chunk stays unsealed; the next pass tries again.
     *
     * @return true if the sealed version is in place.
     */
    private fun writeAtomically(target: File, bytes: ByteArray, rename: (File, File) -> Boolean): Boolean {
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(bytes)
            it.flush()
            it.fd.sync()
        }
        if (rename(tmp, target)) return true
        tmp.delete()
        return false
    }
}
