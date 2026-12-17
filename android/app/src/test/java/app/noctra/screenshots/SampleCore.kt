package app.noctra.screenshots

import app.noctra.core.Category
import app.noctra.core.Chapter
import app.noctra.core.DayStat
import app.noctra.core.ForecastConfidence
import app.noctra.core.LibraryDuplicate
import app.noctra.core.PageBookmark
import app.noctra.core.ReadingStats
import app.noctra.core.ReleaseForecast
import app.noctra.core.SeriesStat
import app.noctra.core.HistoryItem
import app.noctra.core.InstalledTheme
import app.noctra.core.LibraryItem
import app.noctra.core.LibrarySort
import app.noctra.core.Manga
import app.noctra.core.MangaStatus
import app.noctra.core.MangaWithChapters
import app.noctra.core.NoHandle
import app.noctra.core.NoctraCore
import app.noctra.core.RepoError
import app.noctra.core.ThemeCatalog
import app.noctra.core.ThemeListing
import app.noctra.core.ThemeRepo
import app.noctra.core.UpdateInfo

/**
 * The Rust core, replaced by a made-up library for the README's screenshots. The series,
 * authors and covers are invented. Only the calls the pictured screens make are answered;
 * anything else would try to reach Rust and fail, which shows up as a test error.
 */
class SampleCore(private val settings: MutableMap<String, String>) : NoctraCore(NoHandle) {
    override fun getSetting(key: String): String? = settings[key]
    override fun setSetting(key: String, value: String) {
        settings[key] = value
    }

    override fun library(sort: LibrarySort, query: String?): List<LibraryItem> = Sample.library
    override fun history(limit: UInt): List<HistoryItem> = Sample.history.take(limit.toInt())
    override fun nextChapter(mangaId: Long): Chapter? = Sample.chapters(mangaId).lastOrNull { !it.read }
    override fun manga(mangaId: Long): MangaWithChapters = Sample.details(mangaId)
    override suspend fun refreshManga(mangaId: Long): MangaWithChapters = Sample.details(mangaId)
    override suspend fun imageBytes(url: String, sourceId: String?): ByteArray = CoverArt.png(url)
    override suspend fun checkForUpdate(nightly: Boolean): UpdateInfo? = null
    override suspend fun coverAccent(url: String, sourceId: String?): UInt? = CoverArt.accent(url).toUInt()

    override fun categories(): List<Category> = Sample.categories
    override fun mangaCategories(mangaId: Long): List<Long> = Sample.categoryOf(mangaId)
    override fun libraryDuplicates(mangaId: Long): List<LibraryDuplicate> = emptyList()
    override fun pageBookmarks(mangaId: Long): List<PageBookmark> = if (mangaId == 1L) Sample.bookmarks else emptyList()
    override fun releaseForecast(mangaId: Long): ReleaseForecast? = ReleaseForecast(
        expectedAt = Sample.NOW + 3 * 86_400, lastReleaseAt = Sample.NOW - 4 * 86_400, intervalDays = 7.0,
        confidence = ForecastConfidence.HIGH, overdue = false, onBreak = false,
    )
    override fun readingStats(from: Long, to: Long, utcOffsetSeconds: Int): ReadingStats = Sample.stats

    override fun installedThemes(): List<InstalledTheme> = Sample.storeThemes.map { (id, name) ->
        InstalledTheme(id = id, name = name, author = "Noctra", version = "1.0.0", repoUrl = Sample.THEME_REPO, json = Sample.themeJson(id))
    }
    override fun themeRepos(): List<ThemeRepo> = listOf(ThemeRepo(url = Sample.THEME_REPO, name = "Noctra Themes"))
    override suspend fun themeCatalog(): ThemeCatalog = ThemeCatalog(
        themes = Sample.storeThemes.map { (id, name) ->
            val json = Sample.themeJson(id)
            ThemeListing(
                repoUrl = Sample.THEME_REPO, id = id, name = name, author = "Noctra",
                description = Regex("\"description\"\\s*:\\s*\"([^\"]*)\"").find(json)?.groupValues?.get(1).orEmpty(),
                version = "1.0.0",
                preview = Regex("\"primary\"\\s*:\\s*\"(#[0-9A-Fa-f]{6})\"").findAll(json).map { it.groupValues[1] }.toList(),
                installedVersion = "1.0.0", hasUpdate = false,
            )
        },
        errors = emptyList<RepoError>(),
    )
}

