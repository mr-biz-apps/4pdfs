package uk.mr_biz.fourpdfs.data

import java.io.File

/**
 * Where an export's cache copy lives, and how copies left by an earlier run are cleared, for
 * one cache directory.
 *
 * **The copies used to be `export-<id>.pdf` at the root of the cache.** Two things about Share
 * moved them (P16):
 *
 *  - **A provider path names a directory, never a file name.** Over the old layout the only
 *    `FileProvider` path that could reach a copy was the whole cache directory, which also holds
 *    the scanner's page copies and the bench's sources. A directory of their own is the narrowest
 *    path that reaches the copies and nothing else.
 *  - **The copy's own file name is the name the other app shows.** Measured on the emulator: with
 *    the copy called `export-scan-1796047177.pdf`, the share sheet's preview read
 *    `export-scan-1796047177.pdf` — and it read that even when the URI carried
 *    `?displayName=scan-1796047177.pdf` and the intent carried `EXTRA_TITLE`, because the sheet
 *    takes the name from the URI's last segment and not from the provider's `_display_name`. So
 *    the copy is written under `exports/<id>/` and **named as the user named the scan**, which
 *    makes both answers the same answer and leaves nothing for a receiving app to choose between.
 *
 * [sweep] clears everything under [dir] **and the old copies at the root of the cache**: a device
 * updating from a build that wrote them there would otherwise strand them for good, and a
 * complete copy of a document sitting in the cache is the one outcome the privacy policy's
 * *Discard* sentence cannot survive.
 */
class ExportCache(private val cacheDir: File) {

    /** The directory every export copy lives under. It may not exist yet; [toWrite] makes it. */
    val dir: File = File(cacheDir, DIR)

    /** The scan [id]'s own directory under [dir]. Everything in it is that scan's copy. */
    fun dirFor(id: String): File = File(dir, id)

    /**
     * The scan [id]'s copy, ready to be written to: its directory emptied and made, and the file
     * named [name] inside it.
     *
     * The directory is emptied first because the name can change between two exports of the same
     * scan, and a copy under the old name would otherwise stay until the next start — Share does
     * not delete the copy it handed out, so nothing else would reach it.
     *
     * Any directory part of [name] is dropped and `.`/`..` fall back to [FALLBACK]: [name] comes
     * from [normaliseName], which tidies a name the user typed but does not make it a safe path
     * segment, and this is the first place in 4PDFs where it becomes one.
     */
    fun toWrite(id: String, name: String): File {
        val scanDir = dirFor(id)
        scanDir.deleteRecursively()
        scanDir.mkdirs()
        return File(scanDir, fileName(name))
    }

    /** Delete the scan [id]'s copy and its directory; answers with what it could not delete. */
    fun delete(id: String): File? {
        val scanDir = dirFor(id)
        if (!scanDir.exists()) return null
        return if (scanDir.deleteRecursively()) null else scanDir
    }

    /**
     * Delete every export copy: everything under [dir], whatever it is called, **and any
     * `export-*.pdf` at the root of the cache directory**, which is where a build before this one
     * wrote them. Answers with what it could not delete.
     *
     * At the root only that one name shape is touched: nothing else in the cache is this class's
     * to remove.
     */
    fun sweep(): List<File> =
        ((dir.listFiles()?.toList() ?: emptyList()) + oldCopiesAtTheRoot())
            .filter { !it.deleteRecursively() }

    private fun oldCopiesAtTheRoot(): List<File> =
        cacheDir.listFiles { f -> f.isFile && f.name.startsWith(OLD_PREFIX) && f.name.endsWith(OLD_SUFFIX) }
            ?.toList() ?: emptyList()

    private fun fileName(name: String): String {
        val base = File(name).name
        return if (base.isEmpty() || base == "." || base == "..") FALLBACK else base
    }

    private companion object {
        const val DIR = "exports"
        const val OLD_PREFIX = "export-"
        const val OLD_SUFFIX = ".pdf"

        /** What [normaliseName] calls a scan with no name left; a copy always has a file name. */
        const val FALLBACK = "scan.pdf"
    }
}
