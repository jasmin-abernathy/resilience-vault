package org.lepotager.resiliencevault.portable

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.lepotager.resiliencevault.export.ExportInterval

/** One non-exact persisted Android job. No alarms, foreground service or receiver. */
internal object PortableExportSchedule {
    private const val JOB_ID = 0x525650
    fun cancel(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
    }

    fun reconcile(context: Context, interval: ExportInterval, configured: Boolean): Boolean {
        if (!AndroidPortableExportRunner.ready() || !configured || interval == ExportInterval.MANUAL) {
            cancel(context)
            return false
        }
        val scheduler = checkNotNull(context.getSystemService(JobScheduler::class.java))
        val period = interval.hours * 3_600_000L
        val existing = scheduler.getPendingJob(JOB_ID)
        if (existing != null && existing.intervalMillis == period && existing.isPersisted) return true
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, PortableExportJob::class.java))
            .setPeriodic(period)
            .setPersisted(true)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
        return scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
    }
}

/** Android invokes this bound service; application cannot start an arbitrary export via intents. */
class PortableExportJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running: Job? = null
    private var activeParameters: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!AndroidPortableExportRunner.ready() || running != null) return false
        activeParameters = params
        running = scope.launch {
            var retry = false
            try {
                AndroidPortableExportRunner.forInstallation(applicationContext).runIfDue()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // No source path, provider error or content logged. Retry through scheduler.
                retry = true
            } finally {
                if (activeParameters === params) {
                    activeParameters = null
                    running = null
                    jobFinished(params, retry)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (activeParameters === params) {
            activeParameters = null
            running?.cancel()
            running = null
        }
        return AndroidPortableExportRunner.ready()
    }

    override fun onDestroy() {
        activeParameters = null
        scope.cancel()
        super.onDestroy()
    }
}
