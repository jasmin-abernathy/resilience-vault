package org.lepotager.resiliencevault.portable

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.lepotager.resiliencevault.export.ExportSource
import org.lepotager.resiliencevault.export.SelectedExportEntry

class PortableRecoveryTest {
    @get:Rule val temp = TemporaryFolder()

    private class Signer : PortableReceiptSigner {
        private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val publicKey: ByteArray = pair.public.encoded
        override val fingerprint = PortableReceipt.fingerprint(pair.public)
        override fun sign(body: ByteArray) = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private); update(body)
        }.sign()
    }

    private class Destination : NewRecoveryDestination {
        val files = linkedMapOf<String, ByteArray>()
        var corruptArchiveRead = false
        override fun createNew(name: String): NewRecoveryDestination.Document {
            check(name !in files)
            files[name] = byteArrayOf()
            return object : NewRecoveryDestination.Document {
                override fun write() = object : ByteArrayOutputStream() {
                    override fun close() { files[name] = toByteArray() }
                }
                override fun read() = ByteArrayInputStream(checkNotNull(files[name]).copyOf().also {
                    if (corruptArchiveRead && name.endsWith(".rvp") && it.isNotEmpty())
                        it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
                })
            }
        }
    }

    private fun entry(path: String = "folder/file.txt", text: String = "protected test",
                      source: ExportSource = ExportSource.GENERIC) =
        SelectedExportEntry(source, path, text.toByteArray().size.toLong(),
            { text.byteInputStream() }, { true })

    private suspend fun expectFailure(block: suspend () -> Unit) {
        assertTrue("expected failure", try { block(); false } catch (_: Exception) { true })
    }

    @Test fun publicOnlyExportAndIndependentRecoveryAfterLocalStagingRemoved() = runTest {
        PortableRecoveryArchive.generateRecoveryKit().use { kit ->
            val signer = Signer()
            val destination = Destination()
            val stage = temp.newFolder("stage")
            val receipt = PortableExportTransaction(stage) {}.export(
                PortableRecoveryArchive.Recipient.parse(kit.publicKey, kit.fingerprint), signer,
                sequenceOf(entry(), entry("signal.backup", "signal fixture", ExportSource.SIGNAL)), destination, 1234L)
            assertEquals(0, stage.list()!!.size)
            val archive = destination.files.getValue("rv-${receipt.snapshotId}.rvp")
            val manifest = destination.files.getValue("rv-${receipt.snapshotId}.rvr")
            assertFalse(archive.decodeToString().contains("protected test"))
            assertFalse(manifest.decodeToString().contains("folder/file.txt"))
            assertTrue(stage.delete())
            val result = PortableRestore(temp.newFolder("recovery")) {}.restore(
                PortableRecoveryArchive.RecoveryKey.parse(kit.privateKey, kit.fingerprint), manifest,
                signer.publicKey, signer.fingerprint, receipt.snapshotId, { archive.inputStream() })
            assertEquals("protected test", File(result, "documents/folder/file.txt").readText())
            assertEquals("signal fixture", File(result, "signal/signal.backup").readText())
        }
    }

    @Test fun privateKeyCannotBeEnrolledAsARecipientAndWrongFingerprintRejected() =
        PortableRecoveryArchive.generateRecoveryKit().use { kit ->
            assertTrue(runCatching {
                PortableRecoveryArchive.Recipient.parse(kit.privateKey, sha256(kit.privateKey).hex())
            }.isFailure)
            assertTrue(runCatching { PortableRecoveryArchive.Recipient.parse(kit.publicKey, "a".repeat(64)) }.isFailure)
        }

    @Test fun failedReadBackAndInterruptedSourceNeverPublishReceiptNorOverwritePrevious() = runTest {
        PortableRecoveryArchive.generateRecoveryKit().use { kit ->
            val recipient = PortableRecoveryArchive.Recipient.parse(kit.publicKey, kit.fingerprint)
            val signer = Signer()
            val destination = Destination()
            val stage = temp.newFolder("interrupted")
            val transaction = PortableExportTransaction(stage) {}
            val old = transaction.export(recipient, signer, sequenceOf(entry()), destination, 100L)
            val oldArchive = destination.files.getValue("rv-${old.snapshotId}.rvp").copyOf()
            val broken = SelectedExportEntry(ExportSource.GENERIC, "broken", null, { throw IOException() }, { true })
            expectFailure { transaction.export(recipient, signer, sequenceOf(broken), destination, 101L) }
            assertEquals(2, destination.files.size)
            destination.corruptArchiveRead = true
            expectFailure { transaction.export(recipient, signer, sequenceOf(entry()), destination, 102L) }
            assertEquals(1, destination.files.keys.count { it.endsWith(".rvr") })
            assertArrayEquals(oldArchive, destination.files.getValue("rv-${old.snapshotId}.rvp"))
            assertEquals(0, stage.list()!!.size)
        }
    }

    @Test fun alteredReceiptArchiveWrongHeadAndWrongKeyAreRejectedBeforePublication() = runTest {
        PortableRecoveryArchive.generateRecoveryKit().use { kit ->
            PortableRecoveryArchive.generateRecoveryKit().use { other ->
                val signer = Signer()
                val destination = Destination()
                val receipt = PortableExportTransaction(temp.newFolder("temp")) {}.export(
                    PortableRecoveryArchive.Recipient.parse(kit.publicKey, kit.fingerprint), signer,
                    sequenceOf(entry()), destination, 100L)
                val archive = destination.files.getValue("rv-${receipt.snapshotId}.rvp")
                val manifest = destination.files.getValue("rv-${receipt.snapshotId}.rvr")
                val parent = temp.newFolder("result")
                val restore = PortableRestore(parent) {}
                val key = PortableRecoveryArchive.RecoveryKey.parse(kit.privateKey, kit.fingerprint)
                expectFailure { restore.restore(key, manifest, signer.publicKey, signer.fingerprint,
                    "b".repeat(64), { archive.inputStream() }) }
                expectFailure { restore.restore(key, manifest, signer.publicKey, signer.fingerprint,
                    receipt.snapshotId, { archive.copyOf(archive.size - 1).inputStream() }) }
                expectFailure { restore.restore(key, manifest.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() },
                    signer.publicKey, signer.fingerprint, receipt.snapshotId, { archive.inputStream() }) }
                expectFailure { restore.restore(PortableRecoveryArchive.RecoveryKey.parse(other.privateKey, other.fingerprint),
                    manifest, signer.publicKey, signer.fingerprint, receipt.snapshotId, { archive.inputStream() }) }
                assertEquals(0, parent.list()!!.size)
            }
        }
    }

    @Test fun unapprovedSimplexAndRevokedAuthorizationRemainOutsidePublication() = runTest {
        PortableRecoveryArchive.generateRecoveryKit().use { kit ->
            val destination = Destination()
            val recipient = PortableRecoveryArchive.Recipient.parse(kit.publicKey, kit.fingerprint)
            val signer = Signer()
            val transaction = PortableExportTransaction(temp.newFolder("excluded")) {}
            expectFailure { transaction.export(recipient, signer,
                sequenceOf(entry(source = ExportSource.SIMPLEX)), destination, 100L) }
            expectFailure { transaction.export(recipient, signer, sequenceOf(entry()), destination, 100L) { error("revoked") } }
            assertTrue(destination.files.isEmpty())
        }
    }
    @Test fun explicitlySelectedSimplexZipSurvivesIndependentRestoreByteForByte() = runTest {
        val clearZip = ByteArrayOutputStream().also { bytes ->
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("fixture"))
                zip.write("fixture not a real database".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        PortableRecoveryArchive.generateRecoveryKit().use { kit ->
            val signer = Signer()
            val destination = Destination()
            val source = SelectedExportEntry(ExportSource.SIMPLEX, "simplex-chat.zip", clearZip.size.toLong(),
                { org.lepotager.resiliencevault.connectors.simplex.openCheckedSimplexZip(
                    "simplex-chat.zip", clearZip.size.toLong(), clearZip.inputStream()) }, { true })
            val receipt = PortableExportTransaction(temp.newFolder("simplex-stage")) {}.export(
                PortableRecoveryArchive.Recipient.parse(kit.publicKey, kit.fingerprint), signer,
                sequenceOf(source), destination, 100L, allowSimplex = true)
            val restored = PortableRestore(temp.newFolder("simplex-recovery")) {}.restore(
                PortableRecoveryArchive.RecoveryKey.parse(kit.privateKey, kit.fingerprint),
                destination.files.getValue("rv-${receipt.snapshotId}.rvr"), signer.publicKey,
                signer.fingerprint, receipt.snapshotId,
                { destination.files.getValue("rv-${receipt.snapshotId}.rvp").inputStream() })
            assertArrayEquals(clearZip, File(restored, "simplex/simplex-chat.zip").readBytes())
        }
    }

}
