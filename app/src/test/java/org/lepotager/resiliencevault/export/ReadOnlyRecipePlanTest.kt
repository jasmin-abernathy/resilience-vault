package org.lepotager.resiliencevault.export

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ReadOnlyRecipePlanTest {
    private fun entry(source: ExportSource, path: String, bytes: Long?) =
        SelectedExportEntry(source, path, bytes, { error("Recipe must not read file contents") },
            { error("Recipe must not read file contents") })

    @Test fun recursiveMetadataOnlyAndSeparateSources() = runBlocking {
        val plan = ReadOnlyRecipePlan.review(sequenceOf(
            entry(ExportSource.GENERIC, "alpha.txt", 5),
            entry(ExportSource.GENERIC, "nested/beta.txt", 7),
            entry(ExportSource.INDIVIDUAL, "gamma.txt", null),
            entry(ExportSource.SIGNAL, "backup", 11),
        ))
        assertEquals(ReadOnlyRecipePlan.Summary(4, 2, 1, 23, 1), plan)
    }

    @Test fun duplicateOrOversizedInventoryFailsClosed() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                ReadOnlyRecipePlan.review(sequenceOf(
                    entry(ExportSource.GENERIC, "same", 1),
                    entry(ExportSource.GENERIC, "same", 1)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                ReadOnlyRecipePlan.review(sequenceOf(
                    entry(ExportSource.GENERIC, "large", SelectedExportArchive.MAX_SOURCE_BYTES + 1)))
            }
        }
    }
}
