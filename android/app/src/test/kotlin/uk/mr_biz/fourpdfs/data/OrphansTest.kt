package uk.mr_biz.fourpdfs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** `sweepOrphans` (P5 part 3): what a scan that never finished left, and nothing else. */
class OrphansTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val nobody: (String) -> Boolean = { false }

    /** A store that can be made to fail, to lie, or to say it is not the app's own. */
    private class TestStore(private val inner: Store, private val isPrivate: Boolean = true) : Store by inner {
        var listThrows = false

        /** Names the listing leaves out though they are there: a listing that misses things. */
        val unlisted = HashSet<String>()
        val existsThrows = HashSet<String>()
        val refuse = HashSet<String>()
        val pretend = HashSet<String>()
        val removed = ArrayList<String>()
        override val privateToApp: Boolean get() = isPrivate

        override fun list(): List<String> =
            if (listThrows) throw IOException("cannot list") else inner.list().filter { it !in unlisted }

        override fun exists(path: String): Boolean =
            if (path in existsThrows) throw IOException("$path: cannot look") else inner.exists(path)

        override fun remove(path: String) {
            if (path in refuse) throw IOException("$path: could not remove")
            removed += path
            if (path in pretend) return
            inner.remove(path)
        }
    }

    private fun orphan(store: Store, id: String, pages: Int = 2) {
        repeat(pages) { store.write(capturePath(id, it), "jpg-$id-$it".toByteArray()) }
    }

    @Test
    fun anUnfinishedScanGoesAndAFinishedOneIsUntouched() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        val lib = Library(store).open()
        // A scan that succeeded with its originals kept: the regression that matters.
        val kept = lib.add(listOf("p0".toByteArray(), "p1".toByteArray()), "{}", "%PDF-kept".toByteArray(), 2, 5, "kept", "x", true, nowSecs = 100)
        // One that succeeded and kept nothing, so it has no directory at all.
        val bare = lib.add(listOf("p0".toByteArray()), "{}", "%PDF-bare".toByteArray(), 1, 5, "bare", "x", false, nowSecs = 101)
        orphan(store, "scan-200", pages = 3)
        orphan(store, "scan-200-1")
        val before = File(root, kept.id).listFiles()!!.map { it.name to it.readText() }.toSet()

        val reopened = Library(store).open()
        assertEquals(2, reopened.sweepOrphans(nobody))

        assertFalse(store.exists("scan-200"))
        assertFalse(store.exists("scan-200-1"))
        assertEquals(before, File(root, kept.id).listFiles()!!.map { it.name to it.readText() }.toSet())
        assertEquals("%PDF-kept", String(reopened.pdf(kept.id)))
        assertEquals(2, reopened.originals(kept.id)!!.first.size)
        assertEquals(setOf(kept.id, bare.id), Library(store).open().entries.map { it.id }.toSet())
        // And again: nothing left to find.
        assertEquals(0, Library(store).open().sweepOrphans(nobody))
    }

    @Test
    fun aScanBeingWrittenIsNeverACandidate() {
        val store = FileStore(temp.newFolder("lib"), "lib")
        orphan(store, "scan-300")
        orphan(store, "scan-301")
        val lib = Library(store).open()

        assertEquals(1, lib.sweepOrphans { it == "scan-300" })
        assertTrue("the one in progress is still there, whole", store.exists(capturePath("scan-300", 1)))
        assertFalse(store.exists("scan-301"))
    }

    /**
     * The order of the two questions. A scan that ends while the sweep is looking at it ends
     * with its sidecar and PDF in place and leaves the set: asked "being written?" first and
     * the files second, the sweep sees a finished scan. The other way round it would see no
     * files, then no scan in progress, and delete the originals of a scan just stored.
     */
    @Test
    fun aScanThatFinishesUnderTheSweepKeepsItsOriginals() {
        val store = FileStore(temp.newFolder("lib"), "lib")
        orphan(store, "scan-400")
        var inProgress = true
        var looked = 0
        val finishingStore = object : Store by store {
            override fun exists(path: String): Boolean {
                val was = store.exists(path)
                if (path == "scan-400.json" || path == "scan-400.pdf") looked++
                // The scan completes at the worst moment: just after the sweep has looked for
                // its PDF and not found it. Stored with its originals, and out of the set.
                if (inProgress && path == "scan-400.pdf") {
                    store.write("scan-400.pdf", "%PDF".toByteArray())
                    store.write("scan-400.json", "{}".toByteArray())
                    inProgress = false
                }
                return was
            }
        }
        val lib = Library(finishingStore).open()
        looked = 0

        // Asked first, it is in progress: its files are not consulted at all, and it stays.
        assertEquals(0, lib.sweepOrphans { inProgress })
        assertEquals(0, looked)
        assertTrue(store.exists(capturePath("scan-400", 0)))
        assertTrue(store.exists(capturePath("scan-400", 1)))

        // The same moment, were the question not asked: this is what it prevents. The store
        // was asked for both files before the scan finished, and so all of it is taken.
        assertEquals(1, lib.sweepOrphans { false })
        assertFalse("without the question, a scan stored a moment ago is removed", store.exists("scan-400"))
        assertFalse(store.exists("scan-400.pdf"))
        assertFalse(store.exists("scan-400.json"))
    }

    @Test
    fun onlyADirectoryNamedAsAScanIsLookedAt() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        val others = listOf("Holiday", "scan", "scan-", "scan-abc", "scan-12-3-4", "scan-12x", "xscan-12", "Scan-12", "bench-defer", "scan-12 (1)")
        for (name in others) store.write("$name/page-0.jpg", "theirs".toByteArray())
        // A file, not a directory, with a scan's name.
        File(root, "scan-500").writeText("a file")
        orphan(store, "scan-501")

        assertEquals(1, Library(store).open().sweepOrphans(nobody))

        for (name in others) assertTrue(name, store.exists("$name/page-0.jpg"))
        assertTrue(File(root, "scan-500").isFile)
        assertFalse(store.exists("scan-501"))
    }

    /** Everything under [root], name to content, so "untouched" can be said byte for byte. */
    private fun everything(root: File): Map<String, String> =
        root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to it.readText() }

    /** A scan that failed between its PDF and its sidecar: the whole PDF, which nothing shows. */
    @Test
    fun aPdfWithoutItsSidecarGoes_andItsCapturesWithIt() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        store.write("scan-600.pdf", "%PDF a whole document".toByteArray())
        store.write("scan-601.pdf", "%PDF another".toByteArray())
        orphan(store, "scan-601")
        val lib = Library(store).open()
        assertTrue("neither is listed", lib.entries.isEmpty())

        assertEquals("two scans, not three files", 2, lib.sweepOrphans(nobody))
        assertTrue(everything(root).isEmpty())
        assertTrue(root.list()!!.isEmpty())
    }

    /** What Discard leaves when the sidecar's own removal is refused after the PDF has gone. */
    @Test
    fun aSidecarWithoutItsPdfGoes() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        val lib = Library(store).open()
        val gone = lib.add(listOf("p".toByteArray()), "{}", "%PDF".toByteArray(), 1, 3, "three secret words", "x", false, nowSecs = 610)
        File(root, gone.pdfName).delete()
        store.write("scan-611.json", "not even json".toByteArray())
        orphan(store, "scan-611")

        val reopened = Library(store).open()
        assertTrue(reopened.entries.isEmpty())
        assertEquals(2, reopened.sweepOrphans(nobody))
        assertTrue(root.list()!!.isEmpty())
    }

    /**
     * The regression that matters: scans the library shows are not touched, byte for byte,
     * while orphans of every kind go from beside them. A scan whose sidecar cannot be parsed
     * is not shown either, and is not an orphan: both its files are there.
     */
    @Test
    fun scansThatAreWholeAreUntouched_whileEveryKindOfOrphanGoesFromBesideThem() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        val lib = Library(store).open()
        val kept = lib.add(listOf("p0".toByteArray(), "p1".toByteArray()), "{\"o\":1}", "%PDF-kept".toByteArray(), 2, 5, "kept", "x", true, nowSecs = 620)
        val bare = lib.add(listOf("p0".toByteArray()), "{}", "%PDF-bare".toByteArray(), 1, 5, "bare", "x", false, nowSecs = 621)
        store.write("scan-622.json", "{ this is not json".toByteArray())
        store.write("scan-622.pdf", "%PDF-unreadable-sidecar".toByteArray())
        orphan(store, "scan-622")
        // A temporary left beside a scan that is whole (a rebuild that ran out of space) is
        // that scan's, and the sweep leaves it: it goes at the next write or with a Discard.
        File(root, "${kept.id}.pdf.tmp").writeText("half a rebuild")
        File(root, "${bare.id}.json.tmp").writeText("half a sidecar")
        val whole = everything(root)
        assertEquals(setOf("${kept.id}.json", "${kept.id}.pdf", "${kept.id}/page-0.jpg", "${kept.id}/page-1.jpg", "${kept.id}/ocr.json",
            "${kept.id}.pdf.tmp", "${bare.id}.json", "${bare.id}.pdf", "${bare.id}.json.tmp",
            "scan-622.json", "scan-622.pdf", "scan-622/page-0.jpg", "scan-622/page-1.jpg"), whole.keys)

        orphan(store, "scan-630")                                  // captures alone
        store.write("scan-631.pdf", "%PDF-orphan".toByteArray())   // a PDF alone
        store.write("scan-632.json", "{}".toByteArray())           // a sidecar alone
        store.write("scan-633.pdf", "%PDF-orphan".toByteArray())   // a PDF with its captures
        orphan(store, "scan-633")
        File(root, "scan-634.pdf.tmp").writeText("half a PDF")      // a full disk during the PDF
        File(root, "scan-635.json.tmp").writeText("half")           // a full disk during the sidecar

        val reopened = Library(store).open()
        assertEquals(setOf(kept.id, bare.id), reopened.entries.map { it.id }.toSet())
        assertEquals(6, reopened.sweepOrphans(nobody))
        assertEquals(whole, everything(root))
        // And a second time, with nothing left to find.
        assertEquals(0, Library(store).open().sweepOrphans(nobody))
        assertEquals(whole, everything(root))
    }

    /**
     * **The test that stands between the sweep and a user's only copy of a document.** The
     * listing misses a sidecar, or misses a PDF, that is in fact there. Nothing is decided
     * from the listing: the store is asked, says the other file exists, and nothing goes.
     */
    @Test
    fun aListingThatMissesAFileCostsNothing() {
        val root = temp.newFolder("lib")
        val store = TestStore(FileStore(root, "lib"))
        val lib = Library(store).open()
        val a = lib.add(listOf("p".toByteArray()), "{}", "%PDF-a".toByteArray(), 1, 1, "a", "x", true, nowSecs = 640)
        val b = lib.add(listOf("p".toByteArray()), "{}", "%PDF-b".toByteArray(), 1, 1, "b", "x", false, nowSecs = 641)
        File(root, "${a.id}.pdf.tmp").writeText("a rebuild in progress, or what one left")
        File(root, "${b.id}.json.tmp").writeText("the same, for a sidecar")
        val whole = everything(root)
        store.removed.clear() // b's own captures, removed when it was stored without them

        // The sidecar of one and the PDF of the other are left out of the listing. `open`
        // reads the listing too, so neither scan is in the library's own list either.
        store.unlisted += a.sidecarName
        store.unlisted += b.pdfName
        val blind = Library(store).open()
        assertEquals("b's sidecar is listed and its PDF is found by asking", listOf(b.id), blind.entries.map { it.id })

        assertEquals(0, blind.sweepOrphans(nobody))
        assertTrue(store.removed.isEmpty())
        assertEquals(whole, everything(root))

        // Both left out, and the directory too: still asked, still whole, still nothing.
        store.unlisted += listOf(a.pdfName, b.sidecarName)
        assertEquals(0, Library(store).open().sweepOrphans(nobody))
        assertTrue(store.removed.isEmpty())
        assertEquals(whole, everything(root))
    }

    /** A PDF alone, or a sidecar alone, under an id that is being written, is that scan half way. */
    @Test
    fun aPdfOrASidecarOfAScanBeingWrittenIsNeverACandidate() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        orphan(store, "scan-650")
        store.write("scan-650.pdf", "%PDF being stored".toByteArray())
        store.write("scan-651.json", "{}".toByteArray())
        store.write("scan-652.pdf", "%PDF orphan".toByteArray())
        // A write in progress: the temporary it is filling, and nothing else of that id yet.
        File(root, "scan-653.pdf.tmp").writeText("being filled")
        File(root, "scan-650.json.tmp").writeText("being filled")
        val whole = everything(root)

        val busy = setOf("scan-650", "scan-651", "scan-653")
        assertEquals(1, Library(store).open().sweepOrphans { it in busy })
        assertEquals(whole - "scan-652.pdf", everything(root))
    }

    @Test
    fun onlyNamesThatAreAScansOwnAreProposed() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        val theirs = listOf(
            "Holiday.pdf", "notes.json", "scan.pdf", "scan-.json", "scan-abc.pdf", "scan-12-3-4.json",
            "scan-12 (1).pdf", "scan-12.pdf.bak", "Scan-12.pdf", "scan-12.PDF", "scan-12.txt",
            "scan-12.tmp", "scan-12.jpg.tmp", "scan-12.pdf.tmp.bak", "scan-12.pdf.tmp (1)", "Holiday.pdf.tmp", "scan-abc.json.tmp",
        )
        for (name in theirs) File(root, name).writeText("theirs")
        store.write("scan-13.pdf", "%PDF orphan".toByteArray())
        File(root, "scan-14.pdf.tmp").writeText("orphan")
        File(root, "scan-15.json.tmp").writeText("orphan")

        assertEquals(3, Library(store).open().sweepOrphans(nobody))
        assertEquals(theirs.toSet(), root.list()!!.toSet())
    }

    /** Asking the store fails for one file of one id: nothing at all is removed. */
    @Test
    fun whenTheStoreCannotSayWhetherTheOtherFileIsThere_nothingGoes() {
        val root = temp.newFolder("lib")
        val store = TestStore(FileStore(root, "lib"))
        store.write("scan-660.pdf", "%PDF the only copy".toByteArray())
        store.write("scan-661.json", "{}".toByteArray())
        orphan(store, "scan-662")
        val whole = everything(root)
        val lib = Library(store).open()

        for (unanswerable in listOf("scan-660.json", "scan-661.pdf", "scan-662.json", "scan-662.pdf")) {
            store.existsThrows.clear()
            store.existsThrows += unanswerable
            try {
                lib.sweepOrphans(nobody)
                fail("$unanswerable: a store that cannot answer must be reported")
            } catch (e: IOException) {
                // as it should
            }
            assertTrue(unanswerable, store.removed.isEmpty())
            assertEquals(unanswerable, whole, everything(root))
        }
        store.existsThrows.clear()
        assertEquals(3, lib.sweepOrphans(nobody))
        assertTrue(everything(root).isEmpty())
    }

    /** One scan is one, however many of its files there were, and only once all of it is gone. */
    @Test
    fun aScanCountsOnceAndOnlyWhenAllOfItIsGone() {
        val root = temp.newFolder("lib")
        val store = TestStore(FileStore(root, "lib"))
        store.write("scan-670.pdf", "%PDF".toByteArray())
        orphan(store, "scan-670", pages = 3)
        store.write("scan-671.pdf", "%PDF".toByteArray())
        orphan(store, "scan-671")
        store.refuse += "scan-671.pdf"

        assertEquals(1, Library(store).open().sweepOrphans(nobody))
        assertFalse(store.exists("scan-670") || store.exists("scan-670.pdf"))
        // Its captures went; its PDF could not; it is not counted, and is met again.
        assertFalse(store.exists("scan-671"))
        assertTrue(store.exists("scan-671.pdf"))
        store.refuse.clear()
        assertEquals(1, Library(store).open().sweepOrphans(nobody))
        assertTrue(root.list()!!.isEmpty())
    }

    @Test
    fun aStoreThatCannotAnswerIsNotSwept() {
        val store = TestStore(FileStore(temp.newFolder("lib"), "lib"))
        orphan(store, "scan-700")
        orphan(store, "scan-701")
        val lib = Library(store).open()

        // One candidate's sidecar cannot be looked for: nothing goes, the other orphan included.
        store.existsThrows += "scan-701.json"
        try {
            lib.sweepOrphans(nobody)
            fail("a store that cannot answer must be reported")
        } catch (e: IOException) {
            // as it should
        }
        assertTrue(store.removed.isEmpty())
        store.existsThrows.clear()
        store.existsThrows += "scan-700.pdf"
        try {
            lib.sweepOrphans(nobody)
            fail("a store that cannot answer must be reported")
        } catch (e: IOException) {
            // as it should
        }
        assertTrue(store.removed.isEmpty())
        store.existsThrows.clear()

        // Nor when it cannot be listed.
        store.listThrows = true
        try {
            lib.sweepOrphans(nobody)
            fail("a store that cannot be listed must be reported")
        } catch (e: IOException) {
            // as it should
        }
        assertTrue(store.removed.isEmpty())
        store.listThrows = false
        assertTrue(store.exists(capturePath("scan-700", 0)))
        assertTrue(store.exists(capturePath("scan-701", 0)))

        // Once it answers again, both go.
        assertEquals(2, lib.sweepOrphans(nobody))
    }

    @Test
    fun aRemovalThatFailsIsNotCountedAndStopsNothing() {
        val store = TestStore(FileStore(temp.newFolder("lib"), "lib"))
        orphan(store, "scan-800")
        orphan(store, "scan-801")
        orphan(store, "scan-802")
        store.refuse += "scan-800"
        store.pretend += "scan-801"

        assertEquals(1, Library(store).open().sweepOrphans(nobody))
        assertTrue(store.exists("scan-800"))
        assertTrue("a removal that returned without removing is not believed", store.exists("scan-801"))
        assertFalse(store.exists("scan-802"))
    }

    /** A folder the user picked is theirs: nothing in it is removed, whatever it is called. */
    @Test
    fun aStoreThatIsNotTheAppsOwnIsNeverSwept() {
        val picked = TestStore(FileStore(temp.newFolder("picked"), "picked"), isPrivate = false)
        orphan(picked, "scan-900")
        picked.listThrows = true // not even listed

        assertEquals(0, Library(FileStore(temp.newFolder("empty"), "empty")).open().sweepOrphans(nobody))
        val lib = Library(TestStore(FileStore(temp.newFolder("other"), "other"), isPrivate = false)).open()
        assertEquals(0, lib.sweepOrphans(nobody))

        picked.listThrows = false
        val pickedLib = Library(picked).open()
        picked.listThrows = true
        assertEquals(0, pickedLib.sweepOrphans(nobody))
        assertTrue(picked.removed.isEmpty())
        picked.listThrows = false
        assertTrue(picked.exists(capturePath("scan-900", 0)))

        // And the two real stores say which they are.
        assertTrue(FileStore(temp.newFolder("own"), "own").privateToApp)
        assertFalse(picked.privateToApp)
    }

    /**
     * What a full disk leaves: `FileStore.write` fills `<name>.tmp` and renames it, and a
     * write that runs out of space leaves the temporary, part written. For the PDF that is
     * most of the document.
     */
    @Test
    fun whatAFullDiskLeavesGoes_withWhateverElseIsOfThatScan() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        File(root, "scan-900.pdf.tmp").writeText("most of a PDF")            // the PDF's write failed
        orphan(store, "scan-900")                                            // ... with its captures stored
        store.write("scan-901.pdf", "%PDF whole".toByteArray())              // the sidecar's write failed
        File(root, "scan-901.json.tmp").writeText("half a sidecar")
        File(root, "scan-902.json.tmp").writeText("alone")
        val lib = Library(store).open()
        assertTrue(lib.entries.isEmpty())

        assertEquals("three scans", 3, lib.sweepOrphans(nobody))
        assertTrue(root.list()!!.isEmpty())
    }

    /** The store cannot say whether the scan a temporary belongs to is whole: nothing goes. */
    @Test
    fun aTemporaryIsNotRemovedWhenTheStoreCannotAnswerForItsScan() {
        val root = temp.newFolder("lib")
        val store = TestStore(FileStore(root, "lib"))
        File(root, "scan-910.pdf.tmp").writeText("most of a PDF")
        val lib = Library(store).open()
        for (unanswerable in listOf("scan-910.json", "scan-910.pdf")) {
            store.existsThrows.clear()
            store.existsThrows += unanswerable
            try {
                lib.sweepOrphans(nobody)
                fail("$unanswerable: a store that cannot answer must be reported")
            } catch (e: IOException) {
                // as it should
            }
            assertTrue(File(root, "scan-910.pdf.tmp").exists())
        }
        store.existsThrows.clear()
        assertEquals(1, lib.sweepOrphans(nobody))
        assertTrue(root.list()!!.isEmpty())
    }

    // ---- Discard on the app's own store: a file takes its own temporary with it ----

    @Test
    fun discardTakesTheTemporariesOfTheScansOwnFiles_andNoOneElses() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        val lib = Library(store).open()
        val gone = lib.add(listOf("p".toByteArray()), "{}", "%PDF-gone".toByteArray(), 1, 1, "gone", "x", true, nowSecs = 920)
        val stays = lib.add(listOf("p".toByteArray()), "{}", "%PDF-stays".toByteArray(), 1, 1, "stays", "x", true, nowSecs = 9200)
        assertEquals("scan-920" to "scan-9200", gone.id to stays.id)
        // What a rebuild and a rename that ran out of space leave beside the scan being discarded,
        File(root, "scan-920.pdf.tmp").writeText("most of a rebuilt PDF")
        File(root, "scan-920.json.tmp").writeText("half a sidecar")
        // and beside its near-namesake, with a few files that are nobody's temporary.
        File(root, "scan-9200.pdf.tmp").writeText("the other scan's")
        File(root, "scan-920.tmp").writeText("named for the folder, which has no temporary")
        File(root, "scan-920.pdf.tmp.bak").writeText("not a temporary")
        val others = everything(root).filterKeys { !it.startsWith("scan-920.") && !it.startsWith("scan-920/") } +
            mapOf("scan-920.tmp" to "named for the folder, which has no temporary", "scan-920.pdf.tmp.bak" to "not a temporary")

        assertEquals(emptyList<String>(), lib.remove(gone.id))
        assertEquals(others, everything(root))
        assertEquals(listOf(stays.id), Library(store).open().entries.map { it.id })
    }

    @Test
    fun removingAFile_takesItsTemporary_andAnAbsentNameOrAFolderTakesNone() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        store.write("scan-930.pdf", "%PDF".toByteArray())
        File(root, "scan-930.pdf.tmp").writeText("left by a write that failed")
        store.remove("scan-930.pdf")
        assertTrue(root.list()!!.isEmpty())

        // Absent: answered as gone, and the temporary of that name is not this call's to take.
        File(root, "scan-931.pdf.tmp").writeText("left by a write that failed")
        store.remove("scan-931.pdf")
        assertEquals(listOf("scan-931.pdf.tmp"), root.list()!!.toList())

        // A folder: its contents go, a file named like its temporary does not.
        store.write("scan-932/page-0.jpg", "jpg".toByteArray())
        File(root, "scan-932/page-1.jpg.tmp").writeText("inside the folder")
        File(root, "scan-932.tmp").writeText("beside the folder")
        store.remove("scan-932")
        assertEquals(setOf("scan-931.pdf.tmp", "scan-932.tmp"), root.list()!!.toSet())
    }

    /** An ordinary write is not disturbed: it leaves no temporary, and replaces one that was there. */
    @Test
    fun anOrdinaryWriteLeavesNoTemporary() {
        val root = temp.newFolder("lib")
        val store = FileStore(root, "lib")
        File(root, "scan-940.pdf.tmp").writeText("left by an earlier write that failed")
        store.write("scan-940.pdf", "%PDF new".toByteArray())
        store.write("scan-940.pdf", "%PDF newer".toByteArray())
        assertEquals(mapOf("scan-940.pdf" to "%PDF newer"), everything(root))
    }
}
