package app.noctra.feature.downloads

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.noctra.R
import app.noctra.feature.widget.WidgetIntents

/** The ongoing "Downloading…" notification, with a Pause button. */
object DownloadNotification {
    const val ID = 2001
    private const val CHANNEL = "downloads"
    const val ACTION_PAUSE = "app.noctra.action.PAUSE_DOWNLOADS"

    fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun build(context: Context, item: QueuedDownload, progress: DownloadProgress?, waiting: Int): Notification {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            // Low importance: no sound for every progress update.
            NotificationChannel(CHANNEL, context.getString(R.string.notification_channel_downloads), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            context, ID, WidgetIntents.openDownloads(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pause = PendingIntent.getBroadcast(
            context, ID,
            Intent(context, PauseReceiver::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val left = waiting - 1
        val title = item.mangaTitle.ifBlank { "Downloading" }
        val text = buildString {
            append(item.chapterTitle)
            if (progress != null && progress.total > 0) append(" · ${progress.done}/${progress.total}")
            if (left > 0) append(" · $left more queued")
        }
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_noctra)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(progress?.total ?: 0, progress?.done ?: 0, progress == null || progress.total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Pause", pause)
            .build()
    }

    /** Shown when the worker can't run in the foreground. */
    fun show(context: Context, notification: Notification) {
        if (allowed(context)) runCatching { NotificationManagerCompat.from(context).notify(ID, notification) }
    }

    fun cancel(context: Context) = NotificationManagerCompat.from(context).cancel(ID)

    /** "Pause" on the notification. */
    class PauseReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_PAUSE) Downloads.setPaused(context, true)
        }
    }
}