/** Invented series. Times are Unix seconds, counted back from [NOW]. */
object Sample {
    const val THEME_REPO = "https://raw.githubusercontent.com/TRMNL/Noctra-Themes/main/index.json"
    /** Now, so the history reads "Today", "Yesterday" and so on. */
    val NOW = System.currentTimeMillis() / 1000 - 1_800
    private const val DAY = 86_400L

    /** Store themes shown as installed, besides the bundled Noctra and Ember. */
    val storeThemes = listOf("abyss" to "Abyss", "paper" to "Paper", "sakura" to "Sakura")

    fun themeJson(id: String): String =
        Sample::class.java.getResourceAsStream("/screenshots/$id.json")!!.bufferedReader().readText()

    data class Series(
        val id: Long,
        val title: String,
        val author: String,
        val genres: List<String>,
        val status: MangaStatus,
        val chapters: Int,
        val read: Int,
        val lastReadDaysAgo: Long?,
        val description: String,
    )

    val series = listOf(
        Series(1, "The Moonlit Cartographer", "Mira Solenne", listOf("Fantasy", "Adventure", "Drama"), MangaStatus.ONGOING, 48, 41, 0,
            "Ilse maps a kingdom that redraws itself every full moon. When her latest map shows a city that " +
                "vanished a century ago, she sets out to find who keeps erasing it, and why it is calling her name."),
        Series(2, "Ashes of the Ninth Sky", "Kael Varo", listOf("Action", "Martial arts"), MangaStatus.ONGOING, 132, 120, 1, ""),
        Series(3, "Starfall Academy", "Juniper Hale", listOf("School", "Magic", "Comedy"), MangaStatus.ONGOING, 77, 77, 2, ""),
        Series(4, "Clockwork Garden", "Ottilie Brand", listOf("Mystery", "Steampunk"), MangaStatus.COMPLETED, 64, 30, 3, ""),
        Series(5, "Tidebound", "Rafe Moreno", listOf("Adventure", "Drama"), MangaStatus.ONGOING, 39, 0, null, ""),
        Series(6, "Neon Ronin", "Sora Ito", listOf("Action", "Sci-fi"), MangaStatus.HIATUS, 58, 12, 5, ""),
        Series(7, "The Lantern Keeper's Daughter", "Wren Ashby", listOf("Romance", "Fantasy"), MangaStatus.ONGOING, 91, 88, 4, ""),
        Series(8, "Paper Dragons", "Pia Lund", listOf("Comedy", "Slice of life"), MangaStatus.ONGOING, 24, 0, null, ""),
        Series(9, "Echoes Beneath the Pines", "Hollis Grey", listOf("Supernatural", "Mystery"), MangaStatus.ONGOING, 53, 50, 6, ""),
    )

    val categories = listOf(
        Category(id = 1, name = "Reading", mangaCount = 6u),
        Category(id = 2, name = "Plan to read", mangaCount = 2u),
        Category(id = 3, name = "Completed", mangaCount = 1u),
    )

    fun categoryOf(mangaId: Long): List<Long> = when (mangaId) {
        5L, 8L -> listOf(2L)
        3L -> listOf(3L)
        else -> listOf(1L)
    }

    private fun find(id: Long) = series.first { it.id == id }

    fun cover(id: Long) = "sample://cover/$id"

    val library: List<LibraryItem> = series.map { s ->
        LibraryItem(
            mangaId = s.id, sourceId = "sample", title = s.title, coverUrl = cover(s.id),
            unreadCount = (s.chapters - s.read).toUInt(), totalChapters = s.chapters.toUInt(),
            lastReadAt = s.lastReadDaysAgo?.let { NOW - it * DAY - s.id * 3_600 },
            latestUploadAt = NOW - s.id * DAY, addedAt = NOW - 90 * DAY + s.id,
            newCount = if (s.id == 2L || s.id == 6L) 2u else 0u, categoryIds = categoryOf(s.id),
        )
    }

