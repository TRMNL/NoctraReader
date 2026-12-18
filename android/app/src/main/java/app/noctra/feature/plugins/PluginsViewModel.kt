package app.noctra.feature.plugins

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.PluginCatalog
import app.noctra.core.PluginListing
import app.noctra.core.PluginRepo
import app.noctra.data.LOCAL_SOURCE_ID
import app.noctra.data.Loadable
import app.noctra.data.io
import app.noctra.data.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class PluginsViewModel(private val container: AppContainer) : ViewModel() {
    private val core get() = container.core

    private val _catalog = MutableStateFlow<Loadable<PluginCatalog>>(Loadable.Loading)
    val catalog = _catalog.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing = _refreshing.asStateFlow()

    /** Plugin ids with an install/update/uninstall in flight. */
    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    val busy = _busy.asStateFlow()

    private val _repos = MutableStateFlow<List<PluginRepo>>(emptyList())
    val repos = _repos.asStateFlow()

    /** Ids of installed listings, for "Select all" when removing. */
    private val _installed = MutableStateFlow<List<String>>(emptyList())
    val installed = _installed.asStateFlow()

    private val _removing = MutableStateFlow(false)
    val removing = _removing.asStateFlow()

    /** Listing ids of installed extensions that have settings. */
    private val _withSettings = MutableStateFlow<Set<String>>(emptySet())
    val withSettings = _withSettings.asStateFlow()

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            _refreshing.value = true
            _repos.value = runCatching { io { core.pluginRepos() } }.getOrDefault(emptyList())
            val result = runCatching { core.pluginCatalog() }
            _catalog.value = result.fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
            val listed = result.getOrNull()?.plugins.orEmpty().filter { it.installedVersion != null }
            _installed.value = listed.map { it.id }.distinct()
            _refreshing.value = false
            _withSettings.value = runCatching {
                io {
                    listed.filter { it.extension && container.extensions.hasSettings(packageOf(it)) }.map { it.id }.toSet()
                }
            }.getOrDefault(emptySet())
        }
    }

    fun install(plugin: PluginListing) = withBusy(plugin.id) {
        val source = core.installPlugin(plugin.repoUrl, plugin.id)
        container.messages.show("${source.name} ${source.version} installed")
    }

    fun uninstall(plugin: PluginListing) = withBusy(plugin.id) {
        io { core.uninstallPlugin(plugin.id) }
        container.messages.show("${plugin.name} removed")
    }

    /** Uninstalls the chosen plugins. Series in the library stay, as with removing one plugin. */
    fun uninstallSelected(chosen: Set<String>) {
        if (_removing.value || chosen.isEmpty()) return
        viewModelScope.launch {
            _removing.value = true
            val ids = chosen.filter { it != LOCAL_SOURCE_ID }
            val failed = ids.count { id -> runCatching { io { core.uninstallPlugin(id) } }.isFailure }
            val removed = ids.size - failed
            container.messages.show(
                when {
                    failed > 0 -> "Removed $removed of ${ids.size} plugins"
                    removed == 1 -> "Removed 1 plugin"
                    else -> "Removed $removed plugins"
                },
            )
            _removing.value = false
            refresh()
        }
    }

    companion object {
        /** The package name of an extension listing, whose id is `ext:` and the package. */
        fun packageOf(plugin: PluginListing): String = plugin.id.removePrefix("ext:")
    }

    fun addRepo(input: String) {
        viewModelScope.launch {
            runCatching { core.addPluginRepo(input) }
                .onSuccess { container.messages.show("Added ${it.name}"); refresh() }
                .onFailure { container.messages.show(it.userMessage()) }
        }
    }

    fun removeRepo(repo: PluginRepo) {
        viewModelScope.launch {
            runCatching { io { core.removePluginRepo(repo.url) } }
                .onFailure { container.messages.show(it.userMessage()) }
            refresh()
        }
    }

    private fun withBusy(id: String, action: suspend () -> Unit) {
        if (id in _busy.value) return
        viewModelScope.launch {
            _busy.update { it + id }
            runCatching { action() }.onFailure { container.messages.show(it.userMessage()) }
            _busy.update { it - id }
            refresh()
        }
    }
}
