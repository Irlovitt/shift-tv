package com.irlovitt.shifttv

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract

/** Small helpers for drives granted through Android's folder picker. */
object Docs {
    data class Entry(val id: String, val name: String, val isDir: Boolean)

    fun children(context: Context, tree: Uri, parentId: String): List<Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val out = mutableListOf<Entry>()
        context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Entry(c.getString(0), c.getString(1) ?: continue, c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR)
            }
        }
        return out
    }

    /** The other files in the same folder as [doc], e.g. the .bin tracks next to a .cue. */
    fun siblings(context: Context, doc: Uri): List<Pair<String, Uri>> {
        val docId = DocumentsContract.getDocumentId(doc)
        val parentId = docId.substringBeforeLast('/', "").ifEmpty { return emptyList() }
        val tree = DocumentsContract.buildTreeDocumentUri(doc.authority, DocumentsContract.getTreeDocumentId(doc))
        return children(context, tree, parentId).filter { !it.isDir && it.id != docId }
            .map { it.name to DocumentsContract.buildDocumentUriUsingTree(tree, it.id) }
    }

    fun name(doc: Uri): String = DocumentsContract.getDocumentId(doc).substringAfterLast('/').substringAfterLast(':')
}
