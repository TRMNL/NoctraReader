package app.noctra.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import android.net.Uri
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.noctra.BuildConfig
import app.noctra.core.BrowserFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/**
 * Loads pages for the Rust core in an invisible WebView.
 *
 * Some sites answer every non-browser client with an anti-bot challenge on
 * certain pages. A real browser engine passes those checks like any visitor,
 * so the core asks this class for the page's HTML instead. Nothing is shown
 * to the user; images are not loaded.
 */
class WebViewFetcher(
    private val context: Context,
    /** The core's current user agent: a custom one can be set while the app runs. */
    private val userAgent: () -> String,
) : BrowserFetcher {

    /** One page at a time: each load creates its own WebView. */
    private val lock = Mutex()

    override fun fetchHtml(url: String): String? {
        // Blocking the main thread here would deadlock: the WebView runs there.
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return runBlocking {
            lock.withLock {
                withTimeoutOrNull(TIMEOUT_MS) { withContext(Dispatchers.Main) { load(url) } }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun load(url: String): String {
        val webView = WebView(context.applicationContext)
        try {
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                userAgentString = userAgent()
                loadsImagesAutomatically = false
                blockNetworkImage = true
            }
            webView.webViewClient = LeanClient(siteOf(Uri.parse(url)))
            webView.loadUrl(url)
            // Poll until the real page (not the challenge) has been parsed.
            while (true) {
                delay(POLL_MS)
                webView.evaluate(READY_PAGE_HTML)?.let { html ->
                    if (BuildConfig.DEBUG) Log.d(TAG, "loaded $url (${html.length} chars)")
                    return html
                }
            }
        } finally {
            webView.stopLoading()
            webView.destroy()
        }
    }

    /** Runs [script] and returns its result if it is a string, else null. */
    private suspend fun WebView.evaluate(script: String): String? = suspendCancellableCoroutine { cont ->
        evaluateJavascript(script) { json ->
            // The result arrives JSON-encoded: "null" or a quoted string.
            cont.resume(runCatching { JSONTokener(json).nextValue() as? String }.getOrNull())
        }
    }

    /**
     * Loads only what the page itself needs: the document and the site's own
     * scripts (challenges run on them). Ads, analytics, fonts, styles and media
     * are answered with an empty response, which is most of a page's load time.
     */
    private class LeanClient(private val site: String?) : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (request.isForMainFrame) return null
            val uri = request.url
            val host = uri.host.orEmpty()
            val ownSite = site != null && siteOf(uri) == site
            val challenge = host.endsWith("challenges.cloudflare.com")
            val path = uri.path.orEmpty().lowercase()
            val decoration = SKIPPED_EXTENSIONS.any(path::endsWith)
            return if ((ownSite || challenge) && !decoration) null else emptyResponse()
        }
    }

    private companion object {
        const val TAG = "WebViewFetcher"
        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 150L

        val SKIPPED_EXTENSIONS = listOf(
            ".css", ".woff", ".woff2", ".ttf", ".otf", ".png", ".jpg", ".jpeg", ".webp", ".gif", ".avif", ".svg",
            ".ico", ".mp4", ".webm", ".mp3",
        )

        fun emptyResponse() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

        /** The registrable part of a host, roughly: the last two labels (`cdn.example.com` → `example.com`). */
        fun siteOf(uri: Uri): String? = uri.host?.split('.')?.takeLast(2)?.joinToString(".")

        /**
         * The page's HTML once it has been parsed and is not a challenge page;
         * null otherwise. Waiting for "interactive" rather than "complete"
         * skips the wait for late scripts and frames. The WebView starts on an
         * empty about:blank document. Challenge pages define `_cf_chl_opt` or
         * use the "Just a moment..." title.
         */
        const val READY_PAGE_HTML = """
            (function () {
              if (location.href === 'about:blank' || document.readyState === 'loading') return null;
              if (!document.body || document.body.childElementCount === 0) return null;
              if (typeof window._cf_chl_opt !== 'undefined') return null;
              if (document.title === 'Just a moment...') return null;
              return document.documentElement.outerHTML;
            })()
        """
    }
}