    /** Newest first, as the core stores them. The first unread chapter is half read. */
    fun chapters(mangaId: Long): List<Chapter> {
        val s = find(mangaId)
        return (s.chapters downTo 1).map { n ->
            val resume = n == s.read + 1 && s.read > 0
            Chapter(
                id = mangaId * 1_000 + n, mangaId = mangaId, key = "c$n",
                title = if (mangaId == 1L) chapterTitle(n) else "Chapter $n",
                number = n.toDouble(), uploadedAt = NOW - (s.chapters - n) * 7 * DAY - 2 * DAY, url = null,
                read = n <= s.read, bookmarked = mangaId == 1L && n == 27,
                lastPage = if (resume) 6u else 0u, pageCount = if (resume) 18u else 0u,
                downloaded = mangaId == 1L && n in 42..45, fetchedAt = NOW,
            )
        }
    }

    private val titles = mapOf(
        48 to "The Map That Breathed", 47 to "Lanterns on the Water", 46 to "A City Under Glass",
        45 to "The Cartographers' Guild", 44 to "Ink and Tide", 43 to "Night Market", 42 to "The Silver Coast",
        41 to "What the Compass Knew", 40 to "Full Moon, Empty Streets",
    )

    private fun chapterTitle(n: Int) = titles[n]?.let { "Chapter $n: $it" } ?: "Chapter $n"

    fun details(mangaId: Long): MangaWithChapters {
        val s = find(mangaId)
        return MangaWithChapters(
            manga = Manga(
                id = s.id, sourceId = "sample", key = "m${s.id}", title = s.title, coverUrl = cover(s.id), url = null,
                description = s.description.ifEmpty { null }, authors = listOf(s.author), artists = listOf(s.author),
                genres = s.genres, status = s.status, inLibrary = true, addedAt = NOW - 90 * DAY, detailsFetchedAt = NOW,
            ),
            chapters = chapters(mangaId),
            newChapters = 0u,
        )
    }

    val history: List<HistoryItem> = series.filter { it.lastReadDaysAgo != null }
        .sortedBy { it.lastReadDaysAgo }
        .map { s ->
            val chapter = chapters(s.id).first { it.number == (if (s.id == 1L) s.read + 1 else s.read).toDouble() }
            HistoryItem(
                mangaId = s.id, sourceId = "sample", mangaTitle = s.title, coverUrl = cover(s.id),
                chapterId = chapter.id, chapterTitle = chapter.title, chapterRead = s.id != 1L,
                lastPage = chapter.lastPage, pageCount = chapter.pageCount,
                readAt = NOW - s.lastReadDaysAgo!! * DAY - s.id * 3_600,
            )
        }

    val bookmarks = listOf(
        PageBookmark(id = 1, mangaId = 1, chapterId = 1_027, chapterTitle = "Chapter 27", chapterNumber = 27.0, page = 11u,
            note = "The map of the drowned city", createdAt = NOW - 20 * DAY),
        PageBookmark(id = 2, mangaId = 1, chapterId = 1_038, chapterTitle = "Chapter 38", chapterNumber = 38.0, page = 4u,
            note = "", createdAt = NOW - 9 * DAY),
    )

    /** A year of reading: more in the evenings of the later months. */
    val stats: ReadingStats by lazy {
        val today = NOW / DAY
        val year = java.time.LocalDate.ofEpochDay(today).withDayOfYear(1).toEpochDay()
        val random = kotlin.random.Random(42)
        val days = (year..today).filter { random.nextInt(100) < 45 + ((it - year) * 30 / 365).toInt() }.map {
            val chapters = 1 + random.nextInt(4)
            DayStat(day = it, chaptersRead = chapters.toUInt(), seconds = (chapters * (300 + random.nextInt(400))).toULong())
        }
        val chapters = days.sumOf { it.chaptersRead.toInt() }
        ReadingStats(
            chaptersRead = chapters.toUInt(), seconds = days.sumOf { it.seconds }, pages = (chapters * 17).toULong(),
            seriesCount = 9u, daysRead = days.size.toUInt(), longestStreak = 12u, currentStreak = 5u,
            topSeries = listOf(2L, 1L, 7L, 9L, 3L).mapIndexed { i, id ->
                val s = find(id)
                SeriesStat(mangaId = id, sourceId = "sample", title = s.title, coverUrl = cover(id),
                    chaptersRead = (chapters * (30 - i * 5) / 100).toUInt(), seconds = (chapters * (30 - i * 5) * 6).toULong())
            },
            topGenres = listOf("Fantasy", "Action", "Mystery"),
            days = days,
            firstReadAt = year * DAY + 3_600,
        )
    }
}
