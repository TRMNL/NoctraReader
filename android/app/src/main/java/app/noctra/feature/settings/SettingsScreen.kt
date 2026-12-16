package app.noctra.feature.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.BuildConfig
import app.noctra.core.TrackerAccount
import app.noctra.data.CoreImage
import app.noctra.data.ReaderMode
import app.noctra.data.Settings
import app.noctra.data.ThemeMode
import app.noctra.data.io
import app.noctra.feature.library.LibraryUpdateWorker
import app.noctra.feature.tracking.TrackerLogin
import app.noctra.feature.update.UpdateState
import app.noctra.feature.update.updateViewModel
import app.noctra.ui.components.SectionHeader
import app.noctra.ui.navigation.appContainer
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen() {
    val container = appContainer()
    val settings = container.settings
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updates = updateViewModel()
    val updateState by updates.state.collectAsStateWithLifecycle()

    // Tracker account
    val accountVersion by TrackerLogin.accountVersion.collectAsStateWithLifecycle()
    var malConfigured by remember { mutableStateOf(true) }
    var account by remember { mutableStateOf<TrackerAccount?>(null) }
    LaunchedEffect(accountVersion) {
        io {
            malConfigured = TrackerLogin.MAL in container.core.trackers()
            account = runCatching { container.core.trackerAccount(TrackerLogin.MAL) }.getOrNull()
        }
    }

    // Storage
    var cacheSize by remember { mutableStateOf(0L) }
    var storageVersion by remember { mutableStateOf(0) }
    LaunchedEffect(storageVersion) { cacheSize = io { container.core.imageCacheSize().toLong() } }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    Scaffold(topBar = { TopAppBar(title = { Text("More") }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            SectionHeader("Tracking")
            when {
                !malConfigured -> ListItem(
                    headlineContent = { Text("MyAnimeList") },
                    supportingContent = { Text("Not configured in this build (missing client ID)") },
                )
                account == null -> ListItem(
                    leadingContent = { Icon(Icons.Outlined.AccountCircle, null) },
                    headlineContent = { Text("MyAnimeList") },
                    supportingContent = { Text("Sign in to sync reading progress") },
                    trailingContent = { TextButton(onClick = { scope.launch { TrackerLogin.start(context, container) } }) { Text("Sign in") } },
                )
                else -> ListItem(
                    leadingContent = {
                        val avatar = account?.avatarUrl
                        if (avatar != null) {
                            AsyncImage(CoreImage(avatar), null, Modifier.size(40.dp).clip(CircleShape))
                        } else {
                            Icon(Icons.Outlined.AccountCircle, null)
                        }
                    },
                    headlineContent = { Text("MyAnimeList") },
                    supportingContent = { Text("Signed in as ${account?.username}") },
                    trailingContent = { TextButton(onClick = { scope.launch { TrackerLogin.logout(container) } }) { Text("Sign out") } },
                )
            }

            SectionHeader("Reader")
            ChoicePref("Reading mode", settings.readerMode, ReaderMode.entries) { it.label }
            SwitchPref("Trim page margins", "Crop uniform white or black borders", settings.trimBorders)
            SwitchPref("Keep screen on", "While reading", settings.keepScreenOn)

            SectionHeader("Appearance")
            ChoicePref("Theme", settings.themeMode, ThemeMode.entries) { it.label }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SwitchPref("Wallpaper colors", "Use Material You colors from your wallpaper", settings.dynamicColor)
            }

            SectionHeader("Library")
            SwitchPref(
                "Check for new chapters",
                "Every 12 hours on a network connection, with a notification",
                settings.autoUpdateLibrary,
            ) { enabled ->
                LibraryUpdateWorker.schedule(context, enabled)
                if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            SectionHeader("Storage")
            ListItem(
                headlineContent = { Text("Clear image cache") },
                supportingContent = { Text("Using ${Formatter.formatShortFileSize(context, cacheSize)}") },
                modifier = Modifier.clickable {
                    scope.launch {
                        io { container.core.clearImageCache() }
                        storageVersion++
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

            SectionHeader("About")
            ListItem(
                headlineContent = { Text("Version") },
                supportingContent = { Text(BuildConfig.VERSION_NAME) },
            )
            ListItem(
                headlineContent = { Text("Check for updates") },
                supportingContent = {
                    Text(if (updateState == UpdateState.Checking) "Checking…" else "From github.com/${BuildConfig.GITHUB_REPO}")
                },
                modifier = Modifier.clickable(enabled = updateState == UpdateState.Idle) { updates.checkNow() },
            )
            SwitchPref("Check automatically", "Look for a new version when the app starts", settings.checkAppUpdates)
            ListItem(
                headlineContent = { Text("Source code") },
                supportingContent = { Text("github.com/${BuildConfig.GITHUB_REPO}") },
                modifier = Modifier.clickable {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${BuildConfig.GITHUB_REPO}")))
                },
            )
        }
    }
}

@Composable
private fun SwitchPref(
    title: String,
    summary: String,
    pref: Settings.Pref<Boolean>,
    onChanged: (Boolean) -> Unit = {},
) {
    val value by pref.flow.collectAsStateWithLifecycle()
    val toggle = { v: Boolean -> pref.set(v); onChanged(v) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        trailingContent = { Switch(checked = value, onCheckedChange = toggle) },
        modifier = Modifier.clickable { toggle(!value) },
    )
}

@Composable
private fun <T> ChoicePref(title: String, pref: Settings.Pref<T>, options: List<T>, label: (T) -> String) {
    val value by pref.flow.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    Box {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = { Text(label(value)) },
            modifier = Modifier.clickable { open = true },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(label(option)) }, onClick = { pref.set(option); open = false })
            }
        }
    }
}
