package app.noctra.feature.widget

import android.content.Context
import android.content.Intent
import app.noctra.MainActivity
import app.noctra.ui.navigation.Route

/** Intents the home screen widget opens the app with, and where each one leads. */
object WidgetIntents {
    private const val ACTION_OPEN_CHAPTER = "app.noctra.widget.OPEN_CHAPTER"
    private const val ACTION_OPEN_SERIES = "app.noctra.widget.OPEN_SERIES"
    private const val ACTION_OPEN_DOWNLOADS = "app.noctra.OPEN_DOWNLOADS"
    private const val EXTRA_ID = "id"

    fun openApp(context: Context): Intent =
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openChapter(context: Context, chapterId: Long): Intent =
        openApp(context).setAction(ACTION_OPEN_CHAPTER).putExtra(EXTRA_ID, chapterId)

    fun openSeries(context: Context, mangaId: Long): Intent =
        openApp(context).setAction(ACTION_OPEN_SERIES).putExtra(EXTRA_ID, mangaId)

    /** The download queue, from the "Downloading…" notification. */
    fun openDownloads(context: Context): Intent =
        openApp(context).setAction(ACTION_OPEN_DOWNLOADS)

    /** The screen [intent] asks for, or null when it isn't from the widget or a notification. */
    fun route(intent: Intent): Route? {
        if (intent.action == ACTION_OPEN_DOWNLOADS) return Route.Downloads
        val id = intent.getLongExtra(EXTRA_ID, -1L).takeIf { it >= 0 } ?: return null
        return when (intent.action) {
            ACTION_OPEN_CHAPTER -> Route.Reader(id)
            ACTION_OPEN_SERIES -> Route.Details(id)
            else -> null
        }
    }
}
