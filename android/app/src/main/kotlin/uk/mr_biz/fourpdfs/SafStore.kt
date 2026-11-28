package uk.mr_biz.fourpdfs

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

/**
 * File operations on a folder the user picked with ACTION_OPEN_DOCUMENT_TREE, for the Rust
 * side's `Store` trait. Paths are relative to the tree, `/`-separated, at most two segments.
 *
 * Everything goes through [DocumentsContract] queries rather than DocumentFile, which issues
 * one query per file for every attribute and makes listing a large folder slow.
 */
class SafStore(private val resolver: ContentResolver, private val tree: Uri) {

    companion object {
        private const val TAG = "SafStore"
        private val COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )

        fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "json" -> "application/json"
            "pdf" -> "application/pdf"
            else -> "application/octet-stream"
        }
    }

    private class Child(val id: String, val name: String, val isDir: Boolean)

    private fun rootId(): String = DocumentsContract.getTreeDocumentId(tree)

    private fun docUri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun children(parentId: String): List<Child>? {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val out = ArrayList<Child>()
        try {
            resolver.query(uri, COLUMNS, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val mime = c.getString(2) ?: ""
                    out.add(Child(c.getString(0), c.getString(1) ?: "", mime == DocumentsContract.Document.MIME_TYPE_DIR))
                }
            } ?: return null
        } catch (e: Exception) {
            Log.w(TAG, "list $parentId failed", e)
            return null
        }
        return out
    }

    private fun segments(path: String): List<String> =
        path.split('/').filter { it.isNotEmpty() }.also { parts ->
            require(parts.none { it == "." || it == ".." }) { "bad path $path" }
        }

    /** The document id at [path], or null when any segment is missing. */
    private fun find(path: String): Child? {
        var parent = rootId()
        var found: Child? = null
        for (segment in segments(path)) {
            found = children(parent)?.firstOrNull { it.name == segment } ?: return null
            parent = found.id
        }
        return found
    }

    /** Names in the root, directories suffixed with `/`; null when the tree cannot be read. */
    fun list(): Array<String>? =
        children(rootId())?.map { if (it.isDir) "${it.name}/" else it.name }?.toTypedArray()

    fun read(path: String): ByteArray? {
        val child = find(path) ?: return null
        return try {
            resolver.openInputStream(docUri(child.id))?.use { it.readBytes() }
        } catch (e: Exception) {
            Log.w(TAG, "read $path failed", e)
            null
        }
    }

    fun write(path: String, data: ByteArray): Boolean {
        val parts = segments(path)
        if (parts.isEmpty()) return false
        try {
            var parentId = rootId()
            for (dir in parts.dropLast(1)) {
                val existing = children(parentId)?.firstOrNull { it.name == dir }
                parentId = when {
                    existing == null -> {
                        val made = DocumentsContract.createDocument(
                            resolver, docUri(parentId), DocumentsContract.Document.MIME_TYPE_DIR, dir
                        ) ?: return false
                        DocumentsContract.getDocumentId(made)
                    }
                    existing.isDir -> existing.id
                    else -> return false
                }
            }
            val name = parts.last()
            val existing = children(parentId)?.firstOrNull { it.name == name }
            val target = if (existing != null && !existing.isDir) {
                docUri(existing.id)
            } else {
                DocumentsContract.createDocument(resolver, docUri(parentId), mimeFor(name), name)
                    ?: return false
            }
            resolver.openOutputStream(target, "wt")?.use { it.write(data) } ?: return false
            return true
        } catch (e: Exception) {
            Log.w(TAG, "write $path failed", e)
            return false
        }
    }

    /** Remove a file or a directory with its contents; absent is success. */
    fun remove(path: String): Boolean {
        val child = find(path) ?: return true
        return try {
            DocumentsContract.deleteDocument(resolver, docUri(child.id))
        } catch (e: Exception) {
            Log.w(TAG, "remove $path failed", e)
            false
        }
    }

    fun exists(path: String): Boolean = try {
        find(path) != null
    } catch (e: Exception) {
        false
    }
}
