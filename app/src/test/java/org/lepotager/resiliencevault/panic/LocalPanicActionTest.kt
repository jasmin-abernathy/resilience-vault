package org.lepotager.resiliencevault.panic

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LocalPanicActionTest {
    private class Effects : LocalCriticalPanicEffects, PostDestructionPanicEffects {
        val calls = mutableListOf<String>()
        var keys = PanicEffectResult.COMPLETED
        var purge = PanicEffectResult.COMPLETED
        override suspend fun invalidateInFlightAccess(): PanicEffectResult {
            calls += "drain"; return PanicEffectResult.COMPLETED
        }
        override suspend fun destroyLocalReadCapability(): PanicEffectResult {
            calls += "keys"; return keys
        }
        override suspend fun purgePrivateStaging(): PanicEffectResult {
            calls += "purge"; return purge
        }
        override suspend fun revokeDedicatedSessions() = PanicEffectResult.NOT_ATTEMPTED
        override suspend fun deleteRemoteVault(intent: RemoteDeleteIntent): RemoteDeleteAttempt {
            calls += "remote"
            return RemoteDeleteAttempt.RetryableFailure(RemoteDeleteRetryReason.ADAPTER_UNAVAILABLE)
        }
    }

    private fun action(store: InMemoryPanicStateStore, effects: Effects, enabled: Boolean = true) =
        LocalPanicAction({ enabled }, { PanicAdmissionService(store).acceptLocal() }, store,
            PanicRecoveryCoordinator(store, effects, effects))

    @Test fun gatedBuildCannotAdmitOrResume() = runTest {
        val store = InMemoryPanicStateStore()
        val effects = Effects()
        assertEquals(LocalPanicStatus.LOCKED_FOR_REVIEW, action(store, effects, false).request())
        assertEquals(LocalPanicStatus.LOCKED_FOR_REVIEW, action(store, effects, false).resume())
        assertEquals(PanicPhase.IDLE, (store.read() as PanicStoreReadResult.Ready).state.phase)
        assertTrue(effects.calls.isEmpty())
    }

    @Test fun oneRequestDrainsAndDestroysBeforeCleaningAndNeverCallsRemote() = runTest {
        val store = InMemoryPanicStateStore()
        val effects = Effects()
        assertEquals(LocalPanicStatus.LOCAL_CLEANUP_COMPLETE, action(store, effects).request())
        assertEquals(listOf("drain", "keys", "purge"), effects.calls)
        assertEquals(LocalPanicStatus.LOCAL_CLEANUP_COMPLETE, action(store, effects).request())
        assertEquals(listOf("drain", "keys", "purge"), effects.calls)
        assertEquals(PanicPhase.POST_PENDING, (store.read() as PanicStoreReadResult.Ready).state.phase)
    }

    @Test fun failedKeyEffectAndProcessRestartRemainPendingThenResume() = runTest {
        val store = InMemoryPanicStateStore()
        val effects = Effects().apply { keys = PanicEffectResult.RETRYABLE_FAILURE }
        assertEquals(LocalPanicStatus.LOCAL_PENDING, action(store, effects).request())
        assertEquals(listOf("drain", "keys"), effects.calls)
        effects.keys = PanicEffectResult.COMPLETED
        assertEquals(LocalPanicStatus.LOCAL_CLEANUP_COMPLETE, action(store, effects).resume())
        assertEquals(listOf("drain", "keys", "drain", "keys", "purge"), effects.calls)
    }

    @Test fun cleanupFailureNeverClaimsCompletionAndRetriesWithoutKeys() = runTest {
        val store = InMemoryPanicStateStore()
        val effects = Effects().apply { purge = PanicEffectResult.RETRYABLE_FAILURE }
        assertEquals(LocalPanicStatus.LOCAL_KEYS_DESTROYED, action(store, effects).request())
        effects.purge = PanicEffectResult.COMPLETED
        assertEquals(LocalPanicStatus.LOCAL_CLEANUP_COMPLETE, action(store, effects).resume())
        assertEquals(listOf("drain", "keys", "purge", "purge"), effects.calls)
    }

    @Test fun localResumeNeverInvokesRemoteEvenWithRemoteIntent() = runTest {
        val intent = RemoteDeleteIntent(1, "1".repeat(32), "tenant", "2".repeat(64),
            "3".repeat(64), "service", "4".repeat(64))
        val store = InMemoryPanicStateStore(PanicPersistentState(
            phase = PanicPhase.POST_PENDING, panicIdHex = "5".repeat(64),
            remoteDeleteConfiguration = RemoteDeleteConfiguration.CONFIGURED,
            remoteDeleteCheckpoint = RemoteDeleteCheckpoint.PENDING, remoteDeleteIntent = intent
        ))
        val effects = Effects()
        assertEquals(LocalPanicStatus.LOCAL_CLEANUP_COMPLETE, action(store, effects).resume())
        assertEquals(listOf("purge"), effects.calls)
        assertEquals(RemoteDeleteCheckpoint.PENDING, (store.read() as PanicStoreReadResult.Ready).state.remoteDeleteCheckpoint)
    }

    @Test fun admissionCommitFailureDoesNotDestroyAnything() = runTest {
        val store = InMemoryPanicStateStore().apply { failNextCommit = true }
        val effects = Effects()
        assertEquals(LocalPanicStatus.UNAVAILABLE, action(store, effects).request())
        assertTrue(effects.calls.isEmpty())
    }
}
