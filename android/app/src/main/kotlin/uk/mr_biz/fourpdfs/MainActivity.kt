package uk.mr_biz.fourpdfs

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import uk.mr_biz.fourpdfs.data.Folder
import uk.mr_biz.fourpdfs.data.LicenceList
import uk.mr_biz.fourpdfs.ui.FourPdfsTheme
import uk.mr_biz.fourpdfs.ui.HomeScreen
import uk.mr_biz.fourpdfs.ui.LicencesScreen
import uk.mr_biz.fourpdfs.ui.SettingsScreen
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The app's one activity. Compose owns the UI, [ScannerViewModel] the state (it survives the
 * phone <-> DeX recreation), the Rust engine ([ScanPdf]) builds PDFs. The activity keeps only
 * what needs an Activity: the scanner and picker launchers.
 */
class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
    }

    private val vm: ScannerViewModel by viewModels()

    /** Scanner intent creation, OCR and the export copy: never on the main thread. */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    /**
     * The attribution lists, read once and only when first asked for. Over a megabyte of raw
     * resource is not work to do at startup for a screen most runs never open, and not work to
     * repeat on every recomposition of one that is.
     */
    private class Licences(val android: List<LicenceList.Entry>, val rust: List<LicenceList.Entry>, val rustPreamble: String)

    private val licences: Licences by lazy {
        fun raw(id: Int) = resources.openRawResource(id).use { it.readBytes() }
        val rust = runCatching { raw(R.raw.rust_licences).toString(Charsets.UTF_8) }.getOrDefault("")
        Licences(
            android = runCatching {
                LicenceList.parseAndroid(
                    metadata = raw(R.raw.third_party_license_metadata).toString(Charsets.UTF_8),
                    licences = raw(R.raw.third_party_licenses),
                    apache20 = raw(R.raw.licence_apache_2_0).toString(Charsets.UTF_8),
                )
            }.getOrDefault(emptyList()),
            rust = LicenceList.parseRust(rust),
            rustPreamble = LicenceList.rustPreamble(rust),
        )
    }

    private val scanLauncher: ActivityResultLauncher<IntentSenderRequest> =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            onScanResult(result.resultCode, result.data)
        }

    private val exportLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
            onExportTarget(uri)
        }

    private val folderLauncher: ActivityResultLauncher<Uri?> =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            onFolderChosen(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Log.i(TAG, "engine: ${ScanPdf.version()}")
        AppShortcuts.publish(this)
        if (savedInstanceState == null) handleVerb(intent)
        setContent {
            FourPdfsTheme(useOwnColours = vm.settings.useOwnColours) {
                if (vm.showLicences) {
                    BackHandler { vm.showLicences = false }
                    LicencesScreen(
                        android = licences.android,
                        rust = licences.rust,
                        rustPreamble = licences.rustPreamble,
                        onBack = { vm.showLicences = false },
                    )
                } else if (vm.showSettings) {
                    BackHandler { vm.showSettings = false }
                    SettingsScreen(
                        settings = vm.settings,
                        libraryLabel = vm.libraryLabel,
                        volumes = vm.volumes,
                        busy = vm.busy,
                        onChange = vm::updateSettings,
                        onSelectLocation = vm::moveLibrary,
                        onPickLibraryFolder = { pickFolder(FolderPurpose.Library) },
                        onPickRawFolder = { pickFolder(FolderPurpose.RawFolder) },
                        onStopRaw = { vm.updateSettings { it.copy(rawFolder = null) } },
                        onOpenLicences = { vm.showLicences = true },
                        onOpenWebAddress = ::openOwnWebPage,
                        versionName = BuildConfig.VERSION_NAME,
                        versionCode = BuildConfig.VERSION_CODE,
                        onBack = { vm.showSettings = false },
                    )
                } else {
                    HomeScreen(
                        page = vm.homePage,
                        onPage = { vm.homePage = it },
                        settings = vm.settings,
                        onChange = vm::updateSettings,
                        entries = vm.entries,
                        status = vm.status,
                        busy = vm.busy,
                        onScan = ::startScan,
                        onSettings = ::openSettings,
                        onRename = vm::rename,
                        onExport = ::startExport,
                        onShare = ::startShare,
                        onDiscard = vm::discard,
                        onRemoveOriginals = vm::removeOriginals,
                        onSaveOriginals = { id -> pickFolder(FolderPurpose.SaveOriginals(id)) },
                        onPageSize = vm::setPageSize,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleVerb(intent)
    }

    /**
     * One of 4PDFs' own pages ([SiteAddresses]), opened where the user already reads the web.
     *
     * A plain `ACTION_VIEW` on an https address, deliberately NOT [handleVerb]'s path: that one
     * translates a `fourpdfs://` address into a verb of this app, and a manual page is not a verb.
     * Nothing is handed over and nothing comes back, so there is no launcher, no permission and no
     * result to wait for.
     *
     * Failure is swallowed, as 4Zones settled it: a device with no browser at all cannot be helped
     * by a message, and a crash from tapping "User manual" would be a worse answer than nothing.
     */
    private fun openOwnWebPage(address: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }
            .onFailure { Log.w(TAG, "nothing on this device opens $address", it) }
    }

    /**
     * A launcher shortcut, a `fourpdfs://` address or another app asked for one of the verbs.
     *
     * An `ACTION_VIEW` carrying a `fourpdfs://<host>` address is the same verb by another name,
     * so it is translated here rather than handled twice; anything else about the intent is
     * ignored. See [AppShortcuts.actionForLink] for the host table and why there is no BROWSABLE.
     */
    private fun handleVerb(intent: Intent?) {
        val verb = if (intent?.action == Intent.ACTION_VIEW) {
            AppShortcuts.actionForLink(intent.data)
        } else {
            intent?.action
        }
        // A verb always lands on the screen it names: the licences page is a leaf of Settings and
        // must not be left covering whatever the shortcut asked for.
        when (verb) {
            AppShortcuts.ACTION_SCAN -> {
                vm.showLicences = false
                vm.showSettings = false
                vm.homePage = HomePage.Scan
                startScan()
            }
            // Opens the app and starts NOTHING: the page size, image mode, JPEG quality and
            // resolution cards are on the Scan page, so this is the route to them. ACTION_SCAN
            // cannot serve, because it opens the camera at once.
            AppShortcuts.ACTION_OPEN -> {
                vm.showLicences = false
                vm.showSettings = false
                vm.homePage = HomePage.Scan
            }
            AppShortcuts.ACTION_LIBRARY -> {
                vm.showLicences = false
                vm.showSettings = false
                vm.homePage = HomePage.Library
            }
            AppShortcuts.ACTION_SETTINGS -> openSettings()
            // The verb Ctrl+E used to be. Nothing to export on an empty library, and silence is
            // right: a shortcut fired at an empty library has done all it was asked.
            AppShortcuts.ACTION_EXPORT_LATEST -> vm.entries.firstOrNull()?.let {
                vm.showLicences = false
                vm.showSettings = false
                vm.homePage = HomePage.Library
                startExport(it.id)
            }
        }
    }

    private fun openSettings() {
        vm.refreshVolumes()
        vm.showLicences = false
        vm.showSettings = true
    }

    /**
     * **4PDFs BINDS NO KEYS OF ITS OWN, AND THE FAMILY'S RULE IS WHY.** This once held Ctrl+N,
     * Ctrl+E and Ctrl+, for Scan, Export latest and Settings. They were removed, 1 Nov 2026:
     *
     *  - **They removed the user's choice.** Nothing in 4PDFs could rebind or disable them.
     *  - **They lost to 4Zones, silently.** 4Zones' accessibility service filters keys before
     *    the focused app's window and consumes a matched chord's DOWN, repeats and UP, and its
     *    recorded bindings take Ctrl (`Chord.of(ctrl = …)`). A user who had recorded Ctrl+N
     *    got nothing from 4PDFs and no indication from either app.
     *  - **They duplicated a door that already works.** Every verb in [AppShortcuts] is offered
     *    through `ACTION_CREATE_SHORTCUT`, which 4Zones' picker enumerates, so a key for any of
     *    them is recorded in 4Zones — on the keyboard and the chord the user chose.
     *
     * So keys live in 4Zones, and a 4PDFs user who wants them installs it. Without a keyboard
     * every verb is still reachable: the buttons, the launcher shortcuts, and a right-click on
     * a card or the background.
     *
     * Escape stays, and is not an exception: it dismisses the panel in front rather than firing
     * a verb, carries no modifier, and acts only while Settings or Licences is open.
     *
     * RestrictedApi is a false alarm: this overrides the public Activity.dispatchKeyEvent;
     * androidx.core's ComponentActivity, between the two, marks its own copy internal.
     */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_ESCAPE &&
            (vm.showSettings || vm.showLicences)
        ) {
            // Escape leaves the innermost screen first: licences back to Settings, then out.
            if (vm.showLicences) vm.showLicences = false else vm.showSettings = false
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    // ---- scanning ------------------------------------------------------------------------

    private fun startScan() {
        if (vm.busy) return
        val debuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable && intent?.getBooleanExtra("bench_scan", false) == true) {
            val runs = intent.getIntExtra("bench_runs", 7)
            val mode = intent.getStringExtra("bench_mode") ?: "time"
            val counts = intent.getStringExtra("bench_counts")?.split(',')?.map { it.trim().toInt() } ?: listOf(1, 4, 8)
            worker.execute {
                val pages = ScanBench.render(4)
                runOnUiThread {
                    when (mode) {
                        "ceiling" -> vm.benchCeiling(pages, counts.first())
                        "stream" -> vm.benchStreamCeiling(pages, counts.first(), intent.getBooleanExtra("bench_ocr", false))
                        "defer" -> vm.benchDeferAndIdentity(pages, counts, runs)
                        else -> vm.runBench(pages, counts, runs)
                    }
                }
            }
            return
        }
        vm.scanStarted()
        // Debug builds only, like the bench: a release ignores the extra and opens the camera.
        if (debuggable && intent?.getBooleanExtra("dummy_scan", false) == true) {
            worker.execute {
                val scan = DummyScan.render(vm.scanOcr)
                vm.storeScan(listOf(scan.jpeg), scan.ocrJson)
            }
            return
        }
        // The limit this device's memory allows, set by `scanStarted` just above (P5 part 5).
        val pageLimit = vm.scanPageLimit
        worker.execute {
            try {
                val sender = DocumentScanner.startScanIntent(this, pageLimit)
                runOnUiThread { launchScanner(sender) }
            } catch (e: Exception) {
                Log.e(TAG, "document scanner unavailable", e)
                runOnUiThread { vm.scanCancelled(getString(R.string.status_scanner_unavailable, e.message ?: "")) }
            }
        }
    }

    /**
     * Hand the scanner's IntentSender to [scanLauncher], on the main thread, some time after
     * [startScan] asked for it: Play services built it on the worker in between.
     *
     * This activity may be gone by now (rotated, backed out of, reclaimed), and a destroyed
     * activity's launcher is unregistered: `launch` on it throws `IllegalStateException`, here on
     * the main looper where the worker's `try` in [startScan] cannot reach. That was the one
     * crash 0.3.3 had in production. So the scan is launched only while the activity is started;
     * otherwise it is cancelled, which frees the view model the next activity shares. The `catch`
     * is for the race the state check cannot close, and ends the same way as a scanner that
     * could not be reached at all.
     */
    private fun launchScanner(sender: android.content.IntentSender) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            Log.w(TAG, "scan not launched: the activity is ${lifecycle.currentState}")
            vm.scanCancelled(getString(R.string.status_scan_not_started))
            return
        }
        try {
            scanLauncher.launch(IntentSenderRequest.Builder(sender).build())
        } catch (e: IllegalStateException) {
            Log.e(TAG, "document scanner unavailable", e)
            vm.scanCancelled(getString(R.string.status_scanner_unavailable, e.message ?: ""))
        }
    }

    private fun onScanResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK) {
            vm.scanCancelled()
            return
        }
        val pages = try {
            DocumentScanner.pageUris(data)
        } catch (e: Exception) {
            Log.e(TAG, "scan result unreadable", e)
            vm.scanCancelled(getString(R.string.status_build_failed, e.message ?: ""))
            return
        }
        if (pages == null) vm.scanCancelled() else vm.storeCaptured(pages, vm.scanOcr)
    }

    // ---- folders -------------------------------------------------------------------------

    private fun pickFolder(purpose: FolderPurpose) {
        if (vm.busy) return
        vm.folderRequested(purpose)
        try {
            folderLauncher.launch(null)
        } catch (e: Exception) {
            Log.e(TAG, "no folder picker", e)
            vm.folderChosen(null)
        }
    }

    private fun onFolderChosen(uri: Uri?) {
        if (uri == null) {
            vm.folderChosen(null)
            return
        }
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: Exception) {
            Log.w(TAG, "could not persist access to $uri", e)
        }
        vm.folderChosen(Folder(uri.toString(), folderLabel(uri)))
    }

    /** "Internal/Documents/Scans" from a tree URI such as `primary:Documents/Scans`. */
    private fun folderLabel(uri: Uri): String {
        val id = try {
            DocumentsContract.getTreeDocumentId(uri)
        } catch (e: Exception) {
            return uri.lastPathSegment ?: uri.toString()
        }
        val volume = id.substringBefore(':')
        val path = id.substringAfter(':', "")
        val where = when {
            volume == "primary" -> getString(R.string.folder_internal)
            uri.authority == "com.android.externalstorage.documents" -> getString(R.string.folder_card, volume)
            else -> uri.authority?.substringAfterLast('.')?.replaceFirstChar { it.uppercase() } ?: volume
        }
        return if (path.isEmpty()) where else "$where/$path"
    }

    // ---- export --------------------------------------------------------------------------

    /**
     * The file handed to the picker lives on the view model, not here (P4 part 3). It used to
     * be a field of this activity, and the activity does not survive a rotation, the move
     * between phone and DeX, or the system reclaiming memory while the picker is in front: the
     * result then arrived with nothing to copy, the export was reported as cancelled, and the
     * user was left with the 0-byte document the picker had already created for them.
     *
     * The view model carries the file across a configuration change. It does not carry it
     * across the process being killed, which is what reclaiming memory means in practice: see
     * [ScannerViewModel.pendingExport] for what happens then and why that is left as it is.
     */
    private fun startExport(id: String) {
        vm.prepareExport(id) { _, name ->
            try {
                exportLauncher.launch(name)
            } catch (e: Exception) {
                Log.e(TAG, "no document picker", e)
                vm.exportFinished(false, getString(R.string.status_no_picker, e.message ?: ""))
            }
        }
    }

    /**
     * Share: the same prepared export copy, offered to the apps on the phone instead of written
     * into a folder (P16). Before this there was no way at all to hand a scan to another app, and
     * a PDF workbench whose only way in is being sent a document — no launcher activity of any
     * kind — could not be reached from 4PDFs however the user tried.
     *
     * Three things about the intent:
     *
     *  - **`EXTRA_TITLE` goes on the send intent, not on the chooser.** On the send intent it is
     *    the document's title, which a receiving app may offer as its name; on a chooser intent
     *    the same extra is the chooser dialog's own heading, and the file name is not that.
     *  - **The read grant is on both.** The inner intent's grant is the one the chosen app gets,
     *    and the system's own record of it was read on the emulator: one URI, read only, held by
     *    the activity the user picked. The chooser's own flag is what the platform asks for so
     *    that the share sheet may read the document for its preview; whether the sheet manages
     *    without it was not measured.
     *  - **The URI is a `FileProvider` one** over `cache/exports/` alone (`export_paths.xml`).
     *    A `file://` URI has not been allowed out of an app since API 24, and the cache copy is
     *    the only thing 4PDFs ever shows another app.
     *
     * **The name the other app shows is the cache copy's own file name**, not `EXTRA_TITLE` and
     * not the provider's `_display_name`: `ExportCache` has the measurement, and is why the copy
     * is written under the scan's name rather than `export-<id>.pdf`.
     *
     * [ScannerViewModel.shareOffered] says why the end of this is not [ScannerViewModel.exportFinished]:
     * the copy stays, and a chooser that opened is not an export that succeeded.
     */
    private fun startShare(id: String) {
        vm.prepareExport(id) { file, name ->
            try {
                val uri = FileProvider.getUriForFile(this, "$packageName.exports", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TITLE, name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(
                    Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                )
                vm.shareOffered(getString(R.string.status_choose_app))
            } catch (e: Exception) {
                // No chooser at all, or a provider that cannot name the file. The copy is of no
                // use to anyone now, so this ends the export the ordinary way and it goes.
                Log.e(TAG, "the PDF could not be offered to another app", e)
                vm.exportFinished(false, getString(R.string.status_no_share, e.message ?: ""))
            }
        }
    }

    private fun onExportTarget(uri: Uri?) {
        val source = vm.pendingExport
        if (uri == null) {
            // The user backed out: the picker created nothing, so there is nothing to tidy.
            vm.exportFinished(false, getString(R.string.status_export_cancelled))
            return
        }
        if (source == null || !source.isFile) {
            // Two provider calls, so not on the main thread; the message goes back to it.
            worker.execute {
                removeUnwrittenDestination(uri)
                runOnUiThread { vm.exportFinished(false, getString(R.string.status_export_cancelled)) }
            }
            return
        }
        worker.execute {
            try {
                val out = contentResolver.openOutputStream(uri, "wt")
                    ?: throw IllegalStateException("could not open $uri for writing")
                out.use { sink -> source.inputStream().use { it.copyTo(sink) } }
                val message = getString(R.string.status_saved, source.length() / 1024, displayName(uri))
                runOnUiThread { vm.exportFinished(true, message) }
            } catch (e: Exception) {
                Log.e(TAG, "export failed", e)
                removeUnwrittenDestination(uri)
                runOnUiThread { vm.exportFinished(false, getString(R.string.status_export_failed, e.message ?: "")) }
            }
        }
    }

    /**
     * Remove the document the picker created when nothing was written into it. `CreateDocument`
     * makes the file before this app ever sees the result, so a failed export otherwise leaves
     * an empty PDF exactly where the user asked for their scan.
     *
     * Only an empty document is removed. The stream above is opened `"wt"`, so a copy that died
     * part way through has already truncated whatever was there, and deleting the remains of
     * someone else's file on a guess would be the worse mistake of the two. A failure that
     * leaves bytes behind keeps them, and the status line says the export failed.
     */
    private fun removeUnwrittenDestination(uri: Uri) {
        try {
            if (sizeOf(uri) != 0L) return
            if (!DocumentsContract.deleteDocument(contentResolver, uri)) {
                Log.w(TAG, "the empty export destination $uri could not be deleted")
            }
        } catch (e: Exception) {
            // Some providers refuse deletion (read-only trees, a provider without
            // FLAG_SUPPORTS_DELETE). Nothing more can be done from here, and an empty file is
            // not worth failing the message the user is about to read.
            Log.w(TAG, "the empty export destination $uri could not be deleted", e)
        }
    }

    /** The size of a document, or -1 when the provider will not say. */
    private fun sizeOf(uri: Uri): Long {
        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.SIZE)
                if (i >= 0 && !c.isNull(i)) return c.getLong(i)
            }
        }
        return -1L
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) c.getString(i)?.let { return it }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "no display name for $uri", e)
        }
        return uri.lastPathSegment ?: uri.toString()
    }
}
