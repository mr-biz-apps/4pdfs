package uk.mr_biz.fourpdfs

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream

/**
 * A documents provider for the instrumented tests of [SafStore] (P9): a real
 * [DocumentsProvider] over a directory, whose misbehaviour is switched on per test from the
 * companion object. `SafStore` reaches it through the same `DocumentsContract` calls and the
 * same `ContentResolver` methods it uses on a folder the user picked.
 *
 * **It is not declared in a manifest and no process but the test's ever sees it.** The tests
 * hand `SafStore` a resolver made by `ContentResolver.wrap(provider)`, which sends every call
 * straight to this object. A provider declared in the test APK's manifest would belong to the
 * test package — its own process and its own uid — so switches set from a test would not
 * reach it, and `SafStore`, running as the app, would need a grant to a provider that the
 * platform insists is guarded by `MANAGE_DOCUMENTS`. Wrapped, there is nothing exported,
 * nothing to grant, and the switches are the test's own statics.
 *
 * **What it does like a real provider**, because `SafStore` depends on each: document ids
 * that are opaque to the caller; names unique within a directory, a second document of a
 * name being numbered ` (1)`; `COLUMN_FLAGS` that say what it will in fact do; a rename that
 * may keep the id or change it; `"wt"` truncating at open; and every call going through
 * `DocumentsProvider`'s own tree checks ([isChildDocument]).
 *
 * **Where it differs from `externalstorage.documents`**, apart from the switches: there is no
 * binder between caller and provider, so an exception arrives as the object that was thrown
 * rather than rebuilt from a parcel, and a cursor is the provider's own rather than a copy.
 * `SafStore` catches `Exception` at every call and reads cursors by column index, so neither
 * can change a route.
 */
class FakeDocuments : DocumentsProvider() {

    companion object {
        const val AUTHORITY = "uk.mr_biz.fourpdfs.test.fakedocuments"
        const val ROOT_ID = "root"

        /** The tree `SafStore` is given: what the folder picker would have returned. */
        val treeUri: Uri get() = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_ID)

        // ---- the switches. Each is off, or unset, in a provider that behaves. ----

        /** False: no document offers `FLAG_SUPPORTS_RENAME`, and `renameDocument` throws. */
        @Volatile var renameSupported = true

        /**
         * True: documents created from now on do not offer rename, though older ones do. The
         * flag and the call agree. This is the way into route S3, which is decided by the
         * temporary document's own flags.
         */
        @Volatile var newDocumentsLackRename = false

        /** True: a rename keeps the document's id. False: the renamed document has a new one. */
        @Volatile var renameKeepsId = false

        /** True: `renameDocument` renames, then throws. */
        @Volatile var renameThrowsAfterRenaming = false

        /** True: the flag promises rename and `renameDocument` throws without renaming. */
        @Volatile var renameFailsDespiteFlag = false

        /**
         * True: `renameDocument` returns normally, having given the document a name that is
         * neither its old one nor the one asked for (as a provider does when it believes the
         * name is taken: `x.pdf` becomes `x (1).pdf`).
         */
        @Volatile var renameLosesName = false

        /**
         * True: a created document's name is finished the way `externalstorage.documents`
         * was measured to: when the name's extension is not the MIME type's, the type's
         * extension is added (`x.pdf.tmp` asked for as a PDF becomes `x.pdf.tmp.pdf`, and a
         * second one `x.pdf.tmp (1).pdf`). False: the name is kept as asked.
         */
        @Volatile var mangleCreatedName = false

        /** Set: a stream opened for writing accepts this many bytes and then fails. */
        @Volatile var writeFailsAfterBytes: Int? = null

        /** Set: [writeFailsAfterBytes] and [writeRefused] apply only to a document of this name. */
        @Volatile var writeFaultOnlyFor: String? = null

        /** True: a document cannot be opened for writing at all. */
        @Volatile var writeRefused = false

        /** Set: a document of this name cannot be opened for reading. */
        @Volatile var readRefusedFor: String? = null

        /**
         * Set, with [readTamperFor]: a document of that name reads back as what this makes of
         * its stored bytes, though the file itself is as written (a provider that stores
         * faithfully and serves badly, or the other way round: the caller cannot tell which).
         */
        @Volatile var readServes: ((ByteArray) -> ByteArray)? = null
        @Volatile var readTamperFor: String? = null

