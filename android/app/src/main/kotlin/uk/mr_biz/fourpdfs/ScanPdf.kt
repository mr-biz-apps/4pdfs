package uk.mr_biz.fourpdfs

/**
 * The Rust PDF engine (`crates/scan-jni`, `libfourpdfs.so`): pure functions over the scanner's
 * JPEGs and the OCR JSON (SPEC.md 2.3). Errors arrive as [RuntimeException]s with the engine's
 * message. Call from a worker thread; building decodes and re-encodes every page.
 *
 * `optionsJson` is the engine's `BuildOptions`: `{"page_size":"A4"|"Letter"|"Dpi300",
 * "image_mode":"Gray"|"BlackWhite"|"Color","jpeg_quality":60,"max_dpi":200|null,
 * "split_spreads":false,"title":null}`; omitted fields take the defaults shown.
 */
object ScanPdf {
    init {
        System.loadLibrary("fourpdfs")
    }

    /** The engine's name and version, for the log. */
    @JvmStatic
    external fun version(): String

    /**
     * What a scan becomes under the options, without decoding an image:
     * `{"captures":N,"pdf_pages":N,"words":N,"preview":"first words"}`.
     */
    @JvmStatic
    external fun describe(captureCount: Int, ocrJson: String, optionsJson: String): String

    /** The searchable PDF for the pages (one JPEG per capture) and their OCR. */
    @JvmStatic
    external fun buildPdf(pages: Array<ByteArray>, ocrJson: String, optionsJson: String): ByteArray
}
