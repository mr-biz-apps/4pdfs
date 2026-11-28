package uk.mr_biz.fourpdfs.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
