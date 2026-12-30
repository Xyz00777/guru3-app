package org.guru3.phonebook

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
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
    val favoriteGroups: List<FavoriteGroup> = emptyList(),
    val favoritesCustomOrder: Boolean = false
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
    val eventsFailed: Boolean = false, val cachedEvents: Set<String> = emptySet(),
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
    data class SwitchEvent(val event: String) : Action
    data object LoadEvents : Action
    data object ShowMyExtensions : Action
    data object HideMyExtensions : Action
    data class SetWifiOnly(val enabled: Boolean) : Action
    data class SetNumberAction(val action: NumberAction) : Action
    data class SetFavoriteGroups(val enabled: Boolean) : Action
    data class SetLanguage(val language: String) : Action
    data class SetFavoriteGroup(val event: String, val entry: Entry, val group: String) : Action
    data class MoveFavorite(val event: String, val extension: String, val targetExtension: String) : Action
    data class SetDefaultSort(val sort: SortField) : Action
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
    private val directory: Directory,
    private val dailyPreference: DailyRefreshPreference? = null,
    private val settingsStore: SettingsStore = MemorySettingsStore(),
    private val clock: () -> Long = System::currentTimeMillis
) : ViewModel() {
    private var accountSession: AccountSession? = null
    private var downloadJob: Job? = null
    private var dailyCheckJob: Job? = null
    private var dailyRefreshing = false
    private var foreground = false
    private var myJob: Job? = null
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
        checkDailyRefresh()
    }

    fun loadLibrary() = updateLibrary {}

    fun reloadLocal() {
        val settings = settingsStore.load()
        current.value = current.value.copy(settings = settings, sync = settingsStore.sync(),
            dailyRefresh = dailyPreference?.enabled == true)
        loadLibrary()
    }

    fun onForeground() {
        foreground = true
        checkDailyRefresh()
    }

    fun onBackground() {
        foreground = false
        dailyCheckJob?.cancel()
        dailyCheckJob = null
        if (dailyRefreshing) {
            dailyRefreshing = false
            downloadJob?.cancel()
            downloadJob = null
            current.value = current.value.copy(download = null)
        }
    }

    override fun onCleared() {
        dailyCheckJob?.cancel()
        downloadJob?.cancel()
        dailyRefreshing = false
        myJob?.cancel()
        accountSession?.discard()
        accountSession = null
    }

    private fun cancelDownload(code: String? = null) {
        dailyRefreshing = false
        downloadJob?.cancel()
        downloadJob = null
        current.value = current.value.copy(download = null,
            notice = code?.let { UiNotice(it) })
    }

    private fun download(forcedEvent: String? = null) {
        val screen = current.value
        if (screen.download != null || screen.offline) return
        if (screen.settings.wifiOnly && !screen.unmetered) {
            current.value = screen.copy(notice = UiNotice(Code.WIFI_REQUIRED))
            return
        }
        dailyCheckJob?.cancel()
        dailyCheckJob = null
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
                settingsStore.recordSync(now, null)
                current.value = current.value.copy(sync = settingsStore.sync())
                loadLibrary()
                UiNotice(Code.DOWNLOADED, book.entries.size.toString(), book.event)
            } catch (e: Exception) {
                ensureActive()
                when (e) {
                    is SyncRunning -> error = null
                    is LoginRequired -> error = Code.AUTH
                    is EventMissing -> {
                        error = Code.EVENT
                        val library = directory.library()
                        if (library.bookSavedAt == null && dailyPreference?.enabled == true)
                            dailyPreference.setEnabled(false)
                        current.value = current.value.copy(library = library,
                            dailyRefresh = dailyPreference?.enabled == true,
                            sync = settingsStore.sync())
                    }
                    is InconsistentBook, is EventChanged -> error = Code.EVENT
                    is IOException -> error = Code.NETWORK
                    is android.database.SQLException -> error = Code.STORAGE
                    else -> throw e
                }
                if (error != null) {
                    settingsStore.recordSync(now, error)
                    current.value = current.value.copy(sync = settingsStore.sync())
                }
                when (e) {
                    is SyncRunning -> UiNotice(Code.ALREADY_SYNCING)
                    is LoginRequired -> UiNotice(Code.LOGIN_FOR_DOWNLOAD)
                    is EventMissing ->
                        if (screen.library.event.isNotBlank() &&
                            current.value.library.event != screen.library.event)
                            UiNotice(Code.EVENT_REMOVED, screen.library.event)
                        else UiNotice(Code.DOWNLOAD_CHANGED)
                    is InconsistentBook, is EventChanged -> UiNotice(Code.DOWNLOAD_CHANGED)
                    is android.database.SQLException -> UiNotice(Code.DOWNLOAD_STORAGE)
                    else -> UiNotice(Code.DOWNLOAD_FAILED)
                }
            }
            ensureActive()
            current.value = current.value.copy(download = null, notice = message)
            downloadJob = null
            checkDailyRefresh()
        }
    }

    private fun login(action: Action.Login) {
        if (current.value.offline || action.username.isBlank() || action.password.isEmpty()) return
        current.value = current.value.copy(accountBusy = true, busy = null)
        viewModelScope.launch {
            val user = action.username.trim()
            try {
                val session = directory.login(user, action.password)
                myJob?.cancel()
                myJob = null
                val previous = accountSession
                accountSession = session
                previous?.discard()
                current.value = current.value.copy(accountBusy = false, account = user,
                    myExtensions = null, myBusy = false, myError = null,
                    notice = UiNotice(Code.SIGNED_IN, user))
            } catch (_: IOException) {
                current.value = current.value.copy(accountBusy = false, notice = UiNotice(Code.LOGIN_FAILED))
            }
        }
    }

    private fun logout() {
        val session = accountSession ?: return
        myJob?.cancel()
        myJob = null
        current.value = current.value.copy(accountBusy = true, myExtensions = null, myBusy = false,
            myError = null)
        viewModelScope.launch {
            val online = !current.value.offline
            val remote = try {
                withTimeoutOrNull(6000) { session.logout(online); online } == true
            } catch (_: IOException) { false }
            if (accountSession === session) accountSession = null
            current.value = current.value.copy(account = null, accountBusy = false,
                notice = UiNotice(if (remote) Code.SIGNED_OUT else Code.SIGNED_OUT_LOCAL))
        }
    }

    private fun loadEvents() {
        if (current.value.eventsBusy || current.value.offline) return
        current.value = current.value.copy(eventsBusy = true, eventsFailed = false)
        viewModelScope.launch {
            try {
                val list = directory.events()
                val available = list.toSet()
                val screen = current.value
                val active = directory.library().event
                val candidates = (directory.cachedEvents() +
                    listOfNotNull(active.takeIf { it.isNotBlank() })).toSet()
                val removed = candidates.filter { it !in available }
                    .filter { directory.discardEvent(it) }
                val activeRemoved = active.isNotBlank() && active in removed
                val library = directory.library()
                if (activeRemoved) {
                    work?.cancel()
                    failedKey = null
                    if (dailyPreference?.enabled == true && library.bookSavedAt == null)
                        dailyPreference.setEnabled(false)
                    current.value = screen.copy(
                        query = "", page = null, busy = null, error = null,
                        library = library, sync = settingsStore.sync(),
                        dailyRefresh = dailyPreference?.enabled == true && library.bookSavedAt != null,
                        events = list, cachedEvents = directory.cachedEvents(),
                        eventsBusy = false, eventsFailed = false,
                        notice = UiNotice(Code.EVENT_REMOVED, active))
                    checkDailyRefresh()
                } else {
                    current.value = screen.copy(
                        library = library, sync = settingsStore.sync(),
                        dailyRefresh = dailyPreference?.enabled == true && library.bookSavedAt != null,
                        events = list, cachedEvents = directory.cachedEvents(),
                        eventsBusy = false, eventsFailed = false,
                        notice = removed.firstOrNull()?.let { UiNotice(Code.EVENT_REMOVED, it) } ?: screen.notice)
                }
            } catch (_: IOException) {
                current.value = current.value.copy(eventsBusy = false, eventsFailed = true)
            } catch (_: android.database.SQLException) {
                current.value = current.value.copy(eventsBusy = false, eventsFailed = true)
            }
        }
    }

    private fun switchEvent(event: String) {
        val screen = current.value
        if (event.isBlank() || event == screen.library.event || screen.download != null) return
        viewModelScope.launch {
            work?.cancel()
            failedKey = null
            if (directory.activateEvent(event)) {
                val library = directory.library()
                current.value = current.value.copy(
                    query = "", page = null, busy = null, error = null, notice = null,
                    library = library, sync = settingsStore.sync(),
                    dailyRefresh = dailyPreference?.enabled == true && library.bookSavedAt != null,
                    cachedEvents = directory.cachedEvents())
                checkDailyRefresh()
            }
        }
    }

    private fun showMyExtensions() {
        if (current.value.account == null || current.value.myBusy) return
        if (current.value.offline) {
            current.value = current.value.copy(myError = Code.MY_LOAD_FAILED)
            return
        }
        val session = accountSession
        if (session == null) {
            current.value = current.value.copy(myError = Code.MY_SESSION_EXPIRED)
            return
        }
        val user = current.value.account
        current.value = current.value.copy(myBusy = true, myError = null)
        myJob?.cancel()
        myJob = viewModelScope.launch {
            try {
                val result = session.ownExtensions()
                if (current.value.account != user) return@launch
                current.value = current.value.copy(myExtensions = result, myBusy = false, myError = null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (current.value.account != user) return@launch
                current.value = current.value.copy(myBusy = false,
                    myError = if (e is LoginRequired) Code.MY_SESSION_EXPIRED else Code.MY_LOAD_FAILED)
            }
        }
    }

    // Local writes outlive search edits. Read the latest screen after suspension
    // so a completed star tap cannot restore a previous query or page.
    private fun updateLibrary(change: suspend Directory.() -> Unit) {
        viewModelScope.launch {
            try {
                directory.change()
                val library = directory.library()
                if (library.bookSavedAt == null && dailyPreference?.enabled == true)
                    dailyPreference.setEnabled(false)
                current.value = current.value.copy(library = library,
                    cachedEvents = directory.cachedEvents(),
                    dailyRefresh = dailyPreference?.enabled == true && library.bookSavedAt != null,
                    sync = settingsStore.sync())
                checkDailyRefresh()
            } catch (_: android.database.SQLException) {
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
            is Action.DownloadEvent -> download(action.event)
            is Action.SwitchEvent -> switchEvent(action.event)
            Action.LoadEvents -> loadEvents()
            Action.ShowMyExtensions -> showMyExtensions()
            Action.HideMyExtensions -> {
                myJob?.cancel()
                myJob = null
                current.value = screen.copy(myExtensions = null, myBusy = false, myError = null)
            }
            is Action.SetWifiOnly -> {
                val settings = screen.settings.copy(wifiOnly = action.enabled)
                settingsStore.save(settings)
                current.value = screen.copy(settings = settings)
                if (action.enabled && !screen.unmetered && screen.download != null)
                    cancelDownload(Code.WIFI_REQUIRED)
                checkDailyRefresh()
            }
            is Action.SetNumberAction -> {
                val settings = screen.settings.copy(numberAction = action.action)
                settingsStore.save(settings)
                current.value = screen.copy(settings = settings)
            }
            is Action.SetDefaultSort -> {
                val settings = screen.settings.copy(defaultSort = action.sort)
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
            is Action.MoveFavorite -> updateLibrary {
                moveFavorite(action.event, action.extension, action.targetExtension)
            }
            is Action.SetDailyRefresh -> {
                if (dailyPreference == null || (action.enabled && screen.library.bookSavedAt == null)) return
                dailyPreference.setEnabled(action.enabled)
                if (!action.enabled) {
                    dailyCheckJob?.cancel()
                    dailyCheckJob = null
                    if (dailyRefreshing) cancelDownload()
                }
                current.value = current.value.copy(dailyRefresh = dailyPreference.enabled)
                checkDailyRefresh()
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
                if (term.length >= 3) load(SearchKey(term, defaultOrder(screen.settings)), debounce = true)
            }
            is Action.ToggleFavorite -> updateLibrary {
                toggleFavorite(action.event, action.entry)
            }
            Action.ClearCache -> {
                work?.cancel()
                failedKey = null
                cancelDownload()
                dailyCheckJob?.cancel()
                dailyCheckJob = null
                dailyPreference?.setEnabled(false)
                current.value = screen.copy(query = "", page = null, busy = null, error = null,
                    notice = null, download = null, dailyRefresh = false,
                    myExtensions = null, myBusy = false, myError = null)
                updateLibrary { clear() }
            }
            else -> {
                if (screen.busy != null) return
                when (action) {
                    Action.Submit -> if (screen.query.isNotBlank())
                        load(SearchKey(screen.query.trim(), defaultOrder(screen.settings)))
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

    private fun checkDailyRefresh() {
        dailyCheckJob?.cancel()
        dailyCheckJob = null
        val screen = current.value
        val bookSavedAt = screen.library.bookSavedAt ?: return
        if (!foreground || !screen.dailyRefresh) return
        if (downloadJob?.isActive == true || screen.download != null) return
        if (screen.offline || (screen.settings.wifiOnly && !screen.unmetered)) return
        val now = clock()
        val dueAt = maxOf(bookSavedAt, screen.sync.lastAttempt ?: 0L) + DAILY_REFRESH_INTERVAL_MS
        if (now < dueAt) {
            dailyCheckJob = viewModelScope.launch {
                delay(dueAt - now)
                dailyCheckJob = null
                checkDailyRefresh()
            }
            return
        }
        startDailyRefresh(now)
    }

    private fun startDailyRefresh(now: Long) {
        if (downloadJob?.isActive == true) return
        val screen = current.value
        dailyRefreshing = true
        current.value = screen.copy(download = DownloadProgress())
        downloadJob = viewModelScope.launch {
            var finished = false
            var removedEvent: String? = null
            try {
                val refreshed = directory.refreshIfDue(now, screen.sync.lastAttempt) { progress ->
                    current.value = current.value.copy(download = progress)
                }
                if (refreshed) {
                    settingsStore.recordSync(now, null)
                    finished = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val code = when (e) {
                    is InconsistentBook -> Code.LAYOUT
                    is LoginRequired -> Code.AUTH
                    is EventMissing -> {
                        removedEvent = screen.library.event.takeIf { it.isNotBlank() }
                        Code.EVENT
                    }
                    is EventChanged -> Code.EVENT
                    is IOException -> Code.NETWORK
                    is android.database.SQLException -> Code.STORAGE
                    else -> throw e
                }
                settingsStore.recordSync(now, code)
                finished = true
            } finally {
                if (dailyRefreshing) {
                    dailyRefreshing = false
                    downloadJob = null
                    val library = try { directory.library() } catch (_: Exception) { current.value.library }
                    if (library.bookSavedAt == null && dailyPreference?.enabled == true)
                        dailyPreference.setEnabled(false)
                    current.value = current.value.copy(
                        download = null, library = library, sync = settingsStore.sync(),
                        dailyRefresh = dailyPreference?.enabled == true,
                        notice = if (removedEvent != null && library.event.isBlank())
                            UiNotice(Code.EVENT_REMOVED, removedEvent) else current.value.notice)
                }
            }
            if (finished && foreground) checkDailyRefresh()
        }
    }

    private fun defaultOrder(settings: AppSettings): String =
        if (settings.defaultSort == SortField.NAME) "name" else "extension"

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
