package org.lepotager.resiliencevault.panic

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AtomicFilePanicStateStoreInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun localPanicPersistsBeforeCorruptionLatchesStoreClosed() = runBlocking {
        // Keep the real application's singleton and its failure latch entirely untouched.
        val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "panic-store-ci-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = root
        }
        val path = File(isolated.noBackupFilesDir, "security/remote-panic-state.bin")
        try {
            val store = AtomicFilePanicStateStore.create(isolated)
            assertSame(store, AtomicFilePanicStateStore.create(isolated))
            assertEquals(PanicInitializationResult.Created, store.initializeFresh())
            val initial = store.read()
            assertTrue(initial is PanicStoreReadResult.Ready)
            assertEquals(
                PanicPhase.IDLE,
                (initial as PanicStoreReadResult.Ready).state.phase
            )

            val admitted = PanicAdmissionService(store).acceptLocal()
            assertTrue(admitted is AdmissionResult.Accepted)

            val pending = store.read()
            assertTrue(pending is PanicStoreReadResult.Ready)
            assertEquals(
                PanicPhase.LOCAL_PENDING,
                (pending as PanicStoreReadResult.Ready).state.phase
            )
            assertTrue(
                path.canonicalPath.startsWith(
                    context.noBackupFilesDir.canonicalPath + File.separator
                )
            )

            // A corrupt durable panic record must close access rather than fall back to IDLE.
            path.writeBytes(byteArrayOf(0x52, 0x56, 0x50, 0x00))
            val corrupt = store.read()
            assertEquals(
                PanicStoreFailure.CORRUPT,
                (corrupt as PanicStoreReadResult.Unavailable).failure
            )

            val gate = PanicAccessGate(store).check()
            assertTrue(gate is VaultAccessDecision.Blocked)

            val retry = PanicAdmissionService(store).acceptLocal()
            assertEquals(
                PanicStoreFailure.CORRUPT,
                (retry as AdmissionResult.StorageUnavailable).failure
            )

            // Even restored valid bytes cannot silently reopen this failed instance.
            path.writeBytes(PanicStateCodec.encode(PanicPersistentState.initial()))
            assertEquals(
                PanicStoreFailure.CORRUPT,
                (store.read() as PanicStoreReadResult.Unavailable).failure
            )
        } finally {
            check(root.deleteRecursively())
        }
    }
}
