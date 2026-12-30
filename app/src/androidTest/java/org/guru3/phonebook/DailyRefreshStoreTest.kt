package org.guru3.phonebook

import android.app.job.JobScheduler
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class DailyRefreshStoreTest {
    @Test fun preferencePersistsWithoutSchedulingBackgroundJobs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("options", Context.MODE_PRIVATE)
        val jobs = context.getSystemService(JobScheduler::class.java)
        prefs.edit().remove("daily_refresh_enabled").commit()
        jobs.cancel(301)
        try {
            val store = DailyRefreshStore(context)
            assertFalse(store.enabled)
            store.setEnabled(true)
            assertTrue(DailyRefreshStore(context).enabled)
            assertTrue(jobs.allPendingJobs.none { it.id == 301 })
            store.setEnabled(false)
            assertFalse(DailyRefreshStore(context).enabled)
            assertTrue(jobs.allPendingJobs.none { it.id == 301 })
        } finally {
            prefs.edit().remove("daily_refresh_enabled").commit()
            jobs.cancel(301)
        }
    }
}
