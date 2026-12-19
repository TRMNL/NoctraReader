package app.noctra.data

import app.noctra.core.NoctraCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

enum class ReaderMode(val label: String) {
    Webtoon("Webtoon (vertical scroll)"),
    PagedLtr("Paged, left to right"),
    PagedRtl("Paged, right to left"),
}

enum class ThemeMode(val label: String) { System("Follow system"), Light("Light"), Dark("Dark") }

enum class LibraryDisplay(val label: String) {
    CompactGrid("Compact grid"),
    ComfortableGrid("Comfortable grid"),
    List("List"),
}

/** How big covers are when browsing a source; [minWidth] is the smallest card width in dp. */
enum class BrowseCardSize(val label: String, val minWidth: Int) {
    Large("Large", 160),
    Medium("Medium", 124),
    Small("Small", 100),
}

enum class UpdateInterval(val hours: Long, val label: String) {
    Off(0, "Never"),
    Every6Hours(6, "Every 6 hours"),
    Every12Hours(12, "Every 12 hours"),
    Daily(24, "Daily"),
    Every2Days(48, "Every 2 days"),
    Weekly(168, "Weekly"),
}

enum class BackupInterval(val hours: Long, val label: String) {
    Off(0, "Off"),
    Daily(24, "Daily"),
    Every2Days(48, "Every 2 days"),
    Weekly(168, "Weekly"),
}

/** How a page fits the screen in paged mode. */
enum class PageScale(val label: String) { FitScreen("Fit screen"), FitWidth("Fit width") }

/** When paged mode shows two pages side by side. */
enum class DoublePages(val label: String) {
    Auto("On wide screens"),
    On("Always"),
    Off("Never"),
}

enum class ReaderBackground(val label: String) { Black("Black"), Gray("Gray"), White("White") }

/** What tapping the sides of a page does. */
enum class TapZones(val label: String) {
    Default("Edges turn pages"),
    Inverted("Edges turn pages (inverted)"),
    Off("Off (tap shows the menu)"),
}

/** DNS over HTTPS resolvers; [id] is what the core expects. */
enum class DnsProvider(val id: String, val label: String) {
    System("", "Off (use the network's DNS)"),
    Cloudflare("cloudflare", "Cloudflare"),
    Google("google", "Google"),
    AdGuard("adguard", "AdGuard (unfiltered)"),
    Quad9("quad9", "Quad9"),
    ;

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id } ?: System
    }
}

/** When the data saver is on. */
enum class DataSaverMode(val label: String) {
    Off("Off"),
    MobileData("On mobile data"),
    Always("Always"),
}

/** Image quality the data saver asks for; lower saves more. */
enum class DataSaverQuality(val percent: Int, val label: String) {
    Low(40, "Low (saves the most)"),
    Medium(60, "Medium"),
    High(80, "High (saves the least)"),
}

/** How much memory the reader may use to keep pages ready; more means fewer reloads when paging back. */
enum class ReaderMemory(val factor: Double, val label: String) {
    Low(0.5, "Low (for phones that close apps often)"),
    Normal(1.0, "Normal"),
    High(2.0, "High (keeps more pages ready)"),
}

/** Choices for the image cache size limit, in MiB; 0 is no limit. Must include the core's default (512). */
val ImageCacheLimits = listOf(128, 256, 512, 1024, 2048, 5120, 0)

/** Choices for removing cached images that haven't been used, in days; 0 keeps them. */
val ImageCacheAges = listOf(0, 1, 3, 7, 14, 30)

/** Choices for the request timeout, in seconds; 0 is the core's default (60). */
val NetworkTimeouts = listOf(15, 30, 0, 120, 300)

/**
 * User preferences, stored in the core's settings table so they live next to
 * the library data and survive reinstalls via backup.
 */
class Settings(private val core: NoctraCore, private val scope: CoroutineScope) {

    inner class Pref<T>(private val key: String, private val default: T, private val parse: (String) -> T?) {
        private val state = MutableStateFlow(load())
        val value: T get() = state.value
        val flow: StateFlow<T> = state.asStateFlow()

        private fun load(): T = runCatching { core.getSetting(key)?.let(parse) }.getOrNull() ?: default

        fun set(value: T) {
            state.value = value
            scope.launch(ioDispatcher) { runCatching { core.setSetting(key, value.toString()) } }
        }
    }

    private inline fun <reified E : Enum<E>> enumPref(key: String, default: E) =
        Pref(key, default) { name -> enumValues<E>().firstOrNull { it.name == name } }

    private fun boolPref(key: String, default: Boolean) = Pref(key, default) { it.toBooleanStrictOrNull() }

