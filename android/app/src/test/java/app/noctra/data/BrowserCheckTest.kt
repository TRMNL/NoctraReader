package app.noctra.data

import app.noctra.core.CoreException
import eu.kanade.tachiyomi.network.HttpException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCheckTest {

    private val site = "https://example.com"

    @Test
    fun `the core's challenge error is a check at its own address`() {
        val e = CoreException.Challenge("https://example.com/series/1")
        assertEquals(BrowserCheck.Needed, e.browserCheck)
        assertEquals("https://example.com/series/1", e.verifyUrl(site))
    }

    @Test
    fun `errors that talk about cloudflare are checks`() {
        listOf(
            CoreException.Source("parse error: page was <title>Just a moment...</title>"),
            CoreException.Plugin("Failed to bypass Cloudflare"),
            CoreException.Source("HTTP 403: Open in WebView to verify"),
            IOException("wrapper", IOException("captcha required")),
        ).forEach { e ->
            assertEquals(e.toString(), BrowserCheck.Needed, e.browserCheck)
            assertEquals(site, e.verifyUrl(site))
            assertTrue(e.userMessage().contains("Cloudflare"))
        }
    }

    @Test
    fun `an address in the error wins over the source's site`() {
        val e = CoreException.Plugin("Cloudflare check at https://example.com/chapter/9. Try again")
        assertEquals("https://example.com/chapter/9", e.verifyUrl(site))
        assertEquals("https://example.com/chapter/9", e.challengeUrl)
    }

    @Test
    fun `forbidden and unavailable might be a check`() {
        listOf(
            CoreException.Source("HTTP 403: Forbidden"),
            CoreException.Source("HTTP 503: Service Unavailable"),
            HttpException(403),
            CoreException.Network("https://cdn.example.com/1.jpg returned 503"),
        ).forEach { e ->
            assertEquals(e.toString(), BrowserCheck.Possible, e.browserCheck)
            assertTrue(e.verifyUrl(site) != null)
        }
    }

    @Test
    fun `other failures are not checks`() {
        listOf(
            CoreException.Network("timed out"),
            CoreException.Source("HTTP 404: Not Found"),
            CoreException.NotFound("page 4"),
            IllegalStateException("pages 403 to 410 missing"),
        ).forEach { e ->
            assertEquals(e.toString(), BrowserCheck.None, e.browserCheck)
            assertNull(e.verifyUrl(site))
        }
    }

    @Test
    fun `no site and no address means no button`() {
        assertNull(CoreException.Source("HTTP 403: Forbidden").verifyUrl(null))
    }
}
