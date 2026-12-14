package org.lepotager.resiliencevault.portable

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Random
import java.util.UUID
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.lepotager.resiliencevault.BuildConfig
import org.lepotager.resiliencevault.export.ExportSource
import org.lepotager.resiliencevault.export.SelectedExportEntry
import org.lepotager.resiliencevault.export.SelectedExportFiles

/** Synthetic fixtures, isolated directories and temporary test alias; no production key, grants,
 * account, network, application reset or real user data. One-device simulation, not a two-device
 * hardware acceptance test.
 */
@RunWith(AndroidJUnit4::class)
class PortableRecoveryInstrumentedTest {
    @Test fun portableRecoverySurvivesTestSigningKeyDestructionOnAndroid() = runBlocking {
        assertFalse(BuildConfig.PRODUCTION_CRYPTO_READY)
        assertFalse(BuildConfig.PORTABLE_BACKGROUND_READY)
        assertFalse(BuildConfig.SIMPLEX_COOPERATIVE_ERASE_READY)
        val context: Context = ApplicationProvider.getApplicationContext()
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "rv-portable-test-").toFile()
        val alias = "rv.test.portable.${UUID.randomUUID()}"
        fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(false)
                .build())
            val pair = generator.generateKeyPair()
            assertNull(pair.private.encoded)
            val public = pair.public.encoded
            val signer = object : PortableReceiptSigner {
                override val fingerprint = PortableReceipt.fingerprint(pair.public)
                override fun sign(body: ByteArray): ByteArray =
                    Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(body) }.sign()
            }
            val externalFixture = File(root, "external-fixture").apply { check(mkdir()) }
            val destination = object : NewRecoveryDestination {
                override fun createNew(name: String): NewRecoveryDestination.Document {
                    val file = File(externalFixture, name)
                    check(file.createNewFile())
                    return object : NewRecoveryDestination.Document {
                        override fun write() = file.outputStream()
                        override fun read() = file.inputStream()
                    }
                }
            }
            PortableRecoveryArchive.generateRecoveryKit().use { kit ->
                val source = ByteArray(1_200_000).also { Random(42).nextBytes(it) }
                val stage = File(root, "export")
                val receipt = PortableExportTransaction(stage, SelectedExportFiles::sync).export(
                    PortableRecoveryArchive.Recipient.parse(kit.publicKey, kit.fingerprint),
                    signer, sequenceOf(SelectedExportEntry(ExportSource.INDIVIDUAL, "fixture.bin", source.size.toLong(),
                        { source.inputStream() }, { true })), destination, 12345L)
                assertTrue(stage.listFiles()!!.isEmpty())
                assertTrue(stage.delete())
                store().deleteEntry(alias)
                assertFalse(store().containsAlias(alias))
                val archive = File(externalFixture, "rv-${receipt.snapshotId}.rvp")
                val signedReceipt = File(externalFixture, "rv-${receipt.snapshotId}.rvr").readBytes()
                assertTrue(archive.length() > 1024L * 1024L)
                val recoveryRoot = File(root, "recovery").apply { check(mkdir()) }
                val key = PortableRecoveryArchive.RecoveryKey.parse(kit.privateKey, kit.fingerprint)
                val restored = PortableRestore(recoveryRoot, SelectedExportFiles::sync).restore(
                    key, signedReceipt, public, signer.fingerprint, receipt.snapshotId, { archive.inputStream() })
                assertArrayEquals(source, File(restored, "files/fixture.bin").readBytes())

                // Corrupted ciphertext must not publish a restored directory.
                val badRoot = File(root, "corrupt").apply { check(mkdir()) }
                val corrupt = archive.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
                assertTrue(runCatching {
                    PortableRestore(badRoot, SelectedExportFiles::sync).restore(
                        key, signedReceipt, public, signer.fingerprint, receipt.snapshotId, { corrupt.inputStream() })
                }.isFailure)
                assertTrue(badRoot.listFiles()!!.isEmpty())
                assertTrue(archive.isFile)
            }
        } finally {
            if (store().containsAlias(alias)) store().deleteEntry(alias)
            check(root.deleteRecursively())
        }
    }
}
