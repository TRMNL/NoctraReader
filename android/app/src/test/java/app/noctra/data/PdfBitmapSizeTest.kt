package app.noctra.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfBitmapSizeTest {
    @Test
    fun portraitPagesGetTheAskedWidth() {
        // An A4 page is 595 × 842 points.
        assertEquals(1600 to 2264, pdfBitmapSize(595, 842, 1600))
        assertEquals(480 to 679, pdfBitmapSize(595, 842, 480))
    }

    @Test
    fun spreadsGetHalfAsWideAgain() {
        val (w, h) = pdfBitmapSize(1190, 842, 1600)
        assertEquals(2400, w)
        assertEquals(1698, h)
    }

    @Test
    fun longPagesStayUnderTheMemoryCap() {
        // A webtoon strip exported as one tall page.
        val (w, h) = pdfBitmapSize(800, 40_000, 1600)
        assertTrue("$w × $h", w.toLong() * h <= 8_000_000L + w + h)
        assertTrue(w in 300..1600)
    }

    @Test
    fun oddSizesDontBreak() {
        val (w, h) = pdfBitmapSize(0, 0, 1600)
        assertTrue(w >= 1 && h >= 1)
    }
}
