package app.noctra.feature.sync

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.PairingCode
import app.noctra.core.SyncReport
import app.noctra.core.SyncResult
import app.noctra.core.SyncedDevice
import app.noctra.data.userMessage
import app.noctra.ui.components.SectionHeader
import app.noctra.ui.navigation.appContainer
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Settings > Sync between devices. */
@Composable
fun DeviceSyncSettings() {
    val container = appContainer()
    val sync = container.deviceSync
    val scope = rememberCoroutineScope()
    val loaded by sync.status.collectAsStateWithLifecycle()
    /** What is being done right now, or null. */
    var busy by remember { mutableStateOf<String?>(null) }
    var showingCode by rememberSaveable { mutableStateOf(false) }
    var typingCode by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<SyncedDevice?>(null) }

    /** Runs [work] with [label] showing, then shows the message it returns. */
    fun run(label: String, work: suspend () -> String?) {
        if (busy != null) return
        busy = label
        scope.launch {
            try {
                work()?.let(container.messages::show)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                container.messages.show(e.userMessage())
            } finally {
                busy = null
            }
        }
    }

    fun pair(code: String) = run("Pairing…") { "Paired. " + describe(sync.pair(code)) }

    fun setEnabled(on: Boolean) = run(if (on) "Looking for your other device…" else "Turning off…") {
        sync.setEnabled(on)
        null
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let(::pair) }

    LaunchedEffect(sync) { runCatching { sync.refresh() }.onFailure { container.messages.show(it.userMessage()) } }

    val status = loaded ?: return
    val devices = status.devices

    if (devices.isNotEmpty()) {
        ListItem(
            headlineContent = { Text("Sync with paired devices") },
            supportingContent = { Text("While Noctra is open on both and they share a Wi-Fi or hotspot") },
            trailingContent = {
                Switch(checked = status.enabled, onCheckedChange = ::setEnabled, enabled = busy == null)
            },
            modifier = Modifier.clickable(enabled = busy == null) { setEnabled(!status.enabled) },
        )
        ListItem(
            headlineContent = { Text("Sync now") },
            supportingContent = { Text(busy ?: "Open Noctra on the other device first") },
            trailingContent = { if (busy != null) CircularProgressIndicator(Modifier.size(24.dp)) },
            modifier = Modifier.clickable(enabled = status.enabled && busy == null) {
                run("Looking for your other device…") { describe(sync.syncNow()) }
            },
        )
        if (status.missingSources.isNotEmpty()) {
            ListItem(
                headlineContent = { Text("Install missing sources") },
                supportingContent = {
                    Text(
                        "Synced series need ${status.missingSources.joinToString()} to open here. This also adds the " +
                            "plugin lists your other device uses, if needed.",
                    )
                },
                modifier = Modifier.clickable(enabled = busy == null) {
                    run("Installing sources…") {
                        val failed = sync.installSources()
                        if (failed.isEmpty()) "Sources installed" else "Couldn't install ${failed.joinToString()}"
                    }
                },
            )
        }

        SectionHeader("Paired devices")
        devices.forEach { device ->
            ListItem(
                headlineContent = { Text(device.name) },
                supportingContent = { Text(lastSync(device)) },
                trailingContent = {
                    IconButton(onClick = { removing = device }) { Icon(Icons.Outlined.DeleteOutline, "Remove ${device.name}") }
                },
            )
        }
        SectionHeader("Pair another device")
    } else {
        Note(
            "Use Noctra on two devices? Pair them once, and they keep your library and the chapters you've read the same. " +
                "Away from home, turn on one device's hotspot and join it with the other.",
        )
        busy?.let { Note(it) }
    }

    ListItem(
        headlineContent = { Text("Show a code") },
        supportingContent = { Text("On this device, for the other one to scan or type in") },
        modifier = Modifier.clickable(enabled = busy == null) { showingCode = true },
    )
    ListItem(
        headlineContent = { Text("Scan a code") },
        supportingContent = { Text("With this device's camera, from the other one's screen") },
        modifier = Modifier.clickable(enabled = busy == null) {
            scanner.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt("Scan the code on your other device")
                    .setBeepEnabled(false)
                    .setOrientationLocked(false),
            )
        },
    )
    ListItem(
        headlineContent = { Text("Type a code") },
        supportingContent = { Text("If this device has no camera") },
        modifier = Modifier.clickable(enabled = busy == null) { typingCode = true },
    )

    SectionHeader("What is shared")
    Note(
        "Series in your library, their categories, read chapters, page positions, reading history and bookmarks. The " +
            "furthest page wins, and removing a series removes it on both. The first sync only adds.",
    )
    Note(
        "Everything goes straight between your devices, encrypted, with no account and no server. Logins, cookies, " +
            "tracker accounts, settings, downloads and local files stay on each device.",
    )

    if (showingCode) {
        CodeDialog(onDismiss = { showingCode = false }, onPaired = { name ->
            showingCode = false
            container.messages.show("Paired with $name")
        })
    }
    if (typingCode) {
        TypeCodeDialog(onDismiss = { typingCode = false }, onPair = {
            typingCode = false
            pair(it)
        })
    }
    removing?.let { device ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Stop syncing with ${device.name}?") },
            text = { Text("Both devices keep their library. To sync again, pair them again.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    run("Removing…") { sync.remove(device.id).let { null } }
                }) { Text("Stop syncing") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

/** Shows this device's pairing code until another device uses it. */
@Composable
private fun CodeDialog(onDismiss: () -> Unit, onPaired: (String) -> Unit) {
    val sync = appContainer().deviceSync
    var code by remember { mutableStateOf<PairingCode?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        runCatching { sync.createCode() }.onSuccess { code = it }.onFailure { error = it.userMessage() }
    }
    LaunchedEffect(Unit) { sync.paired.collect { onPaired(it) } }
    val view = LocalView.current
    DisposableEffect(Unit) {
        val before = view.keepScreenOn
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = before
            // The code stops working once it's off the screen.
            sync.cancelCode()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pair a device") },
        text = {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val shown = code
                when {
                    error != null -> Text(error.orEmpty())
                    shown == null -> CircularProgressIndicator()
                    else -> {
                        Text(
                            "On your other device, on the same Wi-Fi or hotspot, open Settings > Sync between devices " +
                                "and scan this code.",
                        )
                        QrCode(shown.qr, Modifier.size(220.dp))
                        Text("Or type it in:", style = MaterialTheme.typography.bodySmall)
                        Text(
                            shown.code,
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = FontFamily.Monospace,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            "Works once, for ${shown.validFor / 60u} minutes, while this is open.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun TypeCodeDialog(onDismiss: () -> Unit, onPair: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Type the code") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Code on the other device") },
                placeholder = { Text("ABCD-EFGH-JKMN-PQRS") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onPair(text) }, enabled = text.isNotBlank()) { Text("Pair") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Always black on white, so cameras read it in dark themes too. */
@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val modules = remember(text) { qrModules(text) }
    Canvas(modifier.background(Color.White).semantics { contentDescription = "Pairing QR code" }) {
        val side = size.width / modules.width
        for (y in 0 until modules.height) {
            for (x in 0 until modules.width) {
                // A touch larger than a square, so no thin lines show between them.
                if (modules[x, y]) drawRect(Color.Black, Offset(x * side, y * side), Size(side + 0.5f, side + 0.5f))
            }
        }
    }
}

/** The QR code's squares, one per element, with the empty border scanners need. */
internal fun qrModules(text: String): BitMatrix =
    QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 3))

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

private fun lastSync(device: SyncedDevice): String {
    val at = device.lastSync ?: return "Not synced yet"
    val now = System.currentTimeMillis()
    if (now - at * 1000 < DateUtils.MINUTE_IN_MILLIS) return "Synced just now"
    return "Synced " + DateUtils.getRelativeTimeSpanString(at * 1000, now, DateUtils.MINUTE_IN_MILLIS)
}

/** What a sync changed on this device. */
internal fun describe(report: SyncReport): String {
    val parts = listOfNotNull(
        report.seriesAdded.takeIf { it > 0u }?.let { "$it added" },
        report.seriesUpdated.takeIf { it > 0u }?.let { "$it updated" },
        report.seriesRemoved.takeIf { it > 0u }?.let { "$it removed" },
    )
    return "Synced with ${report.deviceName}" + if (parts.isEmpty()) ", nothing new here" else ": series ${parts.joinToString()}"
}

internal fun describe(result: SyncResult): String {
    val parts = result.synced.map(::describe) +
        result.failed.map { "The sync with $it broke off. Try again." } +
        if (result.notFound.isEmpty()) {
            emptyList()
        } else {
            listOf("Couldn't find ${result.notFound.joinToString()}. Open Noctra there, on the same Wi-Fi or hotspot.")
        }
    return parts.joinToString(" · ").ifEmpty { "No paired devices" }
}
