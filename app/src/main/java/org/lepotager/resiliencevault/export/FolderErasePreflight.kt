package org.lepotager.resiliencevault.export

/**
 * Necessary checks for a future, explicitly opted-in, local-source folder wipe.
 * This is a pure policy, not an authorization token or a destructive adapter.
 * Inputs MUST come from an audited provider, committed export and independent
 * restoration proof. In particular, a signed export receipt is NOT a restore proof.
 */
internal object FolderErasePreflight {
    enum class Block {
        CONSENT, LOCAL_PROVIDER, WRITE_GRANT, INDEPENDENT_RECOVERY, RECOVERY_NOT_VERIFIED,
        GENERATION_MISMATCH, INVENTORY_INCOMPLETE, INVENTORY_MISMATCH, SOURCE_NOT_QUIESCENT,
        OVERLAP, EMPTY
    }

    // SHA-256 of the exact file bytes, not of a path or mutable size/date metadata.
    // No toString containing paths, identifiers or hashes.
    class Entry(val relativePath: String, val sha256: String, val bytes: Long) {
        init {
            require(relativePath.length in 1..1024 && '\\' !in relativePath && ':' !in relativePath &&
                relativePath.none { it.isISOControl() } &&
                relativePath.split('/').all { it.isNotEmpty() && it != "." && it != ".." })
            require(sha256.matches(Regex("[0-9a-f]{64}")))
            require(bytes in 0..SelectedExportArchive.MAX_SOURCE_BYTES)
        }
        override fun toString() = "FolderEraseEntry[redacted]"
    }

    class Generation(
        val selectionRevision: Long,
        val snapshotId: String,
        val rootIdentity: String,
        files: List<Entry>,
    ) {
        val files = files.toList()
        init {
            require(selectionRevision >= 0)
            require(snapshotId.matches(Regex("[0-9a-f]{64}")))
            require(rootIdentity.matches(Regex("[0-9a-f]{64}")))
            require(files.size <= SelectedExportArchive.MAX_ENTRIES)
            require(files.map { it.relativePath }.toSet().size == files.size)
            var total = 0L
            files.forEach { entry ->
                require(entry.bytes <= SelectedExportArchive.MAX_SOURCE_BYTES - total)
                total += entry.bytes
            }
        }
        override fun toString() = "FolderEraseGeneration[redacted]"
    }

    data class Conditions(
        val explicitOneShotConsent: Boolean,
        val providerVerifiedLocal: Boolean,
        val explicitScopedWriteGrant: Boolean,
        val destinationAndKitIndependent: Boolean,
        val verifiedIndependentRestore: Boolean,
        val completeCurrentInventory: Boolean,
        val sourceQuiescent: Boolean,
        val disjointFromRecoveryAndOtherRoots: Boolean,
    )

    sealed interface Decision {
        data class EligibleForReview(val fileCount: Int) : Decision
        data class Blocked(val reasons: Set<Block>) : Decision
    }

    /** Compare an independently restored manifest to the CURRENT selected local
     * generation. Names, sizes, and hashes must match exactly. A renamed, added,
     * missing or changed file blocks the entire plan, even with same byte length.
     * Atomic compare-and-delete and durable effects still need implementation.
     */
    fun evaluate(restored: Generation, current: Generation, conditions: Conditions): Decision {
        val blocks = buildSet {
            if (!conditions.explicitOneShotConsent) add(Block.CONSENT)
            if (!conditions.providerVerifiedLocal) add(Block.LOCAL_PROVIDER)
            if (!conditions.explicitScopedWriteGrant) add(Block.WRITE_GRANT)
            if (!conditions.destinationAndKitIndependent) add(Block.INDEPENDENT_RECOVERY)
            if (!conditions.verifiedIndependentRestore) add(Block.RECOVERY_NOT_VERIFIED)
            if (!conditions.completeCurrentInventory) add(Block.INVENTORY_INCOMPLETE)
            if (!conditions.sourceQuiescent) add(Block.SOURCE_NOT_QUIESCENT)
            if (!conditions.disjointFromRecoveryAndOtherRoots) add(Block.OVERLAP)
            if (restored.selectionRevision != current.selectionRevision ||
                restored.snapshotId != current.snapshotId ||
                restored.rootIdentity != current.rootIdentity) add(Block.GENERATION_MISMATCH)
            val expected = restored.files.associate { it.relativePath to (it.sha256 to it.bytes) }
            val actual = current.files.associate { it.relativePath to (it.sha256 to it.bytes) }
            if (expected != actual) add(Block.INVENTORY_MISMATCH)
            if (actual.isEmpty()) add(Block.EMPTY)
        }
        return if (blocks.isEmpty()) Decision.EligibleForReview(current.files.size) else Decision.Blocked(blocks)
    }
}
