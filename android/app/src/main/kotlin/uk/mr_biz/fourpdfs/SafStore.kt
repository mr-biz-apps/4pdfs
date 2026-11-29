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
            if (existing == null || existing.isDir) {
                // Nothing of this name to lose, so write straight into a new document.
                val made = DocumentsContract.createDocument(resolver, docUri(parentId), mimeFor(name), name)
                    ?: return false
                return fill(made, data)
            }
            return replace(parentId, existing, name, data)
        } catch (e: Exception) {
            Log.w(TAG, "write $path failed", e)
            return false
        }
    }

    /** Write [data] into [target], truncating it. Only ever called on a document we may lose. */
    private fun fill(target: Uri, data: ByteArray): Boolean {
        resolver.openOutputStream(target, "wt")?.use { it.write(data) } ?: return false
        return true
    }

    /**
     * Replace the document [existing] with [data], the shape `FileStore` already uses: write a
     * temporary document beside it, read it back, and only then put it in the target's place.
     *
     * This used to be one `openOutputStream(target, "wt")`. `"wt"` truncates at open, so every
     * overwrite — and `Library.replacePdf` overwrites a scan's PDF in place — began by throwing
     * the old PDF away. A write that then failed part way through (the volume full, the card
     * pulled, access revoked, the process killed) left the user with neither copy.
     *
     * **The replacement is not atomic.** `DocumentsContract` has no atomic rename, so there is a
     * window between deleting the old document and renaming the temporary one into its place,
     * and a process killed inside that window leaves the data under `<name>.tmp` and no
     * `<name>`. That is still much better than truncating: the window is two provider calls
     * wide rather than the whole write, the bytes are complete and verified before anything is
     * deleted, and what survives is a readable file under a neighbouring name rather than a
     * half-written one under the right name.
     */
    private fun replace(parentId: String, existing: Child, name: String, data: ByteArray): Boolean {
        val tmpName = "$name.tmp"
        // A temporary document from an earlier attempt would make createDocument pick another
        // name ("x.pdf (1).tmp"), so clear it first.
        children(parentId)?.firstOrNull { it.name == tmpName }?.let {
            DocumentsContract.deleteDocument(resolver, docUri(it.id))
        }
        val tmpUri = DocumentsContract.createDocument(resolver, docUri(parentId), mimeFor(name), tmpName)
            ?: return false
        val tmpId = DocumentsContract.getDocumentId(tmpUri)
        // The provider decides the display name it actually gave us, so ask rather than assume.
        val tmpActual = children(parentId)?.firstOrNull { it.id == tmpId }?.name ?: tmpName
        // Set only where the replacement is known to have finished. The cleanup below must not
        // work this out for itself: see the note there.
        var replaced = false
        try {
            if (!fill(tmpUri, data)) return false
            val back = resolver.openInputStream(tmpUri)?.use { it.readBytes() } ?: return false
            if (!back.contentEquals(data)) {
                Log.w(TAG, "write $name: the copy read back does not match")
                return false
            }
            if (!DocumentsContract.deleteDocument(resolver, docUri(existing.id))) {
                Log.w(TAG, "write $name: the old document could not be deleted")
                return false
            }
            // From here the old document is gone and the data lives only in the temporary one.
            val renamed = DocumentsContract.renameDocument(resolver, tmpUri, name)
            if (renamed == null) {
                Log.e(TAG, "write $name: renameDocument failed; the data is in $tmpActual")
                return false
            }
            val finalName = children(parentId)?.firstOrNull {
                it.id == DocumentsContract.getDocumentId(renamed)
            }?.name
            if (finalName != null && finalName != name) {
                Log.e(TAG, "write $name: renameDocument produced $finalName")
                return false
            }
            replaced = true
            return true
        } catch (e: Exception) {
            Log.w(TAG, "write $name failed", e)
            return false
        } finally {
            // Tidy a temporary document still sitting there because something above failed
            // before the rename. If the rename is what failed, the temporary document is the
            // only copy of the data, so it is deliberately left alone.
            //
            // **This must not try to work out whether the rename happened.** It asked that
            // question once by looking for a document that still carried the temporary one's
            // id, which is only a proxy for "the temporary document is still a file of its
            // own" if a rename always changes the id — and `renameDocument` promises no such
            // thing: it is documented as returning the existing or the new document. On
            // `externalstorage.documents` the id is the path, so it does change and the proxy
            // held; on a provider with an opaque id that survives a rename it would have found
            // the document just written, under the name just asked for, and deleted it. Every
            // overwrite comes through here, sidecars included, so that would have lost scans
            // from a picked folder on ordinary actions like renaming one.
            if (!replaced) {
                val leftover = children(parentId)?.firstOrNull { it.id == tmpId }
                if (leftover != null && children(parentId)?.any { it.name == name } == true) {
                    runCatching { DocumentsContract.deleteDocument(resolver, docUri(tmpId)) }
                }
            }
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
