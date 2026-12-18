package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.CookieManager
import okhttp3.Cache
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The HTTP client extensions use. Cookies are the WebView's, so a site check passed in
 * the app's site view counts here too, and the user agent is the app's (the WebView's,
 * unless changed in Settings), so those cookies stay valid.
 *
 * It does not get past anti-bot checks by itself: a request that meets one fails with
 * [ChallengeException], and the app asks the user to open the site.
 */
@Suppress("Unused")
class NetworkHelper(context: Context) {
    /** The app sets this to its user agent setting. */
    @Volatile
    var userAgent: () -> String = { "" }

    fun defaultUserAgent(): String = userAgent()

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(WebViewCookieJar())
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(2, TimeUnit.MINUTES)
            .cache(Cache(File(context.cacheDir, "extension_http"), 5L * 1024 * 1024))
            .addInterceptor(UserAgentInterceptor { userAgent() })
            .addInterceptor(ChallengeInterceptor())
            .build()
    }
}

/** A site answered with an anti-bot check that only a person in a browser can pass. */
class ChallengeException(val url: String) : IOException("$url asks for a browser check")

private class UserAgentInterceptor(private val userAgent: () -> String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val agent = userAgent()
        if (request.header("User-Agent") != null || agent.isBlank()) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("User-Agent", agent).build())
    }
}

/** Turns Cloudflare's "checking your browser" pages into a [ChallengeException]. */
private class ChallengeInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (response.code != 403 && response.code != 503) return response
        val cloudflare = response.header("Server").orEmpty().contains("cloudflare", ignoreCase = true)
        val challenge = response.header("cf-mitigated") == "challenge" ||
            (cloudflare && response.peekBody(64 * 1024).string().let { "challenge-platform" in it || "cf-chl" in it })
        if (!challenge) return response
        response.close()
        throw ChallengeException(chain.request().url.toString())
    }
}

/** Shares cookies with the app's WebView. */
private class WebViewCookieJar : CookieJar {
    private val manager by lazy { CookieManager.getInstance() }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val address = url.toString()
        cookies.forEach { manager.setCookie(address, it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val cookies = manager.getCookie(url.toString())
        if (cookies.isNullOrEmpty()) return emptyList()
        return cookies.split(";").mapNotNull { Cookie.parse(url, it.trim()) }
    }
}
