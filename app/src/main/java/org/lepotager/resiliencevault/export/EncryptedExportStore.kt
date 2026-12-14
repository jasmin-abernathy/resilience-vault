package org.lepotager.resiliencevault.export

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.lepotager.resiliencevault.crypto.TinkVaultSession
import org.lepotager.resiliencevault.crypto.VaultBinding

internal data class StagedExportReceipt(
    val binding: VaultBinding, val summary: ExportArchiveSummary, val ciphertextBytes: Long,
) {
    override fun toString() = "StagedExportReceipt[redacted]"
}

/**
 * Internal integration core. Files are ciphertext only; a successful local commit is not an
 * external recovery copy. Production caller must hold the canonical EXPORT lease throughout.
 * This namespace is dedicated and must be kept under noBackupFilesDir.
 */
internal class EncryptedExportStore(
    private val directory: File,
    private val syncDirectory: (File) -> Unit,
) {
    suspend fun create(session: TinkVaultSession, entries: Sequence<SelectedExportEntry>): StagedExportReceipt {
        if (!directory.exists()) {
            check(directory.mkdir()) { "Export directory unavailable" }
            syncDirectory(checkNotNull(directory.parentFile))
        }
        check(directory.isDirectory && !Files.isSymbolicLink(directory.toPath()))
        // Under the installation EXPORT lease, no other snapshot can be writing here.
        // Only exact private abandoned pending files are removed, never prior committed snapshots.
        val abandoned = checkNotNull(directory.listFiles()).filter {
            it.name.matches(Regex("[0-9a-f]{64}\\.pending"))
        }
        check(abandoned.all { Files.isRegularFile(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) })
        abandoned.forEach { Files.delete(it.toPath()) }
        if (abandoned.isNotEmpty()) syncDirectory(directory)
        val id = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        val binding = session.context(VaultBinding.Purpose.OBJECT_DATA, id, 1)
        val committed = File(directory, "$id.rv")
        val pending = File(directory, "$id.pending")
        check(!committed.exists() && pending.createNewFile())
        var published = false
        try {
            val summary = FileOutputStream(pending).use { output ->
                val result = session.encryptStreamingObject(binding, output) {
                    SelectedExportArchive.write(entries, it)
                }
                output.fd.sync()
                result
            }
            pending.inputStream().use {
                check(session.verifyStreamingObject(binding, it, MAX_ZIP_BYTES) > 0)
            }
            currentCoroutineContext().ensureActive()
            session.checkLive()
            check(!committed.exists())
            // No non-atomic fallback; keep previous snapshots untouched.
            Files.move(pending.toPath(), committed.toPath(), StandardCopyOption.ATOMIC_MOVE)
            published = true
            syncDirectory(directory)
            currentCoroutineContext().ensureActive()
            session.checkLive()
            return StagedExportReceipt(binding, summary, committed.length())
        } finally {
            // If directory sync failed after rename, the result is ambiguous; do not report success,
            // overwrite, or delete a previous committed snapshot. A later audit can reconcile it.
            if (!published && pending.exists()) {
                if (!pending.delete()) throw IOException("Ciphertext staging cleanup failed")
                syncDirectory(directory)
            }
        }
    }

    companion object {
        // Source bound plus conservative ZIP overhead (names, central directory and compression).
        const val MAX_ZIP_BYTES = SelectedExportArchive.MAX_SOURCE_BYTES + 64L * 1024 * 1024
    }
}
