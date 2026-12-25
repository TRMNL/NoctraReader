package app.noctra.testing

import app.noctra.core.Category
import app.noctra.core.Chapter
import app.noctra.core.HistoryItem
import app.noctra.core.LibraryItem
import app.noctra.core.LibrarySort
import app.noctra.core.LibraryUpdateResult
import app.noctra.core.Manga
import app.noctra.core.MangaStatus
import app.noctra.core.MangaWithChapters
import app.noctra.core.NoHandle
import app.noctra.core.NoctraCore
import app.noctra.core.PageBookmark
import app.noctra.core.PageRef

/**
 * The Rust core, replaced by an in-memory fake: the tests run on the JVM, where the
 * native library isn't available. Only the calls the tested code makes are faked;
 * anything else would try to reach Rust and fail, which shows up as a test error.
 */
class FakeCore : NoctraCore(NoHandle) {
    /** Every call made, by name with its arguments, in order. */
    val calls = mutableListOf<String>()

    // Settings
    val settings = mutableMapOf<String, String>()
    override fun getSetting(key: String): String? = settings[key]
    override fun setSetting(key: String, value: String) {
        settings[key] = value
    }

    // Library
    var libraryItems: List<LibraryItem> = emptyList()
    var libraryError: Throwable? = null
    override fun library(sort: LibrarySort, query: String?): List<LibraryItem> {
        calls += "library($sort, $query)"
        libraryError?.let { throw it }
        return libraryItems
    }

    val categoryList = mutableListOf<Category>()
    override fun categories(): List<Category> = categoryList.toList()
    override fun createCategory(name: String): Category {
        calls += "createCategory($name)"
        return Category(id = (categoryList.maxOfOrNull { it.id } ?: 0) + 1, name = name, mangaCount = 0u)
            .also { categoryList += it }
    }
    override fun renameCategory(categoryId: Long, name: String) {
        calls += "renameCategory($categoryId, $name)"
    }
    override fun deleteCategory(categoryId: Long) {
        calls += "deleteCategory($categoryId)"
        categoryList.removeAll { it.id == categoryId }
    }
    override fun reorderCategories(categoryIds: List<Long>) {
        calls += "reorderCategories($categoryIds)"
    }
    override fun setMangaCategories(mangaIds: List<Long>, categoryIds: List<Long>) {
        calls += "setMangaCategories($mangaIds, $categoryIds)"
    }

    var historyItems: List<HistoryItem> = emptyList()
    override fun history(limit: UInt): List<HistoryItem> = historyItems.take(limit.toInt())
    val nextChapters = mutableMapOf<Long, Chapter>()
    override fun nextChapter(mangaId: Long): Chapter? = nextChapters[mangaId]

    var updateResult = updateResult()
    var updateError: Throwable? = null
    override suspend fun updateLibrary(skipCompleted: Boolean): LibraryUpdateResult {
        calls += "updateLibrary($skipCompleted)"
        updateError?.let { throw it }
        return updateResult
    }

    // Series and chapters
    val mangas = mutableMapOf<Long, MangaWithChapters>()
    var chapterError: Throwable? = null
    override fun manga(mangaId: Long): MangaWithChapters = mangas.getValue(mangaId)
    override fun chapter(chapterId: Long): Chapter {
        chapterError?.let { throw it }
        return mangas.values.flatMap { it.chapters }.first { it.id == chapterId }
    }

    // Reader
    var pageCount = 10
    override suspend fun chapterPages(chapterId: Long): List<PageRef> =
        List(pageCount) { PageRef(index = it.toUInt(), url = "https://example.org/$chapterId/$it.jpg", headers = emptyList()) }
    var pageError: Throwable? = null
    override suspend fun pageBytes(page: PageRef): ByteArray {
        pageError?.let { throw it }
        return ByteArray(0)
    }
    override fun setProgress(chapterId: Long, page: UInt) {
        calls += "setProgress($chapterId, $page)"
    }
    override fun setChaptersRead(chapterIds: List<Long>, read: Boolean) {
        calls += "setChaptersRead($chapterIds, $read)"
    }
    override fun setBookmarked(chapterId: Long, bookmarked: Boolean) {
        calls += "setBookmarked($chapterId, $bookmarked)"
    }
    override fun recordReading(chapterId: Long, seconds: UInt, pages: UInt, finished: Boolean) {
        calls += "recordReading($chapterId, $seconds, $pages, $finished)"
    }
    override fun deleteDownloads(chapterIds: List<Long>) {
        calls += "deleteDownloads($chapterIds)"
    }

