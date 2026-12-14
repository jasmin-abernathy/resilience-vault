package org.lepotager.resiliencevault.export

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.lepotager.resiliencevault.BuildConfig
import org.lepotager.resiliencevault.panic.AtomicFilePanicStateStore
import org.lepotager.resiliencevault.panic.VaultAccessLeaseManagers
import org.lepotager.resiliencevault.panic.VaultAccessOperation
import org.lepotager.resiliencevault.panic.VaultLeaseExecution

/** Picker results may arrive during panic; never persist a new grant after admission closes. */
internal object SourceSelectionGuard {
    private val mutex = Mutex()
    suspend fun run(context: Context, block: suspend () -> Unit) = mutex.withLock {
        if (!BuildConfig.PRODUCTION_CRYPTO_READY) {
            block() // Selection-only development build; actual panic is disabled.
        } else {
            val leases = VaultAccessLeaseManagers.forStore(AtomicFilePanicStateStore.create(context.applicationContext))
            check(leases.withLease(VaultAccessOperation.EXPORT, block) is VaultLeaseExecution.Completed)
        }
    }
}
