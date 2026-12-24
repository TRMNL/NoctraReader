package app.noctra.feature.reader

import android.os.SystemClock
import androidx.lifecycle.ViewModelStore
import app.noctra.core.CoreException
import app.noctra.data.Loadable
import app.noctra.data.ReaderMode
import app.noctra.testing.MainDispatcherRule
import app.noctra.testing.TestApp
import app.noctra.testing.chapter
import app.noctra.testing.mangaWithChapters
import app.noctra.testing.pageBookmark
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    /** The device clock, in milliseconds, as the reader's reading-time counter sees it. */
    private var clock = 0L

    @Before
    fun setUp() {
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } answers { clock }
        // Pages are decoded by Android's codecs, which unit tests don't have.
        mockkObject(PageDecoder)
        every { PageDecoder.decode(any(), any(), any()) } returns PageImage(1, 1, emptyList(), 1)
    }

    @After
    fun tearDown() = unmockkAll()

    /**
     * Opens chapter [chapterId] of a series with chapters 1 to 5 (stored newest first).
     * The reader is cleared at the end, as when it is closed.
     */
    private fun test(
        chapterId: Long = 3,
        startAt: Int = -1,
        setUp: TestApp.() -> Unit = {},
        body: suspend TestScope.(TestApp, ReaderViewModel) -> Unit,
    ) = runTest(main.dispatcher) {
        val app = TestApp(scope = this)
        app.core.mangas[1] = mangaWithChapters(1, (5L downTo 1L).map { chapter(it, lastPage = 6) })
        app.setUp()
        val vm = ReaderViewModel(app.container, chapterId, startAt)
        store.put("reader", vm)
        advanceUntilIdle()
        body(app, vm)
        close()
    }

    private val store = ViewModelStore()

    /** Closes the reader, as leaving the screen does. */
    private fun TestScope.close() {
        store.clear()
        advanceUntilIdle()
    }

    private fun TestScope.turnTo(vm: ReaderViewModel, page: Int) {
        vm.onPageChanged(page, width = 1080)
        advanceUntilIdle()
    }

    @Test
    fun `opens where the reader left off`() = test { _, vm ->
        val state = vm.state.value
        assertEquals(6, state.startPage)
        assertEquals(6, state.current)
        assertEquals("Series 1", state.mangaTitle)
        assertTrue(state.pages is Loadable.Ready)
    }

    @Test
    fun `a finished chapter opens at the first page`() = test(setUp = {
        core.mangas[1] = mangaWithChapters(1, listOf(chapter(3, read = true, lastPage = 9)))
    }) { _, vm ->
        assertEquals(0, vm.state.value.startPage)
    }

    @Test
    fun `a page bookmark opens at its page`() = test(startAt = 2) { _, vm ->
        assertEquals(2, vm.state.value.startPage)
    }

    @Test
    fun `next is the newer chapter, previous the older one`() = test { _, vm ->
        assertEquals(4L, vm.state.value.nextId)
        assertEquals(2L, vm.state.value.previousId)
    }

    @Test
    fun `the newest chapter has no next one`() = test(chapterId = 5) { _, vm ->
        assertEquals(null, vm.state.value.nextId)
        assertEquals(4L, vm.state.value.previousId)
    }

    @Test
    fun `a chapter that can't be opened shows an error`() = test(setUp = {
        core.chapterError = CoreException.NotFound("chapter 3")
    }) { _, vm ->
        assertTrue(vm.state.value.pages is Loadable.Failed)
    }

    @Test
    fun `turning pages saves progress`() = test { app, vm ->
        turnTo(vm, 7)

        assertEquals(7, vm.state.value.current)
        assertTrue("setProgress(3, 7)" in app.core.calls)
        assertFalse(app.core.calls.any { it.startsWith("setChaptersRead") })
    }

    @Test
    fun `reaching the last page marks the chapter read once`() = test { app, vm ->
        turnTo(vm, 9)
        turnTo(vm, 8)
        turnTo(vm, 9)

        assertEquals(1, app.core.calls.count { it == "setChaptersRead([3], true)" })
    }

    @Test
    fun `incognito doesn't mark chapters read`() = test(setUp = { settings.incognito.set(true) }) { app, vm ->
        turnTo(vm, 9)

        assertFalse(app.core.calls.any { it.startsWith("setChaptersRead") })
    }

    @Test
    fun `bookmarking the chapter`() = test { app, vm ->
        val shown = app.messagesShown(this)

        vm.toggleBookmark()
        advanceUntilIdle()
        assertTrue(vm.state.value.chapter!!.bookmarked)
        vm.toggleBookmark()
        advanceUntilIdle()

        assertFalse(vm.state.value.chapter!!.bookmarked)
        assertEquals(listOf("setBookmarked(3, true)", "setBookmarked(3, false)"), app.core.calls.filter { it.startsWith("setBookmarked") })
        assertEquals(listOf("Chapter bookmarked", "Bookmark removed"), shown)
    }

    @Test
    fun `bookmarking a page, then changing its note`() = test { app, vm ->
        val shown = app.messagesShown(this)

        vm.savePageBookmark(page = 2, note = "")
        advanceUntilIdle()
        vm.savePageBookmark(page = 2, note = "great panel")
        advanceUntilIdle()

        assertEquals(listOf("Page 3 bookmarked", "Note saved"), shown)
        assertEquals(listOf("great panel"), vm.state.value.pageBookmarks.map { it.note })
    }

    @Test
    fun `removing a page bookmark`() = test(setUp = {
        core.pageBookmarks += pageBookmark(id = 1, chapterId = 3, page = 4)
    }) { app, vm ->
        assertEquals(1, vm.state.value.pageBookmarks.size)

        vm.deletePageBookmark(vm.state.value.pageBookmarks.single())
        advanceUntilIdle()

        assertTrue(vm.state.value.pageBookmarks.isEmpty())
        assertTrue("deletePageBookmark(1)" in app.core.calls)
    }

    @Test
    fun `a reading mode for one series is remembered, and can be reset`() = test { app, vm ->
        vm.setSeriesMode(ReaderMode.PagedRtl)
        advanceUntilIdle()
        assertEquals(ReaderMode.PagedRtl, vm.state.value.seriesMode)
        assertEquals(ReaderMode.PagedRtl, app.settings.seriesReaderMode(1))

        vm.setSeriesMode(null)
        advanceUntilIdle()
        assertEquals(null, app.settings.seriesReaderMode(1))
    }

    @Test
    fun `reading time is recorded when the reader leaves the screen`() = test { app, vm ->
        vm.onReaderVisible(true)
        clock += 20_000
        turnTo(vm, 7)
        clock += 25_000
        turnTo(vm, 8)
        clock += 500
        vm.onReaderVisible(false)
        advanceUntilIdle()

        // 45.5 s and one page turn; the half second is kept for next time.
        assertEquals(listOf("recordReading(3, 45, 1, false)"), app.core.calls.filter { it.startsWith("recordReading") })
    }

    @Test
    fun `a long pause counts as three minutes at most`() = test { app, vm ->
        vm.onReaderVisible(true)
        turnTo(vm, 7)
        clock += 60 * 60_000 // put down for an hour
        turnTo(vm, 8)
        vm.onReaderVisible(false)
        advanceUntilIdle()

        assertEquals(listOf("recordReading(3, 180, 1, false)"), app.core.calls.filter { it.startsWith("recordReading") })
    }

    @Test
    fun `finishing the chapter is recorded at the last page`() = test { app, vm ->
        vm.onReaderVisible(true)
        clock += 10_000
        turnTo(vm, 9)

        assertTrue("recordReading(3, 10, 0, true)" in app.core.calls)
    }

    @Test
    fun `a read, downloaded chapter is deleted on leaving when that setting is on`() = test(setUp = {
        core.mangas[1] = mangaWithChapters(1, listOf(chapter(3, downloaded = true)))
        settings.deleteAfterReading.set(true)
    }) { app, vm ->
        turnTo(vm, 9)
        assertFalse(app.core.calls.any { it.startsWith("deleteDownloads") }) // still open: can scroll back

        close()

        assertTrue("deleteDownloads([3])" in app.core.calls)
    }

    @Test
    fun `a downloaded chapter that wasn't finished is kept`() = test(setUp = {
        core.mangas[1] = mangaWithChapters(1, listOf(chapter(3, downloaded = true)))
        settings.deleteAfterReading.set(true)
    }) { app, vm ->
        turnTo(vm, 4)
        close()

        assertFalse(app.core.calls.any { it.startsWith("deleteDownloads") })
    }

    private val ReaderViewModel.stripIds get() = state.value.strip.map { it.chapter.id }

    private fun TestScope.scrollTo(vm: ReaderViewModel, chapter: Long, page: Int) {
        vm.onStripPageChanged(chapter, page, width = 1080)
        advanceUntilIdle()
    }

    @Test
    fun `nearing the end of a chapter loads the next one into the strip`() = test { _, vm ->
        assertEquals(listOf(3L), vm.stripIds)

        scrollTo(vm, 3, 7)

        assertEquals(listOf(3L, 4L), vm.stripIds)
        assertTrue(vm.state.value.strip.all { it.pages is Loadable.Ready })
    }

    @Test
    fun `scrolling into the next chapter moves the reader on to it`() = test { app, vm ->
        scrollTo(vm, 3, 9)
        scrollTo(vm, 4, 0)

        val state = vm.state.value
        assertEquals(4L, state.chapter!!.id)
        assertEquals(5L, state.nextId)
        assertEquals(3L, state.previousId)
        assertEquals(0, state.current)
        assertTrue("setChaptersRead([3], true)" in app.core.calls)
        assertTrue("setProgress(4, 0)" in app.core.calls)
    }

    @Test
    fun `a chapter without pages is an error, not an empty chapter to run past`() = test(setUp = { core.pageCount = 0 }) { app, vm ->
        assertTrue(vm.state.value.pages is Loadable.Failed)

        vm.extendStrip(from = 3, forward = true)
        advanceUntilIdle()
        assertEquals(listOf(3L), vm.stripIds)
        assertEquals(3L, vm.state.value.chapter!!.id)

        app.core.pageCount = 10
        vm.loadPages()
        advanceUntilIdle()
        assertTrue(vm.state.value.pages is Loadable.Ready)
    }

    @Test
    fun `the strip stops at a next chapter without pages`() = test { app, vm ->
        app.core.pageCount = 0
        scrollTo(vm, 3, 9)
        vm.extendStrip(from = 4, forward = true)
        advanceUntilIdle()

        assertEquals(listOf(3L, 4L), vm.stripIds)
        assertTrue(vm.state.value.strip.last().pages is Loadable.Failed)
        assertEquals(3L, vm.state.value.chapter!!.id)
    }

    @Test
    fun `a page's shape is known only once it has loaded`() = test { app, vm ->
        app.core.pageError = CoreException.Network("offline")
        assertTrue(runCatching { vm.page(3, 0, width = 1080) }.isFailure)
        assertEquals(null, vm.pageAspectRatio(3, 0))

        app.core.pageError = null
        vm.page(3, 0, width = 1080)
        assertEquals(1f, vm.pageAspectRatio(3, 0))
    }

    @Test
    fun `chapters two away are unloaded`() = test { _, vm ->
        scrollTo(vm, 3, 8)
        scrollTo(vm, 4, 0)
        scrollTo(vm, 4, 8)
        assertEquals(listOf(3L, 4L, 5L), vm.stripIds)

        scrollTo(vm, 5, 0)

        assertEquals(listOf(4L, 5L), vm.stripIds)
    }

    @Test
    fun `scrolling up past the first page loads the previous chapter`() = test { _, vm ->
        vm.extendStrip(from = 3, forward = false)
        advanceUntilIdle()
        assertEquals(listOf(2L, 3L), vm.stripIds)

        // Only from the end of the strip: a stale request from further in is ignored.
        vm.extendStrip(from = 3, forward = false)
        vm.extendStrip(from = 2, forward = true)
        advanceUntilIdle()
        assertEquals(listOf(2L, 3L), vm.stripIds)
    }

    @Test
    fun `the oldest chapter has nothing before it`() = test(chapterId = 1) { _, vm ->
        vm.extendStrip(from = 1, forward = false)
        advanceUntilIdle()
        assertEquals(listOf(1L), vm.stripIds)
    }

    @Test
    fun `reading time counts for the chapter it was spent on`() = test { app, vm ->
        vm.onReaderVisible(true)
        clock += 10_000
        scrollTo(vm, 3, 9)
        clock += 5_000
        scrollTo(vm, 4, 0)
        clock += 7_000
        vm.onReaderVisible(false)
        advanceUntilIdle()

        assertEquals(
            listOf("recordReading(3, 10, 0, true)", "recordReading(3, 5, 0, false)", "recordReading(4, 7, 0, false)"),
            app.core.calls.filter { it.startsWith("recordReading") },
        )
    }

    @Test
    fun `chapters read on the way are deleted on leaving when that setting is on`() = test(setUp = {
        core.mangas[1] = mangaWithChapters(1, (5L downTo 1L).map { chapter(it, downloaded = true) })
        settings.deleteAfterReading.set(true)
    }) { app, vm ->
        scrollTo(vm, 3, 9)
        scrollTo(vm, 4, 2)
        assertFalse(app.core.calls.any { it.startsWith("deleteDownloads") })

        close()

        assertTrue("deleteDownloads([3])" in app.core.calls)
    }
}
