package app.noctra.feature.tracking

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import app.noctra.AppContainer
import app.noctra.data.io
import app.noctra.data.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** OAuth sign-in for trackers: opens the login page in a Custom Tab and completes on redirect. */
object TrackerLogin {
    const val MAL = "myanimelist"
    const val ANILIST = "anilist"

    /** Redirect host (`noctra://<host>`) for each service, as registered with the tracker. */
    private val redirectHosts = mapOf("mal-auth" to MAL, "anilist-auth" to ANILIST)

    /** Display name for a service id. */
    fun displayName(service: String): String = when (service) {
        MAL -> "MyAnimeList"
        ANILIST -> "AniList"
        else -> service
    }

    private val _accountVersion = MutableStateFlow(0)
    /** Bumped whenever a tracker account signs in or out, so screens can reload. */
    val accountVersion = _accountVersion.asStateFlow()

    suspend fun start(context: Context, container: AppContainer, service: String) {
        runCatching { io { container.core.trackerAuthUrl(service) } }
            .onSuccess { url -> CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, Uri.parse(url)) }
            .onFailure { container.messages.show(it.userMessage()) }
    }

    /** Called by MainActivity with a `noctra://mal-auth?…` or `noctra://anilist-auth#…` redirect. */
    suspend fun complete(container: AppContainer, callbackUrl: String) {
        val service = redirectHosts[Uri.parse(callbackUrl).host] ?: return
        runCatching { container.core.trackerFinishAuth(service, callbackUrl) }
            .onSuccess { container.messages.show("Signed in to ${displayName(service)} as ${it.username}") }
            .onFailure { container.messages.show(it.userMessage()) }
        _accountVersion.value++
    }

    suspend fun logout(container: AppContainer, service: String) {
        runCatching { io { container.core.trackerLogout(service) } }
        _accountVersion.value++
    }
}
