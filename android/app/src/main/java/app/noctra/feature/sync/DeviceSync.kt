package app.noctra.feature.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.NoctraCore
import app.noctra.core.PairingCode
import app.noctra.core.SyncHost
import app.noctra.core.SyncNetwork
import app.noctra.core.SyncReport
import app.noctra.core.SyncResult
import app.noctra.core.SyncStatus
import app.noctra.data.io
import app.noctra.ui.navigation.appContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps the library and reading progress the same on paired devices, over a Wi-Fi or
 * hotspot they share. The core does the pairing, encryption and merging; this tells it
 * which networks there are, and when the app is on screen.
 */
class DeviceSync(
    private val context: Context,
    private val scope: CoroutineScope,
    private val coreProvider: () -> NoctraCore,
) : SyncHost {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** Without this, many phones ignore packets sent to everyone on the network. */
    private val multicast by lazy {
        context.applicationContext.getSystemService(WifiManager::class.java)
            ?.createMulticastLock("noctra-sync")
            ?.apply { setReferenceCounted(false) }
    }

    private val _status = MutableStateFlow<SyncStatus?>(null)

    /** Null until loaded. */
    val status = _status.asStateFlow()

    private val _changes = MutableStateFlow(0)

    /** Goes up when a sync changed the library here. */
    val changes = _changes.asStateFlow()

    private val _paired = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Names of devices that just used this one's code. */
    val paired = _paired.asSharedFlow()

    private val opening = Mutex()
    private var opened = false
    private var job: Job? = null

    /** The core, with device sync loaded. */
    private suspend fun core(): NoctraCore = opening.withLock {
        val core = io { coreProvider() }
        if (!opened) {
            // Never part of Android's cloud backup: it holds the keys shared with paired devices.
            io { core.syncOpen(context.noBackupFilesDir.resolve("sync").absolutePath, deviceName(), this) }
            opened = true
        }
        core
    }

    /** The app came on screen: be reachable, and look for the other device now and then. */
    fun onStart() {
        val stopping = job
        job = scope.launch(Dispatchers.IO) {
            // Not at the same time, or the stop could come last.
            stopping?.cancelAndJoin()
            quietly {
                core().syncStart()
                refresh()
            }
            while (true) {
                if (isOn()) quietly { core().syncNow() }
                delay(SYNC_EVERY)
            }
        }
    }

    /** The app left the screen: pass on what was just read, then stop. */
    fun onStop() {
        val running = job
        job = scope.launch(Dispatchers.IO) {
            running?.cancelAndJoin()
            if (isOn()) withTimeoutOrNull(LAST_SYNC_LIMIT) { quietly { core().syncNow() } }
            quietly { core().syncStop() }
            multicast?.release()
        }
    }

    private fun isOn() = _status.value?.let { it.enabled && it.devices.isNotEmpty() } == true

    /** For work nobody asked for just now: being offline or alone is normal. */
    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "sync: ${e.message}")
        }
    }

    suspend fun refresh() {
        _status.value = core().let { io { it.syncStatus() } }
        if (isOn()) multicast?.acquire()
    }

    suspend fun setEnabled(enabled: Boolean) {
        core().let { io { it.syncSetEnabled(enabled) } }
        refresh()
        if (enabled) quietly { core().syncNow() }
    }

    suspend fun syncNow(): SyncResult = core().syncNow()

    suspend fun createCode(): PairingCode {
        multicast?.acquire()
        return core().syncCreateCode()
    }

    fun cancelCode() {
        scope.launch(Dispatchers.IO) { quietly { core().syncCancelCode() } }
    }

    suspend fun pair(code: String): SyncReport = try {
        core().syncPair(code)
    } finally {
        // Pairing may have worked even when the first sync didn't.
        quietly { refresh() }
    }

    suspend fun remove(deviceId: String) {
        core().let { io { it.syncRemoveDevice(deviceId) } }
        refresh()
    }

    /** Returns the names of the sources that couldn't be installed. */
    suspend fun installSources(): List<String> = core().syncInstallSources().also { refresh() }

    // ------------------------------------------------------------------ called by the core

    override fun onSynced(report: SyncReport) {
        if (report.seriesAdded + report.seriesRemoved + report.seriesUpdated > 0u) _changes.update { it + 1 }
        scope.launch(Dispatchers.IO) { quietly { refresh() } }
    }

    override fun onPaired(deviceName: String) {
        _paired.tryEmit(deviceName)
        scope.launch(Dispatchers.IO) { quietly { refresh() } }
    }

    /**
     * Every Wi-Fi, hotspot and cable network. A hotspot this device shares isn't one of
     * Android's networks, only a network interface, so the interfaces are what's listed.
     */
    override fun networks(): List<SyncNetwork> = runCatching {
        @Suppress("DEPRECATION") // The replacement only reports networks over time, through callbacks.
        val known: Map<String, Pair<Network, LinkProperties>> = connectivity.allNetworks.mapNotNull { network ->
            val link = connectivity.getLinkProperties(network) ?: return@mapNotNull null
            link.interfaceName?.let { it to (network to link) }
        }.toMap()
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && MOBILE.none(it.name::startsWith) }
            .filterNot { nic ->
                val capabilities = known[nic.name]?.let { connectivity.getNetworkCapabilities(it.first) }
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true ||
                    capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
            .flatMap { nic ->
                val (network, link) = known[nic.name] ?: (null to null)
                nic.interfaceAddresses.mapNotNull { at ->
                    val address = at.address as? Inet4Address ?: return@mapNotNull null
                    SyncNetwork(
                        address = address.hostAddress ?: return@mapNotNull null,
                        prefixLength = at.networkPrefixLength.toInt().toUByte(),
                        broadcast = broadcastAddress(address, at.networkPrefixLength.toInt()),
                        gateway = link?.routes?.firstNotNullOfOrNull { route ->
                            (route.gateway as? Inet4Address)?.takeUnless { it.isAnyLocalAddress }?.hostAddress
                        },
                        handle = network?.networkHandle ?: 0L,
                    )
                }
            }
    }.onFailure { Log.w(TAG, "couldn't list networks", it) }.getOrDefault(emptyList())

    private fun deviceName(): String {
        val model = Build.MODEL.orEmpty()
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar(Char::uppercase)
        return if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim()
    }

    private companion object {
        const val TAG = "DeviceSync"
        val SYNC_EVERY = 30.seconds
        val LAST_SYNC_LIMIT = 15.seconds

        /** Interface names of mobile data and VPNs. */
        val MOBILE = listOf("rmnet", "ccmni", "pdp", "ppp", "tun", "v4-", "clat", "dummy")
    }
}

/** The address that reaches everyone on [address]'s network. */
internal fun broadcastAddress(address: Inet4Address, prefixLength: Int): String {
    val hostBits = 32 - prefixLength.coerceIn(0, 32)
    val hostMask = ((1L shl hostBits) - 1).toInt()
    val bytes = address.address.mapIndexed { i, b -> (b.toInt() or (hostMask ushr (24 - 8 * i))).toByte() }
    return InetAddress.getByAddress(bytes.toByteArray()).hostAddress.orEmpty()
}

/** Runs [reload] when a sync changed the library while this screen is showing. */
@Composable
fun OnSynced(reload: () -> Unit) {
    val sync = appContainer().deviceSync
    val changes by sync.changes.collectAsStateWithLifecycle()
    val seen = remember { sync.changes.value }
    LaunchedEffect(changes) { if (changes != seen) reload() }
}
