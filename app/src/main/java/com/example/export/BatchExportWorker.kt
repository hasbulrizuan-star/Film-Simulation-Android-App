package com.example.export

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.delay

/**
 * WorkManager companion ensuring deferrable batch export jobs remain resilient across
 * OS process lifecycle boundaries.
 */
class BatchExportWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        while (BatchExportService.progress.value.active) {
            delay(500L)
        }
        return Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "filmsim_batch_export_guard"

        fun enqueueGuard(context: Context) {
            val request = OneTimeWorkRequestBuilder<BatchExportWorker>().build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
