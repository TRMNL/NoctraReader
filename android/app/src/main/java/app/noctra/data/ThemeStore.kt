package app.noctra.data

import android.content.Context
import android.util.Log
import app.noctra.core.InstalledTheme
import app.noctra.core.NoctraCore
import app.noctra.ui.theme.AppTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Every theme the user can pick: the ones bundled in `assets/themes` plus
 * those installed from repositories or imported from a file. An installed
 * theme with the same id as a bundled one replaces it (that is how bundled
 * themes get updates).
 */
class ThemeStore(private val context: Context, private val core: NoctraCore) {
    private val bundled: List<AppTheme> by lazy {
        val assets = context.assets
        assets.list(ASSETS).orEmpty().sorted().mapNotNull { file ->
            runCatching { AppTheme.parse(assets.open("$ASSETS/$file").bufferedReader().readText(), AppTheme.BUILTIN) }
                .onFailure { Log.e(TAG, "bundled theme $file is invalid", it) }
                .getOrNull()
        }
    }

    private val _themes = MutableStateFlow<List<AppTheme>>(emptyList())
    val themes: StateFlow<List<AppTheme>> = _themes.asStateFlow()

    init {
        // Synchronous on purpose: a few rows and bundled files, and the first
        // frame must already use the chosen theme instead of flashing the default.
        reload()
    }

    /** Re-reads installed themes, e.g. after an install. */
    fun reload() {
        val installed = runCatching { core.installedThemes() }.getOrDefault(emptyList()).mapNotNull(::toAppTheme)
        val ids = installed.map { it.id }.toSet()
        // The default theme first, then the rest by name.
        _themes.value = (bundled.filter { it.id !in ids } + installed)
            .sortedWith(compareBy<AppTheme> { it.id != DEFAULT_ID }.thenBy { it.name.lowercase() })
    }

    fun find(id: String): AppTheme? = _themes.value.firstOrNull { it.id == id }

    /** Used before installed themes load, and if the chosen theme was removed. */
    val default: AppTheme get() = bundled.firstOrNull { it.id == DEFAULT_ID } ?: bundled.first()

    private fun toAppTheme(t: InstalledTheme): AppTheme? =
        runCatching { AppTheme.parse(t.json, t.repoUrl) }
            .onFailure { Log.e(TAG, "installed theme ${t.id} is unreadable", it) }
            .getOrNull()

    companion object {
        const val DEFAULT_ID = "noctra"
        private const val ASSETS = "themes"
        private const val TAG = "ThemeStore"
    }
}
