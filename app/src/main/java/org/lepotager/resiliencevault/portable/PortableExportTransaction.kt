package org.lepotager.resiliencevault.portable

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.SecureRandom
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.lepotager.resiliencevault.export.ExportSource
import org.lepotager.resiliencevault.export.SelectedExportEntry

/** A sink must create NEW documents, never overwrite or delete existing recovery objects. */
internal interface NewRecoveryDestination {
    fun createNew(name: String): Document
    interface Document {
        fun write(): OutputStream
        fun read(): InputStream
    }
}

internal interface PortableReceiptSigner {
    val fingerprint: String
    fun sign(body: ByteArray): ByteArray
}

/**
 * Two-object publication: only a complete archive with a read-back-verified signed receipt is a
 * confirmed copy. No remote deletion or automatic retention; previous snapshots survive failures.
 * Caller must hold shared EXPORT lease, configure verified recipient and signer, and isolate stage.
 */
internal class PortableExportTransaction(private val directory: File, private val syncDirectory: (File) -> Unit) {
    suspend fun export(recipient: PortableRecoveryArchive.Recipient, signer: PortableReceiptSigner,
                       sources: Sequence<SelectedExportEntry>, destination: NewRecoveryDestination,
                       nowUtcMs: Long, allowSimplex: Boolean = false, checkStillAuthorized: suspend () -> Unit = {}): PortableReceipt {
        require(nowUtcMs > 0)
        if (!directory.exists()) {
            check(directory.mkdir())
            syncDirectory(checkNotNull(directory.parentFile))
        }
        check(directory.isDirectory && !Files.isSymbolicLink(directory.toPath()))
        // This directory is exclusively owned by the single portable-export runner.
        val pending = checkNotNull(directory.listFiles())
        check(pending.all { it.name.matches(Regex("[0-9a-f]{64}\\.pending")) &&
            Files.isRegularFile(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) })
        pending.forEach { Files.delete(it.toPath()) }
        if (pending.isNotEmpty()) syncDirectory(directory)

        val id = ByteArray(32).also(SecureRandom()::nextBytes)
        val stage = File(directory, "${id.hex()}.pending")
        check(stage.createNewFile())
        try {
            val encoded = FileOutputStream(stage).use { out ->
                PortableRecoveryArchive.encrypt(recipient, sources.map {
                    require(allowSimplex || it.source != ExportSource.SIMPLEX)
                    it
                }, out, id).also { out.fd.sync() }
            }
            val digest = stage.inputStream().use { copyCiphertext(it) }
            val receipt = PortableReceipt(encoded.id, recipient.fingerprint, signer.fingerprint, digest.sha256,
                digest.bytes, encoded.summary.entries, encoded.summary.sourceBytes, nowUtcMs)
            currentCoroutineContext().ensureActive()
            checkStillAuthorized()
            val archive = destination.createNew("rv-${encoded.id}.rvp")
            val copied = archive.write().use { out ->
                stage.inputStream().use { copyCiphertext(it, out, digest.bytes) }
            }
            require(copied == digest)
            require(archive.read().use { copyCiphertext(it, maxBytes = digest.bytes) } == digest)
            currentCoroutineContext().ensureActive()
            checkStillAuthorized()
            // Publish signed receipt LAST. A partial archive without valid receipt isn't a backup.
            val signed = PortableReceipt.encodeSigned(receipt, signer::sign)
            val manifest = destination.createNew("rv-${encoded.id}.rvr")
            manifest.write().use { it.write(signed) }
            manifest.read().use {
                val readBack = ByteArray(signed.size)
                java.io.DataInputStream(it).readFully(readBack)
                require(java.security.MessageDigest.isEqual(readBack, signed) && it.read() == -1)
            }
            currentCoroutineContext().ensureActive()
            return receipt
        } finally {
            check(stage.delete()) { "Portable ciphertext staging cleanup not confirmed" }
            syncDirectory(directory)
        }
    }
}
