package app.noctra.feature.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import app.noctra.ui.navigation.appContainer

/**
 * App-wide update dialog. Hosted once in the root composable; the Settings
 * screen triggers manual checks on the same (activity-scoped) ViewModel.
 */
@Composable
fun UpdatePrompt() {
    val vm = updateViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.checkOnLaunch() }

    when (val s = state) {
        UpdateState.Idle, UpdateState.Checking -> Unit
        is UpdateState.Available -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text("Noctra ${s.info.version} is available") },
            text = { ReleaseNotes(s.info.notes, s.info.sizeBytes) },
            confirmButton = { TextButton(onClick = { vm.download(context.applicationContext, s.info) }) { Text("Download & install") } },
            dismissButton = { TextButton(onClick = vm::dismiss) { Text("Later") } },
        )
        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Downloading ${s.info.version}") },
            text = { LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
        is UpdateState.ReadyToInstall -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text("Ready to install") },
            text = { Text("Noctra ${s.info.version} has been downloaded.") },
            confirmButton = { TextButton(onClick = { ApkInstaller.install(context, s.apk) }) { Text("Install") } },
            dismissButton = { TextButton(onClick = vm::dismiss) { Text("Close") } },
        )
    }
}

/** The single update ViewModel, scoped to the activity so every screen shares it. */
@Composable
fun updateViewModel(): UpdateViewModel {
    val activity = LocalContext.current.findActivity()
    val container = appContainer()
    return viewModel(viewModelStoreOwner = activity, key = "app-update") { UpdateViewModel(container) }
}

private tailrec fun Context.findActivity(): ComponentActivity = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> error("UpdatePrompt must be hosted in a ComponentActivity")
}

@Composable
private fun ReleaseNotes(notes: String, size: ULong) {
    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
        // Size is unknown (0) when the check fell back to the release page.
        if (size > 0u) Text("Download size: ${size.toLong() / (1024 * 1024)} MB", style = MaterialTheme.typography.labelMedium)
        if (notes.isNotBlank()) Text(notes.trim(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
    }
}
