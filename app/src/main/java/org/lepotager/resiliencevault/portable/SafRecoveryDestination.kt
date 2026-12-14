package org.lepotager.resiliencevault.portable

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/** User-chosen tree; scope differs from source providers in this first integration.
 * SAF is not a proof that cloud replication completed or that provider storage is off-device.
 */
internal class SafRecoveryDestination(private val context: Context, private val tree: Uri,
                                      sourceAuthorities: Set<String>) : NewRecoveryDestination {
    private val resolver get() = context.contentResolver
    private val authority = checkNotNull(tree.authority)
    private val rootId = DocumentsContract.getTreeDocumentId(tree)
    private val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)

    init {
        require(tree.scheme == "content" && authority !in sourceAuthorities)
        checkGrant()
    }

    private fun checkGrant() {
        check(resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission })
    }

    override fun createNew(name: String): NewRecoveryDestination.Document {
        checkGrant()
        require(name.matches(Regex("rv-[0-9a-f]{64}\\.rv[pr]")))
        val before = children()
        require(before.values.none { it == name })
        val uri = checkNotNull(DocumentsContract.createDocument(resolver, root, "application/octet-stream", name))
        require(uri.scheme == "content" && uri.authority == authority)
        val id = DocumentsContract.getDocumentId(uri)
        // Refuse a provider that renames or aliases a previously existing document.
        val after = children()
        check(id !in before && after[id] == name && after.count { it.value == name } == 1)
        return object : NewRecoveryDestination.Document {
            override fun write() = checkNotNull(resolver.openOutputStream(uri, "w"))
            override fun read() = checkNotNull(resolver.openInputStream(uri))
        }
    }

    /** A separately requested, read-only inventory of the chosen destination; no archive
     * content is opened by the reviewer and other filenames are not used.
     */
    fun inventoryForReview(): List<PortableInventoryDocument> {
        checkGrant()
        return children().map { (id, name) ->
            PortableInventoryDocument(name) {
                checkGrant()
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                check(uri.authority == authority && DocumentsContract.getDocumentId(uri) == id)
                checkNotNull(resolver.openInputStream(uri))
            }
        }
    }

    private fun children(): Map<String, String> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
        val result = linkedMapOf<String, String>()
        checkNotNull(resolver.query(query, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME),
            null, null, null)).use {
            check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false))
            val idIndex = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val nameIndex = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            while (it.moveToNext()) {
                check(result.size < 20_000)
                val id = checkNotNull(it.getString(idIndex))
                check(id !in result)
                result[id] = checkNotNull(it.getString(nameIndex))
            }
            check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false))
        }
        return result
    }
}