        /**
         * Set: a document is read through a pipe that holds this many of its bytes when it is
         * handed over, the rest following. The stream then says there is that much to come and
         * no more, as a provider that is not serving a plain file may. 0: it says nothing.
         */
        @Volatile var readThroughPipeHolding: Int? = null

        /** Set: opening a document of this name for reading throws an `Error`, not an exception. */
        @Volatile var errorOnReadFor: String? = null

        /** Set: opening a document of this name for writing throws an `Error`. */
        @Volatile var errorOnWriteFor: String? = null

        /** True: `deleteDocument` throws, having deleted nothing. */
        @Volatile var deleteRefused = false

        /** Set: `deleteDocument` throws for a document of this name only. */
        @Volatile var deleteRefusedFor: String? = null

        /** Set: `deleteDocument` works this many times, then throws. */
        @Volatile var deleteRefusedAfter: Int? = null

        /** True: `createDocument` throws, having created nothing. */
        @Volatile var createRefused = false

        /** Set: `createDocument` throws when asked for exactly this name. */
        @Volatile var createRefusedFor: String? = null

        /**
         * Set: a document asked for under exactly this name is created under a numbered one
         * instead (`x.pdf` comes back `x (1).pdf`), as when a provider believes the name taken.
         */
        @Volatile var createMisnamesFor: String? = null

        /** True: a folder's children cannot be listed. */
        @Volatile var queryThrows = false

        /** True: a folder's children cannot be listed once any delete has been attempted. */
        @Volatile var queryThrowsAfterDelete = false

        fun reset() {
            renameSupported = true
            newDocumentsLackRename = false
            renameKeepsId = false
            renameThrowsAfterRenaming = false
            renameFailsDespiteFlag = false
            renameLosesName = false
            mangleCreatedName = false
            writeFailsAfterBytes = null
            writeFaultOnlyFor = null
            writeRefused = false
            readRefusedFor = null
            readServes = null
            readTamperFor = null
            readThroughPipeHolding = null
            errorOnReadFor = null
            errorOnWriteFor = null
            deleteRefused = false
            deleteRefusedFor = null
            deleteRefusedAfter = null
            createRefused = false
            createRefusedFor = null
            createMisnamesFor = null
            queryThrows = false
            queryThrowsAfterDelete = false
        }

        /** A provider over [root], ready to be wrapped: `ContentResolver.wrap(attach(...))`. */
        fun attach(context: Context, root: File): FakeDocuments {
            val provider = FakeDocuments()
            provider.root = root
            // What the platform demands of any documents provider before it will attach it.
            val info = ProviderInfo().apply {
                authority = AUTHORITY
                exported = true
                grantUriPermissions = true
                readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
            }
            provider.attachInfo(Quiet(context), info)
            return provider
        }

