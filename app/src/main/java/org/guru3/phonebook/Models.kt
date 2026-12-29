package org.guru3.phonebook

data class FavoriteGroup(val name: String, val entries: List<Entry>)

data class OwnExtension(val event: String, val entry: Entry, val listed: Boolean)

fun interface EventCatalog {
    suspend fun events(): List<String>
}

data class UiNotice(val code: String, val arg: String = "", val arg2: String = "")

// UI maps these stable codes to the selected language. Unknown codes display as-is.
object Code {
    const val SEARCHING = "searching"
    const val REFRESHING = "refreshing"
    const val SORTING = "sorting"
    const val LOADING_PAGE = "loading_page"
    const val EVENT_CHANGED = "event_changed"
    const val SESSION_EXPIRED = "session_expired"
    const val LOGIN_REQUIRED = "login_required"
    const val REFRESH_FAILED = "refresh_failed"
    const val OFFLINE_PAGE = "offline_page"
    const val SEARCH_FAILED = "search_failed"
    const val STORAGE_PAGES = "storage_pages"
    const val STORAGE_SAVED = "storage_saved"
    const val SIGNED_IN = "signed_in"
    const val LOGIN_FAILED = "login_failed"
    const val SIGNED_OUT = "signed_out"
    const val SIGNED_OUT_LOCAL = "signed_out_local"
    const val DOWNLOADED = "downloaded"
    const val CANCELED = "download_canceled"
    const val OFFLINE_STOPPED = "offline_stopped"
    const val WIFI_REQUIRED = "wifi_required"
    const val ALREADY_SYNCING = "already_syncing"
    const val LOGIN_FOR_DOWNLOAD = "login_for_download"
    const val DOWNLOAD_CHANGED = "download_changed"
    const val DOWNLOAD_FAILED = "download_failed"
    const val DOWNLOAD_STORAGE = "download_storage"
    const val SCHEDULE_FAILED = "schedule_failed"
    const val MY_LOAD_FAILED = "my_load_failed"
    const val MY_SESSION_EXPIRED = "my_session_expired"
    const val NETWORK = "network"
    const val AUTH = "auth"
    const val LAYOUT = "layout"
    const val EVENT = "event"
    const val STORAGE = "storage"
}
