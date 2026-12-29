package org.guru3.phonebook

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.database.SQLException
import kotlinx.coroutines.*
import java.io.IOException
import java.util.concurrent.TimeUnit

interface RefreshSchedule {
    val enabled: Boolean
    fun setEnabled(enabled: Boolean): Boolean
}

class DailySchedule(
    context: Context,
    private val store: SettingsStore = SharedSettingsStore(context)
) : RefreshSchedule {
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val component = ComponentName(context, DailyRefreshService::class.java)
    private val id = 301
    override val enabled get() = scheduler.getPendingJob(id) != null

    override fun setEnabled(enabled: Boolean): Boolean {
        scheduler.cancel(id)
        if (!enabled) return true
        val network = if (store.load().wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED
            else JobInfo.NETWORK_TYPE_ANY
        val job = JobInfo.Builder(id, component)
            .setPeriodic(TimeUnit.DAYS.toMillis(1), TimeUnit.HOURS.toMillis(1))
            .setRequiredNetworkType(network)
            .setPersisted(true)
            .build()
        return scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
    }
}

// One process-wide owner for foreground and scheduled public cache writes.
object PublicDirectory {
    private var instance: Directory? = null

    @Synchronized
    fun get(context: Context): Directory = instance ?: Directory(
        RoomCache(context.applicationContext), CardDav(), LiveSource()
    ).also { instance = it }
}

class DailyRefreshService : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = CoroutineScope(Dispatchers.Main).launch {
            val now = System.currentTimeMillis()
            val store = SharedSettingsStore(applicationContext)
            val directory = PublicDirectory.get(applicationContext)
            try {
                if (directory.refreshIfDue(now)) {
                    if (isActive) store.recordSync(now, null)
                }
            } catch (_: InconsistentBook) {
                if (isActive) store.recordSync(now, Code.LAYOUT)
            } catch (_: LoginRequired) {
                if (isActive) store.recordSync(now, Code.AUTH)
            } catch (_: EventChanged) {
                if (isActive) store.recordSync(now, Code.EVENT)
            } catch (_: IOException) {
                if (isActive) store.recordSync(now, Code.NETWORK)
            } catch (_: SQLException) {
                if (isActive) store.recordSync(now, Code.STORAGE)
            } finally {
                directory.notifyBackgroundChange()
                if (isActive) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return false
    }
}
