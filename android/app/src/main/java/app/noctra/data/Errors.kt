package app.noctra.data

import app.noctra.core.CoreException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Human-readable text for any failure the UI shows. */
fun Throwable.userMessage(): String = when {
    this !is CoreException.Challenge && browserCheck == BrowserCheck.Needed ->
        "This site wants you to prove you're human (a Cloudflare check). Open it, pass the check, then come back."
    else -> plainMessage()
}

private fun Throwable.plainMessage(): String = when (this) {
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
        ?: if (browserCheck == BrowserCheck.Needed) urlInMessage() else null

/** How sure we are that a failure is a site's anti-bot check (Cloudflare and similar). */
enum class BrowserCheck {
    /** Nothing points to one. */
    None,

    /** The site refused the request (HTTP 403 or 503), which is often a check but not always. */
    Possible,

    /** The error is, or mentions, a browser check. */
    Needed,
}

/**
 * Reads the failure, and what caused it, for signs of a browser check. Plugins and
 * Mihon extensions report these in their own words ("HTTP error 403", "Failed to
 * bypass Cloudflare", "Open in WebView"), so the text is scanned as well as the type.
 */
val Throwable.browserCheck: BrowserCheck
    get() {
        val chain = generateSequence(this) { it.cause }.take(8).toList()
        if (chain.any { it is CoreException.Challenge }) return BrowserCheck.Needed
        val text = chain.joinToString("\n") { it.message.orEmpty() }.lowercase()
        return when {
            CHECK_WORDS.any { it in text } -> BrowserCheck.Needed
            BLOCKED_STATUS.containsMatchIn(text) -> BrowserCheck.Possible
            else -> BrowserCheck.None
        }
    }

/**
 * Where to send the person to pass a browser check for this failure: the address
 * in the error, else [siteUrl] (the source's site). Null when the failure doesn't
 * look like a check, or there is nowhere to send them.
 */
fun Throwable.verifyUrl(siteUrl: String?): String? = when (browserCheck) {
    BrowserCheck.None -> null
    else -> challengeUrl ?: urlInMessage() ?: siteUrl?.takeIf { it.startsWith("http") }
}

private val CHECK_WORDS = listOf(
    "cloudflare",
    "just a moment",
    "cf-chl",
    "cf_chl",
    "challenge-platform",
    "cf-mitigated",
    "turnstile",
    "captcha",
    "checking your browser",
    "verify you are human",
    "verify you're human",
    "ddos-guard",
    "anti-bot",
    "browser check",
    "in webview",
    "open webview",
)

/** "HTTP 403", "HTTP error 503", "returned 403", "status: 403" and the like. */
private val BLOCKED_STATUS = Regex("""(http|status|code|returned|error)\W{0,3}(error\W{0,3})?(403|503)\b""")

private val URL_IN_TEXT = Regex("""https?://[^\s"'<>)]+""")

private fun Throwable.urlInMessage(): String? = generateSequence(this) { it.cause }.take(8)
    .firstNotNullOfOrNull { e -> e.message?.let { URL_IN_TEXT.find(it)?.value?.trimEnd('.', ',', ';', ':') } }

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
