package org.lepotager.resiliencevault.portable

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.lepotager.resiliencevault.export.SelectedExportFiles
import org.lepotager.resiliencevault.panic.AtomicFilePanicStateStore
import org.lepotager.resiliencevault.panic.VaultAccessLeaseManagers
import org.lepotager.resiliencevault.panic.VaultAccessOperation
import org.lepotager.resiliencevault.panic.VaultLeaseExecution

/** Explicit second-device role. No private recovery key persisted in settings or app files. */
internal class AndroidPortableRecoveryDevice private constructor(private val app: Context) {
    private val mutex = Mutex()
    private val leases = VaultAccessLeaseManagers.forStore(AtomicFilePanicStateStore.create(app))

    companion object {
        private val owners = mutableMapOf<String, AndroidPortableRecoveryDevice>()
        @Synchronized fun forInstallation(context: Context): AndroidPortableRecoveryDevice {
            val app = context.applicationContext
            return owners.getOrPut(app.noBackupFilesDir.canonicalPath) { AndroidPortableRecoveryDevice(app) }
        }
        private fun directory(app: Context) = File(app.noBackupFilesDir, "portable-recovery-v1")

        /** Dedicated private recovery attempts only; do not traverse symlinks or touch SAF output. */
        fun purgePrivate(app: Context) {
            val root = directory(app)
            if (Files.notExists(root.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
            check(Files.isDirectory(root.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            val children = checkNotNull(root.listFiles())
            check(children.all { it.name.matches(Regex("(rv-restore-[0-9]+|restored-[0-9a-f]{64})")) &&
                Files.isDirectory(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) })
            for (child in children) {
                // Files.walk without FOLLOW_LINKS; delete leaves (including links) first.
                Files.walk(child.toPath()).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
                }
            }
            check(checkNotNull(root.listFiles()).isEmpty())
            SelectedExportFiles.sync(root)
        }
    }

    suspend fun generate(publicDestination: Uri, privateDestination: Uri): String = inRole {
        require(publicDestination != privateDestination)
        PortableRecoveryArchive.generateRecoveryKit().use { kit ->
            writeAndVerify(privateDestination, kit.privateKey)
            writeAndVerify(publicDestination, kit.publicKey)
            kit.fingerprint
        }
    }

    suspend fun restore(privateDocument: Uri, signerPublicDocument: Uri, signedReceiptDocument: Uri,
                        archiveDocument: Uri, recipientFingerprint: String, signerFingerprint: String,
                        snapshotId: String, outputTree: Uri) = inRole {
        val inputs = listOf(privateDocument, signerPublicDocument, signedReceiptDocument, archiveDocument)
        require(inputs.toSet().size == inputs.size && outputTree !in inputs)
        val resolver = app.contentResolver
        val secret = checkNotNull(resolver.openInputStream(privateDocument)).use {
            readBounded(it, PortableRecoveryArchive.MAX_KEYSET_BYTES)
        }
        try {
            val key = PortableRecoveryArchive.RecoveryKey.parse(secret, recipientFingerprint)
            val signer = checkNotNull(resolver.openInputStream(signerPublicDocument)).use { readBounded(it, 4096) }
            val receipt = checkNotNull(resolver.openInputStream(signedReceiptDocument)).use { readBounded(it, 4096) }
            val root = directory(app)
            if (!root.exists()) { check(root.mkdir()); SelectedExportFiles.sync(checkNotNull(root.parentFile)) }
            purgePrivate(app)
            val restored = PortableRestore(root, SelectedExportFiles::sync).restore(
                key, receipt, signer, signerFingerprint, snapshotId,
                { checkNotNull(resolver.openInputStream(archiveDocument)) })
            try { RecoveryTreePublisher(app, outputTree).publish(restored, snapshotId) }
            finally { purgePrivate(app) }
        } finally { secret.fill(0) }
    }

    private suspend fun <T> inRole(action: suspend () -> T): T = mutex.withLock {
        check(AndroidPortableExportRunner.ready())
        val result = leases.withLease(VaultAccessOperation.RESTORE) {
            withContext(Dispatchers.IO) {
                PortableBackupSettings(app).claimRecoveryRole()
                action()
            }
        }
        when (result) {
            is VaultLeaseExecution.Completed -> result.value
            is VaultLeaseExecution.Blocked -> error("Recovery blocked by local security state")
        }
    }

    private fun writeAndVerify(uri: Uri, data: ByteArray) {
        val resolver = app.contentResolver
        checkNotNull(resolver.openOutputStream(uri, "w")).use { it.write(data) }
        val readback = checkNotNull(resolver.openInputStream(uri)).use {
            readBounded(it, PortableRecoveryArchive.MAX_KEYSET_BYTES)
        }
        try { check(java.security.MessageDigest.isEqual(data, readback)) }
        finally { readback.fill(0) }
    }
}
