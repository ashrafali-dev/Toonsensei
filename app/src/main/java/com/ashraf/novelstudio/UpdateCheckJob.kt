package com.ashraf.novelstudio

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Background library update check.
 *
 * The app already checks for new chapters when it opens; this job also
 * checks roughly every 12 hours while the app is closed, so the Updates
 * badges are ready before the app is even opened. It uses the framework
 * JobScheduler (no extra dependency), needs network, and survives reboots.
 * No notification is posted: the badges inside the app are the signal.
 */
class UpdateCheckJob : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        if (SourceStore.library(this).isEmpty()) return false
        SourceEngine.checkUpdates(this) {
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        private const val JOB_ID = 4201
        private const val PREF_KEY = "extBackgroundUpdateCheck"
        private const val INTERVAL_MS = 12L * 60L * 60L * 1000L

        fun isEnabled(ctx: Context): Boolean = Prefs.bool(ctx, PREF_KEY, true)

        fun setEnabled(ctx: Context, enabled: Boolean) {
            Prefs.putBool(ctx, PREF_KEY, enabled)
            if (enabled) schedule(ctx) else cancel(ctx)
        }

        fun schedule(ctx: Context) {
            if (!isEnabled(ctx)) return
            val scheduler = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
                ?: return
            val info = JobInfo.Builder(
                JOB_ID,
                ComponentName(ctx, UpdateCheckJob::class.java)
            )
                .setPeriodic(INTERVAL_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            scheduler.schedule(info)
        }

        fun cancel(ctx: Context) {
            val scheduler = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            scheduler?.cancel(JOB_ID)
        }
    }
}
