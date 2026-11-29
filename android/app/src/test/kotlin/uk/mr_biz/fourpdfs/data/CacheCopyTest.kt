package uk.mr_biz.fourpdfs.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class CacheCopyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun onlyWhatIsUnderTheDirectoryIsInsideIt() {
        val cache = tmp.newFolder("cache")
        val sibling = tmp.newFolder("cache-other")
        val page = File(File(cache, "scanner").apply { mkdirs() }, "page-0.jpg").apply { writeText("x") }
        val outside = File(sibling, "page-0.jpg").apply { writeText("x") }

        assertTrue(isInside(page, cache))
        assertTrue("a file that is not there yet is still inside", isInside(File(cache, "absent.jpg"), cache))
        assertFalse("the directory is not inside itself", isInside(cache, cache))
        assertFalse(isInside(outside, cache))
        assertFalse("a name that only begins like the directory's", isInside(sibling, cache))
        assertFalse(isInside(tmp.root, cache))
    }

    @Test
    fun aPathThatClimbsOutOrIsLinkedOutIsNotInside() {
        val cache = tmp.newFolder("cache")
        val elsewhere = tmp.newFolder("files")
        val secret = File(elsewhere, "settings.json").apply { writeText("x") }

        // As a sender could write it: under the cache by its spelling, elsewhere in fact.
        assertFalse(isInside(File(cache, "../files/settings.json"), cache))
        assertTrue(isInside(File(cache, "a/../b.jpg"), cache))

        val link = File(cache, "link.jpg")
        Files.createSymbolicLink(link.toPath(), secret.toPath())
        assertFalse("a link in the cache to a file outside it", isInside(link, cache))

        val linkedDir = File(cache, "dir")
        Files.createSymbolicLink(linkedDir.toPath(), elsewhere.toPath())
        assertFalse(isInside(File(linkedDir, "settings.json"), cache))
    }
}
