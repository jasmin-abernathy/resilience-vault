package org.lepotager.resiliencevault.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lepotager.resiliencevault.export.FolderErasePreflight.Entry
import org.lepotager.resiliencevault.export.FolderErasePreflight.Generation
import org.lepotager.resiliencevault.export.FolderErasePreflight.Conditions
import org.lepotager.resiliencevault.export.FolderErasePreflight.Decision
import org.lepotager.resiliencevault.export.FolderErasePreflight.Block

class FolderErasePreflightTest {
    private val a = Entry("one.txt", "a".repeat(64), 12)
    private val b = Entry("nested/two.txt", "b".repeat(64), 5)
    private val ok = Conditions(true, true, true, true, true, true, true, true)
    private fun generation(files: List<Entry> = listOf(a,b), rev: Long = 1,
                           snapshot: String = "c".repeat(64), root: String = "d".repeat(64)) =
        Generation(rev, snapshot, root, files)
    private fun blocked(current: Generation = generation(), conditions: Conditions = ok): Set<Block> =
        (FolderErasePreflight.evaluate(generation(), current, conditions) as Decision.Blocked).reasons

    @Test fun matchingRecursiveManifestEligibleOnlyForReview() {
        assertEquals(Decision.EligibleForReview(2), FolderErasePreflight.evaluate(
            generation(), generation(listOf(b,a)), ok))
    }

    @Test fun sameSizeChangeAndNewMissingRenamedFilesBlockEntireFolder() {
        assertTrue(Block.INVENTORY_MISMATCH in blocked(generation(listOf(
            Entry("one.txt", "e".repeat(64), a.bytes), b))))
        assertTrue(Block.INVENTORY_MISMATCH in blocked(generation(listOf(a))))
        assertTrue(Block.INVENTORY_MISMATCH in blocked(generation(listOf(a,b,Entry("new", "f".repeat(64), 1)))))
        assertTrue(Block.INVENTORY_MISMATCH in blocked(generation(listOf(a,Entry("different/two.txt", b.sha256, b.bytes)))))
    }

    @Test fun staleSelectionAndIdentityBlock() {
        assertTrue(Block.GENERATION_MISMATCH in blocked(generation(rev=2)))
        assertTrue(Block.GENERATION_MISMATCH in blocked(generation(snapshot="e".repeat(64))))
        assertTrue(Block.GENERATION_MISMATCH in blocked(generation(root="e".repeat(64))))
    }

    @Test fun noConsentRemoteProviderOrRestoreProofNeverEligible() {
        val reasons = blocked(conditions=Conditions(false,false,false,false,false,false,false,false))
        assertEquals(Block.entries.toSet() - setOf(Block.EMPTY,Block.GENERATION_MISMATCH,Block.INVENTORY_MISMATCH), reasons)
    }
}
