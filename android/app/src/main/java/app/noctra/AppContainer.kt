package app.noctra

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import app.noctra.core.CoreConfig
import app.noctra.core.NoctraCore
import app.noctra.data.DataSaver
import app.noctra.data.LocalFolder
import app.noctra.data.Settings
import app.noctra.data.UserDataFolder
import app.noctra.data.ThemeStore
import app.noctra.data.UserMessages
import app.noctra.data.WebViewFetcher
import app.noctra.extensions.ExtensionRunner
import app.noctra.extensions.Injection
import app.noctra.feature.sync.DeviceSync
import eu.kanade.tachiyomi.network.NetworkHelper
import app.noctra.ui.navigation.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Manual dependency container. Everything the UI needs hangs off this object,
 * created once in [NoctraApplication].
 */
class AppContainer(context: Context) {
    val context: Context = context.applicationContext

    /** Application-lifetime scope for work that must outlive a screen. */
    val scope = CoroutineScope(SupervisorJob())

    /**
     * Read here, on the main thread, while the container is created. Reading it
     * for the first time loads WebView *on the main thread*, so doing it inside
     * the lazy [core] from a background thread deadlocks with a main thread that
     * is waiting for [core].
     */
    private val userAgent: String = webViewUserAgent(context)

    /** The HTTP client Mihon extensions use, with the app's user agent and the WebView's cookies. */
    val network: NetworkHelper by lazy { NetworkHelper(this.context).apply { userAgent = { core.userAgent() } } }

    /** Installs and runs Mihon extensions for the core. */
    val extensions: ExtensionRunner by lazy {
        Injection.register(this.context, network)
        ExtensionRunner(this.context, network)
    }

    /** The folder chosen for the Local files source. */
    val localFolder = LocalFolder(context)

    /** The folder that keeps downloads, library and settings through a reinstall. */
    val dataFolder = UserDataFolder(context)

    /** The Rust core. First access opens the database, so do it off the main thread. */
    val core: NoctraCore by lazy {
        NoctraCore(
            CoreConfig(
                dataDir = context.filesDir.resolve("core").absolutePath,
                cacheDir = context.cacheDir.resolve("core").absolutePath,
                appVersion = BuildConfig.VERSION_NAME.removeSuffix("-debug"),
                updateRepo = BuildConfig.GITHUB_REPO,
                defaultPluginRepo = BuildConfig.PLUGIN_REPO,
                defaultThemeRepo = BuildConfig.THEME_REPO,
                malClientId = BuildConfig.MAL_CLIENT_ID,
                malRedirectUri = BuildConfig.MAL_REDIRECT_URI,
                anilistClientId = BuildConfig.ANILIST_CLIENT_ID,
                // Same UA as the WebView, so anti-bot cookies solved there stay valid.
                // A custom one from Settings > Advanced replaces it in both.
                userAgent = userAgent,
            ),
        ).also { core ->
            core.setBrowserFetcher(WebViewFetcher(context) { core.userAgent() })
            core.setLocalStorage(localFolder)
            if (dataFolder.isUsable) core.setDataFolder(dataFolder)
            core.setExtensionHost(extensions)
        }
    }

    /** Keeps the library the same on paired devices, over Wi-Fi or a hotspot. */
    val deviceSync: DeviceSync by lazy { DeviceSync(this.context, scope) { core } }

    val settings: Settings by lazy { Settings(core, scope) }

    /** Turns the core's image compression on and off with the setting and the network. */
    val dataSaver: DataSaver by lazy { DataSaver(context, core, settings, scope) }

    /** Built-in and installed themes. */
    val themes: ThemeStore by lazy { ThemeStore(context, core) }

    /** App-wide snackbar messages. */
    val messages = UserMessages()

    /** A screen to open once the app is showing (from a widget tap); cleared when opened. */
    val pendingRoute = MutableStateFlow<Route?>(null)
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
