package uk.mr_biz.fourpdfs.data

import java.io.File

/**
 * Whether [candidate] lies inside [directory], decided on canonical paths: `..` segments and
 * symbolic links are resolved on both sides first, and the comparison is by whole path
 * segments, so `cache-other/x` is not inside `cache`. The directory itself is not inside
 * itself. Anything that cannot be resolved is not inside.
 *
 * This is the guard on deleting the scanner's page copies (P5 part 4): the path comes out of
 * a `Uri`, which is whatever its sender put there, and a delete must never follow it out of
 * the app's own cache directory.
 */
fun isInside(candidate: File, directory: File): Boolean = try {
    val dir = directory.canonicalFile.toPath()
    val file = candidate.canonicalFile.toPath()
    file != dir && file.startsWith(dir)
} catch (e: Exception) {
    false
}
