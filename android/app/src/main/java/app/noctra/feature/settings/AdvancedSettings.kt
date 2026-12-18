package app.noctra.feature.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.text.format.Formatter
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.noctra.feature.downloads.Downloads
import app.noctra.BuildConfig
import app.noctra.data.DataSaverMode
import app.noctra.data.DataSaverQuality
import app.noctra.core.ImageCacheOptions
import app.noctra.core.ImageCacheUsage
import app.noctra.data.DnsProvider
import app.noctra.data.ImageCacheAges
import app.noctra.data.ImageCacheLimits
import app.noctra.data.NetworkTimeouts
import app.noctra.data.ReaderMemory
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.feature.library.LibraryUpdateWorker
import app.noctra.ui.components.SectionHeader
import app.noctra.ui.navigation.appContainer
import coil3.SingletonImageLoader
import kotlinx.coroutines.launch
import java.io.File

// ------------------------------------------------------------------ data saver

@Composable
internal fun DataSaverSettings() {
    val container = appContainer()
    val context = LocalContext.current
    val settings = container.settings
    val mode by settings.dataSaver.flow.collectAsStateWithLifecycle()
    val active by container.dataSaver.active.collectAsStateWithLifecycle()
    val compress by settings.dataSaverCompress.flow.collectAsStateWithLifecycle()
    val on = mode != DataSaverMode.Off

    ChoicePref("Data saver", settings.dataSaver, DataSaverMode.entries) { it.label }
    Note(
        when {
            !on -> "Turn on to use less mobile data while reading."
            active -> "On now. The reader loads 2 pages ahead instead of 6, and stops loading the next chapter early."
            else -> "Off on this network. It turns on by itself when you switch to mobile data."
        },
    )

    SectionHeader("Smaller images")
    SwitchPref(
        "Compress images",
        "Pages and covers load as smaller WebP images, often a third of the size, through wsrv.nl, " +
            "a free image service. It sees the addresses of the pages you read. Downloads keep full quality.",
        settings.dataSaverCompress,
        enabled = on,
    )
    ChoicePref("Image quality", settings.dataSaverQuality, DataSaverQuality.entries, enabled = on && compress) { it.label }
    Note("Images a site won't share with wsrv.nl load normally, and so do pages already saved on this phone.")

    SectionHeader("Wait for Wi-Fi")
    val reschedule = { LibraryUpdateWorker.schedule(context, settings) }
    SwitchPref("Check for new chapters only on Wi-Fi", "Library updates skip mobile data", settings.updateOnlyOnWifi) {
        reschedule()
    }
    SwitchPref("Download only on Wi-Fi", "Queued chapters wait for Wi-Fi", settings.downloadOnlyOnWifi) {
        Downloads.start(context)
    }
    SwitchPref(
        "Download new chapters only on Wi-Fi",
        "Automatic downloads of new chapters wait for Wi-Fi",
        settings.autoDownloadOnlyOnWifi,
    )
}

// ------------------------------------------------------------------ advanced

