package org.guru3.phonebook

import android.app.job.JobScheduler
import android.content.Context
import androidx.core.content.edit

internal const val DAILY_REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L

interface DailyRefreshPreference {
    val enabled: Boolean
    fun setEnabled(enabled: Boolean)
}

class DailyRefreshStore(context: Context) : DailyRefreshPreference {
    private val prefs = context.applicationContext.getSharedPreferences("options", Context.MODE_PRIVATE)
    private val scheduler = context.applicationContext.getSystemService(JobScheduler::class.java)

    init {
        migrateLegacyJob()
    }

    override val enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)

    override fun setEnabled(enabled: Boolean) {
        cancelLegacyJob()
        prefs.edit { putBoolean(KEY_ENABLED, enabled) }
    }

    private fun migrateLegacyJob() {
        val legacy = scheduler?.getPendingJob(LEGACY_JOB_ID) != null
        cancelLegacyJob()
        if (legacy && !prefs.contains(KEY_ENABLED)) {
            prefs.edit { putBoolean(KEY_ENABLED, true) }
        }
    }

    private fun cancelLegacyJob() {
        scheduler?.cancel(LEGACY_JOB_ID)
    }

    private companion object {
        const val KEY_ENABLED = "daily_refresh_enabled"
        const val LEGACY_JOB_ID = 301
    }
}

// One process-wide owner for public cache writes.
object PublicDirectory {
    private var instance: Directory? = null

    @Synchronized
    fun get(context: Context): Directory = instance ?: Directory(
        RoomCache(context.applicationContext), CardDav(), LiveSource()
    ).also { instance = it }
}
