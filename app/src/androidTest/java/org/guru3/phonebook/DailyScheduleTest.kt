package org.guru3.phonebook

import android.app.job.JobInfo
import android.app.job.JobScheduler
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class DailyScheduleTest {
    @Test fun onePersistentDailyNetworkJobAndOptOut() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = MemorySettingsStore()
        val schedule = DailySchedule(context, store)
        val jobs = context.getSystemService(JobScheduler::class.java)
        try {
            repeat(2) { assertTrue(schedule.setEnabled(true)) }
            val job = jobs.allPendingJobs.single { it.service.className == DailyRefreshService::class.java.name }
            assertTrue(job.isPeriodic)
            assertTrue(job.isPersisted)
            assertEquals(86_400_000L, job.intervalMillis)
            assertEquals(JobInfo.NETWORK_TYPE_ANY, job.networkType)
            assertTrue(DailySchedule(context, store).enabled)
            store.settings = store.settings.copy(wifiOnly = true)
            assertTrue(schedule.setEnabled(true))
            val wifiJob = jobs.allPendingJobs.single { it.service.className == DailyRefreshService::class.java.name }
            assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, wifiJob.networkType)
        } finally {
            schedule.setEnabled(false)
        }
        assertFalse(schedule.enabled)
    }
}
