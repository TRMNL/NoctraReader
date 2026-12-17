package app.noctra.data

import app.noctra.core.NoctraCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

enum class UpdateInterval(val hours: Long, val label: String) {
    Off(0, "Never"),
    Every6Hours(6, "Every 6 hours"),
    Every12Hours(12, "Every 12 hours"),
    Daily(24, "Daily"),
    Every2Days(48, "Every 2 days"),
    Weekly(168, "Weekly"),
}

/** How a page fits the screen in paged mode. */
enum class PageScale(val label: String) { FitScreen("Fit screen"), FitWidth("Fit width") }

enum class ReaderBackground(val label: String) { Black("Black"), Gray("Gray"), White("White") }

/** What tapping the sides of a page does. */
enum class TapZones(val label: String) {
    Default("Edges turn pages"),
    Inverted("Edges turn pages (inverted)"),
    Off("Off (tap shows the menu)"),
}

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
            scope.launch(Dispatchers.IO) { runCatching { core.setSetting(key, value.toString()) } }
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

    // Library
    val libraryDisplay = enumPref("library.display", LibraryDisplay.ComfortableGrid)
    /** Grid columns; 0 picks a count from the screen width. */
    val libraryColumns = intPref("library.columns", 0)
    val unreadBadges = boolPref("library.unread_badges", true)
    val unreadOnly = boolPref("library.unread_only", false)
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
    val trimBorders = boolPref("reader.trim_borders", true)
    val keepScreenOn = boolPref("reader.keep_screen_on", true)
    val fullscreen = boolPref("reader.fullscreen", true)
    val showPageNumber = boolPref("reader.page_number", true)
    val readerBackground = enumPref("reader.background", ReaderBackground.Black)
    val tapZones = enumPref("reader.tap_zones", TapZones.Default)
    val volumeKeys = boolPref("reader.volume_keys", false)
    val volumeKeysInverted = boolPref("reader.volume_keys_inverted", false)
    /** Empty space on each side of webtoon pages, in percent of the screen width. */
    val webtoonSidePadding = intPref("reader.webtoon_padding", 0)

    // Browse
    /** The language last picked in the plugin list; empty for all languages. */
    val pluginLanguage = Pref("browse.plugin_language", "") { it }

    // Downloads
    val downloadOnlyOnWifi = boolPref("downloads.wifi_only", false)
    val deleteAfterReading = boolPref("downloads.delete_after_reading", false)

    // Security and privacy
    val appLock = boolPref("security.app_lock", false)
    val secureScreen = boolPref("security.secure_screen", false)

    // App
    val checkAppUpdates = boolPref("app.check_updates", true)
    /** The newest version whose "What's new" the user has seen; empty before the first launch that records it. */
    val lastSeenVersion = Pref("app.last_seen_version", "") { it }
}

/** One-shot messages for the app-wide snackbar host. */
class UserMessages {
    private val channel = Channel<String>(Channel.BUFFERED)
    val flow = channel.receiveAsFlow()
    fun show(message: String) {
        channel.trySend(message)
    }
}