        private val DEFAULT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )

        private val EXTENSION_OF = mapOf("application/pdf" to "pdf", "application/json" to "json", "image/jpeg" to "jpg")
    }

    /**
     * After a rename or a delete, `DocumentsProvider` revokes grants on the old address. This
     * authority is not registered with the system, so there is nothing to revoke.
     */
    private class Quiet(base: Context) : ContextWrapper(base) {
        override fun revokeUriPermission(uri: Uri?, modeFlags: Int) = Unit
        override fun revokeUriPermission(toPackage: String?, uri: Uri?, modeFlags: Int) = Unit
        override fun grantUriPermission(toPackage: String?, uri: Uri?, modeFlags: Int) = Unit
    }

    private lateinit var root: File
    private val lock = Any()
    private val files = HashMap<String, File>()
    private val withoutRename = HashSet<String>()
    private var nextId = 1

    /** How many calls of each kind the provider has received: tests assert on these. */
    val calls = HashMap<String, Int>()
    private fun count(what: String) = synchronized(lock) { calls[what] = (calls[what] ?: 0) + 1 }
    fun called(what: String): Int = synchronized(lock) { calls[what] ?: 0 }

    override fun onCreate(): Boolean = true

    // ---- ids ----

    private fun fileOf(id: String): File = synchronized(lock) {
        if (id == ROOT_ID) root else files[id] ?: throw FileNotFoundException("no document $id")
    }

    private fun idOf(file: File): String = synchronized(lock) {
        if (file == root) return ROOT_ID
        files.entries.firstOrNull { it.value == file }?.key ?: "doc-${nextId++}".also { files[it] = file }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = try { fileOf(parentDocumentId).canonicalFile } catch (e: FileNotFoundException) { return false }
        // A document that no longer exists is still addressed through the tree: let the call
        // itself say that it is gone, as a real provider's would.
        val child = try { fileOf(documentId).canonicalFile } catch (e: FileNotFoundException) { return true }
        return child.toPath().startsWith(parent.toPath())
    }

    // ---- queries ----

    private fun mimeOf(file: File): String = when {
        file.isDirectory -> Document.MIME_TYPE_DIR
        else -> SafStore.mimeFor(file.name)
    }

    private fun offersRename(id: String): Boolean = renameSupported && synchronized(lock) { id !in withoutRename }

    private fun row(cursor: MatrixCursor, id: String, file: File) {
        var flags = Document.FLAG_SUPPORTS_DELETE
        flags = flags or if (file.isDirectory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
        if (offersRename(id)) flags = flags or Document.FLAG_SUPPORTS_RENAME
        val row = cursor.newRow()
        row.add(Document.COLUMN_DOCUMENT_ID, id)
        row.add(Document.COLUMN_DISPLAY_NAME, if (file == root) "fake" else file.name)
        row.add(Document.COLUMN_MIME_TYPE, mimeOf(file))
        row.add(Document.COLUMN_FLAGS, flags)
        row.add(Document.COLUMN_SIZE, file.length())
        row.add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(arrayOf("root_id"))

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        count("queryDocument")
        val file = fileOf(documentId)
        if (!file.exists()) throw FileNotFoundException("no document $documentId")
        return MatrixCursor(projection ?: DEFAULT_COLUMNS).also { row(it, documentId, file) }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        count("queryChildDocuments")
        if (queryThrows) throw IllegalStateException("the folder cannot be listed (switch)")
        if (queryThrowsAfterDelete && called("deleteDocument") > 0) throw IllegalStateException("the folder cannot be listed any more (switch)")
        val parent = fileOf(parentDocumentId)
        val cursor = MatrixCursor(projection ?: DEFAULT_COLUMNS)
        for (file in parent.listFiles()?.sortedBy { it.name } ?: emptyList()) row(cursor, idOf(file), file)
        return cursor
    }

    // ---- changes ----

    /** The file a new document called [displayName] gets in [parent]: unique, and mangled if switched. */
    private fun fileFor(parent: File, mimeType: String, displayName: String): File {
        val dot = displayName.lastIndexOf('.')
        val extension = if (dot > 0) displayName.substring(dot + 1) else null
        val expected = EXTENSION_OF[mimeType]
        val extensionFits = mimeType == Document.MIME_TYPE_DIR || expected == null || expected.equals(extension, ignoreCase = true) ||
            (extension != null && SafStore.mimeFor("x.$extension") == mimeType)
        // The stem that gets numbered, and the ending that follows the number.
        val (stem, ending) = when {
            mimeType == Document.MIME_TYPE_DIR -> displayName to null
            extensionFits && extension != null && expected != null -> displayName.substring(0, dot) to extension
            mangleCreatedName && expected != null -> displayName to expected
            else -> displayName to null
        }
        fun named(n: Int): File {
            val numbered = if (n == 0) stem else "$stem ($n)"
            return File(parent, if (ending == null) numbered else "$numbered.$ending")
        }
        var n = 0
        while (named(n).exists()) n++
        return named(n)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        count("createDocument")
        if (createRefused || createRefusedFor == displayName) throw IllegalStateException("could not create $displayName (switch)")
        val parent = fileOf(parentDocumentId)
        val file = fileFor(parent, mimeType, if (createMisnamesFor == displayName) taken(parent, displayName) else displayName)
        val made = if (mimeType == Document.MIME_TYPE_DIR) file.mkdir() else file.createNewFile()
        if (!made) throw IllegalStateException("could not create ${file.name}")
        val id = idOf(file)
        if (newDocumentsLackRename) synchronized(lock) { withoutRename += id }
        return id
    }

    override fun deleteDocument(documentId: String) {
        val earlier = called("deleteDocument")
        count("deleteDocument")
        val file = fileOf(documentId)
        if (deleteRefused || deleteRefusedFor == file.name || deleteRefusedAfter?.let { earlier >= it } == true) {
            throw IllegalStateException("could not delete ${file.name} (switch)")
        }
        if (!file.exists()) throw FileNotFoundException("no document $documentId")
        if (!file.deleteRecursively()) throw IllegalStateException("could not delete ${file.name}")
        synchronized(lock) { files.entries.removeAll { !it.value.exists() } }
    }

    override fun renameDocument(documentId: String, displayName: String): String? {
        count("renameDocument")
        val before = fileOf(documentId)
        if (!offersRename(documentId)) throw UnsupportedOperationException("Rename not supported")
        if (!before.exists()) throw FileNotFoundException("no document $documentId")
        if (renameFailsDespiteFlag) throw IllegalStateException("could not rename ${before.name} to $displayName (switch)")
        // A real provider gives a taken name a number rather than replace what holds it.
        val parent = before.parentFile!!
        val wanted = if (renameLosesName) taken(parent, displayName) else displayName
        val after = fileFor(parent, mimeOf(before), wanted)
        if (!before.renameTo(after)) throw IllegalStateException("could not rename ${before.name} to ${after.name}")
        val newId: String? = synchronized(lock) {
            if (renameKeepsId) {
                files[documentId] = after
                null // "the id did not change"
            } else {
                files.remove(documentId)
                val moved = withoutRename.remove(documentId)
                val id = "doc-${nextId++}"
                files[id] = after
                if (moved) withoutRename += id
                id
            }
        }
        if (renameThrowsAfterRenaming) throw IllegalStateException("the rename of ${before.name} reported a failure, after renaming (switch)")
        return newId
    }

    /** As if [name] were taken: the name a numbering provider would give instead. */
    private fun taken(parent: File, name: String): String {
        val dot = name.lastIndexOf('.')
        var n = 1
        while (true) {
            val candidate = if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
            if (!File(parent, candidate).exists()) return candidate
            n++
        }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = fileOf(documentId)
        if (!file.exists()) throw FileNotFoundException("no document $documentId")
        if (!mode.contains('w')) {
            count("openForRead")
            if (readRefusedFor == file.name) throw FileNotFoundException("${file.name} cannot be opened for reading (switch)")
            if (errorOnReadFor == file.name) throw OutOfMemoryError("reading ${file.name} (switch)")
            val serves = readServes
            if (serves != null && readTamperFor == file.name) {
                // Served from a copy kept outside the folder, so the folder holds what was written.
                val served = File(file.parentFile!!.parentFile, "served-${file.name}")
                served.writeBytes(serves(file.readBytes()))
                return ParcelFileDescriptor.open(served, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            val holding = readThroughPipeHolding
            if (holding != null) {
                val bytes = file.readBytes()
                val first = minOf(holding, bytes.size, 32 * 1024) // well inside a pipe's buffer
                val (readSide, writeSide) = ParcelFileDescriptor.createPipe()
                val out = ParcelFileDescriptor.AutoCloseOutputStream(writeSide)
                out.write(bytes, 0, first)
                out.flush()
                Thread {
                    try {
                        // The reader must have asked how much there is before the rest arrives.
                        Thread.sleep(150)
                        out.use { it.write(bytes, first, bytes.size - first) }
                    } catch (e: Exception) {
                        // The reader went away.
                    }
                }.start()
                return readSide
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        count("openForWrite")
        if (errorOnWriteFor == file.name) throw OutOfMemoryError("writing ${file.name} (switch)")
        val faulty = writeFaultOnlyFor == null || writeFaultOnlyFor == file.name
        if (writeRefused && faulty) throw FileNotFoundException("${file.name} cannot be opened for writing (switch)")
        val limit = writeFailsAfterBytes
        if (limit == null || !faulty) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))

        // A stream that takes `limit` bytes and then breaks: a pipe whose far end stores that
        // many and closes. The writer's next write fails once the pipe is full, so a payload
        // must be larger than a pipe's buffer (64 KiB) for the failure to be FELT as a throw;
        // a smaller one is swallowed whole and is only found short when it is read back.
        // Both happen to real providers, and they are different routes in `SafStore`.
        // Opened here, not on the thread: it truncates now, as "wt" does, and if the document is
        // deleted before the thread runs the bytes go to the deleted file and nowhere else.
        val stored = FileOutputStream(file)
        val (readSide, writeSide) = ParcelFileDescriptor.createPipe()
        Thread {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(readSide).use { input ->
                    stored.use { out ->
                        val buffer = ByteArray(limit)
                        var got = 0
                        while (got < limit) {
                            val n = input.read(buffer, got, limit - got)
                            if (n < 0) break
                            got += n
                        }
                        out.write(buffer, 0, got)
                    }
                    // The file is complete and closed before the pipe is: whoever sees the
                    // failure, or the end of the write, sees the file as it will stay.
                }
            } catch (e: Exception) {
                // The writer went away first; what was stored is stored.
            }
        }.start()
        return writeSide
    }
}
