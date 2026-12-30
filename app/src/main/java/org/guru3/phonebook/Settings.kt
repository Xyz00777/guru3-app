package org.guru3.phonebook

import android.content.Context
import androidx.core.content.edit

enum class NumberAction { DIAL, COPY, SIP }
enum class SortField { EXTENSION, NAME }

data class AppSettings(
    val language: String = "system",
    val wifiOnly: Boolean = false,
    val numberAction: NumberAction = NumberAction.DIAL,
    val favoriteGroups: Boolean = false,
    val defaultSort: SortField = SortField.EXTENSION
)

data class SyncStatus(
    val lastAttempt: Long? = null,
    val lastSuccess: Long? = null,
    val lastError: String? = null
)

class MemorySettingsStore(
    var settings: AppSettings = AppSettings(),
    var status: SyncStatus = SyncStatus()
) : SettingsStore {
    override fun load() = settings
    override fun save(settings: AppSettings) { this.settings = settings }
    override fun sync() = status
    override fun recordSync(time: Long, error: String?) {
        status = SyncStatus(time, if (error == null) time else status.lastSuccess, error)
    }
}

interface SettingsStore {
    fun load(): AppSettings
    fun save(settings: AppSettings)
    fun sync(): SyncStatus
    fun recordSync(time: Long, error: String?)
}

class SharedSettingsStore(context: Context) : SettingsStore {
    private val prefs = context.applicationContext.getSharedPreferences("options", Context.MODE_PRIVATE)

    override fun load() = AppSettings(
        language = prefs.getString("language", "system") ?: "system",
        wifiOnly = prefs.getBoolean("wifi_only", false),
        numberAction = runCatching {
            NumberAction.valueOf(prefs.getString("number_action", NumberAction.DIAL.name)!!)
        }.getOrDefault(NumberAction.DIAL),
        favoriteGroups = prefs.getBoolean("favorite_groups", false),
        defaultSort = runCatching {
            SortField.valueOf(prefs.getString("default_sort", SortField.EXTENSION.name)!!)
        }.getOrDefault(SortField.EXTENSION)
    )

    override fun save(settings: AppSettings) {
        prefs.edit {
            putString("language", settings.language)
            putBoolean("wifi_only", settings.wifiOnly)
            putString("number_action", settings.numberAction.name)
            putBoolean("favorite_groups", settings.favoriteGroups)
            putString("default_sort", settings.defaultSort.name)
        }
    }

    override fun sync() = SyncStatus(
        lastAttempt = prefs.getLong("sync_attempt", 0).takeIf { it > 0 },
        lastSuccess = prefs.getLong("sync_success", 0).takeIf { it > 0 },
        lastError = prefs.getString("sync_error", null)
    )

    override fun recordSync(time: Long, error: String?) {
        prefs.edit {
            putLong("sync_attempt", time)
            if (error == null) {
                putLong("sync_success", time)
                remove("sync_error")
            } else {
                putString("sync_error", error)
            }
        }
    }
}
