package org.guru3.phonebook

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

data class SearchKey(val query: String, val order: String = "extension", val page: Int = 1)
data class Entry(val extension: String, val name: String, val type: String, val location: String)
data class Library(
    val event: String = "",
    val entries: List<Entry> = emptyList(),
    val favorites: List<Entry> = emptyList(),
    val bookSavedAt: Long? = null, val bookCount: Int = 0,
    val favoriteGroups: List<FavoriteGroup> = emptyList()
)
data class PhonebookPage(
    val key: SearchKey, val entries: List<Entry>, val total: Int,
    val pages: Int, val savedAt: Long, val event: String
)
data class SearchUiState(
    val query: String = "", val page: PhonebookPage? = null,
    val busy: UiNotice? = null, val error: UiNotice? = null, val offline: Boolean = false,
    val library: Library = Library(),
    val account: String? = null, val accountBusy: Boolean = false,
    val download: DownloadProgress? = null, val notice: UiNotice? = null,
    val dailyRefresh: Boolean = false,
    val settings: AppSettings = AppSettings(), val unmetered: Boolean = false,
    val sync: SyncStatus = SyncStatus(),
    val events: List<String> = emptyList(), val eventsBusy: Boolean = false,
    val eventsFailed: Boolean = false,
    val myExtensions: List<OwnExtension>? = null, val myBusy: Boolean = false,
    val myError: String? = null
)

sealed interface Action {
    class Login(val username: String, val password: String) : Action
    data class OpenSite(val url: String) : Action
    data object Logout : Action
    data object DownloadBook : Action
    data object RefreshBook : Action
    data class DownloadEvent(val event: String) : Action
    data object LoadEvents : Action
    data object ShowMyExtensions : Action
    data object HideMyExtensions : Action
    data class SetWifiOnly(val enabled: Boolean) : Action
    data class SetNumberAction(val action: NumberAction) : Action
    data class SetFavoriteGroups(val enabled: Boolean) : Action
    data class SetLanguage(val language: String) : Action
    data class SetFavoriteGroup(val event: String, val entry: Entry, val group: String) : Action
    data class SetDailyRefresh(val enabled: Boolean) : Action
    data object CancelDownload : Action
    data object DismissNotice : Action
    data class Edit(val query: String) : Action
    data class Sort(val order: String) : Action
    data class Go(val page: Int) : Action
    data class Dial(val number: String) : Action
    data class Copy(val number: String) : Action
    data class Sip(val number: String) : Action
    data class ToggleFavorite(val event: String, val entry: Entry) : Action
    data object Submit : Action
    data object Refresh : Action
    data object ClearCache : Action
    data object Retry : Action
}

fun interface PhonebookSource {
    suspend fun fetch(key: SearchKey): PhonebookPage
    suspend fun fetchDirectoryPage(number: Int): PhonebookPage = throw IOException()
    suspend fun logout() {}
    fun discardSession() {}
}

