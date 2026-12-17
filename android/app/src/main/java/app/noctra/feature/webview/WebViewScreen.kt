package app.noctra.feature.webview

import app.noctra.ui.components.TopBarInsets
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import app.noctra.AppContainer
import app.noctra.data.io
import app.noctra.ui.navigation.appContainer
import kotlinx.coroutines.launch

/**
 * In-app browser used to pass anti-bot checks (Cloudflare and similar).
 *
 * The WebView shares the core's user agent. When the user leaves, or the
 * clearance cookie appears, its cookies are handed to the Rust core, so the
 * plugin's next request goes through.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewScreen(url: String, onDone: () -> Unit) {
    val container = appContainer()
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(url) }
    var loading by remember { mutableStateOf(true) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var finished by remember { mutableStateOf(false) }

    fun finish() {
        if (finished) return
        finished = true
        scope.launch {
            syncCookies(container, url, webView?.url)
            onDone()
        }
    }

    BackHandler {
        val wv = webView
        if (wv != null && wv.canGoBack()) wv.goBack() else finish()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = TopBarInsets,
                navigationIcon = { IconButton(onClick = ::finish) { Icon(Icons.Default.Close, "Close") } },
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = { TextButton(onClick = ::finish) { Text("Done") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.userAgentString = container.core.userAgent()
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                loading = true
                            }

                            override fun onPageFinished(view: WebView, pageUrl: String?) {
                                loading = false
                                title = view.title?.takeIf { it.isNotBlank() } ?: pageUrl.orEmpty()
                                // Close automatically once the challenge is solved.
                                val cookies = CookieManager.getInstance().getCookie(pageUrl).orEmpty()
                                val stillChallenging = view.title?.contains("Just a moment", ignoreCase = true) == true
                                if ("cf_clearance=" in cookies && !stillChallenging) finish()
                            }
                        }
                        loadUrl(url)
                        webView = this
                    }
                },
                onRelease = { it.destroy() },
            )
        }
    }
}

private suspend fun syncCookies(container: AppContainer, original: String, current: String?) {
    val manager = CookieManager.getInstance()
    manager.flush()
    io {
        listOfNotNull(original, current).distinct().forEach { pageUrl ->
            val cookies = manager.getCookie(pageUrl)
            if (!cookies.isNullOrBlank()) runCatching { container.core.setCookies(pageUrl, cookies) }
        }
    }
}
