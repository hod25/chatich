package com.hod.chatarchive

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** The automatic backup. Android limits each run to minutes; a stopped run continues where it ended. */
class BackupJob : JobService() {
    private var cancel = AtomicBoolean()

    override fun onStartJob(params: JobParameters): Boolean {
        val cancelled = AtomicBoolean().also { cancel = it }
        thread(name = "backup-job") {
            BackupEngine.run(this) { cancelled.get() }
            Keeper.run(this) { cancelled.get() }
            if (!cancelled.get()) {
                Notify.warnIfStale(this)
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        cancel.set(true)
        return true
    }

    companion object {
        private const val ID = 1
        private const val EVERY_MS = 6 * 60 * 60 * 1000L

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(ID) != null) return
            scheduler.schedule(
                JobInfo.Builder(ID, ComponentName(context, BackupJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setRequiresBatteryNotLow(true)
                    .setPeriodic(EVERY_MS)
                    .setPersisted(true)
                    .build()
            )
        }

        fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(ID)
    }
}
