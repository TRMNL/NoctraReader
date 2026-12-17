package app.noctra.feature.library

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.noctra.NoctraApplication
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
        UpdateNotifications.notify(applicationContext, result.updates)
        ReadingWidget.refresh(applicationContext)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "library-update"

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
