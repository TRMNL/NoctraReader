package app.noctra

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.noctra.feature.datafolder.DataFolderSetup
import app.noctra.feature.library.UpdateNotifications
import app.noctra.feature.reader.ReaderKeys
import app.noctra.feature.security.AppLock
import app.noctra.feature.security.LockScreen
import app.noctra.feature.tracking.TrackerLogin
import app.noctra.feature.widget.ReadingWidget
import app.noctra.feature.widget.WidgetIntents
import app.noctra.ui.navigation.NoctraApp
import app.noctra.ui.theme.NoctraTheme
import app.noctra.ui.theme.isDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch

// FragmentActivity (a ComponentActivity) because the biometric prompt needs one.
class MainActivity : FragmentActivity() {

    private val container get() = (application as NoctraApplication).container
    private val settings get() = container.settings

    /** True while the app lock screen covers the app. */
    private var locked by mutableStateOf(false)
    private var backgroundedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        locked = savedInstanceState?.getBoolean(KEY_LOCKED) ?: settings.appLock.value

        // Hide the app from screenshots and the recents preview when asked.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                settings.secureScreen.flow.collect { secure ->
                    if (secure) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
            }
        }

        setContent {
            val mode by settings.themeMode.flow.collectAsStateWithLifecycle()
            val themeId by settings.themeId.flow.collectAsStateWithLifecycle()
            val themes by container.themes.themes.collectAsStateWithLifecycle()
            val dynamic by settings.dynamicColor.flow.collectAsStateWithLifecycle()
            val pureBlack by settings.pureBlack.flow.collectAsStateWithLifecycle()
            val theme = themes.firstOrNull { it.id == themeId } ?: container.themes.default
            // Status and navigation bar icons follow the app's theme, not the system's.
            val dark = isDarkTheme(mode, theme)
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            NoctraTheme(theme = theme, themeMode = mode, dynamicColor = dynamic, pureBlack = pureBlack) {
                if (locked) {
                    LockScreen(onUnlock = { AppLock.prompt(this) { locked = false } })
                } else {
                    NoctraApp()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val away = SystemClock.elapsedRealtime() - backgroundedAt
        if (backgroundedAt > 0 && away > AppLock.GRACE_MS && settings.appLock.value) locked = true
        container.deviceSync.onStart()
    }

    override fun onStop() {
        super.onStop()
        backgroundedAt = SystemClock.elapsedRealtime()
        // Whatever was read or updated just now shows on the home screen widget.
        container.scope.launch { ReadingWidget.refresh(applicationContext) }
        container.deviceSync.onStop()
        // Keep the data folder's copy of the library and settings up to date.
        DataFolderSetup.saveInBackground(container)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_LOCKED, locked)
    }

    /** Volume keys turn pages while reading, when enabled. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!locked && ReaderKeys.readerOpen && settings.volumeKeys.value &&
            ReaderKeys.handle(event, inverted = settings.volumeKeysInverted.value)
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /**
     * Opens what a new-chapter notification or a widget tap points at, and completes OAuth
     * logins that redirect back to `noctra://…`.
     */
    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (UpdateNotifications.handle(this, intent)) {
            setIntent(Intent(this, MainActivity::class.java))
            return
        }
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        WidgetIntents.route(intent)?.takeUnless { fromRecents }?.let { route ->
            container.pendingRoute.value = route
            // Not again when the activity is recreated.
            setIntent(Intent(this, MainActivity::class.java))
            return
        }
        val uri = intent.data ?: return
        if (uri.scheme == "noctra") {
            lifecycleScope.launch { TrackerLogin.complete(container, uri.toString()) }
            setIntent(Intent(intent).setData(null))
        }
    }

    private companion object {
        const val KEY_LOCKED = "locked"
    }
}
