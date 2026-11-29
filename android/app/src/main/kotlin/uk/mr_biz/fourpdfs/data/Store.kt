package uk.mr_biz.fourpdfs.data

import java.io.File
import java.io.IOException

/**
 * Where the scan library lives: a flat directory of files with at most one level of
 * subdirectories (`<id>.pdf`, `<id>.json`, `<id>/page-N.jpg`). Paths are relative and
 * `/`-separated. Implemented on a plain directory ([FileStore]) and, later, on a folder the
 * user picked through the Storage Access Framework.
 */
interface Store {
    val label: String

    /**
     * Whether this app is the only thing that writes here: its own files directory, or its
     * own folder on a card or drive. False unless a store says otherwise, and false for a
     * folder the user picked, which is theirs. `sweepOrphans` removes nothing from a store
     * that is not private (P5 part 3).
     */
    val privateToApp: Boolean get() = false

    /** Names in the root; directories end with `/`. */
    fun list(): List<String>

    fun read(path: String): ByteArray

    /** Write a whole file, creating its parent directory when needed. */
    fun write(path: String, data: ByteArray)

    /**
     * Remove a file or a directory with everything in it. Absent is not an error.
     *
     * **Returning means it is gone; anything else throws** (`IOException`), the same shape as
     * [read] and [write]. A store must not return while any of it is still there, and must not
     * call "absent" something it merely could not look for. `Library.remove` rests on this, and
     * the privacy policy's sentence that Discard deletes a scan rests on that (P7).
     */
    fun remove(path: String)

    /**
     * Whether something is stored at [path]. False can also mean a store that cannot say
     * (a picked folder that cannot be listed), so false alone is not proof of absence:
     * `Library.remove` takes a file as gone only when [remove] returned AND this is false.
     */
    fun exists(path: String): Boolean
}

class FileStore(private val root: File, override val label: String) : Store {

    /** Both places a [FileStore] is made on are the app's own (`ScannerViewModel.makeStore`). */
    override val privateToApp: Boolean get() = true

    private fun resolve(path: String): File {
        val parts = path.split('/').filter { it.isNotEmpty() }
        require(parts.none { it == "." || it == ".." || it.contains('\\') }) { "bad path $path" }
        return parts.fold(root) { dir, segment -> File(dir, segment) }
    }

    override fun list(): List<String> {
        root.mkdirs()
        return root.listFiles()?.map { if (it.isDirectory) "${it.name}/" else it.name } ?: emptyList()
    }

    override fun read(path: String): ByteArray = resolve(path).readBytes()

    override fun write(path: String, data: ByteArray) {
        val file = resolve(path)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(file)) {
            file.writeBytes(data)
            tmp.delete()
        }
    }

    /**
     * `File.delete` and `deleteRecursively` report failure by returning false and nothing
     * else. This used to ignore both, so a removal the file system refused looked exactly
     * like one that worked: on the internal library, the default, Discard said "Discarded"
     * with the PDF still on disk and the scan back at the next open (P7, measured). A
     * recursive delete that fails part way has still removed what it could.
     */
    override fun remove(path: String) {
        val file = resolve(path)
        if (!file.exists()) return
        val deleted = if (file.isDirectory) file.deleteRecursively() else file.delete()
        if (!deleted || file.exists()) throw IOException("$path: could not remove from $label")
    }

    override fun exists(path: String): Boolean = resolve(path).exists()
}
