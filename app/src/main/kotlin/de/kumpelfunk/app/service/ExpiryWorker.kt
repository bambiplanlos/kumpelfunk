package de.kumpelfunk.app.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.kumpelfunk.app.KumpelfunkApp
import java.util.concurrent.TimeUnit

/** Löscht abgelaufene Nachrichten auch dann, wenn die App geschlossen ist. Android darf das etwas verzögern. */
class ExpiryWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        (applicationContext as KumpelfunkApp).container.client.deleteExpired()
        return Result.success()
    }

    companion object {
        private const val NAME = "expiry"

        fun schedule(context: Context, delayMillis: Long) {
            val request = OneTimeWorkRequestBuilder<ExpiryWorker>()
                .setInitialDelay(delayMillis.coerceAtLeast(0), TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
