package app.noctra.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class PageActionsTest {
    private fun bytes(vararg parts: Any): ByteArray = parts.flatMap { p ->
        when (p) {
            is String -> p.toByteArray(Charsets.US_ASCII).toList()
            is Int -> listOf(p.toByte())
            else -> error("unexpected")
        }
    }.toByteArray()

    @Test
    fun `image type comes from the first bytes`() {
        assertEquals("image/jpeg" to "jpg", imageTypeOf(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals("image/png" to "png", imageTypeOf(bytes(0x89, "PNG", 0x0D, 0x0A)))
        assertEquals("image/webp" to "webp", imageTypeOf(bytes("RIFF", 0, 0, 0, 0, "WEBPVP8 ")))
        assertEquals("image/gif" to "gif", imageTypeOf(bytes("GIF89a")))
        assertEquals("image/avif" to "avif", imageTypeOf(bytes(0, 0, 0, 0x20, "ftypavif")))
        // Unknown or too short: JPEG, which every gallery opens.
        assertEquals("image/jpeg" to "jpg", imageTypeOf(bytes("??")))
        assertEquals("image/jpeg" to "jpg", imageTypeOf(ByteArray(0)))
    }

    @Test
    fun `file names are safe and number pages from one`() {
        assertEquals("Solo Leveling - Chapter 12 - p5", pageFileName("Solo Leveling", "Chapter 12", 4))
        assertEquals("A B - Ch. 1 C - p1", pageFileName("A/B", "Ch. 1: C?", 0))
        assertEquals("Series - p3", pageFileName("Series", "  ", 2))
        assertEquals(120, pageFileName("x".repeat(300), "y", 0).length)
    }
}
