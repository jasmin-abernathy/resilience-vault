package org.lepotager.resiliencevault.portable

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.lepotager.resiliencevault.BuildConfig
import org.lepotager.resiliencevault.connectors.simplex.SimplexCooperativeClient
import org.lepotager.resiliencevault.export.ExportDueStatus
import org.lepotager.resiliencevault.export.ExportInterval
import org.lepotager.resiliencevault.export.ExportSchedule
import org.lepotager.resiliencevault.export.SafExportSources
import org.lepotager.resiliencevault.export.SelectedExportFiles
import org.lepotager.resiliencevault.panic.AtomicFilePanicStateStore
import org.lepotager.resiliencevault.panic.VaultAccessLeaseManagers
import org.lepotager.resiliencevault.panic.VaultAccessOperation
import org.lepotager.resiliencevault.panic.VaultLeaseExecution
import org.lepotager.resiliencevault.settings.VaultSettings
import org.lepotager.resiliencevault.settings.VaultSettingsSnapshot

internal enum class PortableRunResult { NOT_DUE, BLOCKED, COPIED }

/** Uses public-only enrollment and signing-only AndroidKeyStore key, never opens the vault E/DEK.
 * Shared durable panic gate and process lease ensure no new work after panic.
 */
internal class AndroidPortableExportRunner private constructor(private val app: Context) {
    private val mutex = Mutex()
    private val leases = VaultAccessLeaseManagers.forStore(AtomicFilePanicStateStore.create(app))

    companion object {
        private val instances = mutableMapOf<String, AndroidPortableExportRunner>()
        @Synchronized fun forInstallation(context: Context): AndroidPortableExportRunner {
            val app = context.applicationContext
            return instances.getOrPut(app.noBackupFilesDir.canonicalPath) { AndroidPortableExportRunner(app) }
        }
        fun stageDirectory(context: Context) = File(context.noBackupFilesDir, "portable-export-v1")
        fun ready() = BuildConfig.PRODUCTION_CRYPTO_READY && BuildConfig.PORTABLE_BACKGROUND_READY
    }

