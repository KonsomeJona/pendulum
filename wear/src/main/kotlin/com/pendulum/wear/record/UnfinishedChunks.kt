package com.pendulum.wear.record

import com.pendulum.format.ChunkReader
import com.pendulum.format.ChunkRepair
import java.io.File
import java.io.FileOutputStream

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

    /** Indices sealed and indices removed, in ascending order. */
    data class Settled(val sealed: List<Int>, val discarded: List<Int>)

    fun settle(dir: File): Settled {
        val sealed = ArrayList<Int>()
        val discarded = ArrayList<Int>()
        // The leftover of a kill during a previous seal: the original file is still in place.
        dir.listFiles { f -> f.name.endsWith(".pendulum.tmp") }?.forEach { it.delete() }
        val files = dir.listFiles { f -> f.name.endsWith(".pendulum") }
            ?.sortedBy { it.name }
            ?: return Settled(sealed, discarded)
        for (f in files) {
            val idx = f.nameWithoutExtension.toIntOrNull() ?: continue
            val bytes = f.readBytes()
            val repaired = ChunkRepair.seal(bytes)
            when {
                repaired != null -> {
                    writeAtomically(f, repaired)
                    sealed += idx
                }
                !isComplete(bytes) -> {
                    f.delete()
                    discarded += idx
                }
            }
        }
        return Settled(sealed, discarded)
    }

    private fun isComplete(bytes: ByteArray): Boolean = try {
        ChunkReader.forEachBlock(bytes.inputStream()) {}.complete
    } catch (e: Exception) {
        false
    }

    /** `tmp` + `fsync` + `rename`, as `SessionStore` writes its marker: a kill during the seal
     *  leaves either the unsealed file or the sealed one, never half of each. */
    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(bytes)
            it.flush()
            it.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }
}
