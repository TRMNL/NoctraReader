package app.noctra.feature.datafolder

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.AppContainer
import app.noctra.core.BackupSummary
import app.noctra.core.DataFolderBackup
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.feature.changelog.wasUpdated
import app.noctra.ui.components.SectionHeader
import app.noctra.ui.navigation.appContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.system.exitProcess

/**
 * The data folder: picked on first launch or in Settings, it keeps downloads and a copy of the
 * library and settings outside the app, so they come back after a reinstall.
 */
object DataFolderSetup {
    private const val TAG = "DataFolder"

    /**
     * True while the user decides whether to restore what a newly picked folder holds: saving
     * then would replace that library with this one before they had the chance.
     */
    @Volatile
    var savingPaused = false

    /** Writes the library and settings to the data folder, when one is set. */
    fun saveInBackground(container: AppContainer) {
        if (savingPaused || !container.dataFolder.isUsable) return
        container.scope.launch(Dispatchers.IO) {
            runCatching { container.core.saveToDataFolder() }.onFailure { Log.w(TAG, "couldn't save to the data folder", it) }
        }
    }

    /** Starts the app again, so settings restored into the core are read afresh. */
    fun restart(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        context.startActivity(Intent.makeRestartActivityTask(launch.component))
        exitProcess(0)
    }
}

/** Opens the system folder picker, then walks through restoring what the folder holds. */
class DataFolderPicker internal constructor(val pick: () -> Unit, val busy: Boolean)

private sealed interface Step {
    data object Idle : Step
    data class Working(val text: String) : Step
    data class AskRestore(val backup: DataFolderBackup) : Step
    data class Restored(val summary: BackupSummary) : Step
}

@Composable
fun rememberDataFolderPicker(onFinished: () -> Unit = {}): DataFolderPicker {
    val container = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val folder = container.dataFolder
    val core = container.core
    var step by remember { mutableStateOf<Step>(Step.Idle) }

    // Moves downloads made before into the folder and saves the library there.
    fun finish() {
        step = Step.Working("Moving downloads to the folder…")
        scope.launch {
            runCatching {
                io {
                    val moved = core.moveDownloadsToDataFolder()
                    core.saveToDataFolder()
                    moved
                }
            }
                .onSuccess { moved ->
                    val name = io { folder.folderName() } ?: "the folder"
                    container.messages.show(
                        if (moved > 0u) "Using $name. Moved $moved downloaded chapters there." else "Using $name for Noctra's data",
                    )
                }
                .onFailure { container.messages.show(it.userMessage()) }
            DataFolderSetup.savingPaused = false
            step = Step.Idle
            onFinished()
        }
    }

    fun restore(backup: DataFolderBackup) {
        step = Step.Working("Restoring your library…")
        scope.launch {
            runCatching {
                val summary = core.restoreFromDataFolder()
                DataFolderSetup.savingPaused = false
                io {
                    core.moveDownloadsToDataFolder()
                    core.saveToDataFolder()
                }
                summary
            }
                .onSuccess { step = Step.Restored(it) }
                .onFailure {
                    container.messages.show(it.userMessage())
                    // Ask again, so they can retry or keep this library instead.
                    step = Step.AskRestore(backup)
                }
        }
    }

    fun use(uri: Uri) {
        step = Step.Working("Opening the folder…")
        scope.launch {
            val chosen = runCatching {
                io {
                    folder.choose(uri)
                    core.setDataFolder(folder)
                }
            }
            if (chosen.isFailure) {
                container.messages.show("Noctra can't use that folder. Try another one.")
                step = Step.Idle
                return@launch
            }
            DataFolderSetup.savingPaused = true
            // A file that can't be read is replaced by this library, like an empty folder.
            val backup = runCatching { io { core.dataFolderBackup() } }.getOrNull()
            if (backup != null && backup.manga > 0u) step = Step.AskRestore(backup) else finish()
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) use(uri)
    }

    when (val s = step) {
        Step.Idle -> Unit
        is Step.Working -> AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Text(s.text)
                }
            },
        )
        is Step.AskRestore -> {
            val saved = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date(s.backup.savedAt * 1000))
            val series = if (s.backup.manga == 1u) "1 series" else "${s.backup.manga} series"
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Restore your data?") },
                text = {
                    Text(
                        "This folder has a Noctra library with $series, saved $saved. Restoring brings back " +
                            "your library, reading progress, plugins, themes, settings and downloads, added to " +
                            "what is here. Tracker sign-ins aren't kept, so sign in again afterwards.\n\n" +
                            "If you don't restore, the library saved in this folder is replaced with this one.",
                    )
                },
                confirmButton = { TextButton(onClick = { restore(s.backup) }) { Text("Restore") } },
                dismissButton = { TextButton(onClick = { finish() }) { Text("Don't restore") } },
            )
        }
        is Step.Restored -> {
            val missing = s.summary.missingSources
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Restored") },
                text = {
                    Text(
                        "Restored ${s.summary.manga} series. Noctra restarts to apply your settings." +
                            if (missing.isEmpty()) "" else "\n\nNot available: ${missing.joinToString()}",
                    )
                },
                confirmButton = { TextButton(onClick = { DataFolderSetup.restart(context) }) { Text("Restart") } },
            )
        }
    }

    return DataFolderPicker(pick = { launcher.launch(null) }, busy = step != Step.Idle)
}

