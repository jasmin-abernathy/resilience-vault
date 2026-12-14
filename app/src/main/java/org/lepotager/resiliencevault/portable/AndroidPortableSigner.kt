package org.lepotager.resiliencevault.portable

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Write/sign-only key, independent of archive decryption. Explicit enrollment only, never
 * regenerated automatically after a crash, deletion or missing key. No plaintext private bytes.
 */
internal object AndroidPortableSigner {
    private const val ALIAS = "rv.portable.sign.v1"
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun hasKey(): Boolean = keyStore().containsAlias(ALIAS)

    fun generateExplicit(): ByteArray {
        check(!keyStore().containsAlias(ALIAS))
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        generator.initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)
            .build())
        generator.generateKeyPair()
        return publicKey()
    }

    fun publicKey(): ByteArray = checkNotNull(keyStore().getCertificate(ALIAS)).publicKey.encoded

    fun existing(expectedFingerprint: String): PortableReceiptSigner {
        val encoded = publicKey()
        check(sha256(encoded).hex() == expectedFingerprint) { "Exporter signing key mismatch" }
        return object : PortableReceiptSigner {
            override val fingerprint = expectedFingerprint
            override fun sign(body: ByteArray): ByteArray {
                val key = keyStore().getKey(ALIAS, null) as? PrivateKey ?: error("Signing key unavailable")
                check(key.encoded == null)
                check(sha256(publicKey()).hex() == expectedFingerprint)
                return Signature.getInstance("SHA256withECDSA").apply { initSign(key); update(body) }.sign()
            }
        }
    }

    /** Invoked only after the durable panic admission and shared lease drain. */
    fun destroy() {
        val store = keyStore()
        if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS)
        check(!keyStore().containsAlias(ALIAS))
    }
}
