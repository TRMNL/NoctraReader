package app.noctra.feature.update

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.DownloadProgress
import app.noctra.core.UpdateInfo
import app.noctra.data.io
import app.noctra.data.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateState
    data class ReadyToInstall(val info: UpdateInfo, val apk: File) : UpdateState
}

/** Checks GitHub Releases and installs new versions. Shared app-wide via [UpdateCenter]. */
class UpdateViewModel(private val container: AppContainer) : ViewModel() {
    private val core get() = container.core
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state = _state.asStateFlow()

    /** Automatic check: at most every 12 hours, silent when there is nothing new. */
    fun checkOnLaunch() {
        if (!container.settings.checkAppUpdates.value) return
        viewModelScope.launch {
            val now = System.currentTimeMillis() / 1000
            val last = io { core.getSetting(KEY_LAST_CHECK)?.toLongOrNull() } ?: 0
            if (now - last < 12 * 3600) return@launch
            io { core.setSetting(KEY_LAST_CHECK, now.toString()) }
            runCatching { core.checkForUpdate(container.settings.nightlyBuilds.value) }.getOrNull()?.let { _state.value = UpdateState.Available(it) }
        }
    }

    /** Manual check from Settings: always reports the outcome. */
    fun checkNow() {
        viewModelScope.launch {
            _state.value = UpdateState.Checking
            runCatching { core.checkForUpdate(container.settings.nightlyBuilds.value) }
                .onSuccess { info ->
                    _state.value = if (info != null) UpdateState.Available(info) else UpdateState.Idle
                    if (info == null) container.messages.show("You're on the latest version")
                }
                .onFailure {
                    _state.value = UpdateState.Idle
                    container.messages.show(it.userMessage())
                }
        }
    }

    fun download(context: Context, info: UpdateInfo) {
        val apk = File(context.cacheDir, "updates/noctra-${info.version}.apk")
        viewModelScope.launch {
            _state.value = UpdateState.Downloading(info, 0f)
            val progress = object : DownloadProgress {
                override fun onProgress(downloaded: ULong, total: ULong) {
                    val fraction = if (total > 0u) downloaded.toFloat() / total.toFloat() else 0f
                    _state.value = UpdateState.Downloading(info, fraction)
                }
            }
            runCatching { core.downloadUpdate(info, apk.absolutePath, progress) }
                .onSuccess {
                    _state.value = UpdateState.ReadyToInstall(info, apk)
                    ApkInstaller.install(context, apk)
                }
                .onFailure {
                    _state.value = UpdateState.Available(info)
                    container.messages.show(it.userMessage())
                }
        }
    }

    fun dismiss() {
        _state.value = UpdateState.Idle
    }

    private companion object {
        const val KEY_LAST_CHECK = "app.update_last_check"
    }
}
