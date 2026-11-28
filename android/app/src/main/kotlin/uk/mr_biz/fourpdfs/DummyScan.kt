package uk.mr_biz.fourpdfs

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * A stand-in for the scanner and OCR (Phase 3): renders a page of text to a JPEG and reports
 * every word's bounding box in the SPEC.md 2.3 payload format, exactly as ML Kit would.
 * With [render]'s `ocr` off the page has no words, as a real scan with OCR off.
 */
object DummyScan {

    class Result(val jpeg: ByteArray, val ocrJson: String)

    private const val WIDTH = 1240
    private const val HEIGHT = 1754 // A4 at 150 dpi
    private const val MARGIN = 120f

    private val lines = listOf(
        Pair(56f, "Dummy scan from Kotlin"),
        Pair(40f, "Customer: Ångström Ltd"),
        Pair(40f, "Total 1,234.56 EUR"),
        Pair(32f, "Thank you for your business"),
    )

    fun render(ocr: Boolean = true): Result {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(245, 245, 245))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 20, 20) }

        val words = JSONArray()
        var baseline = MARGIN + 60f
        for ((size, text) in lines) {
            paint.textSize = size
            var x = MARGIN
            val bounds = Rect()
            for (word in text.split(' ')) {
                canvas.drawText(word, x, baseline, paint)
                paint.getTextBounds(word, 0, word.length, bounds)
                if (ocr) words.put(
                    JSONObject()
                        .put("text", word)
                        .put("left", (x + bounds.left).toInt())
                        .put("top", (baseline + bounds.top).toInt())
                        .put("right", (x + bounds.right).toInt())
                        .put("bottom", (baseline + bounds.bottom).toInt())
                )
                x += paint.measureText(word) + size / 2
            }
            baseline += size * 2
        }

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bitmap.recycle()

        val page = JSONObject()
            .put("index", 0)
            .put("image_width_px", WIDTH)
            .put("image_height_px", HEIGHT)
            .put("words", words)
        val payload = JSONObject()
            .put("version", 1)
            .put("pages", JSONArray().put(page))
        return Result(out.toByteArray(), payload.toString())
    }
}
