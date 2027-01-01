package com.shomer.phone.vvm

import android.app.job.JobParameters
import android.app.job.JobService

/** System-only persisted background entry. No permanent service or independent mailbox account. */
class MailboxSyncJob : JobService() {
    private var current: MailboxSync.JobRun? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val token = MailboxSync.JobRun()
        current = token
        MailboxSync.startJob(applicationContext, token) {
            if (current === token) {
                current = null
                jobFinished(params, false)
            }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        current?.let { MailboxSync.stopJob(applicationContext, it) }
        current = null
        return true
    }
    override fun onDestroy() {
        current?.let { MailboxSync.stopJob(applicationContext, it) }
        current = null
        super.onDestroy()
    }
}
