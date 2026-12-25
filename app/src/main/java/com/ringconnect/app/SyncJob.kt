package com.ringconnect.app

import android.app.job.*
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.*

/** Syncs about once an hour. Android decides the exact time and may delay it to save battery. */
class SyncJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            try {
                (application as RingApp).repository.backgroundSync()
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    /** Android wants the job to end early. The next hourly run picks up whatever was missed. */
    override fun onStopJob(params: JobParameters): Boolean {
        scope.coroutineContext.cancelChildren()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ID = 1

        fun schedule(context: Context, on: Boolean) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (!on) jobs.cancel(ID)
            // Scheduling again would restart the hour, and stop a sync that's running.
            else if (jobs.getPendingJob(ID) == null) {
                jobs.schedule(
                    JobInfo.Builder(ID, ComponentName(context, SyncJob::class.java))
                        .setPeriodic(60 * 60_000L).setPersisted(true).build()
                )
            }
        }
    }
}
