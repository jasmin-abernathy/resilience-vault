package org.lepotager.resiliencevault.export

import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.lepotager.resiliencevault.crypto.TinkVaultSession

class SelectedExportArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    private fun entry(name: String = "file.txt", content: String = "test", source: ExportSource = ExportSource.GENERIC,
                      unchanged: Boolean = true) =
        SelectedExportEntry(source, name, content.toByteArray().size.toLong(),
            { content.byteInputStream() }, { unchanged })

    private suspend fun expectFailure(block: suspend () -> Unit) {
        val failed = try { block(); false } catch (_: Exception) { true }
        assertTrue("Expected export rejection", failed)
    }

    @Test fun zipContainsSelectedSourcesAndNames() = runTest {
        val output = ByteArrayOutputStream()
        val result = SelectedExportArchive.write(sequenceOf(
            entry("a.txt", "one", ExportSource.SIGNAL), entry("a.txt", "two", ExportSource.GENERIC)
        ), output)
        assertEquals(ExportArchiveSummary(2, 6), result)
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use {
            assertEquals("signal/a.txt", it.nextEntry.name)
            assertEquals("one", it.readBytes().decodeToString())
            assertEquals("documents/a.txt", it.nextEntry.name)
            assertEquals("two", it.readBytes().decodeToString())
            assertNull(it.nextEntry)
        }
    }

    @Test fun rejectsUnsafeDuplicateEmptyAndChangedSources() = runTest {
        listOf("../escape", "/absolute", "a/../b", "a\\b", "x//y", "c:foo").forEach { name ->
            expectFailure { SelectedExportArchive.write(sequenceOf(entry(name)), ByteArrayOutputStream()) }
        }
        expectFailure { SelectedExportArchive.write(sequenceOf(entry(), entry()), ByteArrayOutputStream()) }
        expectFailure { SelectedExportArchive.write(emptySequence(), ByteArrayOutputStream()) }
        expectFailure { SelectedExportArchive.write(sequenceOf(entry(unchanged = false)), ByteArrayOutputStream()) }
        expectFailure { SelectedExportArchive.write(sequenceOf(entry()), ByteArrayOutputStream(), 2) }
    }

    @Test fun readFailureDoesNotPublishAndKeepsPreviousCommit() = runTest {
        TinkVaultSession.create("a".repeat(64), "b".repeat(64), 1).use { session ->
            val dir = temp.newFolder("export")
            val store = EncryptedExportStore(dir) {}
            val first = store.create(session, sequenceOf(entry()))
            val original = File(dir, "${first.binding.objectIdHex}.rv")
            val oldBytes = original.readBytes()
            val broken = SelectedExportEntry(ExportSource.GENERIC, "broken", null,
                { object : InputStream() { override fun read(): Int = throw IOException("test") } },
                { true })
            expectFailure { store.create(session, sequenceOf(broken)) }
            assertArrayEquals(oldBytes, original.readBytes())
            assertEquals(listOf(original.name), dir.list()!!.toList())
            val abandoned = File(dir, "c".repeat(64) + ".pending").apply { writeText("ciphertext fixture") }
            store.create(session, sequenceOf(entry("new.txt")))
            assertFalse(abandoned.exists())
            assertTrue(original.exists())
            assertEquals(2, dir.list()!!.size)
        }
    }

    @Test fun streamedObjectAuthenticatesAndRejectsTamper() = runTest {
        TinkVaultSession.create("a".repeat(64), "b".repeat(64), 1).use { session ->
            val dir = temp.newFolder("verify")
            val store = EncryptedExportStore(dir) {}
            val receipt = store.create(session, sequenceOf(entry(content = "sensitive fixture")))
            val file = File(dir, "${receipt.binding.objectIdHex}.rv")
            val bytes = file.readBytes()
            assertFalse(bytes.decodeToString().contains("sensitive fixture"))
            val plaintext = session.decryptObject(receipt.binding, bytes)
            ZipInputStream(plaintext.inputStream()).use {
                assertEquals("documents/file.txt", it.nextEntry.name)
                assertEquals("sensitive fixture", it.readBytes().decodeToString())
            }
            plaintext.fill(0)
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            expectFailure { session.verifyStreamingObject(receipt.binding, bytes.inputStream(), 100_000) }
        }
    }

    @Test fun localPurgeDoesNotTouchExternalOrUnknownContent() {
        val dir = temp.newFolder("purge")
        val external = temp.newFile("recovery.rv").apply { writeText("external") }
        val own = File(dir, "a".repeat(64) + ".rv").apply { writeText("ciphertext") }
        val unknown = File(dir, "unexpected").apply { writeText("unknown") }
        assertTrue(runCatching { SelectedExportFiles.purge(dir) {} }.isFailure)
        assertTrue(own.exists())
        assertTrue(unknown.delete())
        SelectedExportFiles.purge(dir) {}
        SelectedExportFiles.purge(dir) {}
        assertFalse(own.exists())
        assertEquals("external", external.readText())
    }
}
