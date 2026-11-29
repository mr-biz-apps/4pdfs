package uk.mr_biz.fourpdfs.data

import uk.mr_biz.fourpdfs.DocumentScanner

/**
 * How many pages one scan may have on this device (P5 part 5).
 *
 * The engine takes every page at once (`ScannerViewModel.finishStored`): while the PDF is
 * built every capture is on the Java heap, and the finished PDF comes back as one more array
 * on the same heap. So the heap limit sets how long a scan can be, and a scan over it fails
 * after the user has taken every page. The scanner was allowed 500 pages whatever the
 * device; this works the limit out from the device instead.
 *
 * **It is an estimate, made before any page exists, and it will be wrong in both
 * directions.** A capture's size varies with the camera, the light and the ink on the paper;
 * the PDF's share varies with the output settings. Too low costs the user a second scan; too
 * high costs them the whole scan, so every choice here errs low. When it is still too high
 * the scan fails and says so (`status_scan_too_long`).
 *
 * Pure arithmetic on purpose: the caller reads the heap, this only calculates, so the unit
 * tests can reach it.
 */
object PageLimit {

    /** The fewest pages a scan is ever limited to, however small the heap. */
    const val MIN = 20

    /**
     * Bytes in one capture. **Measured on the emulator, not on a phone**: the mean of the
     * bench's four pages (`ScanBench`: 2030 x 2874 px, JPEG quality 90; 735,539 to 878,413
     * bytes). Captures from a real scanner were not measured and may be larger; [HEAP_PER_CAPTURE]
     * is rounded up partly for that.
     */
    const val RIG_CAPTURE_BYTES = 802_535L

    /**
     * Java heap a scan needs for each page while its PDF is built, as a multiple of one
     * capture's bytes. The capture itself is 1. The rest is that page's share of the finished
     * PDF, measured on the same emulator and pages (29 Nov 2026) as a fraction of a capture:
     * 0.41 at the default output (greyscale, quality 60, 200 dpi), 1.00 for colour at the
     * original resolution, 1.90 for greyscale at quality 100, and 2.12 for colour at quality
     * 100 and 300 dpi, the heaviest found. That is 3.12 at worst, rounded up to 4 for captures
     * larger than the emulator's and for what the app itself holds (about 9 MB there).
     *
     * With the default output the emulator (192 MB limit) built 170 pages and failed at 180;
     * this allows it 62.
     *
     * **What this does not cover.** The engine's own copy of every capture, made as the pages
     * cross into it, and its working memory are native, not Java heap: the heap limit neither
     * sees nor bounds them, and no multiplier of it can stand for them. They did not fail on
     * the emulator at any count the Java heap allowed; they were not measured to their own
     * limit.
     */
    const val HEAP_PER_CAPTURE = 4L

    /**
     * The page limit for a Java heap limit of [maxHeapBytes] when a capture is about
     * [captureBytes]: the pages that fit, never fewer than [MIN], never more than [max].
     * A heap or a capture size that is zero, negative or absurd still gives a limit in that
     * range; nothing here can return 0 or a negative.
     */
    fun forHeap(maxHeapBytes: Long, captureBytes: Long, max: Int = DocumentScanner.MAX_PAGE_LIMIT): Int {
        val top = maxOf(max, MIN)
        if (maxHeapBytes <= 0 || captureBytes <= 0) return MIN
        // Divided in two steps so that no product can overflow.
        val pages = maxHeapBytes / HEAP_PER_CAPTURE / captureBytes
        return pages.coerceIn(MIN.toLong(), top.toLong()).toInt()
    }
}
