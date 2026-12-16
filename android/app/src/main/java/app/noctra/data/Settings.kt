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

    val readerMode = enumPref("reader.mode", ReaderMode.Webtoon)
    val trimBorders = boolPref("reader.trim_borders", true)
    val keepScreenOn = boolPref("reader.keep_screen_on", true)
    val themeMode = enumPref("ui.theme", ThemeMode.System)
    val dynamicColor = boolPref("ui.dynamic_color", false)
    val autoUpdateLibrary = boolPref("library.auto_update", true)
    val checkAppUpdates = boolPref("app.check_updates", true)
}

/** One-shot messages for the app-wide snackbar host. */
class UserMessages {
    private val channel = Channel<String>(Channel.BUFFERED)
    val flow = channel.receiveAsFlow()
    fun show(message: String) {
        channel.trySend(message)
    }
}
