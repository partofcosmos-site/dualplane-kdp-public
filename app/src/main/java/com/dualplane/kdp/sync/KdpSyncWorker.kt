package com.dualplane.kdp.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.dualplane.kdp.data.KdpRepository
import com.dualplane.kdp.data.KdpSyncResult
import com.dualplane.kdp.widget.KdpWidgetUpdater
import java.util.concurrent.TimeUnit

class KdpSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return when (KdpRepository.syncLiveKdpAndFx(applicationContext)) {
            is KdpSyncResult.Synced -> {
                KdpWidgetUpdater.updateAllWidgets(applicationContext)
                Result.success()
            }
            is KdpSyncResult.SessionExpired -> {
                KdpWidgetUpdater.updateAllWidgets(applicationContext)
                // Do not retry tight loops when cookies are expired; user will re-auth
                Result.success()
            }
            is KdpSyncResult.Error -> {
                KdpWidgetUpdater.updateAllWidgets(applicationContext)
                if (runAttemptCount < 2) Result.retry() else Result.success()
            }
        }
    }
}

object KdpSyncScheduler {
    private const val PREFS_NAME = "kdp_sync_prefs"
    private const val KEY_INTERVAL_MIN = "sync_interval_minutes"
    private const val PERIODIC_WORK_NAME = "dualplane_kdp_periodic_sync"
    private const val IMMEDIATE_WORK_NAME = "dualplane_kdp_immediate_sync"
    const val DEFAULT_INTERVAL_MIN = 60

    val INTERVAL_OPTIONS = listOf(
        0 to "Off",
        30 to "30m",
        60 to "1h",
        180 to "3h",
        360 to "6h"
    )

    fun getIntervalMinutes(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_INTERVAL_MIN, DEFAULT_INTERVAL_MIN)

    fun setIntervalMinutes(context: Context, minutes: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_INTERVAL_MIN, minutes)
            .apply()
        applySchedule(context, minutes)
    }

    fun ensureScheduled(context: Context) {
        applySchedule(context, getIntervalMinutes(context))
    }

    private fun applySchedule(context: Context, minutes: Int) {
        val wm = WorkManager.getInstance(context)
        if (minutes <= 0) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val safeMinutes = minutes.coerceAtLeast(15).toLong()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<KdpSyncWorker>(safeMinutes, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun enqueueImmediateSync(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<KdpSyncWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }
}
