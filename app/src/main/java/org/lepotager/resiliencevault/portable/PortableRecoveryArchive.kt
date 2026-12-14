package org.lepotager.resiliencevault.portable

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.lepotager.resiliencevault.export.ExportArchiveSummary
import org.lepotager.resiliencevault.export.SelectedExportArchive
import org.lepotager.resiliencevault.export.SelectedExportEntry

/**
 * Experimental, separately audited portable recovery format (RVP1).
 * Export device imports ONLY an HPKE public key from an independent recovery device.
 * Per-snapshot Tink streaming key is HPKE-wrapped; no read/restore credential is persisted.
 * No new cryptographic primitive. HPKE is not sender authentication: use the signed receipt
 * and independently pinned exporter key, or independently obtained ciphertext digest.
 */
internal object PortableRecoveryArchive {
    private val magic = byteArrayOf(0x52, 0x56, 0x50, 0x31)
    private const val ID_BYTES = 32
    const val MAX_KEYSET_BYTES = 64 * 1024
    const val MAX_CIPHERTEXT_BYTES = SelectedExportArchive.MAX_SOURCE_BYTES + 64L * 1024 * 1024
    private val parameters = HpkeParameters.builder()
        .setKemId(HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
        .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
        .setAeadId(HpkeParameters.AeadId.AES_256_GCM)
        .setVariant(HpkeParameters.Variant.TINK)
        .build()

    internal class Recipient private constructor(
        val fingerprint: String,
        private val encryptor: HybridEncrypt
    ) {
        internal fun wrap(key: ByteArray, context: ByteArray) = encryptor.encrypt(key, context)
        override fun toString() = "PortableRecipient[redacted]"

        companion object {
            fun parse(publicKey: ByteArray, expectedFingerprint: String): Recipient {
                register()
                require(publicKey.size in 1..MAX_KEYSET_BYTES)
                require(sha256(publicKey).hex() == expectedFingerprint)
                val handle = TinkProtoKeysetFormat.parseKeysetWithoutSecret(publicKey)
                require(handle.size() == 1 && handle.primary.key.parameters == parameters)
                // A secret, unexpected suite, disabled key or non-encryptor cannot be enrolled.
                return Recipient(expectedFingerprint,
                    handle.getPrimitive(RegistryConfiguration.get(), HybridEncrypt::class.java))
            }
        }
    }

    /** Generates the kit solely in the recovery role; caller must keep private bytes off exporter.
     * The caller owns and must clear privateKey after use. No automatic storage performed here.
     */
    internal class KeyKit(val publicKey: ByteArray, val privateKey: ByteArray) : AutoCloseable {
        val fingerprint: String get() = sha256(publicKey).hex()
        override fun close() { privateKey.fill(0) }
        override fun toString() = "PortableKeyKit[redacted]"
    }

    fun generateRecoveryKit(): KeyKit {
        register()
        val privateHandle = KeysetHandle.generateNew(parameters)
        return KeyKit(TinkProtoKeysetFormat.serializeKeysetWithoutSecret(privateHandle.publicKeysetHandle),
            TinkProtoKeysetFormat.serializeKeyset(privateHandle, InsecureSecretKeyAccess.get(), RegistryConfiguration.get()))
    }

    internal class RecoveryKey private constructor(val fingerprint: String, private val decryptor: HybridDecrypt) {
        internal fun unwrap(wrapped: ByteArray, context: ByteArray) = decryptor.decrypt(wrapped, context)
        override fun toString() = "PortableRecoveryKey[redacted]"
        companion object {
            fun parse(privateKey: ByteArray, expectedFingerprint: String): RecoveryKey {
                register()
                require(privateKey.size in 1..MAX_KEYSET_BYTES)
                val handle = TinkProtoKeysetFormat.parseKeyset(privateKey, InsecureSecretKeyAccess.get(), RegistryConfiguration.get())
                require(handle.size() == 1 && handle.primary.key.parameters == parameters)
                val publicBytes = TinkProtoKeysetFormat.serializeKeysetWithoutSecret(handle.publicKeysetHandle)
                require(sha256(publicBytes).hex() == expectedFingerprint)
                return RecoveryKey(expectedFingerprint, handle.getPrimitive(RegistryConfiguration.get(), HybridDecrypt::class.java))
            }
        }
    }

    data class Snapshot(val id: String, val recipientFingerprint: String, val summary: ExportArchiveSummary)

    suspend fun encrypt(recipient: Recipient, entries: Sequence<SelectedExportEntry>, destination: OutputStream,
                        snapshotId: ByteArray = ByteArray(ID_BYTES).also(SecureRandom()::nextBytes)): Snapshot {
        require(snapshotId.size == ID_BYTES && snapshotId.any { it != 0.toByte() })
        register()
        val context = magic + recipient.fingerprint.idBytes() + snapshotId
        val key = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB)
        val secret = TinkProtoKeysetFormat.serializeKeyset(key, InsecureSecretKeyAccess.get(), RegistryConfiguration.get())
        val wrapped = try { recipient.wrap(secret, context) } finally { secret.fill(0) }
        require(wrapped.size in 1..MAX_KEYSET_BYTES)
        DataOutputStream(destination).apply { write(context); writeInt(wrapped.size); write(wrapped) }
        val stream = key.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
        val summary = stream.newEncryptingStream(nonClosing(destination), context + wrapped).use {
            SelectedExportArchive.write(entries, it)
        }
        currentCoroutineContext().ensureActive()
        return Snapshot(snapshotId.hex(), recipient.fingerprint, summary)
    }

