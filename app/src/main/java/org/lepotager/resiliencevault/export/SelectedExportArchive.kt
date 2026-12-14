package org.lepotager.resiliencevault.export

import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ExportSource(val namespace: String) {
    SIGNAL("signal"), SIMPLEX("simplex"), GENERIC("documents"), INDIVIDUAL("files")
}

/** Openers must be scoped to explicitly granted sources, never arbitrary file paths. */
internal class SelectedExportEntry(
    val source: ExportSource,
    val relativePath: String,
    val expectedBytes: Long?,
    val open: () -> InputStream,
    val unchangedAfterRead: () -> Boolean,
) {
    override fun toString() = "SelectedExportEntry[redacted]"
}

internal data class ExportArchiveSummary(val entries: Int, val sourceBytes: Long)

/** Standard ZIP, written directly into the existing Tink object stream (never a plaintext file).
 * Does not promise a point-in-time database snapshot; messaging sources must provide one.
 */
internal object SelectedExportArchive {
    const val MAX_ENTRIES = 10_000
    const val MAX_SOURCE_BYTES = 1L * 1024 * 1024 * 1024

    suspend fun write(entries: Sequence<SelectedExportEntry>, destination: OutputStream,
                      maxBytes: Long = MAX_SOURCE_BYTES): ExportArchiveSummary {
        require(maxBytes in 1..MAX_SOURCE_BYTES)
        val names = mutableSetOf<String>()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        try {
            // ZIP owns its compressor, not the caller's encrypted stream.
            ZipOutputStream(object : OutputStream() {
                override fun write(b: Int) = destination.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = destination.write(b, off, len)
                override fun flush() = destination.flush()
            }).use { zip ->
                for (entry in entries) {
                    currentCoroutineContext().ensureActive()
                    val name = archivePath(entry)
                    require(names.size < MAX_ENTRIES && names.add(name)) { "Invalid or duplicate entry" }
                    entry.expectedBytes?.let { require(it in 0..(maxBytes - total)) }
                    zip.putNextEntry(ZipEntry(name).apply { time = 0 })
                    var count = 0L
                    entry.open().use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            check(read > 0 && read <= buffer.size)
                            require(read.toLong() <= maxBytes - total) { "Export size limit exceeded" }
                            zip.write(buffer, 0, read)
                            total += read
                            count += read
                        }
                    }
                    require(entry.expectedBytes == null || entry.expectedBytes == count) { "Source size changed" }
                    check(entry.unchangedAfterRead()) { "Source changed or access lost" }
                    zip.closeEntry()
                }
                require(names.isNotEmpty()) { "No readable selected content" }
                currentCoroutineContext().ensureActive()
            }
            return ExportArchiveSummary(names.size, total)
        } finally { buffer.fill(0) }
    }

    private fun archivePath(entry: SelectedExportEntry): String {
        val path = entry.relativePath
        require(path.length in 1..1024 && '\\' !in path && ':' !in path &&
            path.none { it.isISOControl() } &&
            path.split('/').all { it.isNotEmpty() && it != "." && it != ".." })
        return "${entry.source.namespace}/$path"
    }
}
