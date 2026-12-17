package app.noctra.data

import app.noctra.core.CoreException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Human-readable text for any failure the UI shows. */
fun Throwable.userMessage(): String = when (this) {
    is CoreException.Network -> "Network problem. Check your connection and try again."
    is CoreException.Challenge -> "This site needs a quick browser check before it can load."
    is CoreException.Source -> "The source returned something unexpected. The site may have changed. ($reason)"
    is CoreException.Plugin -> reason
    is CoreException.NotFound -> "Not found: $what"
    is CoreException.Database -> "Database error: $reason"
    is CoreException.Tracker -> reason
    is CoreException.NotAuthenticated -> "Sign in to $service again."
    is CoreException.Image -> "Couldn't load the image: $reason"
    is CoreException.Io -> "Storage error: $reason"
    is CoreException.Theme -> reason
    is CoreException.Backup -> reason
    is CoreException.Invalid -> reason
    else -> message ?: toString()
}

/** URL to open in the WebView when the failure is an anti-bot challenge. */
val Throwable.challengeUrl: String?
    get() = (this as? CoreException.Challenge)?.url

/**
 * Where [io] and other background core calls run: [Dispatchers.IO] in the app.
 * Unit tests point it at their test dispatcher, so they can wait for that work.
 */
@Volatile
var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

/**
 * Runs a synchronous core call off the main thread. The core's synchronous
 * functions only touch the local database, but even that must not block frames.
 */
suspend inline fun <T> io(crossinline block: () -> T): T = withContext(ioDispatcher) { block() }

/** The three states of anything loaded asynchronously. */
sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>
    data class Ready<T>(val value: T) : Loadable<T>
    data class Failed(val error: Throwable) : Loadable<Nothing>
}