    /** Explicit setup; key material read from the chosen document is PUBLIC ONLY.
     * Destination grant is requested now, never by the scheduled job.
     */
    suspend fun enroll(publicKeyDocument: Uri, recipientFingerprint: String, destination: Uri): String =
        mutex.withLock {
            check(ready())
            val execution = leases.withLease(VaultAccessOperation.EXPORT) {
                withContext(Dispatchers.IO) {
                    val resolver = app.contentResolver
                    val settings = VaultSettings(app)
                    val source = settings.snapshot.first()
                    val sourceAuthorities = source.portableSourceUris().map { checkNotNull(it.authority) }.toSet()
                    require((sourceAuthorities.isNotEmpty() || source.simplexDirectEnabled) && destination.authority !in sourceAuthorities)
                    if (source.simplexDirectEnabled) {
                        check(SimplexCooperativeClient.exportReady())
                        checkIndependentSimplexDestination(app, destination)
                    }
                    val keyBytes = checkNotNull(resolver.openInputStream(publicKeyDocument)).use {
                        readBounded(it, PortableRecoveryArchive.MAX_KEYSET_BYTES)
                    }
                    try {
                        PortableRecoveryArchive.Recipient.parse(keyBytes, recipientFingerprint)
                        val settingsStore = PortableBackupSettings(app)
                        check(!settingsStore.isRecoveryRole())
                        val previous = settingsStore.read()
                        val oldGrant = resolver.persistedUriPermissions.firstOrNull { it.uri == destination }
                        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        resolver.takePersistableUriPermission(destination, flags)
                        var enrolled = false
                        try {
                            SafRecoveryDestination(app, destination, sourceAuthorities)
                            if (previous != null) check(AndroidPortableSigner.hasKey()) {
                                "Existing signing key missing; explicit recovery required"
                            }
                            val signerKey = if (AndroidPortableSigner.hasKey()) AndroidPortableSigner.publicKey()
                                else AndroidPortableSigner.generateExplicit()
                            val fingerprint = sha256(signerKey).hex()
                            if (previous != null) require(previous.signerFingerprint == fingerprint)
                            settingsStore.enroll(keyBytes, recipientFingerprint, fingerprint, destination)
                            enrolled = true
                            if (previous != null && previous.destination != destination &&
                                    previous.destination.authority !in sourceAuthorities) {
                                val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == previous.destination }
                                if (grant != null) resolver.releasePersistableUriPermission(previous.destination,
                                    (if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                                        (if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0))
                            }
                            PortableExportSchedule.cancel(app)
                            fingerprint
                        } finally {
                            if (!enrolled) {
                                val acquired = (if (oldGrant?.isReadPermission != true) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                                    (if (oldGrant?.isWritePermission != true) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                                if (acquired != 0) resolver.releasePersistableUriPermission(destination, acquired)
                            }
                        }
                    } finally { keyBytes.fill(0) }
                }
            }
            when (execution) {
                is VaultLeaseExecution.Completed -> execution.value
                is VaultLeaseExecution.Blocked -> error("Enrollment blocked by panic state")
            }
        }

    suspend fun writeSignerPublicKey(destination: Uri) = mutex.withLock {
        check(ready())
        val result = leases.withLease(VaultAccessOperation.EXPORT) {
            withContext(Dispatchers.IO) {
                val enrollment = checkNotNull(PortableBackupSettings(app).read())
                val key = AndroidPortableSigner.publicKey()
                check(sha256(key).hex() == enrollment.signerFingerprint)
                checkNotNull(app.contentResolver.openOutputStream(destination, "w")).use { it.write(key) }
                checkNotNull(app.contentResolver.openInputStream(destination)).use {
                    check(java.security.MessageDigest.isEqual(readBounded(it, 4096), key))
                }
            }
        }
        check(result is VaultLeaseExecution.Completed)
    }

    suspend fun confirmEnrollment(verifiedSignerFingerprint: String) = mutex.withLock {
        check(ready())
        val result = leases.withLease(VaultAccessOperation.EXPORT) {
            withContext(Dispatchers.IO) {
                val config = PortableBackupSettings(app)
                val enrollment = checkNotNull(config.read())
                check(sha256(AndroidPortableSigner.publicKey()).hex() == verifiedSignerFingerprint)
                config.confirmSigner(enrollment.revision, verifiedSignerFingerprint)
                PortableExportSchedule.reconcile(app, VaultSettings(app).snapshot.first().exportInterval, true)
            }
        }
        check(result is VaultLeaseExecution.Completed)
    }

    suspend fun runIfDue(manual: Boolean = false): PortableRunResult = mutex.withLock {
        if (!ready()) return@withLock PortableRunResult.BLOCKED
        when (val execution = leases.withLease(VaultAccessOperation.EXPORT) {
            withContext(Dispatchers.IO) {
                val settings = VaultSettings(app)
                val config = PortableBackupSettings(app)
                val source = settings.snapshot.first()
                val enrollment = config.read() ?: return@withContext PortableRunResult.BLOCKED
                if (!enrollment.armed) return@withContext PortableRunResult.BLOCKED
                if (source.portableSourceUris().isEmpty() && !source.simplexDirectEnabled)
                    return@withContext PortableRunResult.BLOCKED
                val now = System.currentTimeMillis()
                val last = enrollment.lastCopyUtcMs.takeIf { enrollment.lastSourceRevision == source.selectionRevision }
                if (!manual && ExportSchedule.status(source.exportInterval, last, now) != ExportDueStatus.DUE)
                    return@withContext PortableRunResult.NOT_DUE
                val authorities = source.portableSourceUris().map {
                    checkNotNull(it.authority)
                }.toSet()
                if (source.simplexDirectEnabled) checkIndependentSimplexDestination(app, enrollment.destination)
                val destination = SafRecoveryDestination(app, enrollment.destination, authorities)
                // No fallback to a stale manual ZIP if the explicitly selected live source refuses.
                val fresh = if (source.simplexDirectEnabled) SimplexCooperativeClient(app).acquireFreshArchive() else null
                try {
                val selected = SafExportSources(app.contentResolver).entries(source,
                    includeSimplex = source.simplexPortableEnabled && !source.simplexDirectEnabled) +
                    (fresh?.let { sequenceOf(it.entry()) } ?: emptySequence())
                val receipt = PortableExportTransaction(stageDirectory(app), SelectedExportFiles::sync)
                    .export(enrollment.recipient(), AndroidPortableSigner.existing(enrollment.signerFingerprint),
                        selected,
                        destination, now, allowSimplex = source.simplexPortableEnabled || source.simplexDirectEnabled) {
                        val current = settings.snapshot.first()
                        check(ready() && current.selectionRevision == source.selectionRevision &&
                            (manual || current.exportInterval != ExportInterval.MANUAL) &&
                            config.read()?.revision == enrollment.revision)
                    }
                check(settings.snapshot.first().selectionRevision == source.selectionRevision)
                config.recordCopy(enrollment.revision, source.selectionRevision, receipt)
                PortableRunResult.COPIED
                } finally { fresh?.close() }
            }
        }) {
            is VaultLeaseExecution.Blocked -> PortableRunResult.BLOCKED
            is VaultLeaseExecution.Completed -> execution.value
        }
    }
}


// Explicit opt-in: a previously selected manual SimpleX URI is not silently enrolled.
private fun VaultSettingsSnapshot.portableSourceUris() =
    listOfNotNull(signalTreeUri, genericTreeUri, simplexExportUri.takeIf { simplexPortableEnabled && !simplexDirectEnabled }) +
        individualDocumentUris


private fun checkIndependentSimplexDestination(context: Context, uri: Uri) {
    val authority = checkNotNull(uri.authority)
    check(!authority.startsWith(SimplexCooperativeClient.PACKAGE + "."))
    check(context.packageManager.resolveContentProvider(authority, 0)?.packageName != SimplexCooperativeClient.PACKAGE)
}
