package uk.mr_biz.fourpdfs.data

import java.io.File

/**
 * Where the scan library lives: a flat directory of files with at most one level of
 * subdirectories (`<id>.pdf`, `<id>.json`, `<id>/page-N.jpg`). Paths are relative and
 * `/`-separated. Implemented on a plain directory ([FileStore]) and, later, on a folder the
 * user picked through the Storage Access Framework.
 */
interface Store {
    val label: String

    /** Names in the root; directories end with `/`. */
    fun list(): List<String>

    fun read(path: String): ByteArray

    /** Write a whole file, creating its parent directory when needed. */
    fun write(path: String, data: ByteArray)

    /** Remove a file or a directory with everything in it. Absent is not an error. */
    fun remove(path: String)

    fun exists(path: String): Boolean
}

class FileStore(private val root: File, override val label: String) : Store {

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

    override fun remove(path: String) {
        val file = resolve(path)
        if (file.isDirectory) file.deleteRecursively() else file.delete()
    }

    override fun exists(path: String): Boolean = resolve(path).exists()
}
