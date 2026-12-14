package org.lepotager.resiliencevault.panic

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lepotager.resiliencevault.BuildConfig
import org.lepotager.resiliencevault.crypto.AndroidInstallationSecurityMutationCoordinator
import org.lepotager.resiliencevault.crypto.AndroidVaultLifecycle
import org.lepotager.resiliencevault.export.SelectedExportFiles
import org.lepotager.resiliencevault.settings.VaultSettings

/** One installation owner, no destructive operation reachable while the production gate is false. */
internal object AndroidLocalPanicAction {
    private val instances = mutableMapOf<String, LocalPanicAction>()
    @Synchronized fun forInstallation(context: Context): LocalPanicAction {
        val app = context.applicationContext
        return instances.getOrPut(app.noBackupFilesDir.canonicalPath) {
            val store = AtomicFilePanicStateStore.create(app)
            val admission = PanicAdmissionService(store)
            val owner = AndroidInstallationSecurityMutationCoordinator.create(app)
            val lifecycle = AndroidVaultLifecycle.forInstallation(app)
            val post = object : PostDestructionPanicEffects {
                override suspend fun purgePrivateStaging(): PanicEffectResult = withContext(Dispatchers.IO) {
                    // Only app-private ciphertext. Source documents and recovery copies are untouched.
                    SelectedExportFiles.purge(SelectedExportFiles.directory(app))
                    val resolver = app.contentResolver
                    resolver.persistedUriPermissions.filter { it.isReadPermission }.forEach {
                        resolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    check(resolver.persistedUriPermissions.none { it.isReadPermission })
                    VaultSettings(app).forgetExportSelections()
                    PanicEffectResult.COMPLETED
                }

                // Dedicated TDLib session integration is not implemented: never mark it revoked.
                override suspend fun revokeDedicatedSessions() = PanicEffectResult.NOT_ATTEMPTED
                override suspend fun deleteRemoteVault(intent: RemoteDeleteIntent) =
                    RemoteDeleteAttempt.RetryableFailure(RemoteDeleteRetryReason.ADAPTER_UNAVAILABLE)
            }
            LocalPanicAction({ BuildConfig.PRODUCTION_CRYPTO_READY }, { owner.acceptLocal(admission) },
                store, PanicRecoveryCoordinator(store, lifecycle.panicEffects, post))
        }
    }
}