    val pageBookmarks = mutableListOf<PageBookmark>()
    override fun chapterPageBookmarks(chapterId: Long): List<PageBookmark> = pageBookmarks.filter { it.chapterId == chapterId }
    override fun savePageBookmark(chapterId: Long, page: UInt, note: String): PageBookmark {
        calls += "savePageBookmark($chapterId, $page, $note)"
        pageBookmarks.removeAll { it.chapterId == chapterId && it.page == page }
        return pageBookmark(id = pageBookmarks.size + 1L, chapterId = chapterId, page = page.toInt(), note = note)
            .also { pageBookmarks += it }
    }
    override fun deletePageBookmark(bookmarkId: Long) {
        calls += "deletePageBookmark($bookmarkId)"
        pageBookmarks.removeAll { it.id == bookmarkId }
    }
}

// ---- Test data ---------------------------------------------------------------------

fun chapter(
    id: Long,
    mangaId: Long = 1,
    read: Boolean = false,
    lastPage: Int = 0,
    pageCount: Int = 0,
    downloaded: Boolean = false,
    bookmarked: Boolean = false,
) = Chapter(
    id = id, mangaId = mangaId, key = "c$id", title = "Chapter $id", number = id.toDouble(),
    uploadedAt = null, url = null, read = read, bookmarked = bookmarked,
    lastPage = lastPage.toUInt(), pageCount = pageCount.toUInt(), downloaded = downloaded, fetchedAt = 0,
)

fun manga(id: Long = 1, title: String = "Series $id") = Manga(
    id = id, sourceId = "test", key = "m$id", title = title, coverUrl = "https://example.org/$id.jpg",
    url = null, description = null, authors = emptyList(), artists = emptyList(), genres = emptyList(),
    status = MangaStatus.ONGOING, inLibrary = true, addedAt = 0, detailsFetchedAt = null,
)

/** A series with [chapters] stored newest first, as the core returns them. */
fun mangaWithChapters(id: Long = 1, chapters: List<Chapter>) =
    MangaWithChapters(manga = manga(id), chapters = chapters, newChapters = 0u)

fun libraryItem(
    mangaId: Long = 1,
    unread: Int = 0,
    total: Int = 0,
    lastReadAt: Long? = null,
    categoryIds: List<Long> = emptyList(),
) = LibraryItem(
    mangaId = mangaId, sourceId = "test", title = "Series $mangaId", coverUrl = null,
    unreadCount = unread.toUInt(), totalChapters = total.toUInt(), lastReadAt = lastReadAt,
    latestUploadAt = null, addedAt = 0, newCount = 0u, categoryIds = categoryIds,
)

fun historyItem(mangaId: Long, chapterId: Long, read: Boolean, lastPage: Int = 0, pageCount: Int = 0) = HistoryItem(
    mangaId = mangaId, sourceId = "test", mangaTitle = "Series $mangaId", coverUrl = null,
    chapterId = chapterId, chapterTitle = "Chapter $chapterId", chapterRead = read,
    lastPage = lastPage.toUInt(), pageCount = pageCount.toUInt(), readAt = 0,
)

fun updateResult(newChapters: Int = 0, failed: List<String> = emptyList(), skipped: Int = 0) = LibraryUpdateResult(
    checked = 1u, skipped = skipped.toUInt(), newChapters = newChapters.toUInt(), failed = failed, toDownload = emptyList(), updates = emptyList(),
)

fun pageBookmark(id: Long, chapterId: Long, page: Int, note: String = "") = PageBookmark(
    id = id, mangaId = 1, chapterId = chapterId, chapterTitle = "Chapter $chapterId", chapterNumber = null,
    page = page.toUInt(), note = note, createdAt = 0,
)
