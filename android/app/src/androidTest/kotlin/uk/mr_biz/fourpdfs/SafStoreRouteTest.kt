package uk.mr_biz.fourpdfs

import android.content.ContentResolver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * `SafStore.replace`'s route table, run (P9). The names are the routes in the comment above
 * `replace` — R1 and F1 to F3, S1 to S5, C1 to C4, W1 to W3 — and the four places a document
 * is deleted, D1 to D4; each test says which D routes it goes through.
 *
 * **Every test ends by reading the folder itself**, from the file system and not through the
 * provider, and asserting everything in it by name and content. A return value cannot show
 * that nothing else survived, or that nothing was lost.
 *
 * These are instrumented tests: they need a device. **Never run them with a Gradle
 * `connected…` task** — it installs on every attached device. Build, then install and run on
 * one emulator named in full:
 *
 * ```
 * cd android
 * ./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
 * adb -s emulator-5554 emu avd name      # must answer with the emulator's name, not fail
 * adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
 * adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
 * adb -s emulator-5554 shell am instrument -w uk.mr_biz.fourpdfs.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 *
 * The last line prints `OK (28 tests)`, or each failure with the folder it expected and the
 * folder it found. `adb -s emulator-5554 uninstall uk.mr_biz.fourpdfs.test` takes the test
 * package off again.
 */
@RunWith(AndroidJUnit4::class)
class SafStoreRouteTest {

    private lateinit var root: File
    private lateinit var provider: FakeDocuments
    private lateinit var store: SafStore

    private val name = "scan-1.pdf"
    private val old = "OLD: the document that was there".toByteArray()
    private val new = "NEW: the document being written".toByteArray()

    /** Larger than a pipe's buffer, so a write that fails part way is felt as a throw. */
    private val bigOld = ByteArray(200_000) { (it % 251).toByte() }
    private val bigNew = ByteArray(200_000) { (it % 241 + 7).toByte() }

    @Before
    fun setUp() {
        FakeDocuments.reset()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.cacheDir, "fake-documents")
        root.deleteRecursively()
        assertTrue(root.mkdirs())
        provider = FakeDocuments.attach(context, root)
        store = SafStore(ContentResolver.wrap(provider), FakeDocuments.treeUri)
    }

    @After
    fun tearDown() {
        FakeDocuments.reset()
        root.deleteRecursively()
    }

    /** What a file holds, said in the terms the route table uses. */
    private fun describe(bytes: ByteArray): String = when {
        bytes.contentEquals(old) -> "OLD"
        bytes.contentEquals(new) -> "NEW"
        bytes.contentEquals(bigOld) -> "OLD"
        bytes.contentEquals(bigNew) -> "NEW"
        bytes.isEmpty() -> "empty"
        bytes.size < bigNew.size && bytes.contentEquals(bigNew.copyOf(bytes.size)) -> "the first ${bytes.size} bytes of NEW"
        bytes.size < new.size && bytes.contentEquals(new.copyOf(bytes.size)) -> "the first ${bytes.size} bytes of NEW"
        else -> "${bytes.size} other bytes"
    }

    /** Everything in the folder, read from the file system: name to content. */
    private fun folder(): Map<String, String> {
        val found = sortedMapOf<String, String>()
        fun walk(dir: File, prefix: String) {
            for (file in dir.listFiles() ?: emptyArray()) {
                if (file.isDirectory) {
                    found["$prefix${file.name}/"] = "a folder"
                    walk(file, "$prefix${file.name}/")
                } else {
                    found["$prefix${file.name}"] = describe(file.readBytes())
                }
            }
        }
        walk(root, "")
        return found
    }

    private fun assertFolder(vararg expected: Pair<String, String>) = assertEquals(sortedMapOf(*expected), folder())

    private var returned = false
    private var expected = false

    /**
     * Write [bytes] to the name under test. What it returned is checked by [assertReturned],
     * **after** the folder has been asserted: when a write goes wrong, the folder is what
     * says how, and a bare "expected true" says nothing.
     */
    private fun write(bytes: ByteArray, returns: Boolean) {
        expected = returns
        returned = store.write(name, bytes)
    }

    private fun assertReturned() = assertEquals("what write() returned", expected, returned)

    /** The old document, put there by an ordinary first write through the store itself. */
    private fun given(bytes: ByteArray = old) {
        write(bytes, returns = true)
        assertFolder(name to "OLD")
        assertReturned()
    }

    // ---- not a route of `replace`: a name that is not there yet ----

    @Test
    fun aNewNameIsWrittenStraight_andInANewFolder() {
        assertTrue(store.write(name, new))
        assertTrue(store.write("scan-1/page-0.jpg", old))
        assertFolder(name to "NEW", "scan-1/" to "a folder", "scan-1/page-0.jpg" to "OLD")
        assertArrayEquals(new, store.read(name))
        assertEquals(0, provider.called("deleteDocument"))
    }

    // ---- C2: the two that must never break ----

    /** D1. The provider gives the renamed document a new id, as `externalstorage.documents` does. */
    @Test
    fun C2_aPlainOverwrite_theRenamedDocumentHasANewId() {
        given()
        write(new, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals("D1 and nothing else", 1, provider.called("deleteDocument"))
        assertEquals(1, provider.called("renameDocument"))
    }

    /** D1. The id survives the rename, so the temporary's id IS the id now at the target name. */
    @Test
    fun C2_aPlainOverwrite_theRenamedDocumentKeepsItsId() {
        FakeDocuments.renameKeepsId = true
        given()
        write(new, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals("D1 and nothing else: D3 must not take the document it is keeping", 1, provider.called("deleteDocument"))
    }

    /** D1. An overwrite inside a folder of the tree, as a scan's `ocr.json` is. */
    @Test
    fun C2_aPlainOverwrite_insideAFolder() {
        assertTrue(store.write("scan-1/ocr.json", old))
        assertTrue(store.write("scan-1/ocr.json", new))
        assertFolder("scan-1/" to "a folder", "scan-1/ocr.json" to "NEW")
    }

    /**
     * D1. **P4a's defect, and the test this suite exists for.** The rename renames and then
     * throws, on a provider whose ids survive a rename. The cleanup once took the throw to
     * mean the temporary document was still lying about, and deleted it by id — which was the
     * document it had just put under the target name.
     */
    @Test
    fun C2_theRenameThrowsAfterRenaming_andTheIdIsKept() {
        FakeDocuments.renameKeepsId = true
        FakeDocuments.renameThrowsAfterRenaming = true
        given()
        write(new, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals(1, provider.called("deleteDocument"))
    }

    /** D1. The same throw where the id changes: nothing says which document is ours but its bytes. */
    @Test
    fun C2_theRenameThrowsAfterRenaming_andTheIdChanges() {
        FakeDocuments.renameThrowsAfterRenaming = true
        given()
        write(new, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals(1, provider.called("deleteDocument"))
    }

    // ---- R1, F1 to F3: a provider that does not offer the safe replacement ----

    /**
     * No D route: nothing is deleted. **The regression that held 0.3.6**: on a provider
     * without rename the old document was deleted and the temporary one could not be renamed,
     * so every overwrite failed and the scan left the library.
     */
    @Test
    fun R1_F3_noRename_theOverwriteCompletesInPlace() {
        given()
        FakeDocuments.renameSupported = false
        write(new, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals(0, provider.called("deleteDocument"))
        assertEquals(0, provider.called("createDocument") - 1) // only the one that made the old document
        assertEquals(0, provider.called("renameDocument"))
    }

    /** No D route. The write dies part way: a broken file, but under the right name and present. */
    @Test
    fun R1_F2_noRename_theWriteDiesPartWay_aBrokenFileUnderTheName() {
        given(bigOld)
        FakeDocuments.renameSupported = false
        FakeDocuments.writeFailsAfterBytes = 1000
        write(bigNew, returns = false)
        assertFolder(name to "the first 1000 bytes of NEW")
        assertReturned()
        assertEquals(0, provider.called("deleteDocument"))
    }

    /** No D route. The stream will not open: the old document is not touched. */
    @Test
    fun R1_F1_noRename_theStreamWillNotOpen_theOldDocumentStands() {
        given()
        FakeDocuments.renameSupported = false
        FakeDocuments.writeRefused = true
        write(new, returns = false)
        assertFolder(name to "OLD")
        assertReturned()
        assertEquals(0, provider.called("deleteDocument"))
    }

    // ---- staging: the old document is not touched ----

    /** No D route. */
    @Test
    fun S1_noTemporaryCanBeCreated_theOldDocumentStands() {
        given()
        FakeDocuments.createRefused = true
        write(new, returns = false)
        assertFolder(name to "OLD")
        assertReturned()
        assertEquals(0, provider.called("deleteDocument"))
    }

    /**
     * D2. The old document can be renamed and the temporary one cannot — its own flags say
     * so. The temporary is dropped and the write is made in place (R1, F3).
     */
    @Test
    fun S3_theTemporaryCannotBeRenamed_itIsDropped_andTheWriteIsMadeInPlace() {
        given()
        FakeDocuments.newDocumentsLackRename = true
        write(new, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals("D2 only", 1, provider.called("deleteDocument"))
        assertEquals(0, provider.called("renameDocument"))
    }

    /**
     * D2 attempted and refused; then, on the next write, D1 and D3. The table: "if D2 itself
     * fails: a stray TMP, swept on the next success".
     */
    @Test
    fun S3_andTheTemporaryCannotBeDropped_aStrayIsLeft_andSweptByTheNextSuccess() {
        given()
        FakeDocuments.newDocumentsLackRename = true
        FakeDocuments.deleteRefused = true
        write(new, returns = true)
        assertFolder(name to "NEW", "$name.tmp" to "empty")
        assertReturned()

        FakeDocuments.reset()
        write(old, returns = true)
        assertFolder(name to "OLD")
        assertReturned()
    }

    /** D2. **The other that must never break**: the write dies while staging; the old document is whole. */
    @Test
    fun S4_theWriteDiesWhileStaging_theOldDocumentIsByteForByteIntact() {
        given(bigOld)
        FakeDocuments.writeFailsAfterBytes = 1000
        write(bigNew, returns = false)
        assertFolder(name to "OLD")
        assertReturned()
        assertArrayEquals(bigOld, File(root, name).readBytes())
        assertEquals("D2 only: the old document was never asked to go", 1, provider.called("deleteDocument"))
        assertEquals(0, provider.called("renameDocument"))
    }

    /** D2. The write reports success and the temporary reads back short. */
    @Test
    fun S5_theTemporaryReadsBackWrong_theOldDocumentStands() {
        given()
        FakeDocuments.writeFailsAfterBytes = 5 // swallowed whole by the pipe: no throw, a short file
        write(new, returns = false)
        assertFolder(name to "OLD")
        assertReturned()
        assertEquals(1, provider.called("deleteDocument"))
        assertEquals(0, provider.called("renameDocument"))
    }

    // ---- the temporary's name is the provider's to choose ----

    /**
     * D2 three times, then D1 and D3. The provider finishes the temporary's name its own way
     * (`scan-1.pdf.tmp.pdf`). Three failed writes leave nothing behind, because the temporary
     * is dropped by its id, whatever it was called.
     */
    @Test
    fun aMangledTemporaryName_threeFailedWritesLeaveNothingBehind() {
        FakeDocuments.mangleCreatedName = true
        given(bigOld)
        FakeDocuments.writeFailsAfterBytes = 1000
        repeat(3) {
            write(bigNew, returns = false)
            assertFolder(name to "OLD")
            assertReturned()
        }
        assertEquals(3, provider.called("deleteDocument"))
        FakeDocuments.writeFailsAfterBytes = null
        write(bigNew, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
    }

    /**
     * D2 refused three times, then D1 and D3 (three documents). Strays that could not be
     * dropped pile up under the provider's own names; the next success sweeps every one of
     * them, by name, and nothing else.
     */
    @Test
    fun aMangledTemporaryName_straysThatCouldNotBeDroppedAreAllSweptByTheNextSuccess() {
        FakeDocuments.mangleCreatedName = true
        given(bigOld)
        // Not ours, and named nearly like ours: these must survive the sweep.
        File(root, "scan-1.pdf.tmp.notes.txt").writeBytes(old)
        File(root, "scan-10.pdf.tmp.pdf").writeBytes(old)
        File(root, "scan-1.pdf.bak").writeBytes(old)
        FakeDocuments.writeFailsAfterBytes = 1000
        FakeDocuments.deleteRefused = true
        repeat(3) { assertFalse(store.write(name, bigNew)) }
        assertFolder(
            name to "OLD",
            "scan-1.pdf.tmp.pdf" to "the first 1000 bytes of NEW",
            "scan-1.pdf.tmp (1).pdf" to "the first 1000 bytes of NEW",
            "scan-1.pdf.tmp (2).pdf" to "the first 1000 bytes of NEW",
            "scan-1.pdf.tmp.notes.txt" to "OLD",
            "scan-10.pdf.tmp.pdf" to "OLD",
            "scan-1.pdf.bak" to "OLD",
        )

        FakeDocuments.reset()
        FakeDocuments.mangleCreatedName = true
        write(bigNew, returns = true)
        assertFolder(
            name to "NEW",
            "scan-1.pdf.tmp.notes.txt" to "OLD",
            "scan-10.pdf.tmp.pdf" to "OLD",
            "scan-1.pdf.bak" to "OLD",
        )
        assertReturned()
    }

    // ---- commit: the old document's deletion has been attempted ----

    /** D1. The folder cannot be listed afterwards: nothing more is touched. Here the rename had worked. */
    @Test
    fun C1_theFolderCannotBeListedAfterTheDelete_nothingMoreIsTouched() {
        given()
        FakeDocuments.queryThrowsAfterDelete = true
        write(new, returns = false)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals("D1 only", 1, provider.called("deleteDocument"))
        assertEquals("the temporary and nothing after it", 2, provider.called("createDocument"))
    }

    /** D1. The same, where the rename had failed: the whole data stays under the temporary name. */
    @Test
    fun C1_theFolderCannotBeListed_andTheRenameHadFailed_theDataStaysInTheTemporary() {
        given()
        FakeDocuments.queryThrowsAfterDelete = true
        FakeDocuments.renameFailsDespiteFlag = true
        write(new, returns = false)
        assertFolder("$name.tmp" to "NEW")
        assertReturned()
        assertEquals("D1 only", 1, provider.called("deleteDocument"))
        assertEquals("no rewrite is attempted", 2, provider.called("createDocument"))
    }

    /** D1 refused, then D3. The old document could not be deleted: it stands, and the temporary goes. */
    @Test
    fun C3_theOldDocumentCannotBeDeleted_itStands_andTheTemporaryIsRemoved() {
        given()
        FakeDocuments.deleteRefusedFor = name
        write(new, returns = false)
        assertFolder(name to "OLD")
        assertReturned()
        assertEquals("D1 refused, D3 done", 2, provider.called("deleteDocument"))
        assertEquals(0, provider.called("renameDocument"))
    }

    /**
     * D1 refused, and **D3 withheld**. The old document stands but cannot be read, so it is
     * not known to be good: the temporary, which holds the complete new bytes, is kept. This
     * is the guard on D3, and the one case where a failed write leaves two documents.
     */
    @Test
    fun C3_theOldDocumentCannotBeDeletedNorRead_theTemporaryIsKept() {
        given()
        FakeDocuments.deleteRefusedFor = name
        FakeDocuments.readRefusedFor = name
        write(new, returns = false)
        FakeDocuments.readRefusedFor = null
        assertFolder(name to "OLD", "$name.tmp" to "NEW")
        assertReturned()
        assertEquals("D1 refused, and nothing else attempted", 1, provider.called("deleteDocument"))
    }

    /**
     * D1, then D3. The flag promised a rename and the rename failed without renaming, so
     * nothing has the target name: the data is written afresh, and only then does the
     * temporary go.
     */
    @Test
    fun C4_W3_theRenameFailsThoughTheFlagPromisedIt_theDataIsWrittenAfresh() {
        given()
        FakeDocuments.renameFailsDespiteFlag = true
        write(new, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals("D1 and D3", 2, provider.called("deleteDocument"))
        assertEquals("the old one, the temporary, the fresh one", 3, provider.called("createDocument"))
    }

    /** D1, then D3. The rename returned, and the document went to a name nobody asked for. */
    @Test
    fun C4_W3_theRenameLosesTheName_theDataIsWrittenAfresh() {
        given()
        FakeDocuments.renameLosesName = true
        write(new, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals("D1 and D3", 2, provider.called("deleteDocument"))
    }

    /** D1, then D3, where the lost document kept its id. */
    @Test
    fun C4_W3_theRenameLosesTheName_andKeepsTheId() {
        FakeDocuments.renameKeepsId = true
        given()
        FakeDocuments.renameLosesName = true
        write(new, returns = true)
        assertFolder(name to "NEW")
        assertReturned()
        assertEquals("D1 and D3", 2, provider.called("deleteDocument"))
    }

    /**
     * D1, then **D4**. Nothing has the target name; the document made to take it cannot be
     * filled, and is deleted again — it and nothing else. The complete data is still there,
     * under the name the rename gave it.
     */
    @Test
    fun C4_W2_theFreshDocumentCannotBeFilled_itIsDeleted_andTheDataStaysWhereItWas() {
        given(bigOld)
        FakeDocuments.renameLosesName = true
        FakeDocuments.writeFailsAfterBytes = 1000
        FakeDocuments.writeFaultOnlyFor = name // the fresh document, not the temporary
        write(bigNew, returns = false)
        assertFolder("scan-1 (1).pdf" to "NEW")
        assertReturned()
        assertEquals("D1 and D4", 2, provider.called("deleteDocument"))
    }

    /** D1, then D4, where the rename failed outright and the data is still in the temporary. */
    @Test
    fun C4_W2_theFreshDocumentCannotBeFilled_theDataStaysInTheTemporary() {
        given(bigOld)
        FakeDocuments.renameFailsDespiteFlag = true
        FakeDocuments.writeFailsAfterBytes = 1000
        FakeDocuments.writeFaultOnlyFor = name
        write(bigNew, returns = false)
        assertFolder("$name.tmp" to "NEW")
        assertReturned()
        assertEquals("D1 and D4", 2, provider.called("deleteDocument"))
    }

    /**
     * D1, then D4 by its other cause: the fresh document is created, but under a name that
     * was not asked for. It is not written to at all; it is deleted, and the data stays put.
     */
    @Test
    fun C4_W2_theFreshDocumentIsMisnamed_itIsDeleted_andTheDataStaysInTheTemporary() {
        given()
        FakeDocuments.renameFailsDespiteFlag = true
        FakeDocuments.createMisnamesFor = name
        write(new, returns = false)
        assertFolder("$name.tmp" to "NEW")
        assertReturned()
        assertEquals("D1 and D4", 2, provider.called("deleteDocument"))
        assertEquals("the old one when it was made, and the temporary: the fresh one is never opened", 2, provider.called("openForWrite"))
    }

    /** D1, then D4 refused. The table: "if D4 fails: TMP + a broken or misnamed file". */
    @Test
    fun C4_W2_andTheFreshDocumentCannotBeDeletedEither() {
        given(bigOld)
        FakeDocuments.renameFailsDespiteFlag = true
        FakeDocuments.writeFailsAfterBytes = 1000
        FakeDocuments.writeFaultOnlyFor = name
        FakeDocuments.deleteRefusedAfter = 1 // D1 works; D4 does not
        write(bigNew, returns = false)
        assertFolder("$name.tmp" to "NEW", name to "the first 1000 bytes of NEW")
        assertReturned()
    }

    /** D1 only. Nothing has the target name and no fresh document can be made: the data stays in the temporary. */
    @Test
    fun C4_W1_noFreshDocumentCanBeCreated_theDataStaysInTheTemporary() {
        given()
        FakeDocuments.renameFailsDespiteFlag = true
        FakeDocuments.createRefusedFor = name // the temporary is asked for under another name
        write(new, returns = false)
        assertFolder("$name.tmp" to "NEW")
        assertReturned()
        assertEquals("D1 only", 1, provider.called("deleteDocument"))
    }
}
