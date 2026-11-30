package uk.mr_biz.fourpdfs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExportCacheTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun theCopyCarriesTheScansNameInADirectoryOfItsOwn() {
        val cache = tmp.newFolder("cache")
        val exports = ExportCache(cache)

        assertEquals(File(cache, "exports"), exports.dir)
        assertFalse("nothing is made until something is to be written", exports.dir.exists())

        val file = exports.toWrite("scan-1", "Gas bill.pdf")
        assertEquals(File(cache, "exports/scan-1/Gas bill.pdf"), file)
        assertTrue("the directory is made for the write", file.parentFile!!.isDirectory)
        file.writeText("pdf")
        assertTrue(file.isFile)
    }

    /** The name is what a receiving app shows, so the last export's name must not linger. */
    @Test
    fun aSecondExportOfOneScanUnderANewNameLeavesNothingOfTheOld() {
        val cache = tmp.newFolder("cache")
        val exports = ExportCache(cache)
        val first = exports.toWrite("scan-1", "Old name.pdf").apply { writeText("pdf") }

        val second = exports.toWrite("scan-1", "New name.pdf").apply { writeText("pdf") }

        assertFalse(first.exists())
        assertTrue(second.exists())
        assertEquals(listOf("New name.pdf"), exports.dirFor("scan-1").list()!!.toList())
    }

    /**
     * `normaliseName` tidies a name the user typed; it does not make it a safe path segment, and
     * this is the first place in the app where the name becomes one.
     */
    @Test
    fun aNameThatIsNotAPathSegmentCannotLeaveTheScansDirectory() {
        val cache = tmp.newFolder("cache")
        val exports = ExportCache(cache)

        assertEquals(File(cache, "exports/scan-1/bill.pdf"), exports.toWrite("scan-1", "../../bill.pdf"))
        assertEquals(File(cache, "exports/scan-1/bill.pdf"), exports.toWrite("scan-1", "a/b/bill.pdf"))
        assertEquals(File(cache, "exports/scan-1/scan.pdf"), exports.toWrite("scan-1", ".."))
        assertEquals(File(cache, "exports/scan-1/scan.pdf"), exports.toWrite("scan-1", "/"))
        assertEquals(File(cache, "exports/scan-1/scan.pdf"), exports.toWrite("scan-1", ""))
    }

    @Test
    fun oneScansCopyIsDeletedAndTheRestAreLeft() {
        val cache = tmp.newFolder("cache")
        val exports = ExportCache(cache)
        exports.toWrite("scan-1", "one.pdf").writeText("one")
        exports.toWrite("scan-2", "two.pdf").writeText("two")

        assertEquals("deleted, so nothing is left over", null, exports.delete("scan-1"))
        assertFalse("the scan's directory goes with its copy", exports.dirFor("scan-1").exists())
        assertTrue(exports.dirFor("scan-2").isDirectory)
        assertEquals("a copy that is not there is not a failure", null, exports.delete("scan-404"))
    }

    /**
     * The sweep has to look in two places, and the root is the one that matters: builds up to
     * 0.3.10 (13) wrote `export-<id>.pdf` at the root of the cache directory, and on a device
     * updating from one of those nothing would ever look there again (P16).
     */
    @Test
    fun theSweepClearsTheDirectoryAndTheOldCopiesAtTheRoot() {
        val cache = tmp.newFolder("cache")
        val exports = ExportCache(cache)
        exports.toWrite("scan-1", "one.pdf").writeText("one")
        exports.toWrite("scan-2", "two.pdf").writeText("two")
        val atRoot = File(cache, "export-scan-0.pdf").apply { writeText("written by an earlier build") }

        assertEquals("every copy went", emptyList<File>(), exports.sweep())
        assertEquals(emptyList<String>(), exports.dir.list()!!.toList())
        assertFalse("the copy an earlier build left at the root", atRoot.exists())
    }

    /** Nothing else in the cache is this class's to remove. */
    @Test
    fun theSweepTouchesNothingOutsideItsOwnDirectory() {
        val cache = tmp.newFolder("cache")
        val exports = ExportCache(cache)
        val others = listOf(
            File(cache, "served-scan-1.pdf.tmp"),
            File(cache, "export-scan-1.pdf.tmp"),
            File(cache, "exported.pdf"),
            File(cache, "page-0.jpg"),
            // A name of the old shape in some other subdirectory of the cache is nothing to do
            // with an export copy: the sweep looks at the root and in its own directory only.
            File(File(cache, "bench-src").apply { mkdirs() }, "export-0.pdf"),
        ).onEach { it.writeText("x") }

        assertEquals(emptyList<File>(), exports.sweep())
        for (f in others) assertTrue("${f.name} was not the sweep's to delete", f.exists())
    }

    @Test
    fun aSweepOfACacheWithNoCopiesInItIsNotAFailure() {
        val cache = tmp.newFolder("cache")
        assertEquals(emptyList<File>(), ExportCache(cache).sweep())
        assertEquals(emptyList<File>(), ExportCache(File(cache, "not there at all")).sweep())
    }
}
