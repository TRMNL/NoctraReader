package app.noctra.feature.reader

import app.noctra.core.CoreException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRetryTest {

    @Test
    fun `waits grow then settle at thirty seconds`() {
        assertEquals(listOf(2, 4, 8, 16, 30, 30, 30), (0..6).map(::autoRetryDelaySecs))
        assertEquals(30, autoRetryDelaySecs(500))
    }

    @Test
    fun `network and image failures retry by themselves`() {
        assertTrue(CoreException.Network("timed out").worthAutoRetry())
        assertTrue(CoreException.Image("truncated").worthAutoRetry())
        assertTrue(CoreException.Source("HTTP 503").worthAutoRetry())
        assertTrue(IllegalStateException("pages not loaded").worthAutoRetry())
    }

    @Test
    fun `browser checks and missing pages wait for the user`() {
        assertFalse(CoreException.Challenge("https://example.com").worthAutoRetry())
        assertFalse(CoreException.NotFound("page 4").worthAutoRetry())
        assertFalse(CoreException.Source("Failed to bypass Cloudflare").worthAutoRetry())
    }
}
