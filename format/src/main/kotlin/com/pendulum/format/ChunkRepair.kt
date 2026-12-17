package com.pendulum.format

/**
 * Sealing of a chunk whose end marker was never written.
 *
 * The end marker is what tells a complete chunk from one still being written, and a chunk
 * without it is never acknowledged (F-13/F-37). That rule is right while the chunk **is** being
 * written. It becomes a trap once the writer is dead: the file left by a killed process is never
 * sent, never acknowledged, never deleted — the signal it holds is lost to the phone and the
 * file counts against the watch's backlog cap for ever.
 *
 * Sealing is the writer's [ChunkWriter.finish] done after the fact: the bytes up to the end of
 * the last record the reader decodes are kept **as they are**, nothing is re-encoded, and the end
 * marker written for exactly the blocks and telemetry points that survive. What is dropped is
 * the partial record at the tail — at most one FIFO flush, a block the reader would have
 * discarded as `TRUNCATED_TAIL` anyway.
 *
 * **Only for a chunk no writer will ever touch again.** Sealing the chunk being written would
 * put an end marker in the middle of the file; the caller is the one who knows the writer is
 * gone.
 */
object ChunkRepair {

    /**
     * @return the bytes of the sealed chunk, or `null` when there is nothing to seal: the chunk
     *   is already complete, its header is unreadable, or no signal block survives (a header
     *   flushed by `open` and nothing after it).
     */
    /**
     * True when [tail] — the last [ChunkFormat.FOOTER_SIZE] bytes of a chunk — is a valid end
     * marker: its magic, and a CRC that matches. The writer puts the marker last and puts nothing
     * after it, so a chunk that ends this way is complete and has nothing to seal; the caller
     * can skip it without reading, let alone decoding, the rest of the file (revue lot 1,
     * constat 4).
     */
    fun isEndMarker(tail: ByteArray): Boolean {
        if (tail.size != ChunkFormat.FOOTER_SIZE) return false
        val magic = ChunkFormat.FILE_FOOTER_MAGIC
        for (i in magic.indices) if (tail[i] != magic[i]) return false
        val crc = (tail[ChunkFormat.FOOTER_SIZE - 2].toInt() and 0xFF) or
            ((tail[ChunkFormat.FOOTER_SIZE - 1].toInt() and 0xFF) shl 8)
        return ChunkFormat.crc16(tail, 0, ChunkFormat.FOOTER_SIZE - 2) == crc
    }

    fun seal(bytes: ByteArray): ByteArray? {
        var lastTimestampNs = 0L
        val scan = try {
            ChunkReader.forEachBlock(bytes.inputStream()) { lastTimestampNs = it.tLastNs }
        } catch (e: Exception) {
            return null
        }
        if (scan.complete || scan.blockCount == 0) return null

        // The zone that runs to the end of the file, if any, is the partial record left by the
        // kill (or garbage the reader could not resynchronise past): the valid prefix ends where
        // it starts.
        val tail = scan.damagedRanges.lastOrNull()
        val end = if (tail != null && tail.fileOffset + tail.byteLength == bytes.size.toLong()) {
            tail.fileOffset.toInt()
        } else {
            bytes.size
        }
        return bytes.copyOf(end) + encodeFooter(
            blocks = scan.blockCount,
            samples = scan.decodedSampleCount,
            lastTimestampNs = lastTimestampNs,
            telemetryPoints = scan.telemetryPointCount,
        )
    }
}
