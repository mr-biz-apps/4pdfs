package uk.mr_biz.fourpdfs.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class LibraryTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun open(name: String) = Library(FileStore(temp.newFolder(name), name)).open()

    @Test
    fun addListRenameRemoveRoundTrip() {
        val lib = open("lib")
        assertTrue(lib.entries.isEmpty())
        val a = lib.add(listOf("jpg-a".toByteArray()), "{}", "%PDF-a".toByteArray(), 1, 10, "first", "x", true, nowSecs = 100)
        val b = lib.add(listOf("j1".toByteArray(), "j2".toByteArray()), "{}", "%PDF-b".toByteArray(), 3, 20, "second", "x", false, nowSecs = 100)
        assertNotEquals(a.id, b.id)
        assertEquals(2, lib.entries.size)
        assertEquals("%PDF-a", String(lib.pdf(a.id)))
        assertEquals(Pair(2, 3), Pair(b.captures, b.pdfPages))

        lib.update(b.copy(name = "invoice.pdf"))

        // Reopen from disk: same entries, last added first, rename kept.
        val lib2 = Library(lib.store).open()
        assertEquals(2, lib2.entries.size)
        assertEquals(b.id, lib2.entries[0].id)
        assertEquals("invoice.pdf", lib2.entries[0].name)
        assertEquals("first", lib2.entries[1].preview)

        val (pages, ocr) = lib2.originals(a.id)!!
        assertEquals("jpg-a", String(pages[0]))
        assertEquals("{}", ocr)
        assertNull(lib2.originals(b.id))

        val r = lib2.replacePdf(a.id, "%PDF-a2".toByteArray(), 1, "y")
        assertEquals(Pair(7, "y"), Pair(r.pdfBytes, r.builtWith))
        assertTrue(lib2.store.exists(a.id))
        lib2.removeOriginals(a.id)
        assertFalse(lib2.store.exists(a.id))
        assertNull(lib2.originals(a.id))
        assertTrue(lib2.store.exists(a.pdfName))
        lib2.remove(a.id)
        assertFalse(lib2.store.exists(a.pdfName))
        assertEquals(1, lib2.entries.size)
    }

    @Test
    fun capturesStoredPageByPageThenAdded() {
        val lib = open("stream")
        val id = lib.newId(200)
        assertEquals("scan-200", id)
        // Captures written one at a time, before the scan exists.
        for (i in 0 until 3) lib.store.write(capturePath(id, i), "page$i".toByteArray())
        // A scan that never finished keeps its id taken, so its captures are not overwritten.
        assertEquals("scan-200-1", lib.newId(200))
        assertTrue(Library(lib.store).open().entries.isEmpty())

        val kept = lib.addStored(id, 3, "{\"v\":1}", "%PDF".toByteArray(), 3, 0, "", "x", keepOriginals = true, nowSecs = 200)
        val (pages, ocr) = lib.originals(kept.id)!!
        assertEquals(listOf("page0", "page1", "page2"), pages.map { String(it) })
        assertEquals("{\"v\":1}", ocr)

        // Not kept: the captures go, and only after the PDF and sidecar are written.
        val other = lib.newId(200)
        lib.store.write(capturePath(other, 0), "p".toByteArray())
        val dropped = lib.addStored(other, 1, "{}", "%PDF2".toByteArray(), 1, 0, "", "x", keepOriginals = false, nowSecs = 200)
        assertFalse(lib.store.exists(other))
        assertTrue(lib.store.exists(dropped.pdfName) && lib.store.exists(dropped.sidecarName))
        assertEquals(listOf(other, id), Library(lib.store).open().entries.map { it.id })
    }

    @Test
    fun moveCopiesEverythingThenClearsTheSource() {
        val src = open("src")
        val a = src.add(listOf("p0".toByteArray(), "p1".toByteArray()), "{\"v\":1}", "%PDF-a".toByteArray(), 2, 5, "a", "x", true, nowSecs = 7)
        val b = src.add(listOf("q".toByteArray()), "{}", "%PDF-b".toByteArray(), 1, 1, "b", "x", false, nowSecs = 7)
        // A scan already at the destination with another id survives the move.
        val target = FileStore(temp.newFolder("dst"), "dst")
        val c = ScanEntry("other", "other.pdf", 1, 1, 1, "c", 1, 6, "x", false)
        target.write(c.pdfName, "%PDF-c".toByteArray())
        target.write(c.sidecarName, c.toJson().toString().toByteArray())

        assertEquals(2, src.moveTo(target))
        assertTrue(src.entries.isEmpty())
        assertTrue(Library(src.store).open().entries.isEmpty())

        val moved = Library(target).open()
        assertEquals(setOf(a.id, b.id, c.id), moved.entries.map { it.id }.toSet())
        assertEquals("%PDF-a", String(moved.pdf(a.id)))
        val (pages, ocr) = moved.originals(a.id)!!
        assertEquals(listOf("p0", "p1"), pages.map { String(it) })
        assertEquals("{\"v\":1}", ocr)
        assertNull(moved.originals(b.id))
    }

    /** A store whose removals can be made to refuse, or to return having removed nothing. */
    private class FaultyStore(private val inner: Store) : Store by inner {
        val refuse = HashSet<String>()
        val pretend = HashSet<String>()
        val asked = ArrayList<String>()

        override fun remove(path: String) {
            asked += path
            if (path in refuse) throw IOException("$path: could not remove")
            if (path in pretend) return
            inner.remove(path)
        }
    }

    /**
     * Discard must not say a scan is gone while its files are there (P7): our privacy policy
     * says Discard deletes a scan. `remove` used to drop the entry first and swallow every
     * failure, so the scan left the list and came back at the next open.
     */
    @Test
    fun aScanStaysListedUntilItsFilesAreGone() {
        val store = FaultyStore(FileStore(temp.newFolder("refuse"), "refuse"))
        val lib = Library(store).open()
        val a = lib.add(listOf("jpg".toByteArray()), "{}", "%PDF-a".toByteArray(), 1, 1, "a", "x", true, nowSecs = 300)
        val b = lib.add(listOf("jpg".toByteArray()), "{}", "%PDF-b".toByteArray(), 1, 1, "b", "x", true, nowSecs = 301)

        // The PDF is refused. The captures, which come first, go; the sidecar is not touched.
        store.refuse += a.pdfName
        assertEquals(listOf(a.pdfName, a.sidecarName), lib.remove(a.id))
        assertEquals(listOf(a.id, a.pdfName), store.asked)
        // Still listed, here and after a reopen.
        assertEquals(setOf(a.id, b.id), lib.entries.map { it.id }.toSet())
        assertEquals(setOf(a.id, b.id), Library(store).open().entries.map { it.id }.toSet())
        assertFalse(store.exists(a.id))
        assertEquals("%PDF-a", String(lib.pdf(a.id)))

        // Tried again once the store allows it: gone, and it does not come back.
        store.refuse.clear()
        assertEquals(emptyList<String>(), lib.remove(a.id))
        assertEquals(listOf(b.id), lib.entries.map { it.id })
        assertFalse(store.exists(a.pdfName) || store.exists(a.sidecarName) || store.exists(a.id))
        assertEquals(listOf(b.id), Library(store).open().entries.map { it.id })

        // An id that is not here has nothing left to report.
        assertEquals(emptyList<String>(), lib.remove("no-such-scan"))
    }

    /** `remove` returning is not taken on trust: what is still there is still there. */
    @Test
    fun aRemovalThatReturnsWithoutRemovingIsNotBelieved() {
        val store = FaultyStore(FileStore(temp.newFolder("pretend"), "pretend"))
        val lib = Library(store).open()
        val a = lib.add(listOf("jpg".toByteArray()), "{}", "%PDF-a".toByteArray(), 1, 1, "a", "x", true, nowSecs = 400)
        store.pretend += a.id
        assertEquals(listOf(a.id, a.pdfName, a.sidecarName), lib.remove(a.id))
        assertEquals(listOf(a.id), lib.entries.map { it.id })
        assertTrue(store.exists(capturePath(a.id, 0)))
    }

    /**
     * The order of removal, and that nothing is removed after a failure (P7b). Trying all three
     * regardless removed the sidecar when only the PDF was refused, and [Library.open] then no
     * longer listed a scan whose PDF was still on the store.
     */
    @Test
    fun removalStopsAtTheFirstFailureAndTheSidecarGoesLast() {
        val store = FaultyStore(FileStore(temp.newFolder("sequence"), "sequence"))
        val lib = Library(store).open()
        val a = lib.add(listOf("jpg".toByteArray()), "{}", "%PDF-a".toByteArray(), 1, 1, "a", "x", true, nowSecs = 500)

        // The captures are refused: the PDF and the sidecar could go, and are not even asked for.
        store.refuse += a.id
        assertEquals(listOf(a.id, a.pdfName, a.sidecarName), lib.remove(a.id))
        assertEquals(listOf(a.id), store.asked)
        assertTrue(store.exists(capturePath(a.id, 0)) && store.exists(a.pdfName) && store.exists(a.sidecarName))
        assertEquals(listOf(a.id), Library(store).open().entries.map { it.id })

        // All allowed: asked for in order, the sidecar last, and the scan is gone.
        store.refuse.clear()
        store.asked.clear()
        assertEquals(emptyList<String>(), lib.remove(a.id))
        assertEquals(listOf(a.id, a.pdfName, a.sidecarName), store.asked)
        assertTrue(lib.entries.isEmpty() && Library(store).open().entries.isEmpty())

        // The one remnant the order can leave: a sidecar whose removal is refused after its
        // PDF has gone. It is reported, the entry stays for this run, and it is all that stays.
        val b = lib.add(listOf("jpg".toByteArray()), "{}", "%PDF-b".toByteArray(), 1, 1, "b", "x", true, nowSecs = 501)
        store.refuse += b.sidecarName
        assertEquals(listOf(b.sidecarName), lib.remove(b.id))
        assertEquals(listOf(b.id), lib.entries.map { it.id })
        assertFalse(store.exists(b.id) || store.exists(b.pdfName))
        assertTrue(store.exists(b.sidecarName))
    }

    /** A scan whose captures could not be cleared is a stored scan, and is reported as one. */
    @Test
    fun aScanWhoseCapturesCouldNotBeClearedIsStillStored() {
        val store = FaultyStore(FileStore(temp.newFolder("notcleared"), "notcleared"))
        val lib = Library(store).open()
        val id = lib.newId(600)
        lib.store.write(capturePath(id, 0), "p".toByteArray())
        store.refuse += id
        try {
            lib.addStored(id, 1, "{}", "%PDF".toByteArray(), 1, 0, "", "x", keepOriginals = false, nowSecs = 600)
            throw AssertionError("the refused removal was not reported")
        } catch (e: CapturesNotCleared) {
            assertEquals(id, e.entry.id)
        }
        assertEquals(listOf(id), lib.entries.map { it.id })
        assertEquals(listOf(id), Library(store).open().entries.map { it.id })
        assertTrue(store.exists(capturePath(id, 0)))
        // Discarding the scan takes the captures with it.
        store.refuse.clear()
        assertEquals(emptyList<String>(), lib.remove(id))
        assertFalse(store.exists(id))
    }

    /**
     * `File.delete` only returns false when it fails, and `FileStore.remove` ignored it, so on
     * the internal library a refused removal looked like one that worked (P7).
     */
    @Test
    fun fileStoreSaysWhenItCouldNotRemove() {
        val root = temp.newFolder("locked")
        val store = FileStore(root, "locked")
        store.write("a.pdf", "%PDF".toByteArray())
        store.write("a/page-0.jpg", "jpg".toByteArray())
        store.remove("never-there.pdf")

        assertTrue(root.setWritable(false))
        // Nothing here to test where a read-only directory does not stop its owner (root).
        assumeTrue(!runCatching { File(root, "probe").createNewFile() }.getOrDefault(false))
        try {
            for (name in listOf("a.pdf", "a")) {
                try {
                    store.remove(name)
                    throw AssertionError("$name: remove returned with the file still there")
                } catch (e: IOException) {
                    assertTrue(store.exists(name))
                }
            }
            // The directory's contents could go even though the directory itself could not.
            assertFalse(store.exists("a/page-0.jpg"))
        } finally {
            root.setWritable(true)
        }
        store.remove("a.pdf")
        store.remove("a")
        assertFalse(store.exists("a.pdf") || store.exists("a"))
    }

    @Test
    fun namesAndSidecars() {
        assertEquals("scan.pdf", normaliseName("  "))
        assertEquals("Report.pdf", normaliseName("Report"))
        assertEquals("a.PDF", normaliseName("a.PDF"))
        // An old sidecar without pdf_pages reports the capture count.
        val old = ScanEntry.fromJson(JSONObject("""{"id":"x","name":"x.pdf","pages":2}"""))
        assertEquals(2, old.pdfPages)
        assertEquals(listOf("x/page-0.jpg", "x/page-1.jpg", "x/ocr.json"), old.originalNames())
        val e = ScanEntry("s", "s.pdf", 1, 2, 3, "p", 4, 5, "b", true)
        assertEquals(e, ScanEntry.fromJson(e.toJson()))
        val sized = e.copy(pageSize = PageSize.Passport)
        assertEquals(sized, ScanEntry.fromJson(sized.toJson()))
        assertEquals(null, ScanEntry.fromJson(e.toJson()).pageSize)
    }
}
