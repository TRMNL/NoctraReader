package app.noctra.feature.library

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.noctra.MainActivity
import app.noctra.NoctraApplication
import app.noctra.R
import app.noctra.data.Settings
import app.noctra.data.UpdateInterval
import app.noctra.feature.downloads.Downloads
import app.noctra.feature.widget.ReadingWidget
import java.util.concurrent.TimeUnit

/** Periodically checks the library for new chapters and notifies the user. */
class LibraryUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as NoctraApplication).container
        val result = runCatching { container.core.updateLibrary(container.settings.updateSkipCompleted.value) }.getOrElse { return Result.retry() }
        Downloads.autoDownload(applicationContext, result)
        if (result.newChapters > 0u) {
            notify(result.newChapters.toInt())
            ReadingWidget.refresh(applicationContext)
        }
        return Result.success()
    }

    private fun notify(count: Int) {
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.notification_channel_updates), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(if (count == 1) "1 new chapter" else "$count new chapters")
            .setContentText("New chapters are waiting in your library.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    }

    companion object {
        private const val WORK_NAME = "library-update"
        private const val CHANNEL = "library-updates"
        private const val NOTIFICATION_ID = 1001

        /** (Re)schedules background checks from the user's settings. */
        fun schedule(context: Context, settings: Settings) {
            val work = WorkManager.getInstance(context)
            val interval = settings.updateInterval.value
            if (interval == UpdateInterval.Off) {
                work.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<LibraryUpdateWorker>(interval.hours, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(
                            if (settings.updateOnlyOnWifi.value) NetworkType.UNMETERED else NetworkType.CONNECTED,
                        )
                        .setRequiresCharging(settings.updateOnlyWhileCharging.value)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build()
            // UPDATE keeps the current schedule's timing but applies new settings.
            work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