    private fun intPref(key: String, default: Int) = Pref(key, default) { it.toIntOrNull() }

    // Appearance
    val themeMode = enumPref("ui.theme", ThemeMode.System)
    /** Theme id: bundled (noctra, ember) or installed. */
    val themeId = Pref("ui.theme_id", "noctra") { it }
    val dynamicColor = boolPref("ui.dynamic_color", false)
    val pureBlack = boolPref("ui.pure_black", false)
    /** Tint series pages and the reader menu with the cover's colour. */
    val coverColors = boolPref("ui.cover_colors", true)
    /** Play animated covers (GIF, animated WebP) while they're on screen. */
    val animatedCovers = boolPref("ui.animated_covers", true)

    // Library
    val libraryDisplay = enumPref("library.display", LibraryDisplay.ComfortableGrid)
    /** Grid columns; 0 picks a count from the screen width. */
    val libraryColumns = intPref("library.columns", 0)
    val unreadBadges = boolPref("library.unread_badges", true)
    val unreadOnly = boolPref("library.unread_only", false)
    /** Leave series with no chapters out of the library. */
    val hideNoChapters = boolPref("library.hide_no_chapters", false)
    val updateInterval = enumPref(
        "library.update_interval",
        // Carries over the old on/off switch.
        if (runCatching { core.getSetting("library.auto_update") }.getOrNull() == "false") UpdateInterval.Off else UpdateInterval.Every12Hours,
    )
    val updateOnlyOnWifi = boolPref("library.update_wifi_only", false)
    val updateOnlyWhileCharging = boolPref("library.update_charging", false)
    val updateSkipCompleted = boolPref("library.update_skip_completed", false)
    val newBadges = boolPref("library.new_badges", true)

    // Reader
    val readerMode = enumPref("reader.mode", ReaderMode.Webtoon)
    val pageScale = enumPref("reader.page_scale", PageScale.FitScreen)
    /** Two pages side by side in paged mode; Auto does it when the window is wide and in landscape. */
    val doublePages = enumPref("reader.double_pages", DoublePages.Auto)
    /** Shows the first page (the cover) on its own in two-page mode, so the pages after it pair up like the printed book. */
    val coverAlone = boolPref("reader.cover_alone", true)
    val trimBorders = boolPref("reader.trim_borders", true)
    /** Pages that fail to load try again by themselves, with growing waits, until they load. */
    val autoRetryPages = boolPref("reader.auto_retry", true)
    val keepScreenOn = boolPref("reader.keep_screen_on", true)
    val fullscreen = boolPref("reader.fullscreen", true)
    val showPageNumber = boolPref("reader.page_number", true)
    val readerBackground = enumPref("reader.background", ReaderBackground.Black)
    val tapZones = enumPref("reader.tap_zones", TapZones.Default)
    val volumeKeys = boolPref("reader.volume_keys", false)
    val volumeKeysInverted = boolPref("reader.volume_keys_inverted", false)
    /** Empty space on each side of webtoon pages, in percent of the screen width. */
    val webtoonSidePadding = intPref("reader.webtoon_padding", 0)
    /** Webtoon auto-scroll speed, 1 (slowest) to 10. */
    val autoScrollSpeed = intPref("reader.autoscroll_speed", 4)
    /** Night filter over the pages: [filterDim] darkens, [filterWarmth] cuts blue light. */
    val nightFilter = boolPref("reader.filter", false)
    /** How much darker the night filter makes pages, in percent. */
    val filterDim = intPref("reader.filter_dim", 30)
    /** How warm (amber) the night filter makes pages, in percent. */
    val filterWarmth = intPref("reader.filter_warmth", 40)

    /** Pages downloaded ahead of the one on screen (the data saver lowers it to 2). */
    val pagesAhead = intPref("reader.pages_ahead", 6)
    /** Near the end of a chapter, load the next chapter's first pages. */
    val preloadNextChapter = boolPref("reader.preload_next", true)
    val readerMemory = enumPref("reader.memory", ReaderMemory.Normal)

    /** The reading mode chosen for one series, or null to use [readerMode]. Read off the main thread. */
    fun seriesReaderMode(mangaId: Long): ReaderMode? =
        runCatching { core.getSetting(seriesModeKey(mangaId)) }.getOrNull()
            ?.let { name -> ReaderMode.entries.firstOrNull { it.name == name } }

    /** Remembers [mode] for one series; null goes back to the default mode. */
    fun setSeriesReaderMode(mangaId: Long, mode: ReaderMode?) {
        // An empty value means "use the default" (the core has no delete for settings).
        scope.launch(ioDispatcher) { runCatching { core.setSetting(seriesModeKey(mangaId), mode?.name.orEmpty()) } }
    }

