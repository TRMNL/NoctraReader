package app.noctra

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.noctra.feature.tracking.TrackerLogin
import app.noctra.ui.navigation.NoctraApp
import app.noctra.ui.theme.NoctraTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val container get() = (application as NoctraApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIntent(intent)

        setContent {
            val settings = container.settings
            val theme by settings.themeMode.flow.collectAsStateWithLifecycle()
            val dynamic by settings.dynamicColor.flow.collectAsStateWithLifecycle()
            NoctraTheme(themeMode = theme, dynamicColor = dynamic) {
                NoctraApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Completes OAuth logins that redirect back to `noctra://…`. */
    private fun handleIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "noctra") {
            lifecycleScope.launch { TrackerLogin.complete(container, uri.toString()) }
            setIntent(Intent(intent).setData(null))
        }
    }
}
