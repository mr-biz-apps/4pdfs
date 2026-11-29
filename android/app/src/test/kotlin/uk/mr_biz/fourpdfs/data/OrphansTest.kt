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
        val existsThrows = HashSet<String>()
        val refuse = HashSet<String>()
        val pretend = HashSet<String>()
        val removed = ArrayList<String>()
        override val privateToApp: Boolean get() = isPrivate

        override fun list(): List<String> = if (listThrows) throw IOException("cannot list") else inner.list()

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

        // The same moment, were the question not asked: this is what it prevents.
        assertEquals(1, lib.sweepOrphans { false })
        assertFalse("without the question, a scan stored a moment ago loses its originals", store.exists("scan-400"))
        assertTrue(store.exists("scan-400.json"))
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

    @Test
    fun aSidecarOrAPdfAloneKeepsTheDirectory() {
        val store = FileStore(temp.newFolder("lib"), "lib")
        orphan(store, "scan-600")
        store.write("scan-600.json", "not even json".toByteArray())
        orphan(store, "scan-601")
        store.write("scan-601.pdf", "%PDF".toByteArray())

        // Neither is listed by `open`, and neither is an orphan: something of the scan is there.
        val lib = Library(store).open()
        assertTrue(lib.entries.isEmpty())
        assertEquals(0, lib.sweepOrphans(nobody))
        assertTrue(store.exists(capturePath("scan-600", 0)))
        assertTrue(store.exists(capturePath("scan-601", 0)))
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
}
