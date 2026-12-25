package app.noctra.screenshots

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import app.noctra.AppContainer
import app.noctra.NoctraApplication
import app.noctra.data.Settings
import app.noctra.data.ThemeStore
import app.noctra.data.UserDataFolder
import app.noctra.data.UserMessages
import app.noctra.feature.crash.CrashReporter
import app.noctra.ui.navigation.NoctraApp
import app.noctra.ui.navigation.Route
import app.noctra.ui.theme.NoctraTheme
import com.github.takahirom.roborazzi.captureRoboImage
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The app, without its real container: [AppScreenshots] puts in one with sample data. */
class ScreenshotApplication : NoctraApplication() {
    override fun onCreate() {}

    fun use(container: AppContainer) {
        this.container = container
    }
}

/**
 * Draws real screens with a sample library for the README, into docs/images/screenshots/.
 * Skipped in normal test runs; run them with
 * `gradle :app:testDebugUnitTest --tests 'app.noctra.screenshots.*' -Pnoctra.screenshots=true`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = ScreenshotApplication::class, sdk = [35], qualifiers = "w360dp-h780dp-night-xhdpi")
class AppScreenshots {
    @get:Rule val compose = createComposeRule()

    private val outDir = File(System.getProperty("noctra.screenshotDir") ?: "build/screenshots")

    @Before
    fun onlyWhenAsked() {
        assumeTrue("Screenshots run with -Pnoctra.screenshots=true", System.getProperty("noctra.screenshots") == "true")
    }

    @Test fun library() = shoot("app-library", theme = "noctra", waitFor = "The Moonlit Cartographer")

    @Test fun series() = shoot("app-series", theme = "ember", waitFor = "The Map That Breathed") {
        it.navigate(Route.Details(1))
    }

    @Test fun history() = shoot("app-history", theme = "sakura", waitFor = "Ashes of the Ninth Sky") {
        it.navigate(Route.History)
    }

    @Test fun stats() = shoot("app-stats", theme = "noctra", waitFor = "Chapters read") {
        it.navigate(Route.Stats)
    }

    @Test fun themes() = shoot("app-themes", theme = "abyss", waitFor = "Sakura") {
        it.navigate(Route.Themes)
    }

    /** Shows the app in [theme], opens a screen with [open], waits for [waitFor] and the covers, then saves it. */
    private fun shoot(name: String, theme: String, waitFor: String, open: (NavHostController) -> Unit = {}) {
        val app = ApplicationProvider.getApplicationContext<ScreenshotApplication>()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        CrashReporter.install(app)
        val container = sampleContainer(app, theme)
        app.use(container)

        lateinit var nav: NavHostController
        compose.mainClock.autoAdvance = false
        compose.setContent {
            nav = rememberNavController()
            val themes = container.themes
            NoctraTheme(theme = themes.find(theme) ?: themes.default, themeMode = container.settings.themeMode.value) {
                NoctraApp(nav)
            }
        }
        settle(10)
        compose.runOnIdle { open(nav) }
        var tries = 0
        while (compose.onAllNodesWithText(waitFor, substring = true).fetchSemanticsNodes().isEmpty()) {
            check(++tries < 200) { "\"$waitFor\" never appeared on $name" }
            settle(1)
        }
        // Covers load and fade in.
        settle(40)
        outDir.mkdirs()
        compose.onRoot().captureRoboImage(File(outDir, "$name.png").path)
    }

    /** Lets background loads finish and the UI catch up, [steps] times 50 ms. */
    private fun settle(steps: Int) = repeat(steps) {
        Thread.sleep(50)
        compose.mainClock.advanceTimeBy(50)
        compose.waitForIdle()
    }

    private fun sampleContainer(app: Context, theme: String): AppContainer {
        val core = SampleCore(
            mutableMapOf(
                "ui.theme" to "Dark",
                "ui.theme_id" to theme,
                "app.check_updates" to "false",
                // Already seen, so "What's new" stays closed.
                "app.last_seen_version" to "999.0.0",
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = Settings(core, scope)
        val themes = ThemeStore(app, core)
        val messages = UserMessages()
        return mockk {
            every { this@mockk.context } returns app
            every { this@mockk.core } returns core
            every { this@mockk.settings } returns settings
            every { this@mockk.themes } returns themes
            every { this@mockk.messages } returns messages
            every { this@mockk.scope } returns scope
            every { this@mockk.pendingRoute } returns MutableStateFlow<Route?>(null)
            every { this@mockk.deviceSync } returns mockk { every { changes } returns MutableStateFlow(0) }
            // Not a fresh install: the data folder setup stays closed.
            every { this@mockk.dataFolder } returns UserDataFolder(app).apply { setupOffered = true }
        }
    }
}
