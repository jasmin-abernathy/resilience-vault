package org.lepotager.resiliencevault.portable

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PortableRetentionReviewTest {
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val signer = PortableReceipt.fingerprint(pair.public)
    private val recipient = "ab".repeat(32)
    private fun id(i: Int) = i.toString(16).padStart(64, '0')
    private fun documents(i: Int, time: Long): List<PortableInventoryDocument> {
        val receipt = PortableReceipt(id(i), recipient, signer, "cd".repeat(32), 10, 1, 1, time)
        val signed = PortableReceipt.encodeSigned(receipt) {
            Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(it) }.sign()
        }
        return listOf(PortableInventoryDocument("rv-${id(i)}.rvr") { signed.inputStream() },
            PortableInventoryDocument("rv-${id(i)}.rvp") { error("Never open archive in preview") })
    }
    private suspend fun review(documents: List<PortableInventoryDocument>, head: Int? = 4) =
        PortableRetentionReview.inspect(documents, pair.public.encoded, signer, recipient, head?.let(::id), 2)

    @Test fun previewNeverOpensArchivesAndRetainsTiedTimestamps() = runTest {
        val items = documents(1, 5) + documents(2, 10) + documents(3, 10) + documents(4, 20)
        val result = review(items)
        assertEquals(4, result.signedPairs)
        assertEquals(0, result.unresolvedPairs)
        assertEquals(40L, result.declaredCiphertextBytes)
        assertEquals(1, result.olderCandidates)
    }

    @Test fun missingHeadDuplicateOrOrphanSuppressesRecommendations() = runTest {
        val complete = documents(1, 10) + documents(2, 20) + documents(4, 40)
        assertNull(review(complete, null).olderCandidates)
        assertNull(review(complete, 3).olderCandidates)
        val duplicate = complete + complete.first()
        assertEquals(1, review(duplicate).unresolvedPairs)
        assertNull(review(duplicate).olderCandidates)
        val orphan = complete + documents(5, 50).first()
        assertEquals(1, review(orphan).unresolvedPairs)
        assertNull(review(orphan).olderCandidates)
    }

    @Test fun corruptOrNewerReceiptDoesNotProduceRecommendation() = runTest {
        val complete = documents(1, 10) + documents(2, 20) + documents(4, 40)
        val newer = complete + documents(5, 50)
        assertNull(review(newer).olderCandidates)
        val invalid = complete.drop(1) + PortableInventoryDocument("rv-${id(1)}.rvr") { byteArrayOf(1).inputStream() }
        assertEquals(1, review(invalid).unresolvedPairs)
        assertNull(review(invalid).olderCandidates)
    }
}
