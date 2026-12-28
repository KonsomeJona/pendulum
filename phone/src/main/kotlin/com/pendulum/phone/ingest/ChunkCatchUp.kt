package com.pendulum.phone.ingest

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.pendulum.format.ChunkReader
import com.pendulum.format.wire.WirePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Reads back, from the Data Layer store, the chunks the phone was handed and failed to keep.
 *
 * `onDataChanged` is told about an item once. A chunk whose write failed there — disk full,
 * process killed in the middle of a burst — left an item in the store and nothing on the phone:
 * the watch skips every index already in the store, so it never puts it again, and the item holds
 * one of its 24 in-flight slots. Twenty-four of them and the night stops arriving. The bytes are
 * still in the replicated store, on this side of the link: they only have to be read.
 *
 * Files only, no row: [ChunkIngestor.reconcileDisk], which runs right after, writes the rows and
 * the acknowledgement that frees the slots.
 */
object ChunkCatchUp {

    private const val TAG = "PendulumIngest"

    /** The same bound as [AckPublisher]: a dead Google Play Services must not hold a worker. */
    private const val TIMEOUT_S = 60L

    /** @return the number of chunk files written. */
    suspend fun pull(context: Context, store: ChunkStore, sessionHex: String): Int =
        withContext(Dispatchers.IO) {
            val uri = Uri.Builder()
                .scheme(PutDataRequest.WEAR_URI_SCHEME)
                .path(WirePaths.CHUNK_PREFIX + sessionHex + "/")
                .build()
            val items = Tasks.await(
                Wearable.getDataClient(context).getDataItems(uri, DataClient.FILTER_PREFIX),
                TIMEOUT_S, TimeUnit.SECONDS,
            )
            try {
                keepMissing(sessionHex, items.asSequence().mapNotNull { it.data }, store) { startWallMs ->
                    // Re-read for each chunk: an erasure can land while the burst is being written.
                    ErasureGuard.admitChunk(
                        sessionHex, startWallMs, hasRow = true,
                        ErasureGuard.load(context), System.currentTimeMillis(), store,
                    )
                }
            } finally {
                items.release()
            }
        }

    /**
     * Writes the payloads that verify and whose file is absent. One that fails does not prevent
     * the next: the reason for being here is precisely a write that failed.
     */
    internal fun keepMissing(
        sessionHex: String,
        payloads: Sequence<ByteArray>,
        store: ChunkStore,
        admit: (startWallMs: Long?) -> Boolean,
    ): Int {
        var kept = 0
        for (payload in payloads) {
            try {
                val (meta, bytes) = ChunkEnvelope.decode(payload)
                if (ChunkVerifier.verify(sessionHex, meta, bytes) != ChunkVerifier.Verdict.OK) continue
                if (store.exists(sessionHex, meta.idx)) continue
                val start = runCatching { ChunkReader.header(bytes.inputStream()).startWallMs }.getOrNull()
                if (!admit(start)) return kept
                if (store.write(sessionHex, meta.idx, bytes)) {
                    // Asked again: an erasure between the first answer and the write would leave
                    // this file behind it. A refusal removes the directory.
                    if (!admit(start)) return kept
                    kept++
                }
            } catch (e: Exception) {
                Log.w(TAG, "$sessionHex: chunk of the store not kept", e)
            }
        }
        if (kept > 0) Log.i(TAG, "$sessionHex: $kept chunk(s) recovered from the Data Layer")
        return kept
    }
}
