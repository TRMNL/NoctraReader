package app.noctra.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.noctra.core.NoctraCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Decides when the data saver is on, from the setting and whether the current
 * network is metered (mobile data, or a hotspot the system marks as metered).
 *
 * While it is on, the reader loads fewer pages ahead and, if the user chose to,
 * the core fetches pages and covers recompressed.
 */
class DataSaver(context: Context, private val core: NoctraCore, settings: Settings, scope: CoroutineScope) {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val metered = MutableStateFlow(connectivity?.isActiveNetworkMetered ?: false)
    private val _online = MutableStateFlow(connectivity?.activeNetwork != null)

    /** Whether the device has a network at all. The reader waits for it before retrying failed pages. */
    val online: StateFlow<Boolean> = _online

    /** True while pages should be saved on: the setting applies to this network. */
    val active: StateFlow<Boolean> = combine(settings.dataSaver.flow, metered) { mode, onMetered ->
        when (mode) {
            DataSaverMode.Off -> false
            DataSaverMode.MobileData -> onMetered
            DataSaverMode.Always -> true
        }
    }.stateIn(scope, SharingStarted.Eagerly, false)

    init {
        connectivity?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _online.value = true
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                metered.value = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }

            override fun onLost(network: Network) {
                metered.value = connectivity.isActiveNetworkMetered
                _online.value = connectivity.activeNetwork != null
            }
        })
        scope.launch(Dispatchers.IO) {
            combine(active, settings.dataSaverCompress.flow, settings.dataSaverQuality.flow) { on, compress, quality ->
                if (on && compress) quality.percent else 0
            }.collect { quality -> runCatching { core.setDataSaver(quality.toUByte()) } }
        }
    }
}
