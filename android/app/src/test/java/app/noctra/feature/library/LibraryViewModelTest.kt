package app.noctra.feature.library

import app.noctra.core.Category
import app.noctra.core.CoreException
import app.noctra.core.LibrarySort
import app.noctra.data.Loadable
import app.noctra.testing.MainDispatcherRule
import app.noctra.testing.TestApp
import app.noctra.testing.chapter
import app.noctra.testing.historyItem
import app.noctra.testing.libraryItem
import app.noctra.testing.updateResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private fun test(body: suspend TestScope.(TestApp, LibraryViewModel) -> Unit) = runTest(main.dispatcher) {
        val app = TestApp(scope = this)
        val vm = LibraryViewModel(app.container)
        // The list is only loaded while the screen watches it.
        backgroundScope.launch { vm.items.collect {} }
        body(app, vm)
    }

    @Test
    fun `loads the library sorted by last read`() = test { app, vm ->
        app.core.libraryItems = listOf(libraryItem(1), libraryItem(2))
        advanceUntilIdle()

        assertEquals(Loadable.Ready(app.core.libraryItems), vm.items.value)
        assertEquals(listOf("library(LAST_READ, null)"), app.core.calls)
    }

    @Test
    fun `hides series with no chapters when the setting is on`() = test { app, vm ->
        app.core.libraryItems = listOf(libraryItem(1, total = 3), libraryItem(2, total = 0))
        advanceUntilIdle()
        assertEquals(2, (vm.items.value as Loadable.Ready).value.size)

        app.settings.hideNoChapters.set(true)
        advanceUntilIdle()
        assertEquals(listOf(1L), (vm.items.value as Loadable.Ready).value.map { it.mangaId })

        app.settings.hideNoChapters.set(false)
        advanceUntilIdle()
        assertEquals(2, (vm.items.value as Loadable.Ready).value.size)
    }

    @Test
    fun `typing searches once, after a pause`() = test { app, vm ->
        advanceUntilIdle()
        app.core.calls.clear()

        vm.setQuery("o")
        advanceTimeBy(50)
        vm.setQuery("on")
        advanceTimeBy(50)
        vm.setQuery("one")
        advanceUntilIdle()

        assertEquals(listOf("library(LAST_READ, one)"), app.core.calls)
    }

    @Test
    fun `a blank search shows everything`() = test { app, vm ->
        vm.setQuery("   ")
        vm.setSort(LibrarySort.TITLE)
        advanceUntilIdle()

        assertEquals("library(TITLE, null)", app.core.calls.last())
    }

    @Test
    fun `a core failure shows as an error, not a crash`() = test { app, vm ->
        app.core.libraryError = CoreException.Database("disk full")
        advanceUntilIdle()

        assertTrue(vm.items.value is Loadable.Failed)
    }

    @Test
    fun `reload reads the library and categories again`() = test { app, vm ->
        advanceUntilIdle()
        app.core.categoryList += Category(id = 1, name = "Reading", mangaCount = 0u)
        app.core.libraryItems = listOf(libraryItem(7))

        vm.reload()
        advanceUntilIdle()

        assertEquals(listOf("Reading"), vm.categories.value.map { it.name })
        assertEquals(Loadable.Ready(app.core.libraryItems), vm.items.value)
    }

    @Test
    fun `continue reading resumes an unfinished chapter at the next page`() = test { app, vm ->
        app.core.historyItems = listOf(historyItem(mangaId = 3, chapterId = 30, read = false, lastPage = 4, pageCount = 20))

        vm.reload()
        advanceUntilIdle()

        val card = vm.continueReading.value!!
        assertEquals(30L, card.chapterId)
        assertEquals(5, card.page) // 1-based
        assertEquals(20, card.pageCount)
    }

    @Test
    fun `continue reading moves on to the next chapter once one is finished`() = test { app, vm ->
        app.core.historyItems = listOf(historyItem(mangaId = 3, chapterId = 30, read = true))
        app.core.nextChapters[3] = chapter(id = 31, mangaId = 3)

        vm.reload()
        advanceUntilIdle()

        val card = vm.continueReading.value!!
        assertEquals(31L, card.chapterId)
        assertEquals(0, card.page) // not started
    }

    @Test
    fun `no continue reading card when caught up or nothing was read`() = test { app, vm ->
        vm.reload()
        advanceUntilIdle()
        assertNull(vm.continueReading.value)

        app.core.historyItems = listOf(historyItem(mangaId = 3, chapterId = 30, read = true))
        vm.reload()
        advanceUntilIdle()
        assertNull(vm.continueReading.value)
    }

    @Test
    fun `an update with new chapters says so and opens the New tab`() = test { app, vm ->
        val shown = app.messagesShown(this)
        app.core.updateResult = updateResult(newChapters = 3, failed = listOf("bad-source"), skipped = 2)

        vm.updateLibrary()
        advanceUntilIdle()

        assertEquals(listOf("3 new chapters · 1 failed · 2 completed skipped"), shown)
        assertEquals(NEW_TAB, vm.tab.value)
        assertFalse(vm.updating.value)
    }

    @Test
    fun `an update without new chapters stays on the current tab`() = test { app, vm ->
        val shown = app.messagesShown(this)

        vm.updateLibrary()
        advanceUntilIdle()

        assertEquals(listOf("No new chapters"), shown)
        assertEquals(ALL_TAB, vm.tab.value)
    }

    @Test
    fun `update skips completed series when that setting is on`() = test { app, vm ->
        app.settings.updateSkipCompleted.set(true)

        vm.updateLibrary()
        advanceUntilIdle()

        assertTrue("updateLibrary(true)" in app.core.calls)
    }

    @Test
    fun `a failed update shows the error and can be tried again`() = test { app, vm ->
        val shown = app.messagesShown(this)
        app.core.updateError = CoreException.Network("offline")

        vm.updateLibrary()
        advanceUntilIdle()

        assertEquals(listOf("Network problem. Check your connection and try again."), shown)
        assertFalse(vm.updating.value)
    }

    @Test
    fun `deleting the open category goes back to All`() = test { app, vm ->
        val reading = app.core.createCategory("Reading")
        vm.setTab(reading.id)

        vm.deleteCategory(reading)
        advanceUntilIdle()

        assertEquals(ALL_TAB, vm.tab.value)
        assertTrue(vm.categories.value.isEmpty())
    }

    @Test
    fun `categories move up and down, but not past the ends`() = test { app, vm ->
        val a = app.core.createCategory("A")
        val b = app.core.createCategory("B")
        val c = app.core.createCategory("C")
        vm.reload()
        advanceUntilIdle()
        app.core.calls.clear()

        vm.moveCategory(c, up = true)
        advanceUntilIdle()
        assertEquals("reorderCategories([${a.id}, ${c.id}, ${b.id}])", app.core.calls.first())

        app.core.calls.clear()
        vm.moveCategory(a, up = true) // already first
        advanceUntilIdle()
        assertFalse(app.core.calls.any { it.startsWith("reorderCategories") })
    }

    @Test
    fun `picked series go into the chosen categories`() = test { app, vm ->
        val shown = app.messagesShown(this)
        vm.toggleSelected(1)
        vm.toggleSelected(2)
        vm.toggleSelected(3)
        vm.toggleSelected(3) // picked again: unpicked

        vm.setSelectedCategories(setOf(5L))
        advanceUntilIdle()

        assertTrue("setMangaCategories([1, 2], [5])" in app.core.calls)
        assertEquals(listOf("Categories saved for 2 series"), shown)
        assertTrue(vm.selected.value.isEmpty())
    }

    @Test
    fun `progress filters`() {
        val notStarted = libraryItem(unread = 10, total = 10)
        val reading = libraryItem(unread = 4, total = 10, lastReadAt = 1)
        val caughtUp = libraryItem(unread = 0, total = 10, lastReadAt = 1)
        val noChapters = libraryItem(unread = 0, total = 0)

        assertEquals(listOf(reading), listOf(notStarted, reading, caughtUp).filter(LibraryFilter.Reading::matches))
        assertEquals(listOf(notStarted, noChapters), listOf(notStarted, reading, caughtUp, noChapters).filter(LibraryFilter.Planned::matches))
        assertEquals(listOf(caughtUp), listOf(notStarted, reading, caughtUp, noChapters).filter(LibraryFilter.CaughtUp::matches))
        assertTrue(listOf(notStarted, reading, caughtUp, noChapters).all(LibraryFilter.All::matches))
    }

    @Test
    fun `surprise pool is the Plan to read category when there is one`() {
        val plan = Category(id = 2, name = "Plan to Read", mangaCount = 0u)
        val other = Category(id = 1, name = "Favourites", mangaCount = 0u)
        val inPlan = libraryItem(1, unread = 3, total = 10, lastReadAt = 5, categoryIds = listOf(2))
        val notStarted = libraryItem(2, unread = 4, total = 4, categoryIds = listOf(1))
        assertEquals(plan, planToReadCategory(listOf(other, plan)))
        assertEquals(listOf(inPlan), surprisePool(listOf(inPlan, notStarted), listOf(other, plan)))
        // Without that category: series not started yet.
        assertEquals(listOf(notStarted), surprisePool(listOf(inPlan, notStarted), listOf(other)))
        assertNull(planToReadCategory(listOf(other)))
    }

    @Test
    fun `surprise does not pick the same series twice in a row`() {
        val pool = listOf(libraryItem(1), libraryItem(2))
        repeat(20) { assertEquals(2L, pickSurprise(pool, lastPick = 1)?.mangaId) }
        assertEquals(1L, pickSurprise(listOf(libraryItem(1)), lastPick = 1)?.mangaId)
        assertNull(pickSurprise(emptyList(), lastPick = null))
    }

    @Test
    fun `surprise me opens a series from Plan to read`() = test { app, vm ->
        val shown = app.messagesShown(this)
        app.core.createCategory("Plan to read")
        app.core.libraryItems = listOf(libraryItem(1), libraryItem(7, categoryIds = listOf(1)))
        vm.reload()
        advanceUntilIdle()

        val opened = mutableListOf<Long>()
        vm.surpriseMe { opened += it }
        // Only the background message collector has work left, which advanceUntilIdle skips.
        runCurrent()

        assertEquals(listOf(7L), opened)
        assertEquals(listOf("Surprise! Series 7"), shown)
    }

    @Test
    fun `surprise me with an empty Plan to read says so`() = test { app, vm ->
        val shown = app.messagesShown(this)
        app.core.createCategory("Plan to read")
        app.core.libraryItems = listOf(libraryItem(1))
        vm.reload()
        advanceUntilIdle()

        vm.surpriseMe { error("nothing should open") }
        runCurrent()

        assertEquals(listOf("\"Plan to read\" is empty. Add some series to it first."), shown)
    }
}
