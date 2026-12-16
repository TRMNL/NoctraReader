package app.noctra

import android.content.Context
import android.webkit.WebSettings
import app.noctra.core.CoreConfig
import app.noctra.core.NoctraCore
import app.noctra.data.Settings
import app.noctra.data.UserMessages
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
                userAgent = WebSettings.getDefaultUserAgent(appContext),
            ),
        )
    }

    val settings: Settings by lazy { Settings(core, scope) }

    /** App-wide snackbar messages. */
    val messages = UserMessages()
}
