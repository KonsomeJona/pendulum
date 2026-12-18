package com.pendulum.format

import java.io.File
import java.util.Locale

/**
 * The name of a chunk file, `NNNNN.pendulum`, on the watch, on the phone and inside a bundle.
 *
 * Written with [Locale.ROOT]: `"%05d".format(idx)` without a locale localises the digits as soon as
 * the default locale's zero is not '0' (ar-EG, fa-IR, bn-BD…), the trap `WirePaths.chunk` and
 * `WirePaths.nightKey` were already pinned against. A phone in Arabic stored `٠٠٠٠٧.pendulum`;
 * after a change of language the same index was looked up as `00007.pendulum` and not found — a
 * backup left that chunk out without a word, a resend wrote the index a second time under the
 * other name, and the watch skipped the resend the phone asked for.
 *
 * Files named before the pin are still on disk with their localised digits, and nothing deletes raw
 * data to tidy a name. So every reader accepts both forms: [indexOf] reads any decimal digits
 * (`toIntOrNull` goes through `Character.digit`, which knows the Unicode digit sets), [find] falls
 * back to a file of the same index under another spelling, and [byIndex] sorts by the index read,
 * never by the name — `٠٠٠٠١` sorts after `00009` by code point.
 */
object ChunkFileName {

    const val SUFFIX = ".pendulum"

    /** `7` -> `00007.pendulum`, whatever the default locale. */
    fun of(idx: Int): String = "%05d".format(Locale.ROOT, idx) + SUFFIX

    /** The index a chunk file name carries, in ASCII or localised digits; null for any other name. */
    fun indexOf(name: String): Int? =
        if (name.endsWith(SUFFIX)) name.removeSuffix(SUFFIX).toIntOrNull() else null

    /**
     * The file of chunk [idx] in [dir]: the ASCII name when it exists, otherwise a file written
     * under localised digits for the same index, otherwise the ASCII name (a chunk not yet written).
     */
    fun find(dir: File, idx: Int): File {
        val canonical = File(dir, of(idx))
        if (canonical.exists()) return canonical
        return dir.listFiles()?.firstOrNull { it.isFile && indexOf(it.name) == idx } ?: canonical
    }

    /** [files] in chunk order; names that carry no index go last, in name order. */
    fun byIndex(files: Iterable<File>): List<File> =
        files.sortedWith(compareBy<File> { indexOf(it.name) ?: Int.MAX_VALUE }.thenBy { it.name })
}
