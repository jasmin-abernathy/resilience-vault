package org.lepotager.resiliencevault.portable

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.lepotager.resiliencevault.export.SelectedExportArchive

/** Recovery-device only. Parent MUST be dedicated private storage on that device.
 * Ciphertext is captured and hashed once before decryption. Plaintext is never published to the
 * final directory until signature, exact receipt digest/length, ZIP bounds and Tink EOF pass.
 */
internal class PortableRestore(private val parent: File, private val syncDirectory: (File) -> Unit) {
    suspend fun restore(key: PortableRecoveryArchive.RecoveryKey, signedReceipt: ByteArray,
                        exporterPublicKey: ByteArray, exporterFingerprint: String,
                        expectedSnapshotId: String, source: () -> InputStream): File {
        val receipt = PortableReceipt.verifySigned(signedReceipt, exporterPublicKey, exporterFingerprint, key.fingerprint)
        require(receipt.snapshotId == expectedSnapshotId) // independent freshness/head anchor supplied by owner
        require(parent.isDirectory && !Files.isSymbolicLink(parent.toPath()))
        val target = File(parent, "restored-${receipt.snapshotId}")
        check(!target.exists() && !Files.isSymbolicLink(target.toPath()))
        val stage = Files.createTempDirectory(parent.toPath(), "rv-restore-").toFile()
        val ciphertext = File(stage, "archive")
        val extracted = File(stage, "content")
        var committed = false
        try {
            val digest = FileOutputStream(ciphertext).use { out ->
                source().use { copyCiphertext(it, out, receipt.ciphertextBytes) }.also { out.fd.sync() }
            }
            require(digest == CiphertextDigest(receipt.ciphertextBytes, receipt.ciphertextSha256))
            check(extracted.mkdir())
            ciphertext.inputStream().use {
                PortableRecoveryArchive.decrypt(key, receipt.snapshotId, it) { clear ->
                    extract(clear, extracted, receipt)
                }
            }
            currentCoroutineContext().ensureActive()
            // Explicit recovery target is distinct from the exporter; no overwrite/fallback.
            check(!target.exists() && !Files.isSymbolicLink(target.toPath()))
            Files.move(extracted.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            committed = true
            syncDirectory(parent)
            return target
        } finally {
            // Remove only this attempt's private stage. If commit sync failed, don't claim success
            // or remove a potentially published target; reconciliation is explicit on restart.
            check(stage.deleteRecursively()) { "Restore staging cleanup not confirmed" }
            if (!committed) check(!target.exists()) { "Restore publication ambiguous" }
            syncDirectory(parent)
        }
    }

    private suspend fun extract(input: InputStream, directory: File, receipt: PortableReceipt) {
        val paths = mutableSetOf<String>()
        val createdDirectories = mutableSetOf(directory)
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    require(!entry.isDirectory && paths.size < receipt.entries && paths.add(entry.name))
                    val segments = entry.name.split('/')
                    require(entry.name.length in 1..1100 && segments.size >= 2 &&
                        segments.first() in setOf("signal", "documents", "files", "simplex") &&
                        segments.all { it.isNotEmpty() && it != "." && it != ".." &&
                            '\\' !in it && ':' !in it && it.none(Char::isISOControl) })
                    if (segments.first() == "simplex") require(segments.size == 2 && segments.last().endsWith(".zip", ignoreCase = true))
                    var folder = directory
                    for (segment in segments.dropLast(1)) {
                        folder = File(folder, segment)
                        if (!folder.exists()) {
                            check(folder.mkdir())
                            createdDirectories.add(folder)
                        }
                        check(folder.isDirectory && !Files.isSymbolicLink(folder.toPath()))
                    }
                    val target = File(folder, segments.last())
                    check(target.createNewFile()) { "Restore path collision" }
                    FileOutputStream(target).use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = zip.read(buffer)
                            if (n < 0) break
                            require(n > 0 && n.toLong() <= receipt.sourceBytes - total)
                            out.write(buffer, 0, n)
                            total += n
                        }
                        out.fd.sync()
                    }
                    zip.closeEntry()
                }
            }
            require(paths.size == receipt.entries && total == receipt.sourceBytes)
            require(total <= SelectedExportArchive.MAX_SOURCE_BYTES)
            createdDirectories.sortedByDescending { it.path.length }.forEach(syncDirectory)
        } finally { buffer.fill(0) }
    }
}
