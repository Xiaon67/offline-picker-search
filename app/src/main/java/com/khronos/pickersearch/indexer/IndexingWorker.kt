package com.khronos.pickersearch.indexer

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.khronos.pickersearch.MainActivity
import com.khronos.pickersearch.PickerSearchApp
import java.util.concurrent.TimeUnit

class IndexingWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as PickerSearchApp
        val hasPerm = ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.READ_MEDIA_IMAGES
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPerm) {
            return Result.success()
        }

        val forceReindex = inputData.getBoolean(KEY_FORCE_REINDEX, false)
        val isAutoTrigger = inputData.getBoolean(KEY_AUTO_TRIGGER, false)
        val db = app.database
        val indexer = MediaIndexer(applicationContext, db)

        if (!isAutoTrigger) {
            trySetForeground(0, 0, "Scanning library...")
        }

        return try {
            indexer.indexAll(forceReindex = forceReindex) { processed, total, name ->
                if (!isAutoTrigger || total >= 20) {
                    if (processed % 15 == 0 || processed == total) {
                        trySetForeground(processed, total, name)
                    }
                }
            }
            Result.success()
        } catch (e: Exception) {
            if (isStopped) Result.success() else Result.failure()
        } finally {
            indexer.close()
            // Re-arm ContentUri trigger so the next saved screenshot/photo is also auto-indexed.
            if (app.prefs.isAutoIndexEnabled()) {
                scheduleAutoTrigger(applicationContext, replace = false)
            }
        }
    }

    private suspend fun trySetForeground(processed: Int, total: Int, currentName: String) {
        try {
            setForeground(createForegroundInfo(processed, total, currentName))
        } catch (e: Exception) {
            Log.d(TAG, "Running without foreground notification: ${e.message}")
        }
    }

    private fun createForegroundInfo(processed: Int, total: Int, currentName: String): ForegroundInfo {
        val intent = Intent(applicationContext, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = if (total > 0) {
            "$processed / $total • $currentName"
        } else {
            currentName
        }

        val notification: Notification = NotificationCompat.Builder(
            applicationContext,
            PickerSearchApp.INDEXING_CHANNEL_ID
        )
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("Indexing photos offline")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total, processed, total == 0)
            .setContentIntent(pendingIntent)
            .build()

        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    companion object {
        private const val TAG = "IndexingWorker"
        const val WORK_NAME = "offline_media_indexing"
        const val AUTO_TRIGGER_WORK_NAME = "offline_media_auto_trigger"
        const val PERIODIC_WORK_NAME = "offline_media_periodic_sync"
        const val KEY_FORCE_REINDEX = "force_reindex"
        const val KEY_AUTO_TRIGGER = "auto_trigger"
        private const val NOTIFICATION_ID = 1001

        fun enqueue(context: Context, forceReindex: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<IndexingWorker>()
                .setInputData(workDataOf(KEY_FORCE_REINDEX to forceReindex))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                if (forceReindex) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }

        fun enableAutoIndexing(context: Context) {
            scheduleAutoTrigger(context, replace = true)
            val periodic = PeriodicWorkRequestBuilder<IndexingWorker>(6, TimeUnit.HOURS)
                .setInputData(workDataOf(KEY_AUTO_TRIGGER to true))
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                periodic
            )
        }

        fun disableAutoIndexing(context: Context) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(AUTO_TRIGGER_WORK_NAME)
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
        }

        fun scheduleAutoTrigger(context: Context, replace: Boolean = false) {
            val constraints = Constraints.Builder()
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .setTriggerContentUpdateDelay(2, TimeUnit.SECONDS)
                .setTriggerContentMaxDelay(10, TimeUnit.SECONDS)
                .build()

            val request = OneTimeWorkRequestBuilder<IndexingWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_AUTO_TRIGGER to true))
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                AUTO_TRIGGER_WORK_NAME,
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