    /** The caller must verify independently anchored receipt/digest on the exact staged ciphertext
     * before this method, and only publish recovered files after this function returns at EOF.
     */
    suspend fun <T> decrypt(key: RecoveryKey, expectedSnapshotId: String, source: InputStream,
                            consume: suspend (InputStream) -> T): T {
        register()
        val input = DataInputStream(source)
        val context = ByteArray(magic.size + ID_BYTES * 2).also(input::readFully)
        require(MessageDigest.isEqual(context, magic + key.fingerprint.idBytes() + expectedSnapshotId.idBytes()))
        val length = input.readInt()
        require(length in 1..MAX_KEYSET_BYTES)
        val wrapped = ByteArray(length).also(input::readFully)
        val serialized = key.unwrap(wrapped, context)
        val streamKey = try {
            TinkProtoKeysetFormat.parseKeyset(serialized, InsecureSecretKeyAccess.get(), RegistryConfiguration.get())
        } finally { serialized.fill(0) }
        require(streamKey.size() == 1 &&
            streamKey.primary.key.parameters == PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB)
        val stream = streamKey.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
        return stream.newDecryptingStream(input, context + wrapped).use { clear ->
            // A ZIP parser can stop at the central directory. Authenticate to the actual EOF.
            val result = consume(object : InputStream() {
                override fun read() = clear.read()
                override fun read(b: ByteArray, off: Int, len: Int) = clear.read(b, off, len)
                override fun close() = Unit
            })
            val buffer = ByteArray(64 * 1024)
            try {
                var remaining = MAX_CIPHERTEXT_BYTES
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = clear.read(buffer)
                    if (n < 0) break
                    check(n > 0 && n.toLong() <= remaining)
                    remaining -= n
                }
            } finally { buffer.fill(0) }
            currentCoroutineContext().ensureActive()
            result
        }
    }

    private fun register() { HybridConfig.register(); StreamingAeadConfig.register() }
    private fun nonClosing(destination: OutputStream) = object : OutputStream() {
        override fun write(b: Int) = destination.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = destination.write(b, off, len)
        override fun flush() = destination.flush()
    }
}

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
internal fun String.idBytes(): ByteArray {
    require(length == 64 && all { it in '0'..'9' || it in 'a'..'f' })
    return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
