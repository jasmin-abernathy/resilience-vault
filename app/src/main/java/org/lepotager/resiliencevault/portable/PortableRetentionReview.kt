package org.lepotager.resiliencevault.portable

import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Read-only inventory. A matching archive name and signed receipt are NOT evidence that the
 * archive bytes are intact, restorable or durably replicated. No delete/write capability.
 */
internal class PortableInventoryDocument(val name: String, val open: () -> InputStream)

internal data class PortableRetentionReview(
    val signedPairs: Int,
    val unresolvedPairs: Int,
    val declaredCiphertextBytes: Long,
    val olderCandidates: Int?,
) {
    companion object {
        private val filePattern = Regex("rv-([0-9a-f]{64})\\.(rvp|rvr)")
        const val MAX_PAIRS = 1_000

        suspend fun inspect(documents: List<PortableInventoryDocument>, exporterPublicKey: ByteArray,
                            exporterFingerprint: String, recipientFingerprint: String, lastSnapshotId: String?,
                            keepRecent: Int): PortableRetentionReview {
            require(keepRecent in 2..100)
            // Reject untrusted pins even if there is nothing to enumerate.
            require(sha256(exporterPublicKey).hex() == exporterFingerprint)
            recipientFingerprint.idBytes()
            lastSnapshotId?.idBytes()
            val groups = documents.mapNotNull { doc ->
                filePattern.matchEntire(doc.name)?.let { it.groupValues[1] to doc }
            }.groupBy({ it.first }, { it.second })
            require(groups.size <= MAX_PAIRS) { "Backup inventory exceeds review limit" }

            val receipts = mutableListOf<PortableReceipt>()
            var unresolved = 0
            for ((id, objects) in groups) {
                currentCoroutineContext().ensureActive()
                val archive = objects.singleOrNull { it.name == "rv-$id.rvp" }
                val signed = objects.singleOrNull { it.name == "rv-$id.rvr" }
                if (objects.size != 2 || archive == null || signed == null) {
                    unresolved++
                    continue
                }
                try {
                    // Receipt max 292 bytes (160-byte body, 4-byte length, 128-byte signature).
                    val value = signed.open().use { readBounded(it, 292) }
                    val receipt = PortableReceipt.verifySigned(value, exporterPublicKey,
                        exporterFingerprint, recipientFingerprint)
                    require(receipt.snapshotId == id)
                    receipts += receipt
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    unresolved++
                }
            }
            val head = receipts.singleOrNull { it.snapshotId == lastSnapshotId }
            // Suppress recommendations if the inventory is ambiguous, omits the head, or contains
            // a more recent signed timestamp than the last locally confirmed publication.
            val older = if (unresolved != 0 || head == null || receipts.any { it.createdUtcMs > head.createdUtcMs }) {
                null
            } else if (receipts.size <= keepRecent) {
                0
            } else {
                val threshold = receipts.sortedByDescending { it.createdUtcMs }[keepRecent - 1].createdUtcMs
                // Tied timestamps (including the head) are always retained in the preview.
                receipts.count { it.snapshotId != head.snapshotId && it.createdUtcMs < threshold }
            }
            return PortableRetentionReview(receipts.size, unresolved, receipts.sumOf { it.ciphertextBytes }, older)
        }
    }
}
