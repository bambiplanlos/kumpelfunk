package de.kumpelfunk.app.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.kumpelfunk.app.KumpelfunkApp
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

/** Holt nach und verschickt Wartendes, sobald wieder Netz da ist. */
class FetchWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as KumpelfunkApp).container
        if (container.store.username() == null) return Result.success()
        if (!container.client.fetchOnce(5.minutes)) return Result.retry()
        container.notifier.clearGeneric()
        return Result.success()
    }

    companion object {
        const val NAME = "fetch"
        const val POLL = "poll"

        /** Notbehelf ohne Weckruf. Öfter als alle 15 Minuten erlaubt Android nicht. */
        fun startPolling(context: Context) {
            val request = PeriodicWorkRequestBuilder<FetchWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(POLL, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun stopPolling(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(POLL) }

        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<FetchWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
