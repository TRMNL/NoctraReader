package app.noctra.feature.settings

import app.noctra.feature.downloads.DownloadQueueItem
import app.noctra.feature.downloads.Downloads
import app.noctra.feature.crash.CrashLogDialog
import app.noctra.feature.crash.CrashReporter
import app.noctra.ui.components.TopBarInsets
import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.DataSaverOn
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.BuildConfig
import app.noctra.core.TrackerAccount
import app.noctra.data.BackupInterval
import app.noctra.data.CoreImage
import app.noctra.data.LibraryDisplay
import app.noctra.data.DoublePages
import app.noctra.data.ReaderBackground
import app.noctra.data.ReaderMode
import app.noctra.data.Settings
import app.noctra.data.TapZones
import app.noctra.data.ThemeMode
import app.noctra.data.UpdateInterval
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.feature.backup.AutoBackup
import app.noctra.feature.datafolder.DataFolderSettings
import app.noctra.feature.library.LibraryUpdateWorker
import app.noctra.feature.security.AppLock
import app.noctra.feature.sync.DeviceSyncSettings
import app.noctra.feature.tracking.TrackerLogin
import app.noctra.feature.update.UpdateState
import app.noctra.feature.update.updateViewModel
import app.noctra.ui.components.SectionHeader
import app.noctra.ui.navigation.appContainer
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

private enum class SettingsPage(val title: String, val summary: String, val icon: ImageVector) {
    Appearance("Appearance", "Themes, dark mode, pure black", Icons.Outlined.Palette),
    Library("Library", "Layout, badges, new chapter checks", Icons.Outlined.CollectionsBookmark),
    Reader("Reader", "Reading mode, navigation, display", Icons.AutoMirrored.Outlined.ChromeReaderMode),
    Tracking("Tracking", "MyAnimeList, AniList", Icons.Outlined.Sync),
    DeviceSync("Sync between devices", "Same library and progress on your phone and tablet, over Wi-Fi or hotspot", Icons.Outlined.Devices),
    Security("Security and privacy", "Incognito, app lock, crash reports", Icons.Outlined.Security),
    Storage("Data and storage", "Downloads, backup, cache", Icons.Outlined.Storage),
    DataSaver("Data saver", "Smaller images and fewer preloaded pages on mobile data", Icons.Outlined.DataSaverOn),
    Advanced("Advanced", "Cache limits, reader loading, network, clean-up, logs", Icons.Outlined.Build),
    About("About", "Version, what's new, updates, source code", Icons.Outlined.Info),
}

