package org.lepotager.resiliencevault.portable

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.lepotager.resiliencevault.export.SelectedExportArchive

/** Separately pinned exporter verification key authenticates a receipt; it has NO decryption role.
 * Signature alone does not prove freshness or distributed storage durability.
 */
internal data class PortableReceipt(
    val snapshotId: String,
    val recipientFingerprint: String,
    val exporterFingerprint: String,
    val ciphertextSha256: String,
    val ciphertextBytes: Long,
    val entries: Int,
    val sourceBytes: Long,
    val createdUtcMs: Long,
) {
    init {
        listOf(snapshotId, recipientFingerprint, exporterFingerprint, ciphertextSha256).forEach { it.idBytes() }
        require(ciphertextBytes in 1..PortableRecoveryArchive.MAX_CIPHERTEXT_BYTES)
        require(entries in 1..SelectedExportArchive.MAX_ENTRIES)
        require(sourceBytes in 0..SelectedExportArchive.MAX_SOURCE_BYTES)
        require(createdUtcMs > 0)
    }

    fun canonical(): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use {
            it.writeInt(0x52565231) // RVR1 receipt only
            it.write(snapshotId.idBytes()); it.write(recipientFingerprint.idBytes())
            it.write(exporterFingerprint.idBytes()); it.write(ciphertextSha256.idBytes())
            it.writeLong(ciphertextBytes); it.writeInt(entries); it.writeLong(sourceBytes); it.writeLong(createdUtcMs)
        }
    }.toByteArray()

    override fun toString() = "PortableReceipt[redacted]"

    companion object {
        private const val BODY_SIZE = 160
        private const val MAX_SIGNATURE = 128

        fun encodeSigned(receipt: PortableReceipt, sign: (ByteArray) -> ByteArray): ByteArray {
            val body = receipt.canonical()
            check(body.size == BODY_SIZE)
            val signature = sign(body)
            require(signature.size in 1..MAX_SIGNATURE)
            return ByteArrayOutputStream().also { bytes ->
                DataOutputStream(bytes).use {
                    it.write(body); it.writeInt(signature.size); it.write(signature)
                }
            }.toByteArray()
        }

        fun verifySigned(bytes: ByteArray, pinnedExporterPublicKey: ByteArray,
                         expectedExporterFingerprint: String, expectedRecipientFingerprint: String): PortableReceipt {
            require(bytes.size in (BODY_SIZE + 5)..(BODY_SIZE + 4 + MAX_SIGNATURE))
            require(pinnedExporterPublicKey.size in 1..4096)
            require(sha256(pinnedExporterPublicKey).hex() == expectedExporterFingerprint)
            val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pinnedExporterPublicKey))
            val body = bytes.copyOfRange(0, BODY_SIZE)
            val signature = DataInputStream(ByteArrayInputStream(bytes, BODY_SIZE, bytes.size - BODY_SIZE)).use {
                val size = it.readInt()
                require(size in 1..MAX_SIGNATURE)
                ByteArray(size).also(it::readFully).also { _ -> require(it.read() == -1) }
            }
            check(Signature.getInstance("SHA256withECDSA").apply {
                initVerify(publicKey); update(body)
            }.verify(signature))
            return DataInputStream(ByteArrayInputStream(body)).use {
                require(it.readInt() == 0x52565231)
                fun readId() = ByteArray(32).also(it::readFully).hex()
                PortableReceipt(readId(), readId(), readId(), readId(), it.readLong(), it.readInt(),
                    it.readLong(), it.readLong()).also { verified ->
                    require(it.read() == -1)
                    require(verified.exporterFingerprint == expectedExporterFingerprint)
                    require(verified.recipientFingerprint == expectedRecipientFingerprint)
                }
            }
        }

        fun fingerprint(publicKey: PublicKey): String = sha256(publicKey.encoded).hex()
    }
}

internal data class CiphertextDigest(val bytes: Long, val sha256: String)

/** Digest on the exact bytes copied, bounded independently of provider metadata. */
internal suspend fun copyCiphertext(input: InputStream, output: OutputStream? = null,
                                    maxBytes: Long = PortableRecoveryArchive.MAX_CIPHERTEXT_BYTES): CiphertextDigest {
    require(maxBytes in 1..PortableRecoveryArchive.MAX_CIPHERTEXT_BYTES)
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var count = 0L
    try {
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            require(n > 0 && n.toLong() <= maxBytes - count)
            output?.write(buffer, 0, n)
            hash.update(buffer, 0, n)
            count += n
        }
        require(count > 0)
        return CiphertextDigest(count, hash.digest().hex())
    } finally { buffer.fill(0) }
}


/** Used for small, explicitly selected key and receipt documents only. */
internal fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
    require(maxBytes in 1..PortableRecoveryArchive.MAX_KEYSET_BYTES)
    val buffer = ByteArray(maxBytes + 1)
    try {
        var used = 0
        while (used < buffer.size) {
            val n = input.read(buffer, used, buffer.size - used)
            if (n < 0) break
            check(n > 0)
            used += n
        }
        require(used in 1..maxBytes)
        return buffer.copyOf(used)
    } finally { buffer.fill(0) }
}
