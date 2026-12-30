package org.guru3.phonebook

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class OptionsTest {
    private val cache = FakeCache()
    private val store = MemorySettingsStore()
    private val calls = mutableListOf<String>()
    private var fail = false
    private var missing = false
    private var events = listOf("Old", "Dynamic New")
    private val own = listOf(OwnExtension("Camp", Entry("0042", "Desk", "DECT", "Hall"), true))
    private val source = object : PhonebookSource, AccountSource {
        override suspend fun fetch(key: SearchKey) = DemoSource.fetch(key)
        override suspend fun fetchDirectoryPage(number: Int): PhonebookPage {
            calls += "html:$number"
            return PhonebookPage(SearchKey(""), listOf(Entry("0001", "One", "SIP", "")), 1, 1, 10, "Old")
        }
        override suspend fun login(username: String, password: String): PhonebookSource =
            if (password == "ok") object : PhonebookSource, AccountSource {
                override suspend fun fetch(key: SearchKey) = DemoSource.fetch(key)
                override suspend fun login(username: String, password: String): PhonebookSource = this
                override suspend fun ownExtensions() = own
            } else throw IOException()
    }
    private val sync = object : BookSync, EventCatalog {
        override suspend fun events(): List<String> {
            calls += "events"
            return events
        }
        override suspend fun sync(event: String, previous: Book?, report: (DownloadProgress) -> Unit): Book {
            calls += "sync:$event"
            if (missing) throw EventMissing()
            if (fail) throw IOException()
            report(DownloadProgress(1, 1))
            return Book(event, listOf(Entry("0001", "One", "", "Hall")), 50, mapOf("0001" to "e"))
        }
    }
    private var dailyEnabled = false
    private val dailyPreference = object : DailyRefreshPreference {
        override val enabled get() = dailyEnabled
        var enableWrites = 0
        override fun setEnabled(enabled: Boolean) {
            dailyEnabled = enabled
            if (enabled) enableWrites++
        }
    }
    private val directory = Directory(cache, sync, source)
    private val model = PhonebookViewModel(directory, dailyPreference, store)

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun teardown() = Dispatchers.resetMain()

    @Test fun optionsPersistAndDailyRefreshDoesNotScheduleBackgroundWork() = runTest {
        model.handle(Action.SetLanguage("nl"))
        model.handle(Action.SetNumberAction(NumberAction.SIP))
        model.handle(Action.SetFavoriteGroups(true))
        model.handle(Action.SetDefaultSort(SortField.NAME))
        model.handle(Action.SetWifiOnly(true))
        assertEquals("nl", store.load().language)
        assertEquals(NumberAction.SIP, model.state.value.settings.numberAction)
        assertTrue(store.load().favoriteGroups)
        assertEquals(SortField.NAME, store.load().defaultSort)
        assertTrue(store.load().wifiOnly)
        assertEquals(0, dailyPreference.enableWrites)
        cache.saveBook(Book("Old", emptyList(), 1))
        model.loadLibrary()
        advanceUntilIdle()
        model.handle(Action.SetDailyRefresh(true))
        assertEquals(1, dailyPreference.enableWrites)
        assertTrue(model.state.value.dailyRefresh)
        store.settings = store.settings.copy(wifiOnly = false)
        model.handle(Action.SetWifiOnly(true))
        assertEquals(1, dailyPreference.enableWrites)
        model.handle(Action.ClearCache)
        advanceUntilIdle()
        assertFalse(dailyPreference.enabled)
    }

    @Test fun wifiOnlyBlocksManualBookSyncUntilUnmetered() = runTest {
        model.handle(Action.SetWifiOnly(true))
        model.reloadLocal()
        model.handle(Action.DownloadBook)
        advanceUntilIdle()
        assertEquals(Code.WIFI_REQUIRED, model.state.value.notice?.code)
        assertTrue(calls.isEmpty())
        model.setNetwork(true, true)
        model.handle(Action.DownloadBook)
        advanceUntilIdle()
        assertEquals(listOf("html:1", "sync:Old"), calls)
        assertEquals(Code.DOWNLOADED, model.state.value.notice?.code)
        assertEquals(1, model.state.value.library.bookCount)
        assertNotNull(store.sync().lastSuccess)
        model.setNetwork(true, false)
        model.handle(Action.RefreshBook)
        advanceUntilIdle()
        assertEquals(Code.WIFI_REQUIRED, model.state.value.notice?.code)
        model.setNetwork(true, true)
        fail = true
        model.handle(Action.RefreshBook)
        advanceUntilIdle()
        assertEquals(Code.NETWORK, store.sync().lastError)
        assertNotNull(cache.book())
    }

    @Test fun eventsAreDynamicAndSelectingReplacesBook() = runTest {
        model.handle(Action.LoadEvents)
        advanceUntilIdle()
        assertEquals(listOf("Old", "Dynamic New"), model.state.value.events)
        model.handle(Action.DownloadEvent("Dynamic New"))
        advanceUntilIdle()
        assertEquals(listOf("events", "sync:Dynamic New"), calls)
        assertEquals("Dynamic New", model.state.value.library.event)
        assertEquals(1, model.state.value.library.bookCount)
        model.handle(Action.Edit(""))
        advanceUntilIdle()
        assertEquals(0, calls.count { it.startsWith("html") })
        events = emptyList()
        fail = true
        model.handle(Action.DownloadEvent("Another"))
        advanceUntilIdle()
        assertEquals("Dynamic New", cache.book()?.event)
    }

    @Test fun staleEventCacheIsDiscardedWhenEventListNoLongerOffersIt() = runTest {
        val old = Book("Old", listOf(Entry("0001", "Old desk", "DECT", "Hall")), 50)
        cache.saveBook(old)
        model.loadLibrary()
        advanceUntilIdle()
        model.handle(Action.LoadEvents)
        advanceUntilIdle()
        assertEquals(old, cache.book())
        assertEquals("Old", model.state.value.library.event)

        events = listOf("Dynamic New")
        model.handle(Action.LoadEvents)
        advanceUntilIdle()
        assertNull(cache.book())
        assertEquals(Library(), model.state.value.library)
        assertEquals(Code.EVENT_REMOVED, model.state.value.notice?.code)
        assertEquals("Old", model.state.value.notice?.arg)
        assertEquals(listOf("Dynamic New"), model.state.value.events)
    }

    @Test fun staleInactiveEventIsRemovedWithoutDisturbingCurrentEvent() = runTest {
        val old = Book("Old", listOf(Entry("0001", "Old desk", "DECT", "Hall")), 40)
        val current = Book("Current", listOf(Entry("0002", "Current desk", "SIP", "Gate")), 50)
        cache.saveBook(old)
        cache.saveBook(current)
        model.loadLibrary()
        advanceUntilIdle()
        model.handle(Action.ToggleFavorite("Current", current.entries.first()))
        advanceUntilIdle()
        events = listOf("Current")
        model.handle(Action.LoadEvents)
        advanceUntilIdle()
        assertEquals(current, cache.book())
        assertEquals("Current", model.state.value.library.event)
        assertEquals(listOf(current.entries.first()), model.state.value.library.favorites)
        assertEquals(setOf("Current"), model.state.value.cachedEvents)
        assertEquals(Code.EVENT_REMOVED, model.state.value.notice?.code)
        assertEquals("Old", model.state.value.notice?.arg)
    }

    @Test fun missingCurrentEventDuringRefreshClearsCachedData() = runTest {
        val old = Book("Old", listOf(Entry("0001", "Old desk", "DECT", "Hall")), 50)
        cache.saveBook(old)
        model.loadLibrary()
        advanceUntilIdle()
        missing = true
        model.handle(Action.RefreshBook)
        advanceUntilIdle()
        assertNull(cache.book())
        assertEquals("", model.state.value.library.event)
        assertEquals(Code.EVENT_REMOVED, model.state.value.notice?.code)
        assertEquals(Code.EVENT, store.sync().lastError)
    }

    @Test fun switchingBackToCachedEventRestoresBookAndFavoritesWithoutDownload() = runTest {
        val oldBook = Book("Old", listOf(Entry("0007", "Old desk", "DECT", "Hall")), 40)
        cache.saveBook(oldBook)
        model.loadLibrary()
        advanceUntilIdle()
        model.handle(Action.ToggleFavorite("Old", oldBook.entries.first()))
        advanceUntilIdle()
        assertEquals(listOf(oldBook.entries.first()), model.state.value.library.favorites)

        model.handle(Action.DownloadEvent("Dynamic New"))
        advanceUntilIdle()
        assertEquals("Dynamic New", model.state.value.library.event)
        assertEquals(setOf("Old", "Dynamic New"), model.state.value.cachedEvents)

        val callCount = calls.size
        model.handle(Action.SwitchEvent("Old"))
        advanceUntilIdle()
        assertEquals(callCount, calls.size)
        assertEquals("Old", model.state.value.library.event)
        assertEquals(40L, model.state.value.library.bookSavedAt)
        assertEquals(listOf(oldBook.entries.first()), model.state.value.library.favorites)
        assertEquals(oldBook, cache.book())
    }

    @Test fun ownExtensionsAndFavoriteGroups() = runTest {
        model.handle(Action.Login("me", "ok"))
        advanceUntilIdle()
        assertEquals("me", model.state.value.account)
        model.handle(Action.ShowMyExtensions)
        advanceUntilIdle()
        assertEquals(own, model.state.value.myExtensions)
        assertNull(model.state.value.myError)
        model.handle(Action.HideMyExtensions)
        assertNull(model.state.value.myExtensions)
        model.handle(Action.Login("me", "bad"))
        advanceUntilIdle()
        // Existing session remains active when a second login is attempted and fails.
        assertEquals("me", model.state.value.account)
        model.handle(Action.Login("me", "ok"))
        advanceUntilIdle()
        model.handle(Action.Edit("desk"))
        advanceUntilIdle()
        val page = model.state.value.page!!
        val entry = page.entries.first()
        model.handle(Action.ToggleFavorite(page.event, entry))
        model.handle(Action.SetFavoriteGroup(page.event, entry, "  Team  "))
        advanceUntilIdle()
        assertEquals(listOf("Team"), model.state.value.library.favoriteGroups.map { it.name })
        model.handle(Action.SetFavoriteGroup(page.event, entry, ""))
        advanceUntilIdle()
        assertTrue(model.state.value.library.favoriteGroups.isEmpty())
        model.handle(Action.Logout)
        advanceUntilIdle()
        assertNull(model.state.value.myExtensions)
        assertNull(model.state.value.account)
        assertEquals("Example Camp", model.state.value.library.event)
        assertEquals(listOf(entry), model.state.value.library.favorites)
    }
}
