package app.noctra.feature.changelog

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.noctra.BuildConfig
import app.noctra.data.Changelog
import app.noctra.data.Release
import app.noctra.data.Settings
import app.noctra.ui.navigation.appContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** At most this many versions in the dialog; the rest are one tap away in the update log. */
private const val MAX_RELEASES = 5

/**
 * Shows what changed once after every update: every release since the version the user
 * last saw, up to the installed one. Fresh installs see nothing. Returns true while the
 * dialog is showing, so other launch dialogs can wait their turn.
 */
@Composable
fun WhatsNewPrompt(onOpenLog: () -> Unit): Boolean {
    val context = LocalContext.current
    val settings = appContainer().settings
    // Keeps a nightly suffix ("0.3.6-nightly.12"): nightly builds have their own section.
    val current = BuildConfig.VERSION_NAME.removeSuffix("-debug")
    var pending by remember { mutableStateOf<List<Release>?>(null) }
    LaunchedEffect(Unit) { pending = withContext(Dispatchers.IO) { pendingReleases(context, settings, current) } }

    val releases = pending
    if (releases.isNullOrEmpty()) return false

    val dismiss = {
        settings.lastSeenVersion.set(current)
        pending = emptyList()
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("What's new in $current") },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                val single = releases.size == 1
                releases.take(MAX_RELEASES).forEach { ReleaseNotes(it, isCurrent = false, showHeading = !single) }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Got it") } },
        dismissButton = {
            TextButton(onClick = {
                dismiss()
                onOpenLog()
            }) { Text("Full update log") }
        },
    )
    return true
}

private fun pendingReleases(context: Context, settings: Settings, current: String): List<Release> {
    val lastSeen = settings.lastSeenVersion.value
    val all = Changelog.load(context)
    val releases = when {
        lastSeen.isEmpty() -> {
            // First launch of a version that records this. An update from an older
            // version shows the installed version's notes; a fresh install shows nothing.
            if (wasUpdated(context)) all.filter { Changelog.compareVersions(it.version, current) == 0 } else emptyList()
        }
        Changelog.compareVersions(current, lastSeen) > 0 -> Changelog.between(all, lastSeen, current)
        else -> return emptyList()
    }
    if (releases.isEmpty()) settings.lastSeenVersion.set(current)
    return releases
}

/** True when this install is an update rather than a fresh install. */
@Suppress("DEPRECATION")
internal fun wasUpdated(context: Context): Boolean = runCatching {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    info.lastUpdateTime > info.firstInstallTime
}.getOrDefault(false)
