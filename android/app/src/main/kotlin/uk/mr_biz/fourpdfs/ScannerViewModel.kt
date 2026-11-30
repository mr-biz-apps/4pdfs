package uk.mr_biz.fourpdfs

import android.app.Application
import android.net.Uri
import android.os.Environment
import android.os.Process
import android.os.SystemClock
import android.os.storage.StorageManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uk.mr_biz.fourpdfs.data.CapturesNotCleared
import uk.mr_biz.fourpdfs.data.ExportCache
import uk.mr_biz.fourpdfs.data.FileStore
import uk.mr_biz.fourpdfs.data.Folder
import uk.mr_biz.fourpdfs.data.Library
import uk.mr_biz.fourpdfs.data.LibraryLocation
import uk.mr_biz.fourpdfs.data.OriginalsPolicy
import uk.mr_biz.fourpdfs.data.PageLimit
import uk.mr_biz.fourpdfs.data.PageSize
import uk.mr_biz.fourpdfs.data.SafStoreAdapter
import uk.mr_biz.fourpdfs.data.ScanEntry
import uk.mr_biz.fourpdfs.data.Settings
import uk.mr_biz.fourpdfs.data.Store
import uk.mr_biz.fourpdfs.data.capturePath
import uk.mr_biz.fourpdfs.data.isInside
import uk.mr_biz.fourpdfs.data.normaliseName
import uk.mr_biz.fourpdfs.data.sweepOrphans
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** The two pages of the home screen. */
enum class HomePage { Scan, Library }

/** What the next folder picked by the user is for. */
sealed class FolderPurpose {
    object Library : FolderPurpose()
    object RawFolder : FolderPurpose()
    data class SaveOriginals(val id: String) : FolderPurpose()
}

/**
 * Application state that outlives the activity (phone <-> DeX recreates it): settings, the
 * scan library and the status line. Library work runs on one thread; Compose state is only
 * written on the main thread.
 */
class ScannerViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        private const val TAG = "ScannerViewModel"

        /**
         * The ids of the scans being written or moved right now, **by any view model in this
         * process**, each with the number of holders it has. An id is held from before the
         * first file under it is written until that work has ended, however it ends
         * ([writing], [moving]).
         *
         * It is here, and not on the instance, because the library thread is not what it
         * looks like: there is one **per view model**, not one per process. An activity
         * started by a `fourpdfs://` address or a launcher shortcut is finished by Back, its
         * view model is cleared, and the work already on its library thread runs on to the
         * end; the next start makes a second view model with a second thread in the same
         * process. So "library work runs on one thread" says nothing about a scan or a move
         * another view model is half way through, and the sweep of unlisted scans reads this
         * instead of inferring anything from where control is. A process that died part way
         * starts with it empty, which is right: what it left is then an orphan.
         *
         * **Keyed by id, not by store.** A scan has the same id wherever it is stored, and a
         * move writes it in one store while it still stands in another; the sweep may be
         * looking at either. One registration covers both, and can only make the sweep skip
         * more, never less.
         *
         * **Counted, not a set.** Two view models can hold the same id at once — both moving
         * the same library — and the first to finish must not release it for the other.
         */
        private val scansBeingWritten = ConcurrentHashMap<String, Int>()

        private fun hold(id: String) {
            scansBeingWritten.merge(id, 1, Int::plus)
        }

        private fun release(id: String) {
            scansBeingWritten.computeIfPresent(id) { _, holders -> if (holders <= 1) null else holders - 1 }
        }
    }

    /**
     * Run [block], which writes the scan [id], with the id held in [scansBeingWritten] from
     * before its first write until it has ended, by returning or by throwing.
     */
    private inline fun <T> writing(id: String, block: () -> T): T {
        hold(id)
        try {
            return block()
        } finally {
            release(id)
        }
    }

    /**
     * Run [block], which moves the scans [ids] from one store to another, with every one of
     * them held in [scansBeingWritten] for the whole of it, by returning or by throwing.
     *
     * A move copies each scan's PDF before its sidecar, and then removes the scan from the old
     * place PDF first. In either store there are moments when a scan being moved has one of
     * the two without the other, which is exactly what the sweep takes for a scan that cannot
     * be shown. A sweep that met a move at such a moment would remove the PDF just copied,
     * and the move, having checked each file as it wrote it, would go on to empty the old
     * place: the scan would be gone from both.
     */
    private inline fun <T> moving(ids: List<String>, block: () -> T): T {
        ids.forEach(::hold)
        try {
            return block()
        } finally {
            ids.forEach(::release)
        }
    }

    private val filesDir: File = app.filesDir
    private val cacheDir: File = app.cacheDir

    /** Where an export's cache copy goes and how old ones are cleared ([ExportCache]). */
    private val exportCache = ExportCache(cacheDir)
    private val settingsFile = File(filesDir, "settings.json")
    private val libraryThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private val settingsRead = Settings.read(settingsFile)

    var settings by mutableStateOf(settingsRead.settings)
        private set
    var entries by mutableStateOf<List<ScanEntry>>(emptyList())
        private set
    var status by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var showSettings by mutableStateOf(false)

    /** The open-source licences screen, opened from Settings → About and closed back to it. */
    var showLicences by mutableStateOf(false)

    /** The home page shown: the output choices with Scan (the app opens on it) or the library. */
    var homePage by mutableStateOf(HomePage.Scan)
    /** Where the library is right now (may differ from the setting when it fell back). */
    var libraryLabel by mutableStateOf("")
        private set

    /** Removable volumes the app has a private folder on, refreshed when Settings opens. */
    var volumes by mutableStateOf<List<LibraryLocation.Volume>>(emptyList())
        private set
    var pendingFolder: FolderPurpose? = null
        private set

    private var library: Library? = null
    private var exportingId: String? = null

    /**
     * The cache copy handed to the document picker, held here rather than on the activity: the
     * activity is recreated by any configuration change while the picker is in front — a
     * rotation, the move between phone and DeX, a change of theme or display size — and a
     * field on it is gone by the time the picker's result arrives. The view model outlives a
     * configuration change, so the export survives those (P4 part 3).
     *
     * **It does not outlive the process**, and an earlier version of this comment said it did.
     * When the system reclaims memory it kills the process, and the view model dies with it;
     * the same is true of an activity the system destroys outright rather than recreates. The
     * result then arrives in a new process with nothing here: the export ends as cancelled,
     * the empty document the picker created is removed, and the startup sweep deletes the
     * orphaned cache copy. (Measured: the status line says "Export cancelled" only for a
     * moment, because the library's own line replaces it as soon as the library has opened.)
     * That behaviour is deliberate and is not to be changed here. Carrying a
     * pending export through process death would need `SavedStateHandle` (the scan's id, and
     * the copy rebuilt from the library on return), and that is not done.
     */
    var pendingExport: File? = null
        private set

    /**
     * Settings are saved one at a time, newest value last. The JPEG quality slider used to
     * launch a coroutine per tick, every one of them writing and renaming the same
     * `settings.json.tmp`; a conflated channel drained by a single coroutine keeps one write in
     * flight and drops every superseded value, so the value the user settled on is the value on
     * disk (P4 part 1).
     */
    private val settingsToSave = Channel<Settings>(Channel.CONFLATED)

    init {
        viewModelScope.launch(libraryThread) { openLibrary() }
        viewModelScope.launch(Dispatchers.IO) {
            for (toSave in settingsToSave) {
                try {
                    toSave.save(settingsFile)
                } catch (e: Exception) {
                    Log.w(TAG, "could not save settings", e)
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) { sweepExportCache() }
    }

    /**
     * Delete export copies left in the cache by an earlier run (P4 part 2). The process can be
     * killed between writing the copy and the picker's result, and nothing else would ever
     * remove it; our privacy policy says Discard deletes a scan, so no copy of a discarded scan
     * may outlive it. Safe at startup: nothing is in flight in a process that has just begun.
     *
     * Since P16 it clears two more things, both in [ExportCache]: the copies a build before this
     * one wrote at the root of the cache rather than in `exports/`, and the copy a share leaves
     * on purpose, because an `ACTION_SEND` chooser gives no moment at which the app the user
     * picked has finished reading the file.
     */
    private fun sweepExportCache() {
        exportCache.sweep().forEach { Log.w(TAG, "stale export copy ${it.name} could not be deleted") }
    }

    /** The cache copy of one scan's export, deleted wherever the export ends (P4 part 2). */
    private fun deleteExportCopy(id: String) {
        exportCache.delete(id)?.let { Log.w(TAG, "export copy ${it.name} could not be deleted") }
    }

    private fun str(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private fun makeStore(location: LibraryLocation): Store = when (location) {
        LibraryLocation.Internal -> FileStore(File(filesDir, "scans"), str(R.string.location_internal))
        is LibraryLocation.Volume -> {
            check(File(location.path).isDirectory) { str(R.string.status_volume_absent, location.label) }
            FileStore(File(location.path, "scans"), location.label)
        }
        is LibraryLocation.Picked ->
            SafStoreAdapter(getApplication<Application>().contentResolver, location.folder.uri, location.label)
    }

    /** Library thread. Opens the configured location, falling back to internal with a message. */
    private suspend fun openLibrary() {
        val location = settings.library
        var message: String? = null
        val lib = try {
            Library(makeStore(location)).open()
        } catch (e: Exception) {
            Log.w(TAG, "library at ${location.label}: ${e.message}")
            if (location != LibraryLocation.Internal) {
                message = str(R.string.status_library_fallback, location.label, e.message ?: "")
            }
            Library(makeStore(LibraryLocation.Internal)).open()
        }
        library = lib
        sweepUnfinished(lib)
        withContext(Dispatchers.Main) {
            entries = lib.entries.toList()
            libraryLabel = lib.store.label
            // A settings file that is there but unreadable says so first and says it plainly:
            // the defaults put the library back on internal storage, and a user whose scans are
            // on a card or in a picked folder would otherwise see an empty library and no reason
            // for it (P4 part 1). The file itself is left exactly as it is.
            status = when {
                settingsRead.unreadable -> str(R.string.status_settings_unreadable)
                message != null -> message
                lib.entries.isEmpty() -> str(R.string.status_ready)
                else -> str(R.string.status_library_count, lib.entries.size)
            }
        }
    }

    /**
     * Library thread. Remove what is left of scans the library will never show, in the one just opened
     * (`sweepOrphans` has the rules, and declines a picked folder). Here and nowhere else:
     * [reread] opens a library too, from `catch` blocks, and a failure path is the last place
     * to delete from. Silent to the user; one log line when it removed anything, one when the
     * store could not answer and so nothing was removed. Never throws.
     */
    private fun sweepUnfinished(lib: Library) {
        try {
            // `containsKey`, spelled out: on a ConcurrentHashMap `in` asks about the values.
            val removed = lib.sweepOrphans { scansBeingWritten.containsKey(it) }
            if (removed > 0) Log.i(TAG, "removed what was left of $removed unlisted scan(s) from ${lib.store.label}")
        } catch (e: Exception) {
            Log.w(TAG, "unlisted scans in ${lib.store.label} not swept: the store could not answer", e)
        }
    }

    /**
     * Library thread. Read the library again from its store after something failed, so that
     * what is shown is what is stored and not what a failed write was about to store
     * (`Library.update` changes the entry in memory before it writes the sidecar).
     *
     * This never throws. On a picked folder `open` itself throws when the folder cannot be
     * listed, and the places that call this are `catch` blocks: an exception there escapes the
     * coroutine and ends the process, which is the crash this exists to prevent (P6c). If the
     * folder cannot be read the library shows as empty, which is what it is for now.
     */
    private fun reread(lib: Library) {
        try {
            lib.open()
        } catch (e: Exception) {
            Log.w(TAG, "the library at ${lib.store.label} could not be read again", e)
        }
    }

    /**
     * Library thread. A change to the scan [id] threw while being stored (P6c).
     *
     * **Every failure a store reports arrives here as an exception**: `SafStoreAdapter` turns
     * `SafStore`'s false into an `IOException`, and an exception that leaves a
     * `viewModelScope` coroutine ends the process. So each launch on the library thread that
     * can reach a store write catches, and none of them does so silently — a change that did
     * not stick and said nothing is worse than a crash, because the user will believe it.
     *
     * What to say is read from the library, not from the exception, because a write can
     * report failure with the change in place: [took] says whether the scan as stored now has
     * the change. If it has, nothing went wrong that the user needs telling. If the scan is
     * there without it, the line says it stays as it was. If the scan is not there at all,
     * the line says the library could not be written to.
     */
    private suspend fun changeFailed(lib: Library, id: String, e: Exception, took: (ScanEntry) -> Boolean) {
        Log.e(TAG, "a change to $id was not stored", e)
        reread(lib)
        val now = lib.get(id)
        val message = when {
            now == null -> str(R.string.status_copy_failed, lib.store.label, e.message ?: "")
            took(now) -> null
            else -> str(R.string.status_change_not_saved, now.name, e.message ?: "")
        }
        // `busy` is read off the main thread here and in the callers: known, unobserved, left as it is.
        publish(lib, message, busyNow = busy)
    }

    private suspend fun publish(lib: Library, newStatus: String? = null, busyNow: Boolean = false) {
        val list = lib.entries.toList()
        withContext(Dispatchers.Main) {
            entries = list
            busy = busyNow
            if (newStatus != null) status = newStatus
        }
    }

    // ---- storage -------------------------------------------------------------------------

    /** Mounted removable volumes (SD card, USB drive); the built-in one is left out. */
    fun refreshVolumes() {
        val app = getApplication<Application>()
        val found = ArrayList<LibraryLocation.Volume>()
        try {
            val manager = app.getSystemService(StorageManager::class.java)
            for (dir in app.getExternalFilesDirs(null)) {
                if (dir == null) continue
                if (Environment.getExternalStorageState(dir) != Environment.MEDIA_MOUNTED) continue
                val volume = manager?.getStorageVolume(dir) ?: continue
                if (volume.isPrimary || !volume.isRemovable) continue
                found.add(LibraryLocation.Volume(dir.absolutePath, volume.getDescription(app) ?: str(R.string.location_removable)))
            }
        } catch (e: Exception) {
            Log.w(TAG, "storage volumes", e)
        }
        volumes = found
    }

    /** The activity is about to open the folder picker for [purpose]. */
    fun folderRequested(purpose: FolderPurpose) {
        pendingFolder = purpose
        busy = true
        status = str(R.string.status_choose_folder)
    }

    /** The picker closed; [folder] is null when the user cancelled. */
    fun folderChosen(folder: Folder?) {
        val purpose = pendingFolder
        pendingFolder = null
        busy = false
        if (folder == null) {
            status = str(R.string.status_no_folder)
            return
        }
        when (purpose) {
            FolderPurpose.Library -> moveLibrary(LibraryLocation.Picked(folder))
            FolderPurpose.RawFolder -> {
                updateSettings { it.copy(rawFolder = folder) }
                status = str(R.string.status_raw_folder_set, folder.label)
            }
            is FolderPurpose.SaveOriginals -> saveOriginals(purpose.id, folder)
            null -> Log.w(TAG, "folder result without a request")
        }
    }

    /**
     * Move the library to [location]: every file is copied, read back and compared, and only
     * then removed from the old place. The setting changes once the move succeeded.
     */
    fun moveLibrary(location: LibraryLocation) {
        if (busy || location == settings.library) return
        busy = true
        status = str(R.string.status_moving_library, location.label)
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            try {
                val target = makeStore(location)
                val moved = moving(lib.entries.map { it.id }) { lib.moveTo(target) }
                withContext(Dispatchers.Main) { updateSettings { it.copy(library = location) } }
                openLibrary()
                withContext(Dispatchers.Main) {
                    busy = false
                    status = str(R.string.status_moved_library, moved, location.label)
                }
            } catch (e: Exception) {
                Log.e(TAG, "library move failed", e)
                // Not `lib.open()` bare: on a picked folder that throws, and from inside a catch.
                reread(lib)
                publish(lib, str(R.string.status_move_failed, e.message ?: ""))
            }
        }
    }

    /**
     * Library thread. Copy the [count] captures stored under [id], one at a time, and
     * [ocrJson] to a picked folder as `<stem>/page-N.jpg` and `<stem>/ocr.json`. Returns the
     * status line to show.
     */
    private fun copyCaptures(lib: Library, folder: Folder, id: String, count: Int, ocrJson: String, stem: String, what: String): String =
        try {
            val target = SafStoreAdapter(getApplication<Application>().contentResolver, folder.uri, folder.label)
            for (i in 0 until count) target.write("$stem/page-$i.jpg", lib.store.read(capturePath(id, i)))
            target.write("$stem/ocr.json", ocrJson.toByteArray(Charsets.UTF_8))
            str(R.string.status_copied_to_folder, what, count + 1, folder.label)
        } catch (e: Exception) {
            Log.w(TAG, "copy to ${folder.label} failed", e)
            str(R.string.status_copy_failed, folder.label, e.message ?: "")
        }

    /** Copy one scan's originals, as captured, to a folder under a directory named after it. */
    fun saveOriginals(id: String, folder: Folder) {
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            val entry = lib.get(id) ?: return@launch
            val ocrJson = if (entry.hasOriginals) {
                try {
                    String(lib.store.read("$id/ocr.json"), Charsets.UTF_8)
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }
            val result = if (ocrJson == null) {
                str(R.string.status_no_originals)
            } else {
                val stem = entry.name.removeSuffix(".pdf").removeSuffix(".PDF").ifEmpty { entry.id }
                copyCaptures(lib, folder, id, entry.captures, ocrJson, stem, entry.name)
            }
            withContext(Dispatchers.Main) { status = result }
        }
    }

    // ---- settings ------------------------------------------------------------------------

    fun updateSettings(change: (Settings) -> Settings) {
        val updated = change(settings)
        if (updated == settings) return
        settings = updated
        // Conflated: never fails, never blocks, and a value still waiting is replaced rather
        // than queued, so a burst of changes costs one write of the last one.
        settingsToSave.trySend(updated)
    }

    // ---- scanning ------------------------------------------------------------------------

    /** Whether the scan in progress is read by OCR: the choice in force when Scan was pressed. */
    var scanOcr = true
        private set

    /**
     * The most pages the scan in progress may have: worked out from this device's heap limit
     * when Scan was pressed ([PageLimit.forHeap]) and given to the scanner, which enforces
     * it. Read again on the library thread only to log it if the scan still runs out of
     * memory.
     */
    @Volatile
    var scanPageLimit = DocumentScanner.MAX_PAGE_LIMIT
        private set

    fun scanStarted() {
        scanOcr = settings.ocr
        // `maxMemory` is the limit the failing allocation is checked against: the heap growth
        // limit, since the manifest does not ask for a large heap. `ActivityManager.memoryClass`
        // is the same figure in whole megabytes, and `largeMemoryClass` does not apply.
        scanPageLimit = PageLimit.forHeap(Runtime.getRuntime().maxMemory(), PageLimit.ASSUMED_CAPTURE_BYTES)
        busy = true
        status = str(R.string.status_scanning)
    }

    fun scanCancelled(message: String? = null) {
        busy = false
        status = message ?: str(R.string.status_scan_cancelled)
    }

    /**
     * The scanner's pages, [sources] in order, become a scan. Each page is read and written
     * into the library under the new scan's id on its own, and its copy in the cache
     * deleted, so a long scan is never held in memory whole; OCR then reads them back one at
     * a time. If anything after that fails, what was stored under the id is removed again
     * there and then ([removeUnfinished]).
     */
    fun storeCaptured(sources: List<Uri>, ocr: Boolean) {
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            try {
                val (entry, rawStatus) = captureStreamed(lib, sources, ocr)
                publish(lib, str(R.string.status_scanned, entry.pdfPages, entry.words, entry.pdfBytes / 1024))
                rawStatus?.let { withContext(Dispatchers.Main) { status = it } }
            } catch (e: CapturesNotCleared) {
                capturesNotCleared(lib, e)
            } catch (e: OutOfMemoryError) {
                tooLong(lib, sources.size, e)
            } catch (e: Throwable) {
                Log.e(TAG, "store scan failed", e)
                publish(lib, str(R.string.status_build_failed, e.message ?: e.toString()))
            }
        }
    }

    /**
     * Library thread. A scan of [pages] pages ran out of Java heap (P5 part 5). The engine
     * takes every page at once ([finishStored]), so a scan can be too long for the device;
     * the page limit is there to stop that before it starts, but it is an estimate, and this
     * is what is said when it was wrong. It used to read "Could not build the PDF: null",
     * because an `OutOfMemoryError` usually carries no message.
     *
     * Nothing here frees the pages, because nothing here holds them: the array was a
     * temporary in [finishStored]'s call to the engine and went with that frame, so it is
     * already unreachable when this runs and the log line below can allocate.
     *
     * **One way of running out does not arrive here.** When the pages fit and the finished
     * PDF does not, the allocation fails inside the engine's call, and the engine reports it
     * as a `RuntimeException` reading "Rust error: JNI call failed" with no cause (measured
     * at 180 pages on the emulator, 192 MB). That is still shown as `status_build_failed`:
     * nothing on this side can tell it from any other engine failure without guessing from
     * the wording. Letting the `OutOfMemoryError` through belongs in `scan-jni`.
     */
    private suspend fun tooLong(lib: Library, pages: Int, e: OutOfMemoryError) {
        Log.e(
            TAG,
            "a scan of $pages page(s) ran out of memory: the page limit in force was $scanPageLimit, " +
                "the heap limit ${Runtime.getRuntime().maxMemory() shr 20} MB",
            e,
        )
        publish(lib, str(R.string.status_scan_too_long))
    }

    /**
     * Library thread. The scan was built and stored, and the captures that were not to be
     * kept could not be removed (P7b). This used to fall into the catch below it and say
     * "Could not build the PDF", which was false — the PDF was built and the scan is listed —
     * and worse than the silence it replaced. It says what happened and where they are.
     */
    private suspend fun capturesNotCleared(lib: Library, e: CapturesNotCleared) {
        Log.w(TAG, "scan ${e.entry.id} stored; its captures could not be removed", e)
        publish(lib, str(R.string.status_originals_not_cleared, e.entry.name, lib.store.label))
    }

    /** The dummy scan (`--ez dummy_scan true`): pages and OCR already in hand. Any thread. */
    fun storeScan(pages: List<ByteArray>, ocrJson: String) {
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            try {
                val now = System.currentTimeMillis() / 1000
                val id = lib.newId(now)
                val (entry, rawStatus) = writing(id) {
                    try {
                        pages.forEachIndexed { i, page -> lib.store.write(capturePath(id, i), page) }
                        finishStored(lib, id, pages.size, ocrJson, now)
                    } catch (e: CapturesNotCleared) {
                        throw e // stored and listed: see [captureStreamed]
                    } catch (e: Throwable) {
                        removeUnfinished(lib, id)
                        throw e
                    }
                }
                publish(lib, str(R.string.status_scanned, entry.pdfPages, entry.words, entry.pdfBytes / 1024))
                rawStatus?.let { withContext(Dispatchers.Main) { status = it } }
            } catch (e: CapturesNotCleared) {
                capturesNotCleared(lib, e)
            } catch (e: OutOfMemoryError) {
                tooLong(lib, pages.size, e)
            } catch (e: Throwable) {
                Log.e(TAG, "store scan failed", e)
                publish(lib, str(R.string.status_build_failed, e.message ?: e.toString()))
            }
        }
    }

    /**
     * Library thread. Stream [sources] into the library under a new id, run OCR over the
     * stored pages, then [finishStored]. [stage] hears each step (the bench logs them).
     */
    private fun captureStreamed(
        lib: Library,
        sources: List<Uri>,
        ocr: Boolean,
        stage: ((String, String) -> Unit)? = null,
    ): Pair<ScanEntry, String?> {
        val resolver = getApplication<Application>().contentResolver
        val now = System.currentTimeMillis() / 1000
        val id = lib.newId(now)
        // In the set from before the first capture is written until the scan has ended.
        return writing(id) {
            stage?.invoke("id", id)
            // How many pages are stored and their cache copies dropped; the rest are still in the cache.
            var done = 0
            try {
                sources.forEachIndexed { i, uri ->
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("cannot open $uri")
                    lib.store.write(capturePath(id, i), bytes)
                    // The scanner's copies live in the app cache; drop each once stored.
                    dropCacheCopy(uri)
                    done = i + 1
                    stage?.invoke("page", "$i")
                }
                stage?.invoke("stored", "${sources.size}")
                val ocrJson = DocumentScanner.ocr(sources.size, { lib.store.read(capturePath(id, it)) }, ocr)
                stage?.invoke("ocr", "")
                finishStored(lib, id, sources.size, ocrJson, now)
            } catch (e: CapturesNotCleared) {
                // Not a failed scan: it is stored and listed. Nothing is cleaned up.
                throw e
            } catch (e: Throwable) {
                // The scanner's copies not yet reached, from the page that failed onward: it
                // was read, not stored, and so not dropped. Nothing else removes them (the
                // startup sweep matches only `export-*.pdf`). None are left once the loop is done.
                for (j in done until sources.size) dropCacheCopy(sources[j])
                removeUnfinished(lib, id)
                throw e
            }
        }
    }

    /**
     * Library thread. A scan failed: remove what it stored under [id], now, rather than leave
     * it for the next time the library is opened — its captures, and its PDF and its sidecar
     * if it got as far as writing either. A scan that fails between its PDF and its sidecar
     * would otherwise leave a complete PDF that the library never shows; and when it fails
     * because the storage is full, what is left is the part-written `<name>.tmp` that
     * `FileStore.write` was filling, which for the PDF is most of the document.
     *
     * **Only when the scan is not listed** (`lib.get(id) == null`). A scan that reached the
     * end of `Library.addStored` is listed, and what is under its id is the user's scan and
     * perhaps the originals they chose to keep: none of it is touched here.
     *
     * **This runs on every store, a folder the user picked included, and `sweepOrphans` does
     * not — the two are not to be made consistent.** The sweep decides by name, at a later
     * time, what in a folder is ours, and in the user's own folder a name is not enough to go
     * on. This decides nothing: [id] was made by this run a moment ago ([Library.newId] gives
     * only an id that nothing in the store has), so what is under it is what this run wrote.
     *
     * Never throws: the caller is on its way out with the scan's real failure, and that is the
     * one the user must be told. Each of the three is tried whatever became of the others;
     * what cannot be removed is logged. On the app's own storage the sweep meets it at the
     * next open, and in a picked folder it stays.
     */
    private fun removeUnfinished(lib: Library, id: String) {
        if (lib.get(id) != null) return
        for (name in listOf(id, "$id.pdf", "$id.pdf.tmp", "$id.json", "$id.json.tmp")) {
            try {
                lib.store.remove(name)
            } catch (e: Throwable) {
                Log.w(TAG, "$name of the failed scan $id could not be removed from ${lib.store.label}", e)
            }
        }
    }

    /**
     * Delete one of the scanner's page copies, **only when it is inside the app's own cache
     * directory** (P5 part 4). The path comes out of a `Uri`, which is whatever its sender put
     * there; [isInside] resolves both to canonical paths first. Anything else is left alone
     * and logged. Never throws: one copy that cannot be dropped must not fail a scan.
     */
    private fun dropCacheCopy(uri: Uri) {
        val path = uri.path ?: return
        try {
            val file = File(path)
            if (!isInside(file, cacheDir)) {
                Log.w(TAG, "not deleted, it is not in the app's cache: $uri")
                return
            }
            if (file.isFile && !file.delete()) Log.w(TAG, "page copy ${file.name} could not be deleted")
        } catch (e: Exception) {
            Log.w(TAG, "page copy at $uri could not be deleted", e)
        }
    }

    /**
     * Library thread. Build the PDF of the [count] captures stored under [id] and add the
     * scan; the raw-capture folder, when set, gets its copy before the captures may go.
     * The engine takes every page at once, so here they are loaded together. Returns the
     * entry and the raw copy's status line. [stageNs], when given, gets the build and store
     * times.
     */
    private fun finishStored(
        lib: Library,
        id: String,
        count: Int,
        ocrJson: String,
        nowSecs: Long,
        stageNs: LongArray? = null,
    ): Pair<ScanEntry, String?> {
        var t = SystemClock.elapsedRealtimeNanos()
        val options = settings.optionsJson(title = id, created = Settings.pdfDate(nowSecs))
        val description = JSONObject(ScanPdf.describe(count, ocrJson, options))
        val pdf = ScanPdf.buildPdf(Array(count) { lib.store.read(capturePath(id, it)) }, ocrJson, options)
        stageNs?.set(0, SystemClock.elapsedRealtimeNanos() - t)
        t = SystemClock.elapsedRealtimeNanos()
        val rawStatus = settings.rawFolder?.let { copyCaptures(lib, it, id, count, ocrJson, id, id) }
        val entry = lib.addStored(
            id, count, ocrJson, pdf,
            pdfPages = description.getInt("pdf_pages"),
            words = description.getInt("words"),
            preview = description.getString("preview"),
            builtWith = settings.outputLabel(),
            keepOriginals = settings.originals != OriginalsPolicy.Never,
            nowSecs = nowSecs,
        )
        stageNs?.set(1, SystemClock.elapsedRealtimeNanos() - t)
        return entry to rawStatus
    }

    /** Library thread. The bench's in-memory path: [pages] stored, then [finishStored]. */
    private fun buildAndStore(lib: Library, pages: List<ByteArray>, ocrJson: String, stageNs: LongArray? = null): ScanEntry {
        val now = System.currentTimeMillis() / 1000
        val id = lib.newId(now)
        return writing(id) {
            pages.forEachIndexed { i, page -> lib.store.write(capturePath(id, i), page) }
            finishStored(lib, id, pages.size, ocrJson, now, stageNs).first
        }
    }

    /**
     * The timing bench (debug builds, `--ez bench_scan true`): [pages] go through the real
     * path from capture to stored scan (OCR when on, the engine, the library) [runs] times
     * for each page count and each OCR setting, alternating on and off. Each run's scan is
     * removed again. One line per run on the `ScanBench` log tag. Start it in a fresh
     * process: its first line, `cold`, is the first recognise call, which loads the model.
     */
    fun runBench(pages: List<ByteArray>, pageCounts: List<Int>, runs: Int) {
        if (busy) return
        busy = true
        status = str(R.string.status_scanning)
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            fun once(count: Int, ocr: Boolean, label: String) {
                val captures = List(count) { pages[it % pages.size] }
                val timing = DocumentScanner.Timing()
                val stage = LongArray(2)
                val cpu0 = Process.getElapsedCpuTime()
                val t0 = SystemClock.elapsedRealtimeNanos()
                val scan = DocumentScanner.read(captures, ocr, timing)
                val tRead = SystemClock.elapsedRealtimeNanos() - t0
                val entry = buildAndStore(lib, scan.pages, scan.ocrJson, stage)
                val total = SystemClock.elapsedRealtimeNanos() - t0
                val cpu = Process.getElapsedCpuTime() - cpu0
                lib.remove(entry.id)
                val ms = { ns: Long -> "%.1f".format(ns / 1e6) }
                Log.i(
                    "ScanBench",
                    "$label pages=$count ocr=$ocr total_ms=${ms(total)} read_ms=${ms(tRead)} " +
                        "client_ms=${ms(timing.clientNs)} decode_ms=${ms(timing.decodeNs.sum())} " +
                        "recognise_ms=${ms(timing.recogniseNs.sum())} recognise_cpu_ms=${timing.recogniseCpuMs} " +
                        "build_ms=${ms(stage[0])} store_ms=${ms(stage[1])} cpu_ms=$cpu " +
                        "words=${entry.words} pdf_bytes=${entry.pdfBytes}",
                )
            }
            try {
                // The first recognise in a process loads the model: measured once, apart.
                once(1, true, "cold")
                once(1, false, "warmup")
                for (count in pageCounts) {
                    // Alternate which setting goes first, so neither always follows the other.
                    repeat(runs) { i ->
                        val first = i % 2 == 0
                        once(count, first, "run")
                        once(count, !first, "run")
                    }
                }
                Log.i("ScanBench", "done")
                publish(lib, str(R.string.status_ready))
            } catch (e: Exception) {
                Log.e("ScanBench", "bench failed", e)
                publish(lib, str(R.string.status_build_failed, e.message ?: ""))
            }
        }
    }

    /**
     * Bench, `ceiling` mode: [count] distinct captures (copies, as the scanner delivers
     * separate files) built into one scan with OCR off, as a scan is today: all pages in
     * memory, copied to the engine, the PDF returned whole. Logs the heap limit and the
     * outcome; a native allocation failure ends the process instead, which the log shows.
     */
    fun benchCeiling(pages: List<ByteArray>, count: Int) {
        busy = true
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            val rt = Runtime.getRuntime()
            Log.i("ScanBench", "ceiling start pages=$count heap_max_mb=${rt.maxMemory() shr 20} capture_bytes=${pages.sumOf { it.size } / pages.size}")
            try {
                val captures = List(count) { pages[it % pages.size].copyOf() }
                val t0 = SystemClock.elapsedRealtimeNanos()
                val scan = DocumentScanner.read(captures, false)
                val entry = buildAndStore(lib, scan.pages, scan.ocrJson)
                val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000
                Log.i(
                    "ScanBench",
                    "ceiling ok pages=$count total_ms=$ms pdf_bytes=${entry.pdfBytes} heap_used_mb=${(rt.totalMemory() - rt.freeMemory()) shr 20} " +
                        "native_mb=${android.os.Debug.getNativeHeapAllocatedSize() shr 20}",
                )
                lib.remove(entry.id)
                publish(lib, str(R.string.status_ready))
            } catch (e: Throwable) {
                Log.e("ScanBench", "ceiling failed pages=$count: $e")
                publish(lib, str(R.string.status_build_failed, e.toString()))
            }
        }
    }

    /**
     * Bench, `stream` mode: [count] separate capture files in the cache, as the scanner leaves
     * them, through the real [captureStreamed] (OCR as [ocr]). Logs the Java heap in use after
     * each stage and its peak while storing; on failure, the stage reached and whether the
     * captures are still stored. The bench removes its scan or captures afterwards.
     */
    fun benchStreamCeiling(pages: List<ByteArray>, count: Int, ocr: Boolean) {
        busy = true
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            val rt = Runtime.getRuntime()
            val usedMb = { (rt.totalMemory() - rt.freeMemory()) shr 20 }
            val src = File(cacheDir, "bench-src").apply { mkdirs() }
            var id = ""
            var reached = "start"
            var peak = 0L
            val t0 = SystemClock.elapsedRealtimeNanos()
            try {
                val sources = (0 until count).map { i ->
                    File(src, "page-$i.jpg").apply { writeBytes(pages[i % pages.size]) }.let { Uri.fromFile(it) }
                }
                Log.i("ScanBench", "stream start pages=$count ocr=$ocr heap_max_mb=${rt.maxMemory() shr 20} used_mb=${usedMb()}")
                val (entry, _) = captureStreamed(lib, sources, ocr) { what, detail ->
                    reached = what
                    when (what) {
                        "id" -> id = detail
                        "page" -> peak = maxOf(peak, usedMb())
                        else -> Log.i("ScanBench", "stream $what at_ms=${(SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000} used_mb=${usedMb()} peak_while_storing_mb=$peak")
                    }
                }
                Log.i(
                    "ScanBench",
                    "stream ok pages=$count total_ms=${(SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000} pdf_bytes=${entry.pdfBytes} " +
                        "used_mb=${usedMb()} native_mb=${android.os.Debug.getNativeHeapAllocatedSize() shr 20}",
                )
                lib.remove(entry.id)
                publish(lib, str(R.string.status_ready))
            } catch (e: Throwable) {
                val kept = id.isNotEmpty() && (0 until count).all { lib.store.exists(capturePath(id, it)) }
                Log.e("ScanBench", "stream failed pages=$count after=$reached captures_still_stored=$kept peak_while_storing_mb=$peak: $e")
                // A picked folder's remove throws when it fails, and this is a catch block.
                if (id.isNotEmpty()) runCatching { lib.store.remove(id) }
                publish(lib, str(R.string.status_build_failed, e.toString()))
            } finally {
                src.deleteRecursively()
            }
        }
    }

    /**
     * Bench, `defer` mode: capture to stored as a deferred scan would be, the captures
     * written to the library's store and nothing else, [runs] times for each page count.
     * Then `identity`: the same captures built at once, and built again after a round trip
     * through the store, same settings, title and date; OCR data and PDF compared byte for
     * byte, with OCR on and off.
     */
    fun benchDeferAndIdentity(pages: List<ByteArray>, pageCounts: List<Int>, runs: Int) {
        busy = true
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            try {
                for (count in pageCounts) {
                    repeat(runs) {
                        val captures = List(count) { pages[it % pages.size].copyOf() }
                        val t0 = SystemClock.elapsedRealtimeNanos()
                        captures.forEachIndexed { i, c -> lib.store.write("bench-defer/page-$i.jpg", c) }
                        val ns = SystemClock.elapsedRealtimeNanos() - t0
                        lib.store.remove("bench-defer")
                        Log.i("ScanBench", "defer pages=$count total_ms=${"%.1f".format(ns / 1e6)} bytes=${captures.sumOf { it.size }}")
                    }
                }
                val options = settings.optionsJson(title = "identity", created = Settings.pdfDate(1_792_000_000))
                for (ocr in listOf(true, false)) {
                    val captures = List(pages.size) { pages[it].copyOf() }
                    val now = DocumentScanner.read(captures, ocr)
                    val pdfNow = ScanPdf.buildPdf(now.pages.toTypedArray(), now.ocrJson, options)
                    captures.forEachIndexed { i, c -> lib.store.write("bench-identity/page-$i.jpg", c) }
                    val back = captures.indices.map { lib.store.read("bench-identity/page-$it.jpg") }
                    lib.store.remove("bench-identity")
                    val later = DocumentScanner.read(back, ocr)
                    val pdfLater = ScanPdf.buildPdf(later.pages.toTypedArray(), later.ocrJson, options)
                    val md5 = { b: ByteArray -> java.security.MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) } }
                    Log.i(
                        "ScanBench",
                        "identity ocr=$ocr pages=${captures.size} captures_equal=${captures.indices.all { captures[it].contentEquals(back[it]) }} " +
                            "ocr_equal=${now.ocrJson == later.ocrJson} pdf_equal=${pdfNow.contentEquals(pdfLater)} " +
                            "pdf_md5_now=${md5(pdfNow)} pdf_md5_later=${md5(pdfLater)} pdf_bytes=${pdfNow.size}",
                    )
                }
                Log.i("ScanBench", "done")
                publish(lib, str(R.string.status_ready))
            } catch (e: Throwable) {
                Log.e("ScanBench", "defer/identity failed: $e")
                publish(lib, str(R.string.status_build_failed, e.toString()))
            }
        }
    }

    // ---- export --------------------------------------------------------------------------

    /**
     * Rebuild the PDF from its originals when the output settings changed, copy it to the
     * cache, and hand the file and its name to [launch] on the main thread.
     *
     * **Two routes out of the app share this, and that is deliberate (P16):** [launch] either
     * opens the document picker ([exportFinished] ends it) or offers an `ACTION_SEND` chooser
     * ([shareOffered] ends it). The rebuild, the name tidying, the `OutOfMemoryError` handling
     * and the cache copy are the same work either way, so there is one path and not two.
     */
    fun prepareExport(id: String, launch: (File, String) -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            try {
                var entry = lib.get(id) ?: error("unknown scan")
                val forScan = settings.forScan(entry.pageSize)
                val label = forScan.outputLabel()
                if (entry.builtWith != label) {
                    val originals = lib.originals(id)
                    if (originals != null) {
                        val (pages, ocrJson) = originals
                        val options = forScan.optionsJson(
                            title = entry.name.removeSuffix(".pdf").removeSuffix(".PDF"),
                            created = Settings.pdfDate(entry.createdSecs),
                        )
                        val pages2 = JSONObject(ScanPdf.describe(pages.size, ocrJson, options)).getInt("pdf_pages")
                        val pdf = ScanPdf.buildPdf(pages.toTypedArray(), ocrJson, options)
                        entry = lib.replacePdf(id, pdf, pages2, label)
                    }
                }
                val name = normaliseName(entry.name)
                if (name != entry.name) {
                    entry = entry.copy(name = name)
                    lib.update(entry)
                }
                val file = exportCache.toWrite(entry.id, name)
                file.writeBytes(lib.pdf(id))
                exportingId = id
                publish(lib, str(R.string.status_choose_destination), busyNow = true)
                withContext(Dispatchers.Main) {
                    pendingExport = file
                    launch(file, name)
                }
            } catch (e: OutOfMemoryError) {
                // An `Error`, not an `Exception`: the handler below does not see it, and with
                // nothing else in its way it left this coroutine and ended the process (P11).
                // Measured, both on a picked folder with a 62-page scan: a rebuild at Colour,
                // quality 100, 300 dpi, which died where the write reads the new PDF back to
                // compare it; and no rebuild at all, where reading a 105 MB PDF out of the
                // folder to make the export copy was enough. The app was gone with no word.
                //
                // What does NOT arrive here: a rebuild whose pages fit and whose PDF does not.
                // The engine reports that as a `RuntimeException` ("JNI call failed"), which
                // the handler below has always caught (measured at 100 pages).
                //
                // Not widened to `Throwable`: the two cases say different things, and that
                // would catch cancellation too. The pages and the PDF were locals of the `try`,
                // so they are unreachable here and the lines below can allocate.
                Log.e(
                    TAG,
                    "the export of $id (${lib.get(id)?.captures} capture(s)) ran out of memory; " +
                        "the heap limit is ${Runtime.getRuntime().maxMemory() shr 20} MB",
                    e,
                )
                // As below: a rebuild may have reached memory and not the store.
                reread(lib)
                // `publish` is what clears `busy`, exactly as in the handler below.
                publish(lib, str(R.string.status_export_too_big))
            } catch (e: Exception) {
                Log.e(TAG, "prepare export failed", e)
                // A rebuild or a tidied name may have reached memory and not the store.
                reread(lib)
                publish(lib, str(R.string.status_export_failed, e.message ?: ""))
            }
        }
    }

    /**
     * Every way an export through the document picker ends comes through here — saved, failed,
     * cancelled, no picker at all — so this is where the cache copy goes (P4 part 2). Our
     * privacy policy says Discard deletes a scan; a copy left in the cache would make that
     * untrue for anyone who exported first.
     */
    fun exportFinished(success: Boolean, message: String) = endExport(success, message, keepCopy = false)

    /**
     * A share has been offered: the chooser is up and this export is over as far as the UI is
     * concerned. Two things make it its own entry point rather than an argument to
     * [exportFinished] (P16):
     *
     *  - **The cache copy stays.** An `ACTION_SEND` chooser returns as soon as the app the user
     *    picked has started, not when it has finished reading the file, so there is no moment at
     *    which deleting the copy would be safe — it would hand that app a document just removed
     *    from under it. No third cleanup was added for it: `discard` deletes a scan's copy
     *    whatever became of it, and [sweepExportCache] clears the directory at every start.
     *  - **It can never be a success.** A chooser having opened is no evidence that anything
     *    received the document, and the `UntilExport` branch below removes the originals, which
     *    cannot be undone. There is no argument here that could ask for it.
     */
    fun shareOffered(message: String) = endExport(success = false, message = message, keepCopy = true)

    private fun endExport(success: Boolean, message: String, keepCopy: Boolean) {
        val id = exportingId
        exportingId = null
        val copy = pendingExport
        pendingExport = null
        busy = false
        status = message
        if (!keepCopy) {
            viewModelScope.launch(Dispatchers.IO) {
                if (copy != null && copy.exists() && !copy.delete()) {
                    Log.w(TAG, "export copy ${copy.name} could not be deleted")
                }
                // Belt and braces: the copy is in a directory named after the scan, so it can
                // be found again even if the file this export was handed has been lost — and
                // this is what takes that now-empty directory with it.
                if (id != null) deleteExportCopy(id)
            }
        }
        if (success && id != null && settings.originals == OriginalsPolicy.UntilExport) {
            removeOriginals(id)
        }
    }

    // ---- per-scan actions ----------------------------------------------------------------

    fun rename(id: String, name: String, settle: Boolean) {
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            val entry = lib.get(id) ?: return@launch
            val newName = if (settle) normaliseName(name) else name
            if (newName != entry.name) {
                try {
                    lib.update(entry.copy(name = newName))
                    publish(lib, busyNow = busy)
                } catch (e: Exception) {
                    changeFailed(lib, id, e) { it.name == newName }
                }
            }
        }
    }

    /** This scan's own page size (null follows Settings); a kept scan rebuilds at export. */
    fun setPageSize(id: String, pageSize: PageSize?) {
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            val entry = lib.get(id) ?: return@launch
            if (entry.pageSize != pageSize) {
                try {
                    lib.update(entry.copy(pageSize = pageSize))
                    publish(lib, busyNow = busy)
                } catch (e: Exception) {
                    changeFailed(lib, id, e) { it.pageSize == pageSize }
                }
            }
        }
    }

    fun discard(id: String) {
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            val name = lib.get(id)?.name ?: id
            // "Discarded" is said only when the library has checked that the captures, the PDF
            // and the sidecar are gone (P7): our privacy policy says Discard deletes a scan.
            // `Library.remove` does not throw; it stops at the first it cannot remove, answers
            // with what is still there, and keeps the scan listed, so it can be tried again.
            val left = lib.remove(id)
            // The scan's export copy goes either way, so a crash between an export and its
            // cleanup cannot leave a complete copy of a discarded document behind (P4 part 2).
            deleteExportCopy(id)
            if (left.isEmpty()) {
                publish(lib, str(R.string.status_discarded))
            } else {
                Log.w(TAG, "discard of $id left $left in ${lib.store.label}")
                publish(lib, str(R.string.status_discard_failed, name, lib.store.label))
            }
        }
    }

    fun removeOriginals(id: String) {
        viewModelScope.launch(libraryThread) {
            val lib = library ?: return@launch
            try {
                lib.removeOriginals(id)
                publish(lib, busyNow = busy)
            } catch (e: Exception) {
                // This used to log and say nothing, leaving the card as it was. The captures may
                // be gone with the sidecar still claiming them, or still there: show what is
                // stored and say that the library could not be written to.
                Log.w(TAG, "remove originals failed", e)
                reread(lib)
                publish(lib, str(R.string.status_copy_failed, lib.store.label, e.message ?: ""), busyNow = busy)
            }
        }
    }
}
