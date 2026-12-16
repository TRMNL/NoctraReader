package app.noctra

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import app.noctra.core.CoreConfig
import app.noctra.core.NoctraCore
import app.noctra.data.Settings
import app.noctra.data.UserMessages
import app.noctra.data.WebViewFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency container. Everything the UI needs hangs off this object,
 * created once in [NoctraApplication].
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    /** Application-lifetime scope for work that must outlive a screen. */
    val scope = CoroutineScope(SupervisorJob())

    /**
     * Read here, on the main thread, while the container is created. Reading it
     * for the first time loads WebView *on the main thread*, so doing it inside
     * the lazy [core] from a background thread deadlocks with a main thread that
     * is waiting for [core].
     */
    private val userAgent: String = webViewUserAgent(appContext)

    /** The Rust core. First access opens the database, so do it off the main thread. */
    val core: NoctraCore by lazy {
        NoctraCore(
            CoreConfig(
                dataDir = appContext.filesDir.resolve("core").absolutePath,
                cacheDir = appContext.cacheDir.resolve("core").absolutePath,
                appVersion = BuildConfig.VERSION_NAME.removeSuffix("-debug"),
                updateRepo = BuildConfig.GITHUB_REPO,
                defaultPluginRepo = BuildConfig.PLUGIN_REPO,
                malClientId = BuildConfig.MAL_CLIENT_ID,
                malRedirectUri = BuildConfig.MAL_REDIRECT_URI,
                // Same UA as the WebView, so anti-bot cookies solved there stay valid.
                userAgent = userAgent,
            ),
        ).also { it.setBrowserFetcher(WebViewFetcher(appContext, userAgent)) }
    }

    val settings: Settings by lazy { Settings(core, scope) }

    /** App-wide snackbar messages. */
    val messages = UserMessages()
}

/**
 * The WebView's user agent, cached per WebView version: loading WebView to ask
 * for it costs a noticeable amount of startup time.
 */
private fun webViewUserAgent(context: Context): String {
    val prefs = context.getSharedPreferences("webview", Context.MODE_PRIVATE)
    val key = "user_agent:" + WebView.getCurrentWebViewPackage()?.versionName.orEmpty()
    prefs.getString(key, null)?.let { return it }
    return WebSettings.getDefaultUserAgent(context).also { ua -> prefs.edit().clear().putString(key, ua).apply() }
}
