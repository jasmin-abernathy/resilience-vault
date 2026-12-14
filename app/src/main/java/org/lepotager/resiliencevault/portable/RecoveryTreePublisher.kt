package org.lepotager.resiliencevault.portable

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Explicit recovery export to a chosen folder. No overwrite; final directory name is published
 * only after each file has been read back. Provider atomicity/replication is not asserted.
 * On failure a uniquely named pending folder may remain and needs explicit user cleanup.
 */
internal class RecoveryTreePublisher(private val context: Context, private val tree: Uri) {
    private val resolver = context.contentResolver
    private val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    suspend fun publish(restored: File, snapshotId: String) {
        snapshotId.idBytes()
        require(restored.isDirectory && !Files.isSymbolicLink(restored.toPath()))
        val finalName = "rv-recovered-$snapshotId"
        val pendingName = "$finalName.pending"
        check(children(root).values.none { it == finalName || it == pendingName })
        val stage = create(root, pendingName, Document.MIME_TYPE_DIR)
        var count = 0
        var total = 0L
        try {
            for (file in restored.walkTopDown()) {
                currentCoroutineContext().ensureActive()
                if (file == restored) continue
                check(!Files.isSymbolicLink(file.toPath()))
                val path = file.relativeTo(restored).invariantSeparatorsPath
                require(path.length <= 1100)
                val segments = path.split('/')
                var destination = stage
                for (part in segments.dropLast(1)) {
                    val existing = children(destination).filterValues { it == part }
                    check(existing.size <= 1)
                    destination = if (existing.isEmpty()) create(destination, part, Document.MIME_TYPE_DIR)
                    else DocumentsContract.buildDocumentUriUsingTree(tree, existing.keys.single())
                }
                if (file.isDirectory) {
                    check(children(destination).values.none { it == file.name })
                    create(destination, file.name, Document.MIME_TYPE_DIR)
                } else {
                    check(file.isFile && ++count <= org.lepotager.resiliencevault.export.SelectedExportArchive.MAX_ENTRIES)
                    check(file.length() <= org.lepotager.resiliencevault.export.SelectedExportArchive.MAX_SOURCE_BYTES - total)
                    val document = create(destination, file.name, "application/octet-stream")
                    val written = checkNotNull(resolver.openOutputStream(document, "w")).use { output ->
                        file.inputStream().use { digest(it, output, file.length()) }
                    }
                    total += written.bytes
                    check(checkNotNull(resolver.openInputStream(document)).use { digest(it, null, written.bytes) } == written)
                }
            }
            check(count > 0)
            currentCoroutineContext().ensureActive()
            check(children(root).values.none { it == finalName })
            val renamed = checkNotNull(DocumentsContract.renameDocument(resolver, stage, finalName))
            check(renamed.authority == tree.authority)
            val after = children(root)
            check(after[DocumentsContract.getDocumentId(renamed)] == finalName &&
                after.values.none { it == pendingName })
        } catch (error: Exception) {
            // No DELETE of user-owned content, even when incomplete.
            throw error
        }
    }

    private fun create(parent: Uri, name: String, mime: String): Uri {
        require(name.isNotEmpty() && name != "." && name != ".." && '/' !in name &&
            '\\' !in name && ':' !in name && name.none { it.isISOControl() })
        val before = children(parent)
        check(before.values.none { it == name })
        val created = checkNotNull(DocumentsContract.createDocument(resolver, parent, mime, name))
        check(created.authority == tree.authority)
        val id = DocumentsContract.getDocumentId(created)
        val after = children(parent)
        check(id !in before && after[id] == name && after.count { it.value == name } == 1)
        return created
    }

    private fun children(parent: Uri): Map<String, String> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val result = linkedMapOf<String, String>()
        checkNotNull(resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME),
            null, null, null)).use {
            check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false))
            val id = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val name = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            while (it.moveToNext()) {
                check(result.size < 20_000)
                val key = checkNotNull(it.getString(id))
                check(key !in result)
                result[key] = checkNotNull(it.getString(name))
            }
            check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false))
        }
        return result
    }

    private suspend fun digest(input: InputStream, output: OutputStream?, expected: Long): CiphertextDigest {
        val hash = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(64 * 1024)
        var count = 0L
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(bytes)
                if (n < 0) break
                require(n > 0 && n.toLong() <= expected - count)
                output?.write(bytes, 0, n)
                hash.update(bytes, 0, n)
                count += n
            }
            require(count == expected)
            return CiphertextDigest(count, hash.digest().hex())
        } finally { bytes.fill(0) }
    }
}