@Composable
internal fun AdvancedSettings() {
    val container = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = container.settings
    val core = container.core
    val dohId by settings.dnsOverHttps.flow.collectAsStateWithLifecycle()
    val userAgent by settings.userAgent.flow.collectAsStateWithLifecycle()
    var editingUserAgent by remember { mutableStateOf(false) }
    var confirmCleanUp by remember { mutableStateOf(false) }
    var confirmWebView by remember { mutableStateOf(false) }
    var pickDns by remember { mutableStateOf(false) }

    /** Applies network settings in the core first, so a bad value is never saved. */
    fun applyNetwork(newUserAgent: String, newDoh: String, done: String) {
        scope.launch {
            runCatching { io { core.setNetworkOptions(newUserAgent, newDoh) } }
                .onSuccess {
                    settings.userAgent.set(newUserAgent.trim())
                    settings.dnsOverHttps.set(newDoh)
                    container.messages.show(done)
                }
                .onFailure { container.messages.show(it.userMessage()) }
        }
    }

    SectionHeader("Network")
    ListItem(
        headlineContent = { Text("DNS over HTTPS") },
        supportingContent = {
            Text(DnsProvider.fromId(dohId).label + ". Can open sites your network's DNS blocks or gets wrong.")
        },
        modifier = Modifier.clickable { pickDns = true },
    )
    ListItem(
        headlineContent = { Text("User agent") },
        supportingContent = { Text(userAgent.ifBlank { "Default (this phone's browser)" }, maxLines = 2) },
        modifier = Modifier.clickable { editingUserAgent = true },
    )
    ChoicePref("Request timeout", settings.networkTimeout, NetworkTimeouts, onChanged = { secs ->
        scope.launch {
            runCatching { io { core.setNetworkTimeout(secs.toUInt()) } }
                .onFailure { container.messages.show(it.userMessage()) }
        }
    }) { secs -> timeoutLabel(secs) }
    ListItem(
        headlineContent = { Text("Clear WebView data") },
        supportingContent = { Text("Cookies, storage and cache of the built-in browser. Sites may ask you to verify again.") },
        modifier = Modifier.clickable { confirmWebView = true },
    )

    ImageCacheSection()
    ReaderLoadingSection()

    SectionHeader("Data")
    ListItem(
        headlineContent = { Text("Clean up database") },
        supportingContent = {
            Text("Remove series you only browsed: not in your library, never read, downloaded or tracked")
        },
        modifier = Modifier.clickable { confirmCleanUp = true },
    )
    ListItem(
        headlineContent = { Text("Reset per-series reading modes") },
        supportingContent = { Text("Every series goes back to your default reading mode") },
        modifier = Modifier.clickable {
            scope.launch {
                runCatching { io { core.resetSeriesReaderModes() } }
                    .onSuccess { n -> container.messages.show(if (n == 0u) "No series had its own mode" else "Reset $n series") }
                    .onFailure { container.messages.show(it.userMessage()) }
            }
        },
    )

    SectionHeader("Troubleshooting")
    ListItem(
        headlineContent = { Text("Share app logs") },
        supportingContent = { Text("Recent messages from Noctra, to attach to a bug report") },
        modifier = Modifier.clickable {
            scope.launch {
                runCatching { io { writeLogs(context) } }
                    .onSuccess { file -> shareLogs(context, file) }
                    .onFailure { container.messages.show("Couldn't read the logs: ${it.message}") }
            }
        },
    )
    BatteryOptimizationItem()
    ListItem(
        headlineContent = { Text("Background work keeps stopping?") },
        supportingContent = { Text("Fixes for your phone's brand at dontkillmyapp.com") },
        modifier = Modifier.clickable {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://dontkillmyapp.com/")))
        },
    )

    if (pickDns) {
        AlertDialog(
            onDismissRequest = { pickDns = false },
            title = { Text("DNS over HTTPS") },
            text = {
                Column {
                    DnsProvider.entries.forEach { provider ->
                        ListItem(
                            headlineContent = { Text(provider.label) },
                            trailingContent = { if (provider.id == dohId) Text("✓") },
                            modifier = Modifier.clickable {
                                pickDns = false
                                applyNetwork(userAgent, provider.id, "DNS: ${provider.label}")
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickDns = false }) { Text("Cancel") } },
        )
    }

    if (editingUserAgent) {
        var text by remember { mutableStateOf(userAgent.ifBlank { core.defaultUserAgent() }) }
        AlertDialog(
            onDismissRequest = { editingUserAgent = false },
            title = { Text("User agent") },
            text = {
                Column {
                    Text(
                        "Sent to every site, by Noctra and its built-in browser. Change it only if a site " +
                            "blocks this one. Sites may ask you to verify again.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it.replace("\n", "") },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        maxLines = 6,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    editingUserAgent = false
                    val custom = if (text.trim() == core.defaultUserAgent()) "" else text
                    applyNetwork(custom, dohId, "User agent saved")
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = {
                    editingUserAgent = false
                    applyNetwork("", dohId, "Default user agent restored")
                }) { Text("Reset") }
            },
        )
    }

    if (confirmCleanUp) {
        AlertDialog(
            onDismissRequest = { confirmCleanUp = false },
            title = { Text("Clean up database?") },
            text = {
                Text(
                    "Series you opened while browsing but never added, read, downloaded, tracked, bookmarked or put in a " +
                        "category are removed. Your library, history and reading stats are kept.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmCleanUp = false
                    scope.launch {
                        runCatching { io { core.cleanDatabase() } }
                            .onSuccess { n -> container.messages.show(if (n == 0u) "Nothing to clean up" else "Removed $n series") }
                            .onFailure { container.messages.show(it.userMessage()) }
                    }
                }) { Text("Clean up") }
            },
            dismissButton = { TextButton(onClick = { confirmCleanUp = false }) { Text("Cancel") } },
        )
    }

    if (confirmWebView) {
        AlertDialog(
            onDismissRequest = { confirmWebView = false },
            title = { Text("Clear WebView data?") },
            text = { Text("Sites that check your browser will ask again, and you're signed out of sites in the built-in browser.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmWebView = false
                    clearWebViewData(context)
                    scope.launch {
                        runCatching { io { core.clearCookies() } }
                        container.messages.show("WebView data cleared")
                    }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmWebView = false }) { Text("Cancel") } },
        )
    }
}

/** Size and age limits of the image cache, and ways to empty it. */
@Composable
private fun ImageCacheSection() {
    val container = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = container.settings
    val limit by settings.imageCacheLimit.flow.collectAsStateWithLifecycle()
    var usage by remember { mutableStateOf<ImageCacheUsage?>(null) }
    var version by remember { mutableIntStateOf(0) }
    var confirmClearAll by remember { mutableStateOf(false) }
    LaunchedEffect(version) {
        usage = runCatching { io { container.core.imageCacheUsage() } }.getOrNull()
    }

    fun applyCacheOptions() {
        val options = ImageCacheOptions(
            limitMb = settings.imageCacheLimit.value.toUInt(),
            maxAgeDays = settings.imageCacheMaxAge.value.toUInt(),
            clearOnStart = settings.clearCacheOnStart.value,
        )
        scope.launch {
            runCatching { io { container.core.setImageCacheOptions(options) } }
                .onSuccess { version++ }
                .onFailure { container.messages.show(it.userMessage()) }
        }
    }

    SectionHeader("Image cache")
    Note(
        "Covers and pages you read online are kept on this phone, so they open instantly next time and " +
            "don't use data again. Downloaded chapters are separate and never removed by these options.",
    )
    ListItem(
        headlineContent = { Text("Clear image cache") },
        supportingContent = {
            val used = usage
            Text(
                when {
                    used == null -> "Counting…"
                    limit == 0 -> "${imageCount(used.files)}, ${size(context, used.bytes.toLong())} (no limit)"
                    else -> "${imageCount(used.files)}, ${size(context, used.bytes.toLong())} of ${cacheLimitLabel(limit)}"
                },
            )
        },
        modifier = Modifier.clickable {
            scope.launch {
                io { container.core.clearImageCache() }
                version++
                container.messages.show("Image cache cleared")
            }
        },
    )
    ChoicePref("Cache size limit", settings.imageCacheLimit, ImageCacheLimits, onChanged = { applyCacheOptions() }) {
        cacheLimitLabel(it)
    }
    ChoicePref(
        "Remove images not opened for",
        settings.imageCacheMaxAge,
        ImageCacheAges,
        onChanged = { applyCacheOptions() },
    ) { days -> cacheAgeLabel(days) }
    SwitchPref(
        "Clear when Noctra starts",
        "Start every session with an empty image cache. Pages load from the internet again.",
        settings.clearCacheOnStart,
    ) { applyCacheOptions() }
    ListItem(
        headlineContent = { Text("Clear all caches") },
        supportingContent = {
            Text("Image cache, the built-in browser's cache, covers held in memory and temporary files. Keeps cookies and downloads.")
        },
        modifier = Modifier.clickable { confirmClearAll = true },
    )

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Clear all caches?") },
            text = { Text("Covers and pages load from the internet again. You stay signed in to sites, and downloads are kept.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearAll = false
                    clearBrowserCache(context)
                    SingletonImageLoader.get(context).memoryCache?.clear()
                    scope.launch {
                        val freed = io {
                            val images = container.core.imageCacheUsage().bytes.toLong()
                            container.core.clearImageCache()
                            images + clearTemporaryFiles(context)
                        }
                        version++
                        container.messages.show("Caches cleared, ${size(context, freed)} freed")
                    }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") } },
        )
    }
}

/** How far ahead the reader loads, and how much it keeps in memory. */
@Composable
private fun ReaderLoadingSection() {
    val settings = appContainer().settings
    SectionHeader("Reader loading")
    ChoicePref("Pages loaded ahead", settings.pagesAhead, PagesAheadChoices) { n ->
        if (n == 6) "6 pages (default)" else "$n pages"
    }
    SwitchPref(
        "Load the next chapter early",
        "Near the end of a chapter, fetch the next one's first pages so it opens instantly",
        settings.preloadNextChapter,
    )
    ChoicePref("Reader memory", settings.readerMemory, ReaderMemory.entries) { it.label }
    Note("The data saver still limits loading to 2 pages ahead while it's on. Changes apply to the next chapter you open.")
}

/** Shows whether Android may stop background work, and asks to be left alone. */
@SuppressLint("BatteryLife") // Sideloaded from GitHub; library updates and downloads need it.
@Composable
private fun BatteryOptimizationItem() {
    val context = LocalContext.current
    val power = remember { context.getSystemService(PowerManager::class.java) }
    var ignoring by remember { mutableStateOf(true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Re-checked when coming back from the system screen.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            ignoring = power?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        }
    }
    ListItem(
        headlineContent = { Text("Battery optimization") },
        supportingContent = {
            Text(
                if (ignoring) {
                    "Off for Noctra. Library updates and downloads can run in the background."
                } else {
                    "On. Android may stop library updates and downloads. Tap to turn it off for Noctra."
                },
            )
        },
        modifier = Modifier.clickable {
            val intent = if (ignoring) {
                Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            } else {
                Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            }
            runCatching { context.startActivity(intent) }
                .onFailure { runCatching { context.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
        },
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

private val PagesAheadChoices = listOf(2, 4, 6, 10, 15, 20)

private fun size(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

private fun imageCount(n: ULong) = if (n == 1uL) "1 image" else "$n images"

private fun cacheLimitLabel(mb: Int): String = when {
    mb == 0 -> "No limit"
    mb >= 1024 && mb % 1024 == 0 -> "${mb / 1024} GB"
    else -> "$mb MB"
} + if (mb == 512) " (default)" else ""

private fun cacheAgeLabel(days: Int): String = when (days) {
    0 -> "Never (only when the cache is full)"
    1 -> "1 day"
    else -> "$days days"
}

private fun timeoutLabel(secs: Int): String = when (secs) {
    0 -> "1 minute (default)"
    else -> if (secs % 60 == 0) "${secs / 60} minutes" else "$secs seconds"
}

/** Empties the built-in browser's cache only; cookies and site storage stay. */
private fun clearBrowserCache(context: Context) {
    WebView(context).apply {
        clearCache(true)
        destroy()
    }
}

/** Deletes temporary files (shared logs, downloaded updates) outside the core's own cache. Returns bytes freed. */
private fun clearTemporaryFiles(context: Context): Long =
    listOf("logs", "updates").sumOf { name ->
        val dir = context.cacheDir.resolve(name)
        val bytes = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
        if (dir.deleteRecursively()) bytes else 0L
    }

private fun clearWebViewData(context: Context) {
    CookieManager.getInstance().removeAllCookies(null)
    CookieManager.getInstance().flush()
    WebStorage.getInstance().deleteAllData()
    @Suppress("DEPRECATION")
    WebViewDatabase.getInstance(context).clearFormData()
    WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
    WebView(context).apply {
        clearCache(true)
        destroy()
    }
}

/** This app's recent log lines (Android only lets an app read its own), saved for sharing. */
private fun writeLogs(context: Context): File {
    val dir = context.cacheDir.resolve("logs").apply { mkdirs() }
    val file = dir.resolve("noctra-log.txt")
    val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "--pid=${android.os.Process.myPid()}")
        .redirectErrorStream(true)
        .start()
    val lines = process.inputStream.bufferedReader().readLines().takeLast(MAX_LOG_LINES)
    process.waitFor()
    file.writeText(
        buildString {
            appendLine("Noctra ${BuildConfig.VERSION_NAME}")
            appendLine("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            appendLine()
            lines.forEach(::appendLine)
        },
    )
    return file
}

private fun shareLogs(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Noctra logs")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "Share logs").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private const val MAX_LOG_LINES = 5000
