package com.nhs.callcapture.capture

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs
import com.nhs.callcapture.bootstrap.BootstrapManager
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager keep-alive that ensures the daemon is running and syncs any
 * uncollected staged recordings if CallCapture missed a wake event.
 */
class RecorderKeepAlive(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = (applicationContext as? CallCaptureApp)?.prefs ?: Prefs(applicationContext)
        if (!prefs.autoEnabled) {
            return Result.success()
        }

        val boot = BootstrapManager.ensureDaemonRunning(applicationContext)
        if (boot.isReady) {
            val client = DaemonClient(applicationContext, prefs)
            if (client.listRecordings().isNotEmpty()) {
                runCatching { CallMonitorService.syncNow(applicationContext) }
            }
        }
        runCatching { UpdateChecker.checkIfDueAndNotify(applicationContext) }
        return Result.success()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "callcapture_keepalive_periodic"
        private const val IMMEDIATE_WORK_NAME = "callcapture_keepalive_once"

        fun schedulePeriodic(context: Context) {
            val req = PeriodicWorkRequestBuilder<RecorderKeepAlive>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(PERIODIC_WORK_NAME)
        }

        fun triggerOnce(context: Context) {
            val req = OneTimeWorkRequestBuilder<RecorderKeepAlive>().build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }
}
