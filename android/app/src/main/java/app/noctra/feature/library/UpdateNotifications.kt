package app.noctra.feature.library

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.noctra.MainActivity
import app.noctra.NoctraApplication
import app.noctra.R
import app.noctra.core.Chapter
import app.noctra.core.SeriesUpdate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * New-chapter notifications from background library updates: one per series,
 * with its cover and "Read now" / "Mark read" actions, bundled under a summary.
 */
object UpdateNotifications {
    private const val CHANNEL = "library-updates"
    private const val GROUP = "app.noctra.LIBRARY_UPDATES"
    private const val SUMMARY_ID = 1001
    /** Series notifications use [SERIES_ID_BASE] + manga id, so a newer check replaces the older one. */
    private const val SERIES_ID_BASE = 100_000

    /** More than this many series are listed only in the summary. */
    private const val MAX_SERIES = 20

    const val ACTION_READ = "app.noctra.action.READ_CHAPTER"
    const val ACTION_OPEN_SERIES = "app.noctra.action.OPEN_SERIES"
    const val ACTION_MARK_READ = "app.noctra.action.MARK_READ"
    const val EXTRA_CHAPTER_ID = "chapter_id"
    const val EXTRA_MANGA_ID = "manga_id"
    const val EXTRA_CHAPTER_IDS = "chapter_ids"

    private fun seriesNotificationId(mangaId: Long) = SERIES_ID_BASE + (mangaId and 0x3FFF_FFFF).toInt()

    /** Posts one notification per updated series plus a group summary. */
    suspend fun notify(context: Context, updates: List<SeriesUpdate>) {
        if (updates.isEmpty() || !allowed(context)) return
        ensureChannel(context)
        val manager = NotificationManagerCompat.from(context)
        val shown = updates.sortedBy { it.title.lowercase() }
        shown.take(MAX_SERIES).forEach { update ->
            manager.notify(seriesNotificationId(update.mangaId), seriesNotification(context, update))
        }
        manager.notify(SUMMARY_ID, summaryNotification(context, shown))
    }

    private fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun ensureChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.notification_channel_updates), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private suspend fun seriesNotification(context: Context, update: SeriesUpdate): android.app.Notification {
        val chapters = update.chapters
        // "Read now" opens the oldest new chapter, so nothing is skipped.
        val first = chapters.first()
        val text = if (chapters.size == 1) chapterLabel(first) else "${chapters.size} new chapters"
        val requestCode = seriesNotificationId(update.mangaId)

        val openSeries = PendingIntent.getActivity(
            context, requestCode,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_SERIES)
                .putExtra(EXTRA_MANGA_ID, update.mangaId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val readNow = PendingIntent.getActivity(
            context, requestCode,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_READ)
                .putExtra(EXTRA_CHAPTER_ID, first.id)
                .putExtra(EXTRA_MANGA_ID, update.mangaId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val markRead = PendingIntent.getBroadcast(
            context, requestCode,
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(ACTION_MARK_READ)
                .putExtra(EXTRA_MANGA_ID, update.mangaId)
                .putExtra(EXTRA_CHAPTER_IDS, chapters.map { it.id }.toLongArray()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val style = NotificationCompat.InboxStyle().setBigContentTitle(update.title)
        chapters.take(5).forEach { style.addLine(chapterLabel(it)) }
        if (chapters.size > 5) style.setSummaryText("+${chapters.size - 5} more")

        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(update.title)
            .setContentText(text)
            .setStyle(style)
            .setLargeIcon(cover(context, update))
            .setNumber(chapters.size)
            .setGroup(GROUP)
            .setContentIntent(openSeries)
            .setAutoCancel(true)
            .addAction(0, "Read now", readNow)
            .addAction(0, if (chapters.size == 1) "Mark read" else "Mark all read", markRead)
            .build()
    }

    private fun summaryNotification(context: Context, updates: List<SeriesUpdate>): android.app.Notification {
        val total = updates.sumOf { it.chapters.size }
        val title = if (total == 1) "1 new chapter" else "$total new chapters"
        val text = if (updates.size == 1) updates.first().title else "In ${updates.size} series"
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        updates.take(6).forEach { style.addLine("${it.title} · ${it.chapters.size}") }
        if (updates.size > 6) style.setSummaryText("+${updates.size - 6} more series")
        val open = PendingIntent.getActivity(
            context, SUMMARY_ID, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(style)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
    }

    /** The series cover, cropped square for the notification. Null when it can't be loaded. */
    private suspend fun cover(context: Context, update: SeriesUpdate): Bitmap? {
        val url = update.coverUrl ?: return null
        val core = (context.applicationContext as NoctraApplication).container.core
        return runCatching {
            val bytes = core.imageBytes(url, update.sourceId)
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val side = minOf(raw.width, raw.height)
            // Covers are portrait: keep the top, where titles and faces usually are.
            val square = Bitmap.createBitmap(raw, (raw.width - side) / 2, 0, side, side)
            Bitmap.createScaledBitmap(square, 256, 256, true)
        }.getOrNull()
    }

    private fun chapterLabel(chapter: Chapter): String =
        chapter.title.ifBlank { chapter.number?.let { "Chapter ${formatNumber(it)}" } ?: "New chapter" }

    private fun formatNumber(n: Double): String = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()

    /** Removes a series' notification, and the summary once no series are left. */
    fun dismiss(context: Context, mangaId: Long) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(seriesNotificationId(mangaId))
        val others = manager.activeNotifications.any { it.notification.group == GROUP && it.id != SUMMARY_ID }
        if (!others) manager.cancel(SUMMARY_ID)
    }

    /** What a notification tap asked the app to open. Consumed by the navigation host. */
    sealed interface Target {
        data class Read(val mangaId: Long, val chapterId: Long) : Target
        data class Series(val mangaId: Long) : Target
    }

    private val _pending = MutableStateFlow<Target?>(null)
    val pending = _pending.asStateFlow()

    /** Reads a notification tap from [intent]; true when it was one. */
    fun handle(context: Context, intent: Intent?): Boolean {
        if (intent?.action != ACTION_READ && intent?.action != ACTION_OPEN_SERIES) return false
        val mangaId = intent.getLongExtra(EXTRA_MANGA_ID, -1)
        val chapterId = intent.getLongExtra(EXTRA_CHAPTER_ID, -1)
        val target = when {
            mangaId < 0 -> return false
            intent.action == ACTION_READ && chapterId >= 0 -> Target.Read(mangaId, chapterId)
            else -> Target.Series(mangaId)
        }
        dismiss(context, mangaId)
        _pending.value = target
        return true
    }

    fun consume() {
        _pending.value = null
    }
}

/** Handles "Mark read" on a new-chapter notification without opening the app. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateNotifications.ACTION_MARK_READ) return
        val ids = intent.getLongArrayExtra(UpdateNotifications.EXTRA_CHAPTER_IDS) ?: return
        val mangaId = intent.getLongExtra(UpdateNotifications.EXTRA_MANGA_ID, -1)
        val container = (context.applicationContext as NoctraApplication).container
        val done = goAsync()
        container.scope.launch {
            try {
                runCatching { container.core.setChaptersRead(ids.toList(), true) }
                if (mangaId >= 0) UpdateNotifications.dismiss(context, mangaId)
            } finally {
                done.finish()
            }
        }
    }
}
