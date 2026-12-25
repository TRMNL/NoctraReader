package app.noctra.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.noctra.data.BrowserCheck
import app.noctra.data.LOCAL_SOURCE_ID
import app.noctra.data.browserCheck
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.data.verifyUrl
import app.noctra.ui.navigation.appContainer

@Composable
fun LoadingState(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 16.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (action != null) Box(Modifier.padding(top = 20.dp)) { action() }
    }
}

/**
 * Error view. Failures that are, or look like, an anti-bot check (Cloudflare and
 * similar, see [browserCheck]) get a "Verify in browser" action that opens the
 * site in the WebView, so the person can pass it; [onRetry] runs by itself once
 * they come back. [siteUrl] is where to send them when the error names no address.
 */
@Composable
fun ErrorState(
    error: Throwable,
    onRetry: () -> Unit,
    onOpenWebView: (String) -> Unit,
    modifier: Modifier = Modifier,
    siteUrl: String? = null,
) {
    val check = error.browserCheck
    val verifyUrl = error.verifyUrl(siteUrl)
    val needed = check == BrowserCheck.Needed
    var verifying by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (verifying) {
            verifying = false
            onRetry()
        }
    }
    EmptyState(
        icon = if (needed) Icons.Outlined.VerifiedUser else Icons.Outlined.CloudOff,
        title = if (needed) "Verification needed" else "Something went wrong",
        message = error.userMessage() +
            if (check == BrowserCheck.Possible && verifyUrl != null) {
                "\n\nIf the site is behind Cloudflare, open it and pass the check, then come back."
            } else {
                ""
            },
        modifier = modifier,
        action = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (verifyUrl != null) {
                    Button(onClick = { verifying = true; onOpenWebView(verifyUrl) }) { Text("Verify in browser") }
                }
                FilledTonalButton(onClick = onRetry) { Text("Retry") }
            }
        },
    )
}

/**
 * The web address of source [sourceId], for "Verify in browser" when an error
 * doesn't carry one. Null while loading, for Local files and for unknown sources.
 */
@Composable
fun rememberSiteUrl(sourceId: String?): String? {
    val core = appContainer().core
    val url by produceState<String?>(null, sourceId) {
        value = sourceId?.let { id ->
            runCatching { io { core.sources() } }.getOrNull()
                ?.firstOrNull { it.id == id && it.id != LOCAL_SOURCE_ID }
                ?.baseUrl?.takeIf { it.startsWith("http") }
        }
    }
    return url
}