/**
 * On the first launch of a fresh install, offers to set up a data folder, or to pick the one
 * used before. Returns true while it is showing, so other launch dialogs wait their turn.
 */
@Composable
fun DataFolderFirstRun(): Boolean {
    val context = LocalContext.current
    val folder = appContainer().dataFolder
    var offer by remember { mutableStateOf(false) }
    val picker = rememberDataFolderPicker()
    LaunchedEffect(Unit) {
        if (folder.setupOffered) return@LaunchedEffect
        // Updates from an older version already have their data; only fresh installs are asked.
        val fresh = io { !wasUpdated(context) }
        if (fresh && !folder.isUsable) offer = true else folder.setupOffered = true
    }
    if (offer) {
        val close = {
            folder.setupOffered = true
            offer = false
        }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Keep your data safe") },
            text = {
                Text(
                    "Pick a folder for Noctra's data, for example a new folder called Noctra. Your library, " +
                        "settings and downloads are kept there, so if you reinstall Noctra you can pick the " +
                        "same folder and get everything back.\n\n" +
                        "Used Noctra before? Pick the folder you used then.\n\n" +
                        "You can change this later in Settings.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    close()
                    picker.pick()
                }) { Text("Pick folder") }
            },
            dismissButton = { TextButton(onClick = close) { Text("Not now") } },
        )
    }
    return offer || picker.busy
}

/** The Settings section for the data folder. */
@Composable
fun DataFolderSettings() {
    val container = appContainer()
    val folder = container.dataFolder
    val scope = rememberCoroutineScope()
    val tree by folder.tree.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableStateOf(0) }
    var confirmStop by remember { mutableStateOf(false) }
    val picker = rememberDataFolderPicker(onFinished = { version++ })
    LaunchedEffect(tree, version) { name = if (tree == null) null else io { folder.folderName() } }

    SectionHeader("Data folder")
    Column {
        ListItem(
            headlineContent = { Text("Data folder") },
            supportingContent = {
                Text(
                    when {
                        tree == null -> "Not set. Pick a folder to keep your library, settings and downloads " +
                            "if you reinstall Noctra."
                        name == null -> "Noctra can't open this folder anymore. Tap to pick it again."
                        else -> "$name. Your library, settings and downloads are kept here. After a " +
                            "reinstall, pick this folder again to get them back."
                    },
                )
            },
            modifier = Modifier.clickable(enabled = !picker.busy) { picker.pick() },
        )
        if (tree != null) {
            ListItem(
                headlineContent = { Text("Stop using the data folder") },
                supportingContent = { Text("New downloads are saved inside the app again") },
                modifier = Modifier.clickable { confirmStop = true },
            )
        }
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Stop using the data folder?") },
            text = {
                Text(
                    "Nothing in the folder is deleted. Chapters downloaded there won't open until you pick " +
                        "the folder again, and reinstalling Noctra won't bring your data back.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    scope.launch {
                        io {
                            container.core.setDataFolder(null)
                            folder.forget()
                        }
                        container.messages.show("Stopped using the data folder")
                    }
                }) { Text("Stop using") }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Cancel") } },
        )
    }
}
