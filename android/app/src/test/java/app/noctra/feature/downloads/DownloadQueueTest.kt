package app.noctra.feature.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun item(id: Long, manga: Long = 1, wifiOnly: Boolean = false) =
        QueuedDownload(chapterId = id, mangaId = manga, mangaTitle = "Series $manga", chapterTitle = "Chapter $id", wifiOnly = wifiOnly)

    private fun DownloadQueue.ids() = state.value.items.map { it.chapterId }

    @Test
    fun `adds at the bottom and skips chapters already queued`() {
        val queue = DownloadQueue(null)
        assertEquals(3, queue.add(listOf(item(1), item(2), item(3))))
        assertEquals(1, queue.add(listOf(item(2), item(4))))
        assertEquals(listOf(1L, 2L, 3L, 4L), queue.ids())
    }

    @Test
    fun `adding a failed chapter again retries it in place`() {
        val queue = DownloadQueue(null)
        queue.add(listOf(item(1), item(2)))
        queue.markFailed(1, "broken")
        assertEquals(2L, queue.next(onUnmetered = true, wifiOnly = false)?.chapterId)
        assertEquals(1, queue.add(listOf(item(1))))
        val retried = queue.state.value.items.first()
        assertFalse(retried.failed)
        assertNull(retried.error)
        assertEquals(1L, queue.next(onUnmetered = true, wifiOnly = false)?.chapterId)
    }

    @Test
    fun `reorders, moves to top and bottom, and moves a series up`() {
        val queue = DownloadQueue(null)
        queue.add(listOf(item(1, manga = 1), item(2, manga = 2), item(3, manga = 1), item(4, manga = 3)))
        queue.move(from = 0, to = 2)
        assertEquals(listOf(2L, 3L, 1L, 4L), queue.ids())
        queue.moveToTop(4)
        assertEquals(listOf(4L, 2L, 3L, 1L), queue.ids())
        queue.moveToBottom(4)
        assertEquals(listOf(2L, 3L, 1L, 4L), queue.ids())
        queue.moveSeriesToTop(1)
        assertEquals(listOf(3L, 1L, 2L, 4L), queue.ids())
        // A drag names the rows it saw; a chapter added meanwhile stays at the end.
        queue.add(listOf(item(5)))
        queue.reorder(listOf(4L, 3L, 2L, 1L))
        assertEquals(listOf(4L, 3L, 2L, 1L, 5L), queue.ids())
    }

    @Test
    fun `nothing is next while paused`() {
        val queue = DownloadQueue(null)
        queue.add(listOf(item(1)))
        queue.setPaused(true)
        assertNull(queue.next(onUnmetered = true, wifiOnly = false))
        queue.setPaused(false)
        assertEquals(1L, queue.next(onUnmetered = true, wifiOnly = false)?.chapterId)
    }

    @Test
    fun `on mobile data, chapters that need Wi-Fi are skipped`() {
        val queue = DownloadQueue(null)
        queue.add(listOf(item(1, wifiOnly = true), item(2)))
        assertEquals(2L, queue.next(onUnmetered = false, wifiOnly = false)?.chapterId)
        assertEquals(1L, queue.next(onUnmetered = true, wifiOnly = false)?.chapterId)
        // The global setting holds back everything.
        assertNull(queue.next(onUnmetered = false, wifiOnly = true))
        assertTrue(queue.waitingForWifi(wifiOnly = true))
        assertFalse(queue.waitingForAnyNetwork(wifiOnly = true))
        assertTrue(queue.waitingForAnyNetwork(wifiOnly = false))
    }

    @Test
    fun `network errors fail a chapter only after a few tries`() {
        val queue = DownloadQueue(null)
        queue.add(listOf(item(1)))
        assertFalse(queue.networkError(1, "offline", maxAttempts = 3))
        assertFalse(queue.networkError(1, "offline", maxAttempts = 3))
        assertTrue(queue.networkError(1, "offline", maxAttempts = 3))
        assertEquals("offline", queue.state.value.items.single().error)
        queue.retryFailed()
        assertEquals(0, queue.state.value.items.single().attempts)
        assertEquals(0, queue.state.value.failedCount)
    }

    @Test
    fun `a finished chapter leaves the queue and clears its progress`() {
        val queue = DownloadQueue(null)
        queue.add(listOf(item(1), item(2)))
        queue.setProgress(DownloadProgress(1, 3, 10))
        queue.finished(1)
        assertEquals(listOf(2L), queue.ids())
        assertNull(queue.progress.value)
    }

    @Test
    fun `survives a restart`() {
        val file = tmp.root.resolve("queue.json")
        DownloadQueue(file).apply {
            add(listOf(item(1), item(2, wifiOnly = true)))
            moveToTop(2)
            setPaused(true)
        }
        val reloaded = DownloadQueue(file).state.value
        assertEquals(listOf(2L, 1L), reloaded.items.map { it.chapterId })
        assertTrue(reloaded.items.first().wifiOnly)
        assertTrue(reloaded.paused)
    }

    @Test
    fun `a damaged file starts an empty queue`() {
        val file = tmp.root.resolve("queue.json").apply { writeText("{not json") }
        assertTrue(DownloadQueue(file).state.value.items.isEmpty())
    }
}
