package app.noctra.feature.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.noctra.ui.navigation.appContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * After a crash, the next launch sends the crash log to GitHub (when crash reports are on
 * and this build has a crash relay) and says so. Otherwise it asks once whether to report
 * it on GitHub. Returns true while its dialog is showing, so other launch dialogs wait.
 */
@Composable
fun CrashPrompt(): Boolean {
    val container = appContainer()
    val context = LocalContext.current
    var asking by remember { mutableStateOf<Pair<File, CrashReport>?>(null) }

    LaunchedEffect(Unit) {
        asking = withContext(Dispatchers.IO) {
            if (CrashReporter.unsent().isEmpty()) return@withContext null
            if (container.settings.crashReports.value && CrashReporter.sendPending() > 0) {
                container.messages.show("Noctra crashed last time. A crash report was sent so it can be fixed.")
            }
            // Whatever couldn't be sent: ask once about the newest.
            CrashReporter.unsent().firstOrNull { !it.second.prompted }
        }
    }

    val (file, report) = asking ?: return false
    val done = {
        asking = null
        container.scope.launch(Dispatchers.IO) {
            CrashReporter.unsent().filter { !it.second.prompted }.forEach { (f, r) -> CrashReporter.markPrompted(f, r) }
        }
        Unit
    }
    AlertDialog(
        onDismissRequest = done,
        title = { Text("Noctra closed unexpectedly") },
        text = {
            Text(
                "Sorry about that. Reporting it on GitHub helps get it fixed. The report has the " +
                    "error, the app version and your phone model, and nothing from your library.",
            )
        },
        confirmButton = {
            TextButton(onClick = {
                openIssue(context, report)
                container.scope.launch(Dispatchers.IO) { CrashReporter.markSent(file, report, "manual") }
                done()
            }) { Text("Report on GitHub") }
        },
        dismissButton = { TextButton(onClick = done) { Text("Not now") } },
    )
    return true
}

fun openIssue(context: Context, report: CrashReport) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CrashReporter.newIssueUrl(report)))) }
}

/** Every saved crash log: tap one to report it, copy it, or see where it was reported. */
@Composable
fun CrashLogDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var crashes by remember { mutableStateOf<List<Pair<File, CrashReport>>?>(null) }
    var selected by remember { mutableStateOf<CrashReport?>(null) }
    LaunchedEffect(Unit) { crashes = withContext(Dispatchers.IO) { CrashReporter.all() } }

    selected?.let { report ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(report.title.substringBefore(':').substringAfterLast('.')) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(CrashReporter.issueBody(report).substringAfter("-->").trim())
                }
            },
            confirmButton = {
                val reported = report.issueUrl.startsWith("http")
                TextButton(onClick = {
                    if (reported) {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(report.issueUrl)))
                    } else {
                        openIssue(context, report)
                    }
                }) { Text(if (reported) "Open issue" else "Report on GitHub") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard.setPrimaryClip(ClipData.newPlainText("Noctra crash log", CrashReporter.issueBody(report)))
                }) { Text("Copy") }
            },
        )
        return
    }

    val list = crashes
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Crash logs") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                when {
                    list == null -> Unit
                    list.isEmpty() -> Text("No crashes. Nice.")
                    else -> list.forEach { (_, report) ->
                        ListItem(
                            headlineContent = { Text(report.title.take(80)) },
                            supportingContent = {
                                val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(report.time))
                                val status = when {
                                    report.issueUrl.startsWith("http") -> "sent to GitHub"
                                    report.issueUrl.isNotEmpty() -> "reported"
                                    else -> "not sent"
                                }
                                Text("$time · ${report.appVersion} · $status")
                            },
                            modifier = Modifier.clickable { selected = report },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            if (!list.isNullOrEmpty()) {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { CrashReporter.clear() }
                        crashes = emptyList()
                    }
                }) { Text("Clear") }
            }
        },
    )
}
