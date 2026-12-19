package app.noctra.feature.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.CoreException
import app.noctra.data.BrowserCheck
import app.noctra.data.browserCheck
import app.noctra.data.verifyUrl
import app.noctra.data.userMessage
import app.noctra.ui.navigation.appContainer
import kotlinx.coroutines.delay

/** Seconds to wait before automatic retry number [retry] (counted from 0): 2, 4, 8, 16, then every 30. */
internal fun autoRetryDelaySecs(retry: Int): Int = if (retry >= 4) 30 else 2 shl retry

/** Whether retrying on its own can help: a browser check needs the user, and a missing page stays missing. */
internal fun Throwable.worthAutoRetry(): Boolean =
    this !is CoreException.NotFound && browserCheck != BrowserCheck.Needed

/**
 * Shown in place of a page that failed to load. While [autoRetry] is on it keeps
 * trying again by itself, waiting a little longer each time (up to 30 seconds),
 * counts down to the next try, and tries at once when the connection comes back.
 * "Retry now" skips the wait. Browser checks stop the loop and ask the user to
 * verify instead; the page loads again when they come back from the browser.
 *
 * [retries] is how many retries have run so far, [retrying] is true while one is
 * running, and [onRetry] starts the next one.
 */
@Composable
internal fun PageError(
    error: Throwable,
    pageNumber: Int,
    retries: Int,
    retrying: Boolean,
    onRetry: () -> Unit,
    onOpenWebView: (String) -> Unit,
    siteUrl: String? = null,
    textColor: Color = Color.White,
    modifier: Modifier = Modifier,
) {
    val container = appContainer()
    val autoRetry by container.settings.autoRetryPages.flow.collectAsStateWithLifecycle()
    val online by container.dataSaver.online.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val visible = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val needsCheck = error.browserCheck == BrowserCheck.Needed
    val challenge = error.verifyUrl(siteUrl)
    val automatic = autoRetry && error.worthAutoRetry()
    var countdown by remember { mutableIntStateOf(0) }
    var verifying by remember { mutableStateOf(false) }

    // The retry loop: one wait per failure, restarted by each new failure.
    LaunchedEffect(error, retries, retrying, automatic, online, visible) {
        countdown = 0
        if (!automatic || retrying || !online || !visible) return@LaunchedEffect
        var left = autoRetryDelaySecs(retries)
        while (left > 0) {
            countdown = left
            delay(1_000)
            left--
        }
        countdown = 0
        onRetry()
    }
    // Back online after a drop: no need to wait out the countdown.
    var wasOnline by remember { mutableStateOf(online) }
    LaunchedEffect(online) {
        if (online && !wasOnline && automatic && !retrying) onRetry()
        wasOnline = online
    }
    // Back from the browser check.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (verifying) {
            verifying = false
            onRetry()
        }
    }

    val status = when {
        retrying -> "Retrying…"
        !automatic -> null
        !online -> "Waiting for a connection…"
        countdown > 0 -> "Retrying in ${countdown}s" + if (retries > 0) " · tried ${retries + 1} times" else ""
        else -> null
    }

    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                when {
                    needsCheck -> Icons.Outlined.VerifiedUser
                    error is CoreException.Image -> Icons.Outlined.BrokenImage
                    else -> Icons.Outlined.CloudOff
                },
                contentDescription = null,
                tint = textColor.copy(alpha = 0.7f),
                modifier = Modifier.size(40.dp),
            )
            Text(
                if (needsCheck) "Page $pageNumber needs a browser check" else "Page $pageNumber couldn't load",
                style = MaterialTheme.typography.titleMedium,
                color = textColor,
                textAlign = TextAlign.Center,
            )
            Text(
                error.userMessage(),
                style = MaterialTheme.typography.bodySmall,
                color = textColor.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
            )
            if (status != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (retrying) CircularProgressIndicator(Modifier.size(14.dp), color = textColor, strokeWidth = 2.dp)
                    Text(status, style = MaterialTheme.typography.labelMedium, color = textColor.copy(alpha = 0.85f))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (challenge != null) {
                    Button(onClick = { verifying = true; onOpenWebView(challenge) }) { Text("Verify in browser") }
                }
                FilledTonalButton(onClick = onRetry, enabled = !retrying) {
                    Text(if (automatic) "Retry now" else "Retry")
                }
            }
        }
    }
}
