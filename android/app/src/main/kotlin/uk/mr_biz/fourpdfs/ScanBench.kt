package uk.mr_biz.fourpdfs

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * Pages for the timing bench (`ScannerViewModel.runBench`): a typed letter rendered at the
 * size the document scanner delivers an A4 sheet (2030 x 2874 px, about 245 dpi, as the
 * real captures of 2026-10-14 measured), so the recogniser has a real page's work. No
 * real document is used. Pages are fixed by their seed, so every run reads the same pixels.
 */
object ScanBench {

    const val WIDTH = 2030
    const val HEIGHT = 2874
    private const val MARGIN = 245f // one inch
    private const val TEXT_SIZE = 38f // 11 pt at 245 dpi
    private const val LINE = TEXT_SIZE * 1.45f

    private val vocabulary = (
        "the of and to in a is that for it as was with be by on not he this are or his from at " +
            "which but have an they you were her she there been one all we their has would when " +
            "your invoice order account payment reference date amount period service review letter " +
            "notice please contact office address telephone balance due received thank enclosed " +
            "statement annual charge discount reduction product item April March 2026 £98.76 " +
            "1,234.56 within days writing information decision further details below above"
        ).split(' ')

    /** [count] different pages, as JPEG bytes. */
    fun render(count: Int): List<ByteArray> = (1..count).map { page(it) }

    private fun page(seed: Int): ByteArray {
        val random = Random(seed)
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(246, 245, 240))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(25, 25, 25)
            textSize = TEXT_SIZE
        }
        var y = MARGIN + LINE
        while (y < HEIGHT - MARGIN) {
            // Paragraphs: a short last line, then a blank line.
            val paragraphEnd = random.nextInt(6) == 0
            val sb = StringBuilder()
            val limit = (WIDTH - 2 * MARGIN) * (if (paragraphEnd) random.nextFloat() * 0.6f + 0.2f else 1f)
            while (true) {
                val word = vocabulary[random.nextInt(vocabulary.size)]
                val next = if (sb.isEmpty()) word else "$sb $word"
                if (paint.measureText(next) > limit) break
                sb.clear().append(next)
            }
            canvas.drawText(sb.toString(), MARGIN, y, paint)
            y += if (paragraphEnd) LINE * 2 else LINE
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
