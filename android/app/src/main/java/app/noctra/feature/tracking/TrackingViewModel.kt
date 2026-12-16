package app.noctra.feature.tracking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.Manga
import app.noctra.core.Track
import app.noctra.core.TrackSearchResult
import app.noctra.core.TrackStatus
import app.noctra.core.TrackerAccount
import app.noctra.data.io
import app.noctra.data.userMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TrackingState(
    val configured: Boolean = true,
    val account: TrackerAccount? = null,
    val track: Track? = null,
    val query: String = "",
    val results: List<TrackSearchResult> = emptyList(),
    val searching: Boolean = false,
    val busy: Boolean = false,
    val loaded: Boolean = false,
)

class TrackingViewModel(
    private val container: AppContainer,
    private val manga: Manga,
    private val service: String,
) : ViewModel() {
    private val core get() = container.core
    private val _state = MutableStateFlow(TrackingState(query = manga.title))
    val state = _state.asStateFlow()
    private var searchJob: Job? = null

    init {
        viewModelScope.launch { TrackerLogin.accountVersion.collect { load() } }
    }

    private suspend fun load() {
        val (configured, account, track) = io {
            Triple(service in core.trackers(), runCatching { core.trackerAccount(service) }.getOrNull(), core.trackerTrack(service, manga.id))
        }
        _state.update { it.copy(configured = configured, account = account, track = track, loaded = true) }
        if (account != null && track == null && _state.value.results.isEmpty()) search(_state.value.query)
    }

    fun search(query: String) {
        _state.update { it.copy(query = query) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(350) // debounce typing
            _state.update { it.copy(searching = true) }
            val results = runCatching { core.trackerSearch(service, query) }
                .onFailure { container.messages.show(it.userMessage()) }
                .getOrDefault(emptyList())
            _state.update { it.copy(results = results, searching = false) }
        }
    }

    fun bind(result: TrackSearchResult) = act { core.trackerBind(service, manga.id, result.remoteId) }

    fun update(status: TrackStatus? = null, score: UInt? = null, chapters: UInt? = null) {
        val t = _state.value.track ?: return
        act { core.trackerUpdate(service, manga.id, status ?: t.status, score ?: t.score, chapters ?: t.chaptersRead) }
    }

    fun unbind() {
        viewModelScope.launch {
            runCatching { io { core.trackerUnbind(service, manga.id) } }
            _state.update { it.copy(track = null) }
        }
    }

    private fun act(call: suspend () -> Track) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            runCatching { call() }
                .onSuccess { track -> _state.update { it.copy(track = track) } }
                .onFailure { container.messages.show(it.userMessage()) }
            _state.update { it.copy(busy = false) }
        }
    }
}
