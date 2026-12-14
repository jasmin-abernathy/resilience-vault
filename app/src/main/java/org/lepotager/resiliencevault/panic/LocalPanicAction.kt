package org.lepotager.resiliencevault.panic

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class LocalPanicStatus {
    LOCKED_FOR_REVIEW, NOT_REQUESTED, LOCAL_PENDING, LOCAL_KEYS_DESTROYED, LOCAL_CLEANUP_COMPLETE, UNAVAILABLE
}

/**
 * Local button orchestration only. No SMS, remote DELETE, or other-app erasure.
 * The durable admission is stored before cancellation/destruction, so restart resumes
 * the requested phase rather than opening another vault or inferring success.
 */
internal class LocalPanicAction(
    private val enabled: () -> Boolean,
    private val admit: suspend () -> AdmissionResult,
    private val store: PanicStateStore,
    private val coordinator: PanicRecoveryCoordinator,
) {
    private val mutex = Mutex()

    suspend fun request(): LocalPanicStatus = mutex.withLock {
        if (!enabled()) return@withLock LocalPanicStatus.LOCKED_FOR_REVIEW
        when (val result = admit()) {
            is AdmissionResult.StorageUnavailable -> return@withLock LocalPanicStatus.UNAVAILABLE
            is AdmissionResult.Rejected -> if (result.reason != AdmissionRejectionReason.PANIC_ACTIVE)
                return@withLock LocalPanicStatus.UNAVAILABLE
            is AdmissionResult.Accepted -> Unit
        }
        resumeLocked()
    }

    suspend fun resume(): LocalPanicStatus = mutex.withLock {
        if (!enabled()) LocalPanicStatus.LOCKED_FOR_REVIEW else resumeLocked()
    }

    private suspend fun resumeLocked(): LocalPanicStatus {
        when (coordinator.resumeLocalCritical()) {
            LocalRecoveryResult.NoPanic -> return LocalPanicStatus.NOT_REQUESTED
            is LocalRecoveryResult.StillPending -> return LocalPanicStatus.LOCAL_PENDING
            is LocalRecoveryResult.StorageUnavailable -> return LocalPanicStatus.UNAVAILABLE
            LocalRecoveryResult.AdvancedToPostDestruction, LocalRecoveryResult.AlreadyPastLocalPhase -> Unit
        }
        // This path cannot call either session revocation or remote DELETE, even if a prior
        // record contains a remote intent.
        if (coordinator.resumeLocalCleanupOnly() is PostRecoveryResult.StorageUnavailable)
            return LocalPanicStatus.UNAVAILABLE
        val state = (store.read() as? PanicStoreReadResult.Ready)?.state ?: return LocalPanicStatus.UNAVAILABLE
        return when (state.phase) {
            PanicPhase.POST_PENDING, PanicPhase.COMPLETE -> if (state.purgeComplete)
                LocalPanicStatus.LOCAL_CLEANUP_COMPLETE else LocalPanicStatus.LOCAL_KEYS_DESTROYED
            PanicPhase.LEGACY_COMPLETE_UNVERIFIED -> LocalPanicStatus.UNAVAILABLE
            PanicPhase.LOCAL_PENDING -> LocalPanicStatus.LOCAL_PENDING
            PanicPhase.IDLE -> LocalPanicStatus.UNAVAILABLE
        }
    }
}
