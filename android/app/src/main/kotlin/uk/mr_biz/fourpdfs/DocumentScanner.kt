package uk.mr_biz.fourpdfs

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * ML Kit Document Scanner (Google Play services) plus bundled text recognition.
 *
 * Scanning needs Play services: the scanner module is downloaded by Play services on first
 * use. Recognition uses the bundled Latin model, so it needs no download and no network.
 */
object DocumentScanner {

    private const val TAG = "DocumentScanner"

    /**
     * Hard upper bound on pages per scan (the scanner requires some limit). No device is
     * offered more; what a device is offered is `PageLimit.forHeap`, which this clamps.
     */
    const val MAX_PAGE_LIMIT = 500

    class Scan(val pages: List<ByteArray>, val ocrJson: String)

    /** Build the scanner intent on a background thread; the caller launches the IntentSender. */
    fun startScanIntent(activity: Activity, pageLimit: Int): android.content.IntentSender {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(pageLimit)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        val scanner = GmsDocumentScanning.getClient(options)
        return Tasks.await(scanner.getStartScanIntent(activity))
    }

    /**
     * The scanner result's pages, in order, as the scanner left them in the app's cache;
     * null when it carries none. The caller reads them one at a time
     * (`ScannerViewModel.storeCaptured`), so a long scan is never held in memory whole.
     */
    fun pageUris(data: Intent?): List<Uri>? {
        val result = GmsDocumentScanningResult.fromActivityResultIntent(data) ?: return null
        val pages = result.pages ?: return null
        return pages.map { it.imageUri }.ifEmpty { null }
    }

    /** Where the time of one [read] went, for the timing bench (`ScanBench`). */
    class Timing {
        /** Creating and closing the recogniser client. */
        var clientNs = 0L
        /** Per page: decoding the pixels (OCR on) or only the header (OCR off). */
        val decodeNs = ArrayList<Long>()
        /** Per page: ML Kit's recognise call, wall time. */
        val recogniseNs = ArrayList<Long>()
        /** Process CPU time spent inside the recognise calls, all threads. */
        var recogniseCpuMs = 0L
    }

    /** [ocr] over pages held in memory (the bench and the dummy scan). */
    @Throws(IOException::class)
    fun read(jpegs: List<ByteArray>, ocr: Boolean, timing: Timing? = null): Scan =
        Scan(jpegs, ocr(jpegs.size, { jpegs[it] }, ocr, timing))

    /**
     * Run OCR on each of [count] pages when [ocr] is on and build the SPEC.md 2.3 payload;
     * with [ocr] off the recogniser is never created and every page has no words. [page]
     * loads one page at a time, so only one is held at once.
     *
     * The JPEG bytes are passed through untouched. OCR runs on the decoded raw pixel grid
     * (`BitmapFactory` ignores EXIF orientation, as PDF viewers do), so the word boxes match
     * the image the PDF embeds.
     */
    @Throws(IOException::class)
    fun ocr(count: Int, page: (Int) -> ByteArray, ocr: Boolean, timing: Timing? = null): String {
        var t = SystemClock.elapsedRealtimeNanos()
        val recognizer = if (ocr) TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) else null
        timing?.let { it.clientNs += SystemClock.elapsedRealtimeNanos() - t }
        try {
            val pageJson = JSONArray()
            for (index in 0 until count) {
                val jpeg = page(index)
                val words = JSONArray()
                t = SystemClock.elapsedRealtimeNanos()
                val (w, h) = if (recognizer == null) {
                    // No OCR: only the size the payload needs, without decoding the pixels.
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("page $index is not a decodable JPEG")
                    timing?.decodeNs?.add(SystemClock.elapsedRealtimeNanos() - t)
                    bounds.outWidth to bounds.outHeight
                } else {
                    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                        ?: throw IOException("page $index is not a decodable JPEG")
                    timing?.decodeNs?.add(SystemClock.elapsedRealtimeNanos() - t)
                    try {
                        t = SystemClock.elapsedRealtimeNanos()
                        val cpu = Process.getElapsedCpuTime()
                        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)))
                        timing?.let {
                            it.recogniseNs.add(SystemClock.elapsedRealtimeNanos() - t)
                            it.recogniseCpuMs += Process.getElapsedCpuTime() - cpu
                        }
                        // The recogniser's own grouping goes with each word: the engine keeps its
                        // lines (which follow a curled page's slope) instead of inferring them.
                        var lineId = 0
                        text.textBlocks.forEachIndexed { blockId, block ->
                            for (line in block.lines) {
                                for (element in line.elements) {
                                    val box = element.boundingBox ?: continue
                                    if (element.text.isBlank()) continue
                                    words.put(
                                        JSONObject()
                                            .put("text", element.text)
                                            .put("left", box.left)
                                            .put("top", box.top)
                                            .put("right", box.right)
                                            .put("bottom", box.bottom)
                                            .put("line", lineId)
                                            .put("block", blockId)
                                    )
                                }
                                lineId++
                            }
                        }
                        bitmap.width to bitmap.height
                    } finally {
                        bitmap.recycle()
                    }
                }
                pageJson.put(
                    JSONObject()
                        .put("index", index)
                        .put("image_width_px", w)
                        .put("image_height_px", h)
                        .put("words", words)
                )
                Log.i(TAG, "page $index: ${words.length()} words, ${jpeg.size} bytes")
            }
            return JSONObject().put("version", 1).put("pages", pageJson).toString()
        } finally {
            t = SystemClock.elapsedRealtimeNanos()
            recognizer?.close()
            timing?.let { it.clientNs += SystemClock.elapsedRealtimeNanos() - t }
        }
    }
}
