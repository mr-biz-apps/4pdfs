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

        /** How much of a document is read at a time when it is compared with the bytes in hand. */
        private const val COMPARE_CHUNK = 64 * 1024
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
            resolver.openInputStream(docUri(child.id))?.use { whole(it) }
        } catch (e: Exception) {
            Log.w(TAG, "read $path failed", e)
            null
        }
    }

    /**
     * Everything left in [input], **in one array of the document's own size** when the
     * stream says how much there is to come, which a document that is a file does.
     * `readBytes()` fills a buffer and then copies it out, so it needs the document twice
     * over at its peak, and a PDF of more than about half the heap could not be read at all.
     *
     * What the stream says is not trusted: a document that turns out longer is read to its
     * real end, one that turns out shorter is cut to what arrived, and a stream that says
     * nothing is read the ordinary way.
     */
    private fun whole(input: java.io.InputStream): ByteArray {
        val promised = try {
            input.available()
        } catch (e: java.io.IOException) {
            0
        }
        if (promised <= 0) return input.readBytes()
        var bytes = ByteArray(promised)
        var have = 0
        while (true) {
            if (have == bytes.size) {
                val next = input.read()
                if (next < 0) return bytes // exactly what was promised
                // Longer than promised: make room and carry on.
                val room = maxOf(bytes.size / 2, DEFAULT_BUFFER_SIZE).coerceAtMost(Int.MAX_VALUE - 8 - bytes.size)
                if (room <= 0) throw java.io.IOException("document too large to read whole")
                bytes = bytes.copyOf(bytes.size + room)
                bytes[have++] = next.toByte()
                continue
            }
            val n = input.read(bytes, have, bytes.size - have)
            if (n < 0) return bytes.copyOf(have) // shorter than promised
            have += n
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

    /** Write [data] into [target], truncating it at open. */
    private fun fill(target: Uri, data: ByteArray): Boolean {
        resolver.openOutputStream(target, "wt")?.use { it.write(data) } ?: return false
        return true
    }

    /** The flags the provider reports for one document, or null when it will not say. */
    private fun flags(id: String): Int? = try {
        resolver.query(docUri(id), arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null
        }
    } catch (e: Exception) {
        Log.w(TAG, "the flags of $id could not be read", e)
        null
    }

    /** Whether the provider says it offers every bit of [wanted] on [id]. Unreadable is no. */
    private fun offers(id: String, wanted: Int): Boolean = flags(id)?.let { it and wanted == wanted } ?: false

    /**
     * Whether the document at [uri] holds exactly [data]: the same bytes and the same number
     * of them. It is compared as it is read, a chunk at a time, and stops at the first
     * difference, so nothing the size of the document is allocated: reading it whole to
     * compare it needed a second copy of a PDF that may already fill most of the heap.
     * Null stream is no. Throws what the provider throws.
     */
    private fun sameBytes(uri: Uri, data: ByteArray): Boolean {
        val input = resolver.openInputStream(uri) ?: return false
        input.use {
            val chunk = ByteArray(COMPARE_CHUNK)
            var at = 0
            while (true) {
                val n = it.read(chunk)
                if (n < 0) return at == data.size
                if (n > data.size - at) return false // longer than the bytes in hand
                for (i in 0 until n) if (chunk[i] != data[at + i]) return false
                at += n
            }
        }
    }

    /** Whether [child] holds exactly [data]. Unreadable is no. */
    private fun holds(child: Child, data: ByteArray): Boolean = try {
        sameBytes(docUri(child.id), data)
    } catch (e: Exception) {
        false
    }

    /** Whether [child] can be opened and read at all. */
    private fun readable(child: Child): Boolean = try {
        resolver.openInputStream(docUri(child.id))?.use { it.read(); true } ?: false
    } catch (e: Exception) {
        false
    }

    /**
     * Whether [candidate] is a name a provider could have given the temporary document asked
     * for as `<name>.tmp`. A provider may add its own ending: `externalstorage.documents` was
     * measured to turn `x.pdf.tmp`, asked for as a PDF, into `x.pdf.tmp.pdf`, and it numbers a
     * second one `x.pdf.tmp (1).pdf`. So: the name, an optional ` (n)`, an optional extension.
     */
    private fun isTemporaryFor(name: String, candidate: String): Boolean =
        Regex(Regex.escape("$name.tmp") + """( \(\d+\))?(\.[A-Za-z0-9]{1,8})?""").matches(candidate)

    /**
     * Replace the document [existing], named [name], with [data].
     *
     * **Two routes, chosen by what the provider says it can do.**
     *
     * *The safe route*: write a temporary document beside the old one, read it back, delete
     * the old one, rename the temporary one into its place — the shape `FileStore` uses. It
     * needs a folder that can create, an old document that can be deleted, and a temporary
     * document that can be renamed, and it is taken only when the provider's flags say all
     * three. It is not atomic: `DocumentsContract` has no atomic rename, so between the delete
     * and the rename no document has the target name, and a process killed there leaves the
     * complete, verified data under the temporary name. That is still much better than
     * truncating, because the window is two provider calls wide rather than the whole write.
     *
     * *The fallback*: [overwriteInPlace], the write every version up to 0.3.5 made. It is taken
     * **deliberately** wherever the safe route is not offered — a flag missing, or the flags
     * unreadable — because on such a provider the safe route would delete the old document and
     * then find it cannot rename the new one. What the fallback costs is what it always cost:
     * the old bytes are gone the moment the stream opens, so a write that dies part way leaves
     * a broken file under the right name. Worse than the safe route, far better than a scan
     * that vanishes, and nothing these users did not already have.
     *
     * **The one rule that keeps a file from being lost.** Three rounds of review found three
     * ways for this function to delete the wrong document, each time because a cleanup worked
     * out what had happened from how control reached it (which `return`, which `catch`,
     * whether an id had changed). So nothing here is inferred. A document is deleted in
     * exactly four places, each after a positive check:
     *
     *  - **D1** the old document, once, after the new bytes are in the temporary document and
     *    have been read back equal;
     *  - **D2** the temporary document while staging — before D1 is ever attempted, in a
     *    branch that returns without attempting it, so the old document is certainly intact;
     *  - **D3** a surplus temporary document, only by [discardSurplus]: only when a
     *    *different* document (another id, and the surplus one not itself carrying the target
     *    name) stands at the target name and is known to be good — it is ours, or it holds
     *    the new bytes, or it is the old one and can be read;
     *  - **D4** a document [rewrite] created itself a moment earlier and could not fill.
     *
     * After D1 the outcome is read from the folder by [settle], whatever `deleteDocument` and
     * `renameDocument` returned or threw: a rename may throw after renaming, return null after
     * renaming, keep the document's id or change it, and none of that is assumed.
     *
     * **Every way out, and what the folder holds afterwards** (OLD = the old document under
     * the target name; NEW = the new bytes under the target name; TMP = the temporary
     * document, complete unless said otherwise):
     *
     * ```
     * route
     *  R1  a flag is missing or unreadable -> overwriteInPlace
     *        F1 the stream will not open (null or a throw)    OLD
     *        F2 the write dies part way                       a broken file under the name
     *                                                         (the 0.3.5 cost, see above)
     *        F3 the write completes                           NEW
     * staging (the old document is not touched)
     *  S1  createDocument returns null or throws              OLD
     *  S2  the "temporary" is the old document itself         OLD (nothing deleted)
     *  S3  the temporary cannot be renamed -> D2, then R1     OLD, then F1-F3
     *  S4  fill returns false or throws -> D2                 OLD
     *  S5  the read-back fails, differs or throws -> D2       OLD
     *      (an Error in S4 or S5 -> D2, then it is rethrown)  OLD
     *      (if D2 itself fails in S3-S5)                      OLD + a stray TMP, swept on the
     *                                                         next success
     * commit (D1 is attempted; from here only settle decides)
     *  C1  the folder cannot be listed                        nothing more is touched: NEW,
     *                                                         or OLD + TMP, or TMP alone
     *  C2  our document is at the target name: the rename     NEW
     *      returned it, or it still has the temporary's id,
     *      or what is there holds the new bytes -> D3 on
     *      any other temporary of this name
     *  C3  another document is at the target name (the old    OLD, and TMP too if the old
     *      one: D1 failed or threw) -> D3 if it can be read   one cannot be read
     *  C4  nothing is at the target name -> rewrite:
     *        W1 createDocument fails                          TMP
     *        W2 the new document is misnamed, cannot be       TMP
     *           filled or reads back wrong -> D4              (if D4 fails: TMP + a broken or
     *                                                         misnamed file)
     *        W3 the new document is good -> D3                NEW
     *  --  the process is killed between D1 and the rename    TMP
     * ```
     *
     * **"Nothing" is not on the list, and cannot be**: after D1 the temporary document is
     * deleted only by D3, D3 requires a different good document at the target name, and D4
     * never touches the temporary one. The states that leave the target name empty (C1, W1,
     * W2, the kill) all keep the complete data under the temporary name. This rests on one
     * assumption, stated because it is the edge of what can be defended: that a listing and a
     * read tell the truth at the moment they are made, and that two ids are two documents.
     *
     * **Known, and deliberately not repaired: a scan can be left out of the library with its
     * data safe.** In C1, W1, W2 and the kill, nothing has the target name and the complete
     * bytes sit under the temporary one. `Library.open` shows a scan only when both
     * `<id>.json` and `<id>.pdf` exist, so until that file is renamed by hand the scan is not
     * listed. That is the whole cost: nothing is lost, and it takes a provider failing twice
     * in a row or a kill inside a window two calls wide. **No recovery is attempted, here or
     * when the library opens, and that is a decision, not an oversight.** Recovering would
     * mean renaming `*.tmp*` files found in a folder the user chose and shares with their own
     * documents, on the strength of a name. Whether 4PDFs may touch files it did not create
     * is a product decision, and it has not been taken. Do not add a sweep without it.
     */
    private fun replace(parentId: String, existing: Child, name: String, data: ByteArray): Boolean {
        val dirCreate = DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
        val docDelete = DocumentsContract.Document.FLAG_SUPPORTS_DELETE
        val docRename = DocumentsContract.Document.FLAG_SUPPORTS_RENAME

        // ---- the route ----
        if (!offers(parentId, dirCreate) || !offers(existing.id, docDelete or docRename)) {
            return overwriteInPlace(existing, name, data)                              // R1
        }

        // ---- staging: the old document is not touched ----
        val tmpUri = try {
            DocumentsContract.createDocument(resolver, docUri(parentId), mimeFor(name), "$name.tmp")
        } catch (e: Exception) {
            Log.w(TAG, "write $name: no temporary document", e)
            null
        } ?: return false                                                              // S1
        val tmpId = DocumentsContract.getDocumentId(tmpUri)
        if (tmpId == existing.id) {
            Log.e(TAG, "write $name: the provider handed back the old document as the temporary one")
            return false                                                               // S2
        }
        if (!offers(tmpId, docRename)) {
            dropUnusedTemporary(tmpUri, name)                                          // D2
            return overwriteInPlace(existing, name, data)                              // S3
        }
        val staged = try {
            fill(tmpUri, data) && sameBytes(tmpUri, data)
        } catch (e: Throwable) {
            // `Throwable`, so that an `Error` (out of memory, above all) does not step past D2
            // and leave the whole new document in the folder under the temporary name. The
            // old document has not been touched. An `Error` is not this function's to
            // swallow: once the temporary is dropped it goes on up to whoever can say it.
            Log.w(TAG, "write $name: the temporary document could not be written", e)
            dropUnusedTemporary(tmpUri, name)                                          // D2
            if (e is Error) throw e
            return false                                                               // S4, S5
        }
        if (!staged) {
            dropUnusedTemporary(tmpUri, name)                                          // D2
            return false                                                               // S4, S5
        }

        // ---- commit: from the next call the old document may be gone ----
        var renamedId: String? = null
        try {
            if (DocumentsContract.deleteDocument(resolver, docUri(existing.id))) {     // D1
                renamedId = DocumentsContract.renameDocument(resolver, tmpUri, name)
                    ?.let { DocumentsContract.getDocumentId(it) }
            } else {
                Log.w(TAG, "write $name: the old document could not be deleted")
            }
        } catch (e: Exception) {
            // Not a verdict. Either call may have done its work before it threw; settle looks.
            Log.w(TAG, "write $name: the replacement threw; reading the folder to see how far it got", e)
        }
        return settle(parentId, name, data, tmpId, renamedId)
    }

    /**
     * The write every version up to 0.3.5 made: open the document itself `"wt"` and write.
     * See [replace] for when this is chosen and what it costs.
     */
    private fun overwriteInPlace(existing: Child, name: String, data: ByteArray): Boolean {
        Log.i(TAG, "write $name: the provider does not offer the safe replacement; writing in place")
        return fill(docUri(existing.id), data)
    }

    /** D2 of [replace]: a temporary document made a moment ago, never renamed, old one intact. */
    private fun dropUnusedTemporary(tmpUri: Uri, name: String) {
        try {
            DocumentsContract.deleteDocument(resolver, tmpUri)
        } catch (e: Exception) {
            Log.w(TAG, "write $name: the unused temporary document could not be removed", e)
        }
    }

    /**
     * D3 of [replace]: delete temporary documents of [name] that are surplus because [keep], a
     * good document, stands at the target name. A document is surplus only if it is listed, is
     * not a folder, is **a different document from [keep]** (another id) **and does not itself
     * carry the target name**, and is either one of [ids] or named like a temporary of [name].
     * The middle two conditions are the point: on a provider whose ids survive a rename, the
     * temporary document's id is the id of the document now standing at the target name.
     */
    private fun discardSurplus(listing: List<Child>, name: String, keep: Child, ids: Set<String?>) {
        for (child in listing) {
            if (child.isDir || child.id == keep.id || child.name == name) continue
            if (child.id !in ids && !isTemporaryFor(name, child.name)) continue
            try {
                DocumentsContract.deleteDocument(resolver, docUri(child.id))
            } catch (e: Exception) {
                Log.w(TAG, "write $name: the surplus ${child.name} could not be removed", e)
            }
        }
    }

    /**
     * After the old document's deletion has been attempted: read the folder and decide. See
     * [replace] for the list of outcomes (C1 to C4).
     */
    private fun settle(parentId: String, name: String, data: ByteArray, tmpId: String, renamedId: String?): Boolean {
        val now = children(parentId)
        if (now == null) {
            Log.e(TAG, "write $name: the folder cannot be listed; nothing more is touched")
            return false                                                               // C1
        }
        val atName = now.filter { it.name == name && !it.isDir }
        val ours = atName.firstOrNull { it.id == tmpId || it.id == renamedId }
            ?: atName.firstOrNull { holds(it, data) }
        if (ours != null) {
            discardSurplus(now, name, ours, setOf(tmpId, renamedId))                   // D3
            return true                                                                // C2
        }
        val standing = atName.firstOrNull()
        if (standing != null) {
            // Not ours and not the new bytes: the old document, still there.
            if (readable(standing)) discardSurplus(now, name, standing, setOf(tmpId, renamedId))  // D3
            return false                                                               // C3
        }
        return rewrite(parentId, name, data, now, tmpId, renamedId)                    // C4
    }

    /**
     * C4 of [replace]: the old document is gone and nothing took its name — the rename failed,
     * or produced another name — so the data sits in the temporary document, where
     * `Library.open` would not find the scan. The bytes are still in hand: write them into a
     * new document under the target name, and only once that reads back equal let the
     * temporary one go.
     */
    private fun rewrite(
        parentId: String, name: String, data: ByteArray, now: List<Child>, tmpId: String, renamedId: String?,
    ): Boolean {
        val carrier = now.firstOrNull { it.id == tmpId } ?: now.firstOrNull { it.id == renamedId }
        Log.e(TAG, "write $name: the rename did not take; the data is in ${carrier?.name}; writing it afresh")
        val made = try {
            DocumentsContract.createDocument(resolver, docUri(parentId), mimeFor(name), name)
        } catch (e: Exception) {
            Log.e(TAG, "write $name: could not be written afresh; the data stays in ${carrier?.name}", e)
            null
        } ?: return false                                                              // W1
        val madeId = DocumentsContract.getDocumentId(made)
        val after = children(parentId)
        val fresh = after?.firstOrNull { it.id == madeId }
        val good = fresh != null && fresh.name == name && try {
            fill(made, data) && holds(fresh, data)
        } catch (e: Exception) {
            false
        }
        if (after != null && fresh != null && good) {
            discardSurplus(after, name, fresh, setOf(tmpId, renamedId))                // D3
            return true                                                                // W3
        }
        Log.e(TAG, "write $name: could not be written afresh; the data stays in ${carrier?.name}")
        if (madeId != tmpId && madeId != renamedId) {
            try {
                DocumentsContract.deleteDocument(resolver, made)                       // D4
            } catch (e: Exception) {
                Log.w(TAG, "write $name: the unfinished new document could not be removed", e)
            }
        }
        return false                                                                   // W2
    }

    /**
     * Remove a file or a directory with its contents; absent is success.
     *
     * **A folder that cannot be listed is not an absent file.** A path is walked segment by
     * segment and false is returned when a listing fails: "cannot tell" must never be read
     * as "nothing to remove", or Discard would report success with every file still there.
     *
     * **A file takes its own temporaries with it.** A write that failed part way may have
     * left the document's whole content beside it under a temporary name ([replace]: a stray
     * TMP); when the document is removed those are removed too, or Discard would leave a
     * complete copy of a scan the user had just been told was deleted. Only documents that
     * [isTemporaryFor] recognises as temporaries **of this document's own name**, in its own
     * folder, and only when the document itself is there and is a file. This is not a sweep
     * of the folder for things that look like ours: the name comes from the one document
     * being removed. They go **first**, and if one cannot be removed the document is left
     * and the answer is false, so that a scan whose removal failed is still whole, still
     * listed, and can be discarded again.
     */
    fun remove(path: String): Boolean {
        return try {
            var parent = rootId()
            var found: Child? = null
            var beside: List<Child> = emptyList()
            for (segment in segments(path)) {
                val listed = children(parent) ?: return false    // cannot tell: not removed
                found = listed.firstOrNull { it.name == segment } ?: return true    // absent
                beside = listed
                parent = found.id
            }
            val target = found ?: return false    // an empty path names nothing to remove
            if (!target.isDir) {
                for (other in beside) {
                    if (other.isDir || other.id == target.id || !isTemporaryFor(target.name, other.name)) continue
                    if (!DocumentsContract.deleteDocument(resolver, docUri(other.id))) return false
                }
            }
            DocumentsContract.deleteDocument(resolver, docUri(target.id))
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
