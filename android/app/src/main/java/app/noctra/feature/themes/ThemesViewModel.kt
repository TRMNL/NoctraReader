package app.noctra.feature.themes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.ThemeCatalog
import app.noctra.core.ThemeListing
import app.noctra.core.ThemeRepo
import app.noctra.data.Loadable
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.ui.theme.AppTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ThemesViewModel(private val container: AppContainer) : ViewModel() {
    private val core get() = container.core
    private val store get() = container.themes

    val installed = store.themes

    private val _catalog = MutableStateFlow<Loadable<ThemeCatalog>>(Loadable.Loading)
    val catalog = _catalog.asStateFlow()

    private val _repos = MutableStateFlow<List<ThemeRepo>>(emptyList())
    val repos = _repos.asStateFlow()

    /** Theme ids being installed. */
    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    val busy = _busy.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _repos.value = io { runCatching { core.themeRepos() }.getOrDefault(emptyList()) }
            _catalog.value = Loadable.Loading
            _catalog.value = runCatching { core.themeCatalog() }.fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
        }
    }

    fun select(theme: AppTheme) = container.settings.themeId.set(theme.id)

    fun install(listing: ThemeListing) {
        if (listing.id in _busy.value) return
        viewModelScope.launch {
            _busy.update { it + listing.id }
            runCatching { core.installTheme(listing.repoUrl, listing.id) }
                .onSuccess { theme ->
                    io { store.reload() }
                    container.settings.themeId.set(theme.id)
                    container.messages.show("${theme.name} applied")
                }
                .onFailure { container.messages.show(it.userMessage()) }
            _busy.update { it - listing.id }
            refresh()
        }
    }

    fun uninstall(theme: AppTheme) {
        viewModelScope.launch {
            runCatching { io { core.uninstallTheme(theme.id) } }
                .onFailure { container.messages.show(it.userMessage()) }
            io { store.reload() }
            if (container.settings.themeId.value == theme.id && store.find(theme.id) == null) {
                container.settings.themeId.set(store.default.id)
            }
            refresh()
        }
    }

    /** Installs a theme file the user picked; reports what is wrong with it otherwise. */
    fun import(json: String) {
        viewModelScope.launch {
            runCatching { io { core.importTheme(json) } }
                .onSuccess { theme ->
                    io { store.reload() }
                    container.settings.themeId.set(theme.id)
                    container.messages.show("${theme.name} imported and applied")
                }
                .onFailure { container.messages.show(it.userMessage()) }
        }
    }

    fun addRepo(input: String) {
        viewModelScope.launch {
            runCatching { core.addThemeRepo(input) }
                .onSuccess { container.messages.show("Added ${it.name}") }
                .onFailure { container.messages.show(it.userMessage()) }
            refresh()
        }
    }

    fun removeRepo(url: String) {
        viewModelScope.launch {
            io { runCatching { core.removeThemeRepo(url) } }
            refresh()
        }
    }
}