/** The "More" tab: settings grouped into pages. */
@Composable
fun SettingsScreen(
    onOpenThemes: () -> Unit,
    onOpenChangelog: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenDownloads: () -> Unit = {},
) {
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    BackHandler(enabled = page != null) { page = null }
    AnimatedContent(page, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "settings") { current ->
        if (current == null) {
            SettingsHome(onOpen = { page = it }, onOpenStats = onOpenStats, onOpenDownloads = onOpenDownloads)
        } else {
            SettingsPageScaffold(current.title, onBack = { page = null }) {
                when (current) {
                    SettingsPage.Appearance -> AppearanceSettings(onOpenThemes)
                    SettingsPage.Library -> LibrarySettings()
                    SettingsPage.Reader -> ReaderSettings()
                    SettingsPage.Tracking -> TrackingSettings()
                    SettingsPage.DeviceSync -> DeviceSyncSettings()
                    SettingsPage.Security -> SecuritySettings()
                    SettingsPage.Storage -> StorageSettings()
                    SettingsPage.DataSaver -> DataSaverSettings()
                    SettingsPage.Advanced -> AdvancedSettings()
                    SettingsPage.About -> AboutSettings(onOpenChangelog)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsHome(onOpen: (SettingsPage) -> Unit, onOpenStats: () -> Unit, onOpenDownloads: () -> Unit) {
    Scaffold(topBar = { TopAppBar(windowInsets = TopBarInsets, title = { Text("More") }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            IncognitoPref(icon = true)
            HorizontalDivider()
            ListItem(
                leadingContent = { Icon(Icons.Outlined.Insights, null, tint = MaterialTheme.colorScheme.primary) },
                headlineContent = { Text("Reading stats") },
                supportingContent = { Text("Chapters read, time spent, top series and your yearly recap") },
                modifier = Modifier.clickable(onClick = onOpenStats),
            )
            DownloadQueueItem(onOpenDownloads)
            SettingsPage.entries.forEach { page ->
                ListItem(
                    leadingContent = { Icon(page.icon, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text(page.title) },
                    supportingContent = { Text(page.summary) },
                    modifier = Modifier.clickable { onOpen(page) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsPageScaffold(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = TopBarInsets,
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) { content() }
    }
}

// ------------------------------------------------------------------ pages

@Composable
private fun AppearanceSettings(onOpenThemes: () -> Unit) {
    val container = appContainer()
    val settings = container.settings
    val themeId by settings.themeId.flow.collectAsStateWithLifecycle()
    val themes by container.themes.themes.collectAsStateWithLifecycle()
    ListItem(
        headlineContent = { Text("Theme") },
        supportingContent = { Text((themes.firstOrNull { it.id == themeId } ?: container.themes.default).name + " · browse and install more") },
        modifier = Modifier.clickable(onClick = onOpenThemes),
    )
    ChoicePref("Dark mode", settings.themeMode, ThemeMode.entries) { it.label }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        SwitchPref("Wallpaper colors", "Use Material You colors from your wallpaper", settings.dynamicColor)
    }
    SwitchPref("Pure black dark mode", "True black backgrounds, easier on OLED screens and battery", settings.pureBlack)
    SwitchPref("Cover colors", "Series pages and the reader menu take their accent color from the cover", settings.coverColors)
    val context = LocalContext.current
    SwitchPref(
        "Animated covers",
        "Covers that move on the site (GIF, animated WebP) play while they're on screen. Data saver keeps them still.",
        settings.animatedCovers,
    ) {
        // Covers already in memory were decoded the other way; load them again.
        SingletonImageLoader.get(context).memoryCache?.clear()
    }
}

@Composable
private fun LibrarySettings() {
    val context = LocalContext.current
    val settings = appContainer().settings
    val display by settings.libraryDisplay.flow.collectAsStateWithLifecycle()
    val interval by settings.updateInterval.flow.collectAsStateWithLifecycle()
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val reschedule = { LibraryUpdateWorker.schedule(context, settings) }

    SectionHeader("Display")
    ChoicePref("Layout", settings.libraryDisplay, LibraryDisplay.entries) { it.label }
    if (display != LibraryDisplay.List) {
        ChoicePref("Covers per row", settings.libraryColumns, listOf(0, 2, 3, 4, 5, 6)) { if (it == 0) "Automatic" else "$it" }
    }
    SwitchPref("Unread badges", "Show how many chapters are unread", settings.unreadBadges)
    SwitchPref("New chapter badges", "Mark series with new chapters until you read them", settings.newBadges)
    SwitchPref("Hide series with no chapters", "Leave out series that have no chapters yet", settings.hideNoChapters)

    SectionHeader("New chapters")
    ChoicePref(
        "Check automatically",
        settings.updateInterval,
        UpdateInterval.entries,
        onChanged = { value ->
            reschedule()
            if (value != UpdateInterval.Off && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
    ) { it.label }
    val auto = interval != UpdateInterval.Off
    SwitchPref("Only on Wi-Fi", "Skip checks on mobile data", settings.updateOnlyOnWifi, enabled = auto) { reschedule() }
    SwitchPref("Only while charging", "Save battery", settings.updateOnlyWhileCharging, enabled = auto) { reschedule() }
    SwitchPref(
        "Skip completed series",
        "Don't check series their source marks as completed",
        settings.updateSkipCompleted,
    )
}

@Composable
private fun ReaderSettings() {
    val settings = appContainer().settings
    val volumeKeys by settings.volumeKeys.flow.collectAsStateWithLifecycle()

    SectionHeader("Reading")
    ChoicePref("Default reading mode", settings.readerMode, ReaderMode.entries) { it.label }
    Text(
        "Change the mode for one series from the reader's menu. Noctra remembers it for that series.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    ChoicePref("Webtoon auto-scroll speed", settings.autoScrollSpeed, (1..10).toList()) {
        when (it) {
            1 -> "1 (slowest)"
            10 -> "10 (fastest)"
            else -> "$it"
        }
    }
    ChoicePref("Tap zones", settings.tapZones, TapZones.entries) { it.label }
    SwitchPref("Volume keys turn pages", "Volume down goes forward", settings.volumeKeys)
    SwitchPref("Invert volume keys", "Volume up goes forward", settings.volumeKeysInverted, enabled = volumeKeys)

    SectionHeader("Display")
    SwitchPref("Fullscreen", "Hide the status and navigation bars", settings.fullscreen)
    SwitchPref("Show page number", "Small counter at the bottom", settings.showPageNumber)
    ChoicePref("Two-page spreads", settings.doublePages, DoublePages.entries) { it.label }
    SwitchPref("Cover on its own", "In two-page mode, show the first page alone so the rest pair up like the book", settings.coverAlone)
    ChoicePref("Background color", settings.readerBackground, ReaderBackground.entries) { it.label }
    ChoicePref("Webtoon side padding", settings.webtoonSidePadding, listOf(0, 5, 10, 15, 20, 25)) {
        if (it == 0) "None" else "$it%"
    }
    SwitchPref("Trim page margins", "Crop uniform white or black borders", settings.trimBorders)
    SwitchPref("Retry failed pages automatically", "Keep trying a page that didn't load, and try again as soon as you're back online", settings.autoRetryPages)
    SwitchPref("Keep screen on", "While reading", settings.keepScreenOn)
    SwitchPref("Night filter", "Dim and warm the pages. Adjust it from the reader's settings.", settings.nightFilter)
}

@Composable
private fun TrackingSettings() {
    val container = appContainer()
    val accountVersion by TrackerLogin.accountVersion.collectAsStateWithLifecycle()
    var configured by remember { mutableStateOf<List<String>?>(null) }
    var accounts by remember { mutableStateOf<Map<String, TrackerAccount>>(emptyMap()) }
    LaunchedEffect(accountVersion) {
        io {
            val services = container.core.trackers()
            accounts = services.mapNotNull { s -> runCatching { container.core.trackerAccount(s) }.getOrNull()?.let { s to it } }.toMap()
            configured = services
        }
    }
    val loaded = configured ?: return
    listOf(TrackerLogin.MAL, TrackerLogin.ANILIST).forEach { service ->
        TrackerAccountRow(service, configured = service in loaded, account = accounts[service])
    }
    Text(
        "Progress is sent automatically when you finish a chapter of a tracked series.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}

@Composable
private fun TrackerAccountRow(service: String, configured: Boolean, account: TrackerAccount?) {
    val container = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val name = TrackerLogin.displayName(service)
    when {
        !configured -> ListItem(
            headlineContent = { Text(name) },
            supportingContent = { Text("Not configured in this build (missing client ID)") },
        )
        account == null -> ListItem(
            leadingContent = { Icon(Icons.Outlined.AccountCircle, null) },
            headlineContent = { Text(name) },
            supportingContent = { Text("Sign in to sync reading progress") },
            trailingContent = {
                TextButton(onClick = { scope.launch { TrackerLogin.start(context, container, service) } }) { Text("Sign in") }
            },
        )
        else -> ListItem(
            leadingContent = {
                val avatar = account.avatarUrl
                if (avatar != null) {
                    AsyncImage(CoreImage(avatar), null, Modifier.size(40.dp).clip(CircleShape))
                } else {
                    Icon(Icons.Outlined.AccountCircle, null)
                }
            },
            headlineContent = { Text(name) },
            supportingContent = { Text("Signed in as ${account.username}") },
            trailingContent = {
                TextButton(onClick = { scope.launch { TrackerLogin.logout(container, service) } }) { Text("Sign out") }
            },
        )
    }
}

@Composable
private fun IncognitoPref(icon: Boolean = false) {
    val pref = appContainer().settings.incognito
    val value by pref.flow.collectAsStateWithLifecycle()
    ListItem(
        leadingContent = if (icon) {
            { Icon(Icons.Outlined.VisibilityOff, null, tint = MaterialTheme.colorScheme.primary) }
        } else null,
        headlineContent = { Text("Incognito mode") },
        supportingContent = { Text("Reading isn't saved to history or sent to MyAnimeList or AniList") },
        trailingContent = { Switch(checked = value, onCheckedChange = { pref.set(it) }) },
        modifier = Modifier.clickable { pref.set(!value) },
    )
}

@Composable
private fun SecuritySettings() {
    val container = appContainer()
    val settings = container.settings
    val context = LocalContext.current
    IncognitoPref()
    val available = remember { AppLock.isAvailable(context) }
    SwitchPref(
        "App lock",
        if (available) "Unlock with fingerprint, face or screen lock when you return" else "Set up a screen lock on this device first",
        settings.appLock,
        enabled = available || settings.appLock.value,
        // Confirm it works before turning it on, so nobody locks themselves out.
        intercept = { turningOn ->
            if (!turningOn) return@SwitchPref true
            context.findActivity()?.let { activity -> AppLock.prompt(activity) { settings.appLock.set(true) } }
            false
        },
    )
    SwitchPref("Hide app content", "Blank in recent apps and block screenshots", settings.secureScreen)
    SwitchPref(
        "Send crash reports",
        if (CrashReporter.canSendAutomatically) {
            "After a crash, send the error, app version and phone model to GitHub so it can be fixed"
        } else {
            "After a crash, offer to report it on GitHub"
        },
        settings.crashReports,
    )
}

@Composable
private fun StorageSettings() {
    val container = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = container.settings
    var cacheSize by remember { mutableLongStateOf(0L) }
    var downloadsSize by remember { mutableLongStateOf(0L) }
    var version by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(false) }
    LaunchedEffect(version) {
        cacheSize = io { container.core.imageCacheSize().toLong() }
        downloadsSize = io { container.core.downloadsSize().toLong() }
    }

    // Backup: one JSON file the user saves wherever they like (Drive, Downloads…).
    val createBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val json = io { container.core.exportBackup() }
                io { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray()) } }
            }
                .onSuccess { container.messages.show("Backup saved") }
                .onFailure { container.messages.show(it.userMessage()) }
        }
    }
    val restoreBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            restoring = true
            runCatching {
                val json = io { context.contentResolver.openInputStream(uri)!!.use { it.bufferedReader().readText() } }
                container.core.importBackup(json)
            }
                .onSuccess { r ->
                    io { container.themes.reload() }
                    val missing = if (r.missingSources.isEmpty()) "" else ". Not available: ${r.missingSources.joinToString()}"
                    container.messages.show("Restored ${r.manga} series$missing")
                }
                .onFailure { container.messages.show(it.userMessage()) }
            restoring = false
        }
    }

    DataFolderSettings()

    SectionHeader("Backup")
    ListItem(
        headlineContent = { Text("Create backup") },
        supportingContent = { Text("Library, reading progress, reading stats, tracking, plugins, themes and settings. Account sign-ins are not included.") },
        modifier = Modifier.clickable {
            val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            createBackup.launch("noctra-backup-$date.json")
        },
    )
    ListItem(
        headlineContent = { Text("Restore backup") },
        supportingContent = { Text(if (restoring) "Restoring…" else "Merges with what is here; nothing is deleted") },
        modifier = Modifier.clickable(enabled = !restoring) { restoreBackup.launch(arrayOf("application/json", "*/*")) },
    )

    // Automatic backups: the same file, written on a schedule into a folder the user picks.
    val backupFolder by settings.backupFolder.flow.collectAsStateWithLifecycle()
    val lastAutoBackup by settings.lastAutoBackup.flow.collectAsStateWithLifecycle()
    var folderName by remember { mutableStateOf<String?>(null) }
    var backingUp by remember { mutableStateOf(false) }
    LaunchedEffect(backupFolder) {
        folderName = if (backupFolder.isEmpty()) null else io { AutoBackup.folderName(context, backupFolder) }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) {
            // Turning backups on needs a folder; cancelling the picker leaves them off.
            if (settings.backupFolder.value.isEmpty()) settings.autoBackup.set(BackupInterval.Off)
            return@rememberLauncherForActivityResult
        }
        runCatching { AutoBackup.setFolder(context, settings, uri) }
            .onSuccess {
                if (settings.autoBackup.value == BackupInterval.Off) settings.autoBackup.set(BackupInterval.Daily)
                AutoBackup.schedule(context, settings)
            }
            .onFailure { container.messages.show("Noctra can't use that folder. Try another one.") }
    }
    ChoicePref(
        "Automatic backups",
        settings.autoBackup,
        BackupInterval.entries,
        onChanged = { value ->
            if (value != BackupInterval.Off && settings.backupFolder.value.isEmpty()) {
                pickFolder.launch(null)
            } else {
                AutoBackup.schedule(context, settings)
            }
        },
    ) { it.label }
    ListItem(
        headlineContent = { Text("Backup folder") },
        supportingContent = {
            Text(
                when {
                    backupFolder.isEmpty() -> "Not set. Pick a folder, for example one synced to the cloud."
                    folderName == null -> "Noctra can't open this folder anymore. Tap to pick it again."
                    else -> folderName.orEmpty()
                },
            )
        },
        modifier = Modifier.clickable { pickFolder.launch(null) },
    )
    ChoicePref("Backups to keep", settings.backupKeep, listOf(1, 3, 5, 7, 10, 14)) {
        if (it == 1) "Only the newest" else "The newest $it"
    }
    ListItem(
        headlineContent = { Text("Back up now") },
        supportingContent = {
            Text(
                when {
                    backingUp -> "Backing up…"
                    lastAutoBackup > 0 -> "Last backup to the folder: " +
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
                            .format(java.util.Date(lastAutoBackup))
                    else -> "Writes a backup to the folder right away"
                },
            )
        },
        modifier = Modifier.clickable(enabled = backupFolder.isNotEmpty() && !backingUp) {
            scope.launch {
                backingUp = true
                runCatching { AutoBackup.backUpNow(context, container) }
                    .onSuccess { container.messages.show("Backup saved to ${folderName ?: "the folder"}") }
                    .onFailure { container.messages.show(it.userMessage()) }
                backingUp = false
            }
        },
    )

    SectionHeader("Downloads")
    SwitchPref("Download only on Wi-Fi", "Queued chapters wait for Wi-Fi", settings.downloadOnlyOnWifi) {
        Downloads.start(context)
    }
    SwitchPref("Delete after reading", "Remove a downloaded chapter once you finish it", settings.deleteAfterReading)
    val autoDownload by settings.autoDownloadNew.flow.collectAsStateWithLifecycle()
    SwitchPref(
        "Download new chapters",
        "When a library update finds new chapters of a series you've started reading",
        settings.autoDownloadNew,
    )
    SwitchPref(
        "Download new chapters only on Wi-Fi",
        "New chapters wait for Wi-Fi instead of using mobile data",
        settings.autoDownloadOnlyOnWifi,
        enabled = autoDownload,
    )
    ListItem(
        headlineContent = { Text("Delete all downloads") },
        supportingContent = { Text("Using ${Formatter.formatShortFileSize(context, downloadsSize)}") },
        modifier = Modifier.clickable(enabled = downloadsSize > 0) { confirmDelete = true },
    )
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete all downloads?") },
            text = { Text("Every downloaded chapter is removed from this device. Reading progress is kept.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        io { container.core.deleteAllDownloads() }
                        version++
                        container.messages.show("Downloads deleted")
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    SectionHeader("Cache")
    ListItem(
        headlineContent = { Text("Clear image cache") },
        supportingContent = { Text("Using ${Formatter.formatShortFileSize(context, cacheSize)}") },
        modifier = Modifier.clickable {
            scope.launch {
                io { container.core.clearImageCache() }
                version++
                container.messages.show("Image cache cleared")
            }
        },
    )
    ListItem(
        headlineContent = { Text("Clear cookies") },
        supportingContent = { Text("Sites may ask you to verify again") },
        modifier = Modifier.clickable {
            scope.launch {
                io { container.core.clearCookies() }
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                container.messages.show("Cookies cleared")
            }
        },
    )
}

@Composable
private fun AboutSettings(onOpenChangelog: () -> Unit) {
    val context = LocalContext.current
    val settings = appContainer().settings
    val updates = updateViewModel()
    val updateState by updates.state.collectAsStateWithLifecycle()
    ListItem(headlineContent = { Text("Version") }, supportingContent = { Text(BuildConfig.VERSION_NAME) })
    ListItem(
        headlineContent = { Text("Update log") },
        supportingContent = { Text("What's new and what was fixed in every version") },
        modifier = Modifier.clickable(onClick = onOpenChangelog),
    )
    ListItem(
        headlineContent = { Text("Check for updates") },
        supportingContent = {
            Text(if (updateState == UpdateState.Checking) "Checking…" else "From github.com/${BuildConfig.GITHUB_REPO}")
        },
        modifier = Modifier.clickable(enabled = updateState == UpdateState.Idle) { updates.checkNow() },
    )
    SwitchPref("Check automatically", "Look for a new version when the app starts", settings.checkAppUpdates)
    SwitchPref(
        "Nightly builds",
        "Get new features to try before they reach a release. They may have bugs. " +
            "Turn off to go back to the next release.",
        settings.nightlyBuilds,
        onChanged = { on -> if (on) updates.checkNow() },
    )
    var crashLogs by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("Crash logs") },
        supportingContent = { Text("Crashes saved on this device, and where they were reported") },
        modifier = Modifier.clickable { crashLogs = true },
    )
    if (crashLogs) CrashLogDialog(onDismiss = { crashLogs = false })
    ListItem(
        headlineContent = { Text("Source code") },
        supportingContent = { Text("github.com/${BuildConfig.GITHUB_REPO}") },
        modifier = Modifier.clickable {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${BuildConfig.GITHUB_REPO}")))
        },
    )
}

// ------------------------------------------------------------------ building blocks

/**
 * @param intercept called before a change; return false to apply it yourself later
 *   (e.g. after a confirmation), true to apply it now.
 */
@Composable
internal fun SwitchPref(
    title: String,
    summary: String,
    pref: Settings.Pref<Boolean>,
    enabled: Boolean = true,
    intercept: (Boolean) -> Boolean = { true },
    onChanged: (Boolean) -> Unit = {},
) {
    val value by pref.flow.collectAsStateWithLifecycle()
    val toggle = { v: Boolean ->
        if (intercept(v)) {
            pref.set(v)
            onChanged(v)
        }
    }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        trailingContent = { Switch(checked = value, onCheckedChange = toggle, enabled = enabled) },
        modifier = Modifier.clickable(enabled = enabled) { toggle(!value) },
    )
}

@Composable
internal fun <T> ChoicePref(
    title: String,
    pref: Settings.Pref<T>,
    options: List<T>,
    enabled: Boolean = true,
    onChanged: (T) -> Unit = {},
    label: (T) -> String,
) {
    val value by pref.flow.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(label(value)) },
        modifier = Modifier.clickable(enabled = enabled) { open = true },
    )
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column {
                    options.forEach { option ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .selectable(selected = option == value, role = Role.RadioButton) {
                                    pref.set(option)
                                    onChanged(option)
                                    open = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == value, onClick = null)
                            Text(label(option), Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        )
    }
}

internal tailrec fun Context.findActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
