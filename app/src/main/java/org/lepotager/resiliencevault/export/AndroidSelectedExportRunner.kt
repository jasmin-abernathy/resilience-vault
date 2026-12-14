package org.lepotager.resiliencevault.export

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lepotager.resiliencevault.BuildConfig
import org.lepotager.resiliencevault.crypto.AndroidVaultLifecycle
import org.lepotager.resiliencevault.crypto.AuthenticatedCipherPrompt
import org.lepotager.resiliencevault.crypto.VaultProvisioningJournal
import org.lepotager.resiliencevault.panic.VaultAccessOperation
import org.lepotager.resiliencevault.panic.VaultLeaseExecution
import org.lepotager.resiliencevault.settings.VaultSettingsSnapshot
import org.lepotager.resiliencevault.settings.VaultSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Integration boundary for an explicit authenticated foreground export. No background key. */
internal class AndroidSelectedExportRunner private constructor(private val app: Context) {
    private val scheduleLock = Mutex()

    companion object {
        private val owners = mutableMapOf<String, AndroidSelectedExportRunner>()
        @Synchronized fun forInstallation(context: Context): AndroidSelectedExportRunner {
            val app = context.applicationContext
            return owners.getOrPut(app.noBackupFilesDir.canonicalPath) { AndroidSelectedExportRunner(app) }
        }
    }
    /** Only called by a foreground owner with an authenticated prompt, never a background worker. */
    suspend fun exportIfDue(identity: VaultProvisioningJournal, prompt: AuthenticatedCipherPrompt):
        VaultLeaseExecution<StagedExportReceipt>? = scheduleLock.withLock {
        if (!BuildConfig.PRODUCTION_CRYPTO_READY) return@withLock null
        val selection = VaultSettings(app).snapshot.first()
        if (ExportSchedule.status(selection.exportInterval, selection.localExportCommitUtcMs,
                System.currentTimeMillis()) != ExportDueStatus.DUE) return@withLock null
        exportLocked(identity, prompt, selection)
    }

    suspend fun export(identity: VaultProvisioningJournal, prompt: AuthenticatedCipherPrompt,
                       selection: VaultSettingsSnapshot): VaultLeaseExecution<StagedExportReceipt> =
        scheduleLock.withLock { exportLocked(identity, prompt, selection) }

    private suspend fun exportLocked(identity: VaultProvisioningJournal, prompt: AuthenticatedCipherPrompt,
                                     selection: VaultSettingsSnapshot): VaultLeaseExecution<StagedExportReceipt> {
        check(BuildConfig.PRODUCTION_CRYPTO_READY) { "Export activation requires audit" }
        return AndroidVaultLifecycle.forInstallation(app).useExisting(
            identity, prompt, VaultAccessOperation.EXPORT
        ) { session ->
            withContext(Dispatchers.IO) {
                val store = EncryptedExportStore(SelectedExportFiles.directory(app), SelectedExportFiles::sync)
                val settings = VaultSettings(app)
                check(settings.snapshot.first().selectionRevision == selection.selectionRevision)
                val receipt = store.create(session, SafExportSources(app.contentResolver).entries(selection))
                settings.recordLocalCommit(selection.selectionRevision, System.currentTimeMillis())
                receipt
            }
        }
    }
}

/** No paths supplied by a user, SAF provider or network. Never touches a recovery destination. */
internal object SelectedExportFiles {
    private val filename = Regex("[0-9a-f]{64}\\.(pending|rv)")
    fun directory(context: Context) = File(context.noBackupFilesDir, "selected-export-v1")

    fun sync(directory: File) {
        val descriptor = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
        try { check(OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)); Os.fsync(descriptor) }
        finally { Os.close(descriptor) }
    }

    fun purge(directory: File, syncParent: (File) -> Unit = ::sync) {
        val path = directory.toPath()
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return
        check(Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
        val children = checkNotNull(directory.listFiles())
        // Reject unknown content rather than deleting arbitrary data or traversing directories.
        check(children.all { filename.matches(it.name) &&
            Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) })
        children.forEach { Files.deleteIfExists(it.toPath()) }
        check(checkNotNull(directory.listFiles()).isEmpty())
        syncParent(directory)
    }
}
