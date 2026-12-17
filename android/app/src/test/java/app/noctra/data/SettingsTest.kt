package app.noctra.data

import app.noctra.testing.FakeCore
import app.noctra.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsTest {
    @get:Rule val main = MainDispatcherRule()

    private val core = FakeCore()

    private fun test(body: suspend TestScope.() -> Unit) = runTest(main.dispatcher) { body() }

    private fun TestScope.settings() = Settings(core, backgroundScope)

    @Test
    fun `a fresh install uses the defaults`() = test {
        val s = settings()
        assertEquals(ReaderMode.Webtoon, s.readerMode.value)
        assertEquals(ThemeMode.System, s.themeMode.value)
        assertEquals(UpdateInterval.Every12Hours, s.updateInterval.value)
        assertTrue(s.coverColors.value)
        assertFalse(s.incognito.value)
        assertFalse(s.autoDownloadNew.value)
        assertTrue(s.autoDownloadOnlyOnWifi.value)
        assertEquals(5, s.backupKeep.value)
        assertEquals("", s.lastSeenVersion.value)
    }

    @Test
    fun `saved values are read back`() = test {
        core.settings += mapOf(
            "reader.mode" to "PagedRtl",
            "privacy.incognito" to "true",
            "library.columns" to "4",
            "backup.last_auto" to "1700000000000",
        )
        val s = settings()
        assertEquals(ReaderMode.PagedRtl, s.readerMode.value)
        assertTrue(s.incognito.value)
        assertEquals(4, s.libraryColumns.value)
        assertEquals(1_700_000_000_000L, s.lastAutoBackup.value)
    }

    @Test
    fun `unreadable values fall back to the default`() = test {
        // From an older version, a hand-edited backup, or an enum value that was renamed.
        core.settings += mapOf(
            "reader.mode" to "Sideways",
            "privacy.incognito" to "yes",
            "library.columns" to "four",
        )
        val s = settings()
        assertEquals(ReaderMode.Webtoon, s.readerMode.value)
        assertFalse(s.incognito.value)
        assertEquals(0, s.libraryColumns.value)
    }

    @Test
    fun `a change shows at once and is saved in the core`() = test {
        val s = settings()
        s.pureBlack.set(true)
        s.readerMode.set(ReaderMode.PagedLtr)

        assertTrue(s.pureBlack.value)
        assertTrue(s.pureBlack.flow.value)
        advanceUntilIdle()
        assertEquals("true", core.settings["ui.pure_black"])
        assertEquals("PagedLtr", core.settings["reader.mode"])

        // ...and is there after a restart.
        assertEquals(ReaderMode.PagedLtr, settings().readerMode.value)
    }

    @Test
    fun `the old automatic update switch carries over`() = test {
        core.settings["library.auto_update"] = "false"
        assertEquals(UpdateInterval.Off, settings().updateInterval.value)
    }

    @Test
    fun `a chosen update interval wins over the old switch`() = test {
        core.settings["library.auto_update"] = "false"
        core.settings["library.update_interval"] = "Daily"
        assertEquals(UpdateInterval.Daily, settings().updateInterval.value)
    }

    @Test
    fun `reading mode per series`() = test {
        val s = settings()
        assertNull(s.seriesReaderMode(7))

        s.setSeriesReaderMode(7, ReaderMode.PagedRtl)
        advanceUntilIdle()
        assertEquals(ReaderMode.PagedRtl, s.seriesReaderMode(7))
        assertNull(s.seriesReaderMode(8))

        s.setSeriesReaderMode(7, null)
        advanceUntilIdle()
        assertNull(s.seriesReaderMode(7))
    }

    @Test
    fun `a core that can't be read still gives defaults`() = test {
        val broken = object : app.noctra.core.NoctraCore(app.noctra.core.NoHandle) {
            override fun getSetting(key: String): String? = throw app.noctra.core.CoreException.Database("locked")
        }
        val s = Settings(broken, backgroundScope)
        assertEquals(ReaderMode.Webtoon, s.readerMode.value)
        assertEquals(UpdateInterval.Every12Hours, s.updateInterval.value)
        assertNull(s.seriesReaderMode(1))
    }
}