    private fun seriesModeKey(mangaId: Long) = "reader.mode.series.$mangaId"

    // Browse
    /** The language last picked in the plugin list; empty for all languages. */
    val pluginLanguage = Pref("browse.plugin_language", "") { it }
    /** Card size in source browsing (Large: 2 per row on phones, Medium: 3, Small: 4). */
    val browseCardSize = enumPref("browse.card_size", BrowseCardSize.Medium)

    // Downloads
    val downloadOnlyOnWifi = boolPref("downloads.wifi_only", false)
    val deleteAfterReading = boolPref("downloads.delete_after_reading", false)
    /** Download chapters a library update finds for series being read. */
    val autoDownloadNew = boolPref("downloads.auto_new", false)
    /** Auto-downloads wait for Wi-Fi even when [downloadOnlyOnWifi] is off. */
    val autoDownloadOnlyOnWifi = boolPref("downloads.auto_new_wifi_only", true)

    // Data saver
    val dataSaver = enumPref("data_saver.mode", DataSaverMode.Off)
    /** Fetch pages and covers recompressed through wsrv.nl while the data saver is on. */
    val dataSaverCompress = boolPref("data_saver.compress", false)
    val dataSaverQuality = enumPref("data_saver.quality", DataSaverQuality.Medium)

    // Advanced. The core reads these two itself at startup; change them with
    // NoctraCore.setNetworkOptions so they take effect at once.
    /** DNS over HTTPS provider id, empty for the network's DNS. */
    val dnsOverHttps = Pref("network.doh", "") { it }
    /** Custom user agent, empty for the WebView's. */
    val userAgent = Pref("network.user_agent", "") { it }
    /** Request timeout in seconds, 0 for the default. Change it with NoctraCore.setNetworkTimeout. */
    val networkTimeout = intPref("network.timeout_secs", 0)

    // Image cache. The core reads these at startup; apply changes with NoctraCore.setImageCacheOptions.
    /** Size limit in MiB, 0 for none. The default matches the core's. */
    val imageCacheLimit = intPref("cache.image_limit_mb", 512)
    /** Cached images unused for this many days are removed; 0 keeps them. */
    val imageCacheMaxAge = intPref("cache.image_max_age_days", 0)
    val clearCacheOnStart = boolPref("cache.clear_on_start", false)

    // Automatic backups. These stay on this device: a restored backup doesn't bring them along.
    val autoBackup = enumPref("backup.auto_interval", BackupInterval.Off)
    /** The folder picked for automatic backups (a document tree URI); empty until one is picked. */
    val backupFolder = Pref("backup.folder", "") { it }
    /** How many automatic backups to keep in the folder. */
    val backupKeep = intPref("backup.keep", 5)
    /** When the last automatic backup was written, in epoch milliseconds; 0 if never. */
    val lastAutoBackup = Pref("backup.last_auto", 0L) { it.toLongOrNull() }

    // Security and privacy
    val appLock = boolPref("security.app_lock", false)
    val secureScreen = boolPref("security.secure_screen", false)
    /** Incognito: reading is kept out of history and not sent to trackers. The core reads this key too. */
    val incognito = boolPref("privacy.incognito", false)
    /** Send crash logs to GitHub on the next launch after a crash. */
    val crashReports = boolPref("privacy.crash_reports", true)

    // App
    val checkAppUpdates = boolPref("app.check_updates", true)
    /** Also offer nightly builds (features being tried before they reach a release). */
    val nightlyBuilds = boolPref("app.nightly_builds", false)
    /** The newest version whose "What's new" the user has seen; empty before the first launch that records it. */
    val lastSeenVersion = Pref("app.last_seen_version", "") { it }
}

/** One-shot messages for the app-wide snackbar host. */
class UserMessages {
    /** A snackbar; [verifyUrl] adds a "Verify" action that opens that site in the app's browser. */
    data class Message(val text: String, val verifyUrl: String? = null)

    private val channel = Channel<Message>(Channel.BUFFERED)
    val flow = channel.receiveAsFlow()
    fun show(message: String) {
        channel.trySend(Message(message))
    }

    /**
     * Shows [error]. When it looks like a Cloudflare (or similar) check, the snackbar
     * offers to open the site so the person can pass it; [siteUrl] is used when the
     * error itself names no address.
     */
    fun showError(error: Throwable, siteUrl: String? = null) {
        channel.trySend(Message(error.userMessage(), error.verifyUrl(siteUrl)))
    }
}
