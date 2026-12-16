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
import app.noctra.data.challengeUrl
import app.noctra.data.userMessage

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
 * Error view. Anti-bot challenges get a "Verify in browser" action that opens
 * the WebView; [onRetry] runs again once the user comes back.
 */
@Composable
fun ErrorState(
    error: Throwable,
    onRetry: () -> Unit,
    onOpenWebView: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val challenge = error.challengeUrl
    EmptyState(
        icon = if (challenge != null) Icons.Outlined.VerifiedUser else Icons.Outlined.CloudOff,
        title = if (challenge != null) "Verification needed" else "Something went wrong",
        message = error.userMessage(),
        modifier = modifier,
        action = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (challenge != null) Button(onClick = { onOpenWebView(challenge) }) { Text("Verify in browser") }
                FilledTonalButton(onClick = onRetry) { Text("Retry") }
            }
        },
    )
}
