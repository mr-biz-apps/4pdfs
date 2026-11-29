package uk.mr_biz.fourpdfs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.mr_biz.fourpdfs.DocumentScanner

class PageLimitTest {
    private val mib = 1024L * 1024L
    private val capture = PageLimit.ASSUMED_CAPTURE_BYTES

    /** The one capture size that has been measured: the emulator's own test page. */
    private val emulatorPage = 802_535L

    @Test
    fun aLargeHeapIsHeldToTheScannersOwnMaximum() {
        assertEquals(500, DocumentScanner.MAX_PAGE_LIMIT)
        assertEquals(500, PageLimit.forHeap(16_384 * mib, capture))
        assertEquals(500, PageLimit.forHeap(Long.MAX_VALUE, capture))
        // The first heap that reaches it, and the last that does not.
        val reaches = 500 * PageLimit.HEAP_PER_CAPTURE * capture
        assertEquals(500, PageLimit.forHeap(reaches, capture))
        assertEquals(499, PageLimit.forHeap(reaches - 1, capture))
    }

    @Test
    fun aSmallHeapStillScansTwentyPages() {
        assertEquals(20, PageLimit.MIN)
        assertEquals(20, PageLimit.forHeap(48 * mib, capture))
        assertEquals(20, PageLimit.forHeap(1, capture))
        // The last heap held up to twenty, and the first that earns one more.
        val earns = 21 * PageLimit.HEAP_PER_CAPTURE * capture
        assertEquals(20, PageLimit.forHeap(earns - 1, capture))
        assertEquals(21, PageLimit.forHeap(earns, capture))
    }

    @Test
    fun aMiddlingHeapGivesThePagesThatFit() {
        // What the app allows, with a capture taken to be 1.2 MiB: above every one of the 47
        // read off a real phone (the largest was 1,125,497 bytes).
        assertEquals(1_258_291L, capture)
        assertTrue(capture > 1_125_497L)
        assertEquals(40, PageLimit.forHeap(192 * mib, capture))
        assertEquals(53, PageLimit.forHeap(256 * mib, capture))
        assertEquals(106, PageLimit.forHeap(512 * mib, capture))
        // What the same arithmetic gives for the emulator's measured page, on its 192 MB
        // limit, where 170 pages built at the default output and 180 did not.
        assertEquals(62, PageLimit.forHeap(192 * mib, emulatorPage))
        assertEquals(83, PageLimit.forHeap(256 * mib, emulatorPage))
        assertEquals(167, PageLimit.forHeap(512 * mib, emulatorPage))
        // What it allows fits: the pages at the multiplier are never more than the heap.
        for (heapMib in listOf(64L, 128L, 192L, 256L, 384L, 512L, 1024L)) {
            val pages = PageLimit.forHeap(heapMib * mib, capture)
            assertTrue("$heapMib MB", pages * PageLimit.HEAP_PER_CAPTURE * capture <= heapMib * mib || pages == PageLimit.MIN)
        }
        // Larger captures mean fewer pages, never more.
        assertEquals(31, PageLimit.forHeap(192 * mib, 2 * emulatorPage))
        assertEquals(53, PageLimit.forHeap(512 * mib, 2 * capture))
        assertTrue(PageLimit.forHeap(192 * mib, 3_000_000) <= PageLimit.forHeap(192 * mib, 1_000_000))
    }

    @Test
    fun moreHeapNeverMeansFewerPages() {
        var last = 0
        var heap = 0L
        while (heap <= 4096 * mib) {
            val pages = PageLimit.forHeap(heap, capture)
            assertTrue("at $heap", pages >= last)
            last = pages
            heap += 16 * mib
        }
        assertEquals(500, last)
    }

    @Test
    fun nonsenseStillGivesAtLeastTwenty() {
        for (heap in listOf(0L, -1L, Long.MIN_VALUE)) {
            assertEquals("heap $heap", 20, PageLimit.forHeap(heap, capture))
        }
        for (bytes in listOf(0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE)) {
            assertEquals("capture $bytes", 20, PageLimit.forHeap(192 * mib, bytes))
        }
        assertEquals(20, PageLimit.forHeap(0, 0))
        // A one-byte capture is nonsense the other way: it is held to the maximum, not past it.
        assertEquals(500, PageLimit.forHeap(Long.MAX_VALUE, 1))
        // And an upper limit below the lower one cannot push the answer under twenty.
        assertEquals(20, PageLimit.forHeap(192 * mib, capture, max = 0))
        assertEquals(20, PageLimit.forHeap(192 * mib, capture, max = -5))
    }
}
