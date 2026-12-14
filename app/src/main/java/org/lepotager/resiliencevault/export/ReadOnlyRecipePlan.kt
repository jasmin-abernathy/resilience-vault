package org.lepotager.resiliencevault.export

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Metadata-only estimate. Deliberately has no delete/write/transfer callback. */
internal object ReadOnlyRecipePlan {
    data class Summary(val entries: Int, val genericFiles: Int, val individualFiles: Int,
                       val knownBytes: Long, val unknownSizes: Int)

    suspend fun review(entries: Sequence<SelectedExportEntry>): Summary {
        val names = mutableSetOf<Pair<ExportSource, String>>()
        var generic = 0
        var individual = 0
        var bytes = 0L
        var unknown = 0
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            require(names.size < SelectedExportArchive.MAX_ENTRIES &&
                names.add(entry.source to entry.relativePath)) { "Ambiguous or oversized inventory" }
            val size = entry.expectedBytes
            if (size == null) unknown++ else {
                require(size in 0..(SelectedExportArchive.MAX_SOURCE_BYTES - bytes))
                bytes += size
            }
            if (entry.source == ExportSource.GENERIC) generic++
            if (entry.source == ExportSource.INDIVIDUAL) individual++
            // Never call entry.open() or perform mutation. This is not proof of an export.
        }
        return Summary(names.size, generic, individual, bytes, unknown)
    }
}