class PhonebookViewModel(
    private val publicDirectory: Directory,
    private val schedule: RefreshSchedule? = null,
    private val settingsStore: SettingsStore = MemorySettingsStore(),
    private val privateCache: () -> PageCache = { throw IOException() }
) : ViewModel() {
    private var directory = publicDirectory
    private var downloadJob: Job? = null
    private val current = MutableStateFlow(SearchUiState())
    val state = current.asStateFlow()
    private var work: Job? = null
    private var failedKey: SearchKey? = null

    fun setNetwork(online: Boolean, unmetered: Boolean) {
        val before = current.value
        current.value = before.copy(offline = !online, unmetered = unmetered)
        if (!online && before.download != null) cancelDownload(Code.OFFLINE_STOPPED)
        else if (before.settings.wifiOnly && !unmetered && before.download != null)
            cancelDownload(Code.WIFI_REQUIRED)
    }

    fun loadLibrary() = updateLibrary {}

    fun reloadLocal() {
        val settings = settingsStore.load()
        current.value = current.value.copy(settings = settings, sync = settingsStore.sync(),
            dailyRefresh = schedule?.enabled == true)
        loadLibrary()
    }

    override fun onCleared() {
        if (directory !== publicDirectory) directory.close()
    }

    private fun cancelDownload(code: String? = null) {
        downloadJob?.cancel()
        downloadJob = null
        current.value = current.value.copy(download = null,
            notice = code?.let { UiNotice(it) })
    }

    private fun download(forcedEvent: String? = null, publicEventOnly: Boolean = false) {
        val screen = current.value
        if (screen.download != null || screen.offline) return
        if (publicEventOnly && (directory !== publicDirectory || screen.account != null)) return
        if (screen.settings.wifiOnly && !screen.unmetered) {
            current.value = screen.copy(notice = UiNotice(Code.WIFI_REQUIRED))
            return
        }
        current.value = screen.copy(download = DownloadProgress(), notice = null)
        downloadJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            var error: String? = null
            val message = try {
                val book = if (forcedEvent == null) directory.download {
                    current.value = current.value.copy(download = it)
                } else directory.downloadEvent(forcedEvent) {
                    current.value = current.value.copy(download = it)
                }
                ensureActive()
                work?.cancel()
                failedKey = null
                current.value = current.value.copy(query = "", page = null, error = null, busy = null)
                if (directory === publicDirectory) {
                    settingsStore.recordSync(now, null)
                    current.value = current.value.copy(sync = settingsStore.sync())
                    if (schedule?.enabled == true) schedule.setEnabled(true)
                }
                loadLibrary()
                UiNotice(Code.DOWNLOADED, book.entries.size.toString(), book.event)
            } catch (e: Exception) {
                ensureActive()
                when (e) {
                    is SyncRunning -> error = null
                    is LoginRequired -> error = Code.AUTH
                    is InconsistentBook, is EventChanged -> error = Code.EVENT
                    is IOException -> error = Code.NETWORK
                    is android.database.SQLException -> error = Code.STORAGE
                    else -> throw e
                }
                if (error != null && directory === publicDirectory) {
                    settingsStore.recordSync(now, error)
                    current.value = current.value.copy(sync = settingsStore.sync())
                }
                when (e) {
                    is SyncRunning -> UiNotice(Code.ALREADY_SYNCING)
                    is LoginRequired -> UiNotice(Code.LOGIN_FOR_DOWNLOAD)
                    is InconsistentBook, is EventChanged -> UiNotice(Code.DOWNLOAD_CHANGED)
                    is android.database.SQLException -> UiNotice(Code.DOWNLOAD_STORAGE)
                    else -> UiNotice(Code.DOWNLOAD_FAILED)
                }
            }
            ensureActive()
            current.value = current.value.copy(download = null, notice = message)
        }
    }

    private fun login(action: Action.Login) {
        if (directory !== publicDirectory || current.value.offline || action.username.isBlank() ||
            action.password.isEmpty()) return
        cancelDownload()
        work?.cancel()
        current.value = current.value.copy(accountBusy = true, busy = null)
        viewModelScope.launch {
            val user = action.username.trim()
            try {
                directory = publicDirectory.login(user, action.password, privateCache)
                failedKey = null
                current.value = SearchUiState(offline = current.value.offline,
                    unmetered = current.value.unmetered,
                    library = Library(), settings = current.value.settings,
                    sync = current.value.sync, events = current.value.events,
                    account = user, dailyRefresh = false,
                    notice = UiNotice(Code.SIGNED_IN, user))
            } catch (_: IOException) {
                current.value = current.value.copy(accountBusy = false, notice = UiNotice(Code.LOGIN_FAILED))
            }
        }
    }

    private fun logout() {
        if (directory === publicDirectory) return
        cancelDownload()
        work?.cancel()
        failedKey = null
        val previous = directory
        directory = publicDirectory
        current.value = current.value.copy(accountBusy = true, myExtensions = null, myBusy = false,
            myError = null)
        viewModelScope.launch {
            val online = !current.value.offline
            val remote = try {
                withTimeoutOrNull(6000) { previous.logout(online); online } == true
            } catch (_: IOException) { false }
            current.value = current.value.copy(page = null, query = "", error = null, busy = null,
                account = null, accountBusy = false, notice = UiNotice(
                    if (remote) Code.SIGNED_OUT else Code.SIGNED_OUT_LOCAL))
            reloadLocal()
        }
    }

    private fun loadEvents() {
        if (current.value.eventsBusy || current.value.offline) return
        current.value = current.value.copy(eventsBusy = true, eventsFailed = false)
        viewModelScope.launch {
            try {
                val list = publicDirectory.events()
                current.value = current.value.copy(events = list, eventsBusy = false, eventsFailed = false)
            } catch (_: IOException) {
                current.value = current.value.copy(eventsBusy = false, eventsFailed = true)
            }
        }
    }

    private fun showMyExtensions() {
        if (current.value.account == null || current.value.myBusy) return
        if (current.value.offline) {
            current.value = current.value.copy(myError = Code.MY_LOAD_FAILED)
            return
        }
        val owner = directory
        current.value = current.value.copy(myBusy = true, myError = null)
        viewModelScope.launch {
            try {
                val result = owner.ownExtensions()
                if (owner !== directory) return@launch
                current.value = current.value.copy(myExtensions = result, myBusy = false, myError = null)
            } catch (e: Exception) {
                if (owner !== directory) return@launch
                current.value = current.value.copy(myBusy = false,
                    myError = if (e is LoginRequired) Code.MY_SESSION_EXPIRED else Code.MY_LOAD_FAILED)
            }
        }
    }

    // Local writes outlive search edits. Read the latest screen after suspension
    // so a completed star tap cannot restore a previous query or page.
    private fun updateLibrary(change: suspend Directory.() -> Unit) {
        val owner = directory
        viewModelScope.launch {
            try {
                owner.change()
                if (owner !== directory) return@launch
                val library = owner.library()
                if (owner === directory) {
                    val public = owner === publicDirectory
                    if (public && library.bookSavedAt == null && schedule?.enabled == true)
                        schedule.setEnabled(false)
                    current.value = current.value.copy(library = library,
                        dailyRefresh = public && schedule?.enabled == true,
                        sync = settingsStore.sync())
                }
            } catch (_: android.database.SQLException) {
                if (owner !== directory) return@launch
                current.value = current.value.copy(error = UiNotice(Code.STORAGE_SAVED))
            }
        }
    }

    fun handle(action: Action) {
        val screen = current.value
        if (screen.accountBusy) return
        val page = screen.page
        when (action) {
            is Action.Login -> login(action)
            Action.Logout -> logout()
            Action.DownloadBook -> download()
            Action.RefreshBook -> download(screen.library.event.takeIf { it.isNotBlank() })
            is Action.DownloadEvent -> download(action.event, publicEventOnly = true)
            Action.LoadEvents -> loadEvents()
            Action.ShowMyExtensions -> showMyExtensions()
            Action.HideMyExtensions -> current.value = screen.copy(myExtensions = null, myBusy = false, myError = null)
            is Action.SetWifiOnly -> {
                val settings = screen.settings.copy(wifiOnly = action.enabled)
                settingsStore.save(settings)
                val rescheduled = schedule?.let { if (it.enabled) it.setEnabled(true) else true } ?: true
                if (!rescheduled) {
                    settingsStore.save(settings.copy(wifiOnly = false))
                    current.value = screen.copy(notice = UiNotice(Code.SCHEDULE_FAILED))
                } else {
                    current.value = screen.copy(settings = settings)
                }
                if (action.enabled && !screen.unmetered && screen.download != null)
                    cancelDownload(Code.WIFI_REQUIRED)
            }
            is Action.SetNumberAction -> {
                val settings = screen.settings.copy(numberAction = action.action)
                settingsStore.save(settings)
                current.value = screen.copy(settings = settings)
            }
            is Action.SetFavoriteGroups -> {
                val settings = screen.settings.copy(favoriteGroups = action.enabled)
                settingsStore.save(settings)
                current.value = screen.copy(settings = settings)
            }
            is Action.SetLanguage -> {
                if (action.language !in setOf("system", "en", "de", "nl")) return
                val settings = screen.settings.copy(language = action.language)
                settingsStore.save(settings)
                current.value = screen.copy(settings = settings)
            }
            is Action.SetFavoriteGroup -> updateLibrary {
                setFavoriteGroup(action.event, action.entry, action.group)
            }
            is Action.SetDailyRefresh -> {
                if (directory !== publicDirectory || schedule == null ||
                    (action.enabled && screen.library.bookSavedAt == null)) return
                val ok = schedule.setEnabled(action.enabled)
                current.value = screen.copy(dailyRefresh = schedule.enabled,
                    notice = if (ok) null else UiNotice(Code.SCHEDULE_FAILED))
                reloadLocal()
            }
            Action.CancelDownload -> cancelDownload(Code.CANCELED)
            Action.DismissNotice -> current.value = screen.copy(notice = null)
            is Action.OpenSite, is Action.Dial, is Action.Copy, is Action.Sip -> Unit
            is Action.Edit -> {
                work?.cancel()
                failedKey = null
                current.value = screen.copy(query = action.query, page = null, error = null, busy = null, notice = null)
                val term = action.query.trim()
                if (term.isEmpty()) loadLibrary()
                if (term.length >= 3) load(SearchKey(term), debounce = true)
            }
            is Action.ToggleFavorite -> updateLibrary {
                toggleFavorite(action.event, action.entry)
            }
            Action.ClearCache -> {
                work?.cancel()
                failedKey = null
                cancelDownload()
                if (directory === publicDirectory) schedule?.setEnabled(false)
                current.value = screen.copy(query = "", page = null, busy = null, error = null,
                    notice = null, download = null, dailyRefresh = false,
                    myExtensions = null, myBusy = false, myError = null)
                updateLibrary { clear() }
            }
            else -> {
                if (screen.busy != null) return
                when (action) {
                    Action.Submit -> if (screen.query.isNotBlank()) load(SearchKey(screen.query.trim()))
                    Action.Refresh -> page?.let { load(it.key, refresh = true) }
                    Action.Retry -> failedKey?.let { load(it, refresh = it == page?.key) }
                    is Action.Go -> if (page != null && action.page in 1..page.pages)
                        load(page.key.copy(page = action.page))
                    is Action.Sort -> page?.let { load(it.key.copy(order = action.order, page = 1)) }
                    else -> Unit
                }
            }
        }
    }

    private fun load(key: SearchKey, debounce: Boolean = false, refresh: Boolean = false) {
        work?.cancel()
        failedKey = null
        work = viewModelScope.launch {
            if (debounce) delay(500)
            val before = current.value
            val status = when {
                refresh -> UiNotice(Code.REFRESHING)
                before.page == null -> UiNotice(Code.SEARCHING)
                before.page.key.order != key.order -> UiNotice(Code.SORTING)
                else -> UiNotice(Code.LOADING_PAGE, key.page.toString())
            }
            try {
                current.value = before.copy(busy = status, error = null)
                val result = directory.lookup(key, refresh, before.offline)
                ensureActive()
                current.value = current.value.copy(page = result, busy = null, error = null)
                loadLibrary()
            } catch (_: EventChanged) {
                ensureActive()
                failedKey = key.copy(page = 1)
                current.value = current.value.copy(query = key.query, page = null, busy = null,
                    library = Library(), error = UiNotice(Code.EVENT_CHANGED))
                loadLibrary()
            } catch (e: IOException) {
                ensureActive()
                failedKey = key
                val message = when {
                    e is LoginRequired && current.value.account != null -> UiNotice(Code.SESSION_EXPIRED)
                    e is LoginRequired -> UiNotice(Code.LOGIN_REQUIRED)
                    refresh -> UiNotice(Code.REFRESH_FAILED)
                    e is NotSaved -> UiNotice(Code.OFFLINE_PAGE)
                    else -> UiNotice(Code.SEARCH_FAILED, key.page.toString())
                }
                current.value = current.value.copy(busy = null, error = message)
            } catch (_: android.database.SQLException) {
                ensureActive()
                failedKey = key
                current.value = current.value.copy(busy = null, error = UiNotice(Code.STORAGE_PAGES))
            }
        }
    }
}
