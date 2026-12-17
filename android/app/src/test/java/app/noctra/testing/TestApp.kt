package app.noctra.testing

import android.app.ActivityManager
import android.content.Context
import app.noctra.AppContainer
import app.noctra.NoctraApplication
import app.noctra.data.DataSaver
import app.noctra.data.Settings
import app.noctra.data.UserMessages
import app.noctra.data.ioDispatcher
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Runs the main thread and the app's background core calls on one test dispatcher,
 * so a test can let everything finish with `advanceUntilIdle()`, and so the debounces
 * use virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(val dispatcher: TestDispatcher = StandardTestDispatcher()) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
        ioDispatcher = dispatcher
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
        ioDispatcher = Dispatchers.IO
    }
}

/**
 * An [AppContainer] around [core], built without Android: the real one needs a
 * device to create WebView and open the database.
 *
 * Pass the test's own scope as [scope], not `backgroundScope`: work launched there
 * (settings writes, reading stats) counts as background, and `advanceUntilIdle()`
 * doesn't wait for it.
 */
class TestApp(val core: FakeCore = FakeCore(), scope: CoroutineScope) {
    val messages = UserMessages()
    val settings = Settings(core, scope)

    val context: Context = mockk(relaxed = true)
    /** Whether the data saver is on; tests may flip it. */
    val dataSaverActive = MutableStateFlow(false)
    val dataSaver: DataSaver = mockk { every { active } returns dataSaverActive }
    val container: AppContainer = mockk {
        every { this@mockk.core } returns this@TestApp.core
        every { this@mockk.settings } returns this@TestApp.settings
        every { this@mockk.messages } returns this@TestApp.messages
        every { this@mockk.context } returns this@TestApp.context
        every { this@mockk.scope } returns scope
        every { this@mockk.dataSaver } returns this@TestApp.dataSaver
    }

    init {
        val app = mockk<NoctraApplication> { every { this@mockk.container } returns this@TestApp.container }
        every { context.applicationContext } returns app
        every { context.getSystemService(ActivityManager::class.java) } returns mockk(relaxed = true)
    }

    /** The snackbar messages shown from now on, collected in the background of [test]. */
    fun messagesShown(test: TestScope): List<String> {
        val shown = mutableListOf<String>()
        test.backgroundScope.launch { messages.flow.toList(shown) }
        return shown
    }
}
