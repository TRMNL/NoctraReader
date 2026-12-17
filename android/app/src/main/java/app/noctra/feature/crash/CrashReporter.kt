package app.noctra.feature.crash

import android.content.Context
import android.net.Uri
import android.os.Build
import app.noctra.BuildConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** One crash, as saved on the device and sent to GitHub. */
@Serializable
data class CrashReport(
    /** Same crash, same signature: groups repeats of one bug into one GitHub issue. */
    val signature: String,
    /** "java.lang.IllegalStateException: message", the first line of the trace. */
    val title: String,
    val stackTrace: String,
    val thread: String,
    val time: Long,
    val appVersion: String,
    val device: String,
    val android: String,
    /** What the user was looking at, from [CrashReporter.breadcrumb]. */
    val screen: String = "",
    /** The GitHub issue this report went to, once sent. */
    val issueUrl: String = "",
    /** The user has been asked about it once, so the launch prompt won't ask again. */
    val prompted: Boolean = false,
)

/**
 * Saves a crash log when the app crashes, then sends it to GitHub on the next launch.
 *
 * The handler only writes a small file: the app is going down, so nothing slow or fallible
 * (the Rust core, the network) runs then. Logs live in `files/crashes/` and are sent when
 * the app next starts, through the crash relay ([BuildConfig.CRASH_REPORT_URL]) that files
 * them as GitHub issues. Builds without a relay offer a filled-in GitHub issue instead.
 */
object CrashReporter {
    private const val MAX_FILES = 30
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** The screen the user was on, recorded by navigation, so a report says where it happened. */
    @Volatile var breadcrumb: String = ""

    val canSendAutomatically: Boolean get() = BuildConfig.CRASH_REPORT_URL.isNotBlank()

    private lateinit var dir: File

    fun install(context: Context) {
        dir = File(context.filesDir, "crashes")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { save(build(thread, error)) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun build(thread: Thread, error: Throwable): CrashReport {
        val trace = error.stackTraceToString()
        return CrashReport(
            signature = signature(error),
            title = trace.lineSequence().first().take(200),
            stackTrace = trace.take(32_000),
            thread = thread.name,
            time = System.currentTimeMillis(),
            appVersion = BuildConfig.VERSION_NAME,
            device = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            android = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            screen = breadcrumb,
        )
    }

    /**
     * The root cause's type and the first frame of our own code it went through (or its
     * first frame), hashed. Messages and line numbers are left out so the same bug keeps the
     * same signature across versions and devices.
     */
    fun signature(error: Throwable): String {
        var root = error
        while (root.cause != null && root.cause !== root) root = root.cause!!
        val frames = root.stackTrace
        val frame = frames.firstOrNull { it.className.startsWith("app.noctra") } ?: frames.firstOrNull()
        val key = root.javaClass.name + "|" + (frame?.let { "${it.className}.${it.methodName}" } ?: "")
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }

    private fun save(report: CrashReport) {
        dir.mkdirs()
        File(dir, "crash-${report.time}.json").writeText(json.encodeToString(report))
        dir.listFiles()?.sortedByDescending { it.name }?.drop(MAX_FILES)?.forEach { it.delete() }
    }

    /** Every saved crash, newest first. Call off the main thread. */
    fun all(): List<Pair<File, CrashReport>> =
        dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .sortedByDescending { it.name }
            .mapNotNull { f -> runCatching { f to json.decodeFromString<CrashReport>(f.readText()) }.getOrNull() }

    /** Crashes not sent to GitHub yet. */
    fun unsent(): List<Pair<File, CrashReport>> = all().filter { it.second.issueUrl.isEmpty() }

    fun markSent(file: File, report: CrashReport, issueUrl: String) {
        file.writeText(json.encodeToString(report.copy(issueUrl = issueUrl)))
    }

    fun markPrompted(file: File, report: CrashReport) {
        file.writeText(json.encodeToString(report.copy(prompted = true)))
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /**
     * Sends one report to the crash relay, which opens a GitHub issue or adds it to the open
     * issue for the same crash. Returns the issue's URL, or null if it couldn't be sent.
     */
    fun send(report: CrashReport): String? = runCatching {
        val connection = URL(BuildConfig.CRASH_REPORT_URL).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(json.encodeToString(report).toByteArray()) }
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            json.decodeFromString<RelayResponse>(body).url
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    /** Sends every unsent crash; returns how many went through. */
    fun sendPending(): Int {
        if (!canSendAutomatically) return 0
        var sent = 0
        for ((file, report) in unsent()) {
            val url = send(report) ?: break
            markSent(file, report, url)
            sent++
        }
        return sent
    }

    /** A new GitHub issue filled in with [report], for the user to submit themselves. */
    fun newIssueUrl(report: CrashReport): String {
        // Browsers and GitHub cap URL length, so the trace is shortened to fit.
        val body = issueBody(report, maxTrace = 5_000)
        return Uri.parse("https://github.com/${BuildConfig.GITHUB_REPO}/issues/new").buildUpon()
            .appendQueryParameter("title", issueTitle(report))
            .appendQueryParameter("labels", "crash")
            .appendQueryParameter("body", body)
            .build().toString()
    }

    fun issueTitle(report: CrashReport) = "Crash: ${report.title.take(120)} [crash:${report.signature}]"

    /** Same layout the relay uses, so the crash breakdown reads both kinds. */
    fun issueBody(report: CrashReport, maxTrace: Int = 32_000): String = buildString {
        appendLine("<!-- noctra-crash ${json.encodeToString(Meta(report.signature, report.appVersion, report.device, report.android, report.time))} -->")
        appendLine("**Version:** ${report.appVersion}  ")
        appendLine("**Device:** ${report.device}, Android ${report.android}  ")
        if (report.screen.isNotEmpty()) appendLine("**Screen:** ${report.screen}  ")
        appendLine("**Thread:** ${report.thread}")
        appendLine()
        appendLine("```")
        appendLine(report.stackTrace.take(maxTrace))
        appendLine("```")
    }

    @Serializable
    private data class Meta(val sig: String, val version: String, val device: String, val android: String, val time: Long)

    @Serializable
    private data class RelayResponse(val url: String)
}
