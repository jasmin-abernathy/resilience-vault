package org.lepotager.resiliencevault.export

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.lepotager.resiliencevault.connectors.simplex.openCheckedSimplexZip
import org.lepotager.resiliencevault.settings.VaultSettingsSnapshot
import org.lepotager.resiliencevault.storage.PersistedDocumentAccess
import org.lepotager.resiliencevault.storage.PersistedTreeAccess

/** Strict scanner: a failed/null/partially loaded provider query is NOT an empty directory. */
internal class SafExportSources(private val resolver: ContentResolver) {
    private data class DocumentMetadata(val id: String, val name: String, val mime: String,
                                        val size: Long?, val modified: Long?)
    private val projection = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
    )

    fun entries(snapshot: VaultSettingsSnapshot, includeSimplex: Boolean = true): Sequence<SelectedExportEntry> = sequence {
        snapshot.signalTreeUri?.let { yieldAll(tree(ExportSource.SIGNAL, it)) }
        snapshot.genericTreeUri?.let { yieldAll(tree(ExportSource.GENERIC, it)) }
        snapshot.individualDocumentUris.sortedBy(Uri::toString).forEach { uri ->
            check(PersistedDocumentAccess.hasReadAccess(resolver, uri))
            val info = metadata(uri)
            require(info.mime != Document.MIME_TYPE_DIR)
            yield(entry(ExportSource.INDIVIDUAL, segment(info.name), uri, info))
        }
        if (includeSimplex) snapshot.simplexExportUri?.let { uri ->
            check(PersistedDocumentAccess.hasReadAccess(resolver, uri))
            val info = metadata(uri)
            require(info.mime != Document.MIME_TYPE_DIR && info.name.endsWith(".zip", ignoreCase = true))
            yield(SelectedExportEntry(ExportSource.SIMPLEX, segment(info.name), info.size,
                { openCheckedSimplexZip(info.name, info.size, checkNotNull(resolver.openInputStream(uri))) },
                { PersistedDocumentAccess.hasReadAccess(resolver, uri) && metadata(uri) == info }))
        }
    }

    private fun tree(source: ExportSource, uri: Uri): Sequence<SelectedExportEntry> = sequence {
        check(PersistedTreeAccess.hasReadAccess(resolver, uri))
        val rootId = DocumentsContract.getTreeDocumentId(uri)
        val pending = ArrayDeque<Pair<String, String>>()
        val seen = mutableSetOf(rootId)
        pending.add(rootId to "")
        while (pending.isNotEmpty()) {
            val (id, prefix) = pending.removeLast()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(uri, id)
            // Read bounded metadata before yielding; do not hold provider cursors across export I/O.
            val children = query(childrenUri)
            for (child in children) {
                check(seen.size < SelectedExportArchive.MAX_ENTRIES && seen.add(child.id)) {
                    "Tree cycle, alias or size limit"
                }
                val name = segment(child.name)
                val path = if (prefix.isEmpty()) name else "$prefix/$name"
                require(path.length <= 1024)
                if (child.mime == Document.MIME_TYPE_DIR) pending.add(child.id to path)
                else yield(entry(source, path,
                    DocumentsContract.buildDocumentUriUsingTree(uri, child.id), child))
            }
        }
        check(PersistedTreeAccess.hasReadAccess(resolver, uri))
    }

    private fun entry(source: ExportSource, path: String, uri: Uri, info: DocumentMetadata) =
        SelectedExportEntry(source, path, info.size,
            { checkNotNull(resolver.openInputStream(uri)) { "Selected document unavailable" } },
            { metadata(uri) == info })

    private fun metadata(uri: Uri): DocumentMetadata = query(uri).single()

    private fun query(uri: Uri): List<DocumentMetadata> {
        val result = mutableListOf<DocumentMetadata>()
        checkNotNull(resolver.query(uri, projection, null, null, null)) { "Provider query failed" }.use { cursor ->
            check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)) { "Provider still loading" }
            val id = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val name = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val mime = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val size = cursor.getColumnIndexOrThrow(Document.COLUMN_SIZE)
            val modified = cursor.getColumnIndexOrThrow(Document.COLUMN_LAST_MODIFIED)
            while (cursor.moveToNext()) {
                check(result.size < SelectedExportArchive.MAX_ENTRIES)
                result.add(DocumentMetadata(
                    checkNotNull(cursor.getString(id)), checkNotNull(cursor.getString(name)),
                    checkNotNull(cursor.getString(mime)),
                    if (cursor.isNull(size)) null else cursor.getLong(size).also { require(it >= 0) },
                    if (cursor.isNull(modified)) null else cursor.getLong(modified),
                ))
            }
            check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false))
        }
        return result
    }

    private fun segment(name: String): String {
        require(name.isNotEmpty() && name != "." && name != ".." &&
            '/' !in name && '\\' !in name && ':' !in name && name.none { it.isISOControl() })
        return name
    }
}
