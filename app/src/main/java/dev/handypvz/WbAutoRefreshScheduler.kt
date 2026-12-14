package dev.handypvz

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Duration
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Experimental background auto-refresh for WB. One-shot work that reschedules itself on every run,
 * so the interval is roughly hourly but never on a fixed clock tick (random 45-75 minutes). The
 * 00:00-06:59 window is a quiet period: the next run is pushed to 07:00 + a random 5-45 minutes.
 */
object WbAutoRefreshScheduler {
    private const val UNIQUE_WORK = "wb_auto_refresh"

    /** Schedules the next run and returns the delay (ms) it was scheduled for. */
    fun schedule(context: Context): Long {
        val delay = delayUntilNextRun()
        val request = OneTimeWorkRequestBuilder<WbAutoRefreshWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.REPLACE, request)
        return delay
    }

    /** Milliseconds until the next run. Testable via the injected `now`. */
    fun delayUntilNextRun(now: LocalTime = LocalTime.now()): Long {
        return if (now.hour < 7) {
            val wake = now.withHour(7).withMinute(0).withSecond(0).withNano(0)
            val untilSeven = Duration.between(now, wake).toMillis().coerceAtLeast(0)
            untilSeven + Random.nextLong(5, 46) * 60_000L
        } else {
            Random.nextLong(45, 76) * 60_000L
        }
    }
}

class WbAutoRefreshWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        Log.d(TAG, "WB background check started")
        try {
            val snapshot = CodeStore.snapshot(applicationContext)
            if (snapshot.wbState == "login_required") {
                Log.d(TAG, "WB session is login_required, skipping fetch until user signs in")
            } else {
                when (val result = WbHeadlessFetcher.fetch(applicationContext, notify = true)) {
                    is WbFetchResult.Success ->
                        Log.d(TAG, "WB fetch succeeded (qr length=${result.qrData.length})")
                    WbFetchResult.LoginRequired -> Log.d(TAG, "WB fetch result: login_required")
                    is WbFetchResult.NoOrder -> Log.d(TAG, "WB fetch result: no_order (in_transit=${result.hasInTransit})")
                    WbFetchResult.CodeUnavailable -> Log.d(TAG, "WB fetch result: code_unavailable")
                }
            }
        } finally {
            val delay = WbAutoRefreshScheduler.schedule(applicationContext)
            Log.d(TAG, "next WB auto-refresh scheduled in ${delay / 60_000} min")
        }
        return Result.success()
    }

    private companion object {
        const val TAG = "WbAutoRefresh"
    }
}
