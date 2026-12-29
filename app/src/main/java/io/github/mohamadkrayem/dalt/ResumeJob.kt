package io.github.mohamadkrayem.dalt

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * A safety net while blocking or logging is on. If Android ends our process, it normally
 * restarts [BlockVpnService] within seconds, but sometimes it forgets to.
 */
class ResumeJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        BlockVpnService.resume(this)
        return false // Nothing left to wait for.
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val ID = 1

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(ID) != null) return // Scheduling again would start the wait anew.
            val job = JobInfo.Builder(ID, ComponentName(context, ResumeJob::class.java))
            scheduler.schedule(job.setPeriodic(JobInfo.getMinPeriodMillis()).build())
        }

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.cancel(ID)
        }
    }
}
