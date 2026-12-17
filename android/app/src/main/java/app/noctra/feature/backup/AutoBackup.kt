package app.noctra.feature.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.noctra.AppContainer
import app.noctra.NoctraApplication
import app.noctra.data.BackupInterval
import app.noctra.data.Settings
import app.noctra.data.io
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Automatic backups: the same JSON file as "Create backup", written on a schedule into a
 * folder the user picked, keeping only the newest few. Files we write are named
 * `noctra-auto-<date>_<time>.json`; other files in the folder are never touched.
 */
object AutoBackup {
    private const val WORK_NAME = "auto-backup"
    private const val PREFIX = "noctra-auto-"

    /** (Re)schedules automatic backups from the user's settings. */
    fun schedule(context: Context, settings: Settings) {
        val work = WorkManager.getInstance(context)
        val interval = settings.autoBackup.value
        if (interval == BackupInterval.Off || settings.backupFolder.value.isEmpty()) {
            work.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<Worker>(interval.hours, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Remembers [folder] (from the system folder picker) and keeps access to it across restarts. */
    fun setFolder(context: Context, settings: Settings, folder: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val resolver = context.contentResolver
        resolver.takePersistableUriPermission(folder, flags)
        val old = settings.backupFolder.value
        if (old.isNotEmpty() && old != folder.toString()) {
            runCatching { resolver.releasePersistableUriPermission(Uri.parse(old), flags) }
        }
        settings.backupFolder.set(folder.toString())
    }

    /** The folder's name as the user sees it, or null if it is gone or access was lost. */
    fun folderName(context: Context, folder: String): String? = runCatching {
        val tree = Uri.parse(folder)
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(dir, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** Writes a backup into the chosen folder now and deletes the oldest automatic ones. */
    suspend fun backUpNow(context: Context, container: AppContainer) {
        val settings = container.settings
        val folder = settings.backupFolder.value
        require(folder.isNotEmpty()) { "Pick a backup folder first" }
        io {
            val resolver = context.contentResolver
            val tree = Uri.parse(folder)
            val dirId = DocumentsContract.getTreeDocumentId(tree)
            val dir = DocumentsContract.buildDocumentUriUsingTree(tree, dirId)
            val json = container.core.exportBackup()
            val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
            val file = DocumentsContract.createDocument(resolver, dir, "application/json", "$PREFIX$stamp.json")
                ?: error("Can't write to the backup folder. Pick it again in Settings.")
            try {
                resolver.openOutputStream(file, "wt")!!.use { it.write(json.toByteArray()) }
            } catch (e: Exception) {
                // Don't leave a half-written file that would count as one of the kept backups.
                runCatching { DocumentsContract.deleteDocument(resolver, file) }
                throw e
            }
            prune(context, tree, dirId, settings.backupKeep.value.coerceAtLeast(1))
        }
        settings.lastAutoBackup.set(System.currentTimeMillis())
    }

    private fun prune(context: Context, tree: Uri, dirId: String, keep: Int) {
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val ours = mutableListOf<Pair<String, String>>()
        resolver.query(children, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name.startsWith(PREFIX)) ours += c.getString(0) to name
            }
        }
        // Names start with the date and time, so sorting by name sorts by age.
        ours.sortedByDescending { it.second }.drop(keep).forEach { (id, _) ->
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
        }
    }

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val container = (applicationContext as NoctraApplication).container
            if (container.settings.backupFolder.value.isEmpty()) return Result.success()
            return runCatching { backUpNow(applicationContext, container) }
                .fold({ Result.success() }, { if (runAttemptCount < 3) Result.retry() else Result.failure() })
        }
    }
}
