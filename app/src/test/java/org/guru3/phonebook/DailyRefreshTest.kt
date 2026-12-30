package org.guru3.phonebook

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class DailyRefreshTest {
    private val cache = DailyCache()
    private val day = 86_400_000L
    private val book = Book("Camp", listOf(Entry("0012", "Reception", "", "Hall")), day)
    private val source = object : PhonebookSource {
        override suspend fun fetch(key: SearchKey): PhonebookPage = error("Unexpected search")
        override suspend fun fetchDirectoryPage(number: Int): PhonebookPage {
            check(number == 1)
            return PhonebookPage(SearchKey(""), book.entries, 1, 1, day, book.event)
        }
    }

    @Test fun noInitialOrDuplicateScheduledDownloads() = runTest {
        var calls = 0
        val directory = Directory(cache, BookSync { event, previous, _ ->
            assertEquals(book.event, event)
            assertEquals(if (calls == 0) null else book, previous)
            calls++
            book.copy(savedAt = day * calls)
        }, source)
        assertFalse(directory.refreshIfDue(day))
        directory.download {}
        assertFalse(directory.refreshIfDue(day + 100))
        assertTrue(directory.refreshIfDue(2 * day))
        assertFalse(directory.refreshIfDue(2 * day + 1))
        assertEquals(2, calls)
        assertEquals(2 * day, cache.book()?.savedAt)
        assertFalse(Directory(cache, source).refreshIfDue(4 * day))
    }

    @Test fun manualAndScheduledWorkCannotOverlapOrUndoClear() = runTest {
        cache.saveBook(book)
        val directory = Directory(cache, BookSync { _, _, _ ->
            delay(1000)
            book.copy(savedAt = 2 * day)
        }, source)
        val active = launch {
            try {
                directory.refreshIfDue(2 * day)
                fail("A cleared book must not return")
            } catch (_: EventChanged) { }
        }
        runCurrent()
        try {
            directory.download {}
            fail("Two downloads started")
        } catch (_: SyncRunning) { }
        directory.clear()
        active.join()
        assertNull(cache.book())
    }

    @Test fun explicitEventUsesCardDavWithoutHtmlAndPreviousOnlyForSameEvent() = runTest {
        val first = Book("Camp A", listOf(Entry("0012", "Reception", "DECT", "Hall")), day)
        val second = Book("Camp B", listOf(Entry("0099", "Info", "SIP", "Gate")), 2 * day)
        cache.saveBook(first)
        var html = 0
        val noHtml = object : PhonebookSource {
            override suspend fun fetch(key: SearchKey): PhonebookPage = error("Unexpected search")
            override suspend fun fetchDirectoryPage(number: Int): PhonebookPage {
                html++
                error("HTML discovery must not run")
            }
        }
        val seen = mutableListOf<Pair<String, Book?>>()
        val directory = Directory(cache, BookSync { event, previous, report ->
            seen += event to previous
            report(DownloadProgress(0, 1))
            when (event) {
                "Camp A" -> first.copy(savedAt = 3 * day)
                "Camp B" -> second
                else -> throw InconsistentBook()
            }
        }, noHtml)

        val same = directory.downloadEvent("Camp A") {}
        assertEquals(3 * day, same.savedAt)
        assertEquals(listOf<Pair<String, Book?>>("Camp A" to first), seen)
        assertEquals(0, html)
        assertEquals(same, cache.book())

        val changed = directory.downloadEvent("Camp B") {}
        assertEquals(listOf<Pair<String, Book?>>("Camp A" to first, "Camp B" to null), seen)
        assertEquals(0, html)
        assertEquals(second, changed)
        assertEquals("Camp B", cache.library().event)
        assertEquals(second, cache.book())
    }

    @Test fun explicitEventValidatesAndRespectsClearGeneration() = runTest {
        val noSync = Directory(cache, source)
        try {
            noSync.downloadEvent("Camp") {}
            fail("A directory without CardDAV sync must not download an event")
        } catch (_: IOException) { }

        val directory = Directory(cache, BookSync { _, _, _ ->
            delay(1000)
            book.copy(savedAt = 2 * day)
        }, source)
        try {
            directory.downloadEvent("  ") {}
            fail("Blank event must fail")
        } catch (_: IOException) { }

        cache.saveBook(book)
        val active = launch {
            try {
                directory.downloadEvent(book.event) {}
                fail("A cleared event must not return")
            } catch (_: EventChanged) { }
        }
        runCurrent()
        try {
            directory.download {}
            fail("Concurrent downloads started")
        } catch (_: SyncRunning) { }
        directory.clear()
        active.join()
        assertNull(cache.book())
    }

    @Test fun eventsAndOwnExtensionsDelegateOrFail() = runTest {
        val entry = Entry("0012", "Reception", "DECT", "Hall")
        val account = object : PhonebookSource, AccountSource {
            override suspend fun fetch(key: SearchKey): PhonebookPage = error("Unexpected search")
            override suspend fun login(username: String, password: String): PhonebookSource = this
            override suspend fun ownExtensions() = listOf(OwnExtension("Camp", entry, true))
        }
        val catalog = object : BookSync, EventCatalog {
            override suspend fun sync(
                event: String, previous: Book?, report: (DownloadProgress) -> Unit
            ): Book = error("Unexpected sync")
            override suspend fun events() = listOf("Camp", "Other")
        }
        val directory = Directory(cache, catalog, account)
        assertEquals(listOf("Camp", "Other"), directory.events())
        val session = directory.login("tester", "example")
        assertEquals(listOf(OwnExtension("Camp", entry, true)), session.ownExtensions())
        session.logout(online = true)

        val plainSource = object : PhonebookSource {
            override suspend fun fetch(key: SearchKey): PhonebookPage = error("Unexpected search")
        }
        val plainDirectory = Directory(cache, plainSource)
        try {
            plainDirectory.events()
            fail("Events require a catalog sync")
        } catch (_: IOException) { }
        try {
            plainDirectory.login("tester", "example")
            fail("Account session requires an account source")
        } catch (_: IOException) { }
    }

    @Test fun favoriteGroupDelegatesWithLock() = runTest {
        cache.saveBook(book)
        val directory = Directory(cache, source)
        val entry = Entry("0012", "Reception", "DECT", "Hall")
        directory.setFavoriteGroup(book.event, entry, "Crew")
        assertEquals(listOf(Triple(book.event, "0012", "Crew")), cache.groupCalls)
    }

    @Test fun dailyRefreshIsOptInAndClearDisablesIt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val settings = FakeDailyPreference()
            val model = PhonebookViewModel(Directory(cache, source), settings)
            model.handle(Action.SetDailyRefresh(true))
            assertFalse(settings.enabled)
            cache.saveBook(book)
            model.loadLibrary()
            advanceUntilIdle()
            assertFalse(settings.enabled)
            model.handle(Action.SetDailyRefresh(true))
            assertTrue(model.state.value.dailyRefresh)
            model.handle(Action.ClearCache)
            advanceUntilIdle()
            assertFalse(settings.enabled)
            assertFalse(model.state.value.dailyRefresh)
        } finally {
            Dispatchers.resetMain()
        }
    }
    @Test fun foregroundDailyRefreshRunsOnlyAfterDueWhileOpen() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var calls = 0
            val directory = Directory(cache, BookSync { _, _, report ->
                calls++
                report(DownloadProgress(1, 1))
                book.copy(savedAt = testScheduler.currentTime)
            }, source)
            cache.saveBook(book.copy(savedAt = 0))
            val model = PhonebookViewModel(directory, FakeDailyPreference(true),
                MemorySettingsStore()) { testScheduler.currentTime }
            model.reloadLocal()
            runCurrent()
            assertEquals(0, calls)

            // Nothing runs while the app is in the background.
            model.onBackground()
            advanceTimeBy(2 * day)
            runCurrent()
            assertEquals(0, calls)

            // Entering the foreground refreshes a stale book, then waits a day.
            model.onForeground()
            runCurrent()
            assertEquals(1, calls)
            assertEquals(2 * day, cache.book()?.savedAt)
            advanceTimeBy(day - 1)
            runCurrent()
            assertEquals(1, calls)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(2, calls)
            assertEquals(3 * day, cache.book()?.savedAt)

            // Leaving the foreground cancels the timer; returning refreshes if due.
            model.onBackground()
            advanceTimeBy(2 * day)
            runCurrent()
            assertEquals(2, calls)
            model.onForeground()
            runCurrent()
            assertEquals(3, calls)
            model.onBackground()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun backgroundStopsActiveDailyRefresh() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var started = false
            var cancelled = false
            val directory = Directory(cache, BookSync { _, _, _ ->
                started = true
                try {
                    delay(1000)
                    book.copy(savedAt = testScheduler.currentTime)
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            }, source)
            cache.saveBook(book.copy(savedAt = 0))
            val store = MemorySettingsStore()
            val model = PhonebookViewModel(directory, FakeDailyPreference(true), store) {
                testScheduler.currentTime
            }
            model.reloadLocal()
            runCurrent()
            model.onForeground()
            advanceTimeBy(day)
            runCurrent()
            assertTrue(started)
            assertNotNull(model.state.value.download)

            model.onBackground()
            runCurrent()
            assertTrue(cancelled)
            assertNull(model.state.value.download)
            assertNull(store.sync().lastAttempt)
            assertNull(store.sync().lastSuccess)
            assertEquals(0L, cache.book()?.savedAt)
            advanceTimeBy(2 * day)
            runCurrent()
            assertNull(store.sync().lastAttempt)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun missingEventDuringAutomaticRefreshClearsCacheAndDisablesDaily() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val prefs = FakeDailyPreference(true)
            val directory = Directory(cache, BookSync { _, _, _ -> throw EventMissing() }, source)
            cache.saveBook(book.copy(savedAt = 0))
            val store = MemorySettingsStore()
            val model = PhonebookViewModel(directory, prefs, store) { testScheduler.currentTime }
            model.reloadLocal()
            runCurrent()
            model.onForeground()
            advanceTimeBy(day)
            runCurrent()
            assertNull(cache.book())
            assertFalse(prefs.enabled)
            assertFalse(model.state.value.dailyRefresh)
            assertTrue(model.state.value.library.event.isEmpty())
            assertEquals(Code.EVENT_REMOVED, model.state.value.notice?.code)
            assertEquals(Code.EVENT, store.sync().lastError)
            model.onBackground()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun foregroundDailyRefreshThrottlesFailuresAndHonorsNetwork() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var calls = 0
            var fail = true
            val directory = Directory(cache, BookSync { _, _, _ ->
                calls++
                if (fail) throw IOException()
                book.copy(savedAt = testScheduler.currentTime)
            }, source)
            cache.saveBook(book.copy(savedAt = 0))
            val store = MemorySettingsStore(AppSettings(wifiOnly = true))
            val model = PhonebookViewModel(directory, FakeDailyPreference(true), store) {
                testScheduler.currentTime
            }
            model.reloadLocal()
            runCurrent()
            model.setNetwork(true, false)
            model.onForeground()
            advanceTimeBy(day)
            runCurrent()
            assertEquals(0, calls)

            model.setNetwork(true, true)
            runCurrent()
            assertEquals(1, calls)
            assertEquals(Code.NETWORK, store.sync().lastError)
            assertEquals(day, store.sync().lastAttempt)

            // A failed attempt waits a day instead of retrying repeatedly.
            advanceTimeBy(day - 1)
            runCurrent()
            assertEquals(1, calls)
            fail = false
            advanceTimeBy(1)
            runCurrent()
            assertEquals(2, calls)
            assertNull(store.sync().lastError)
            assertEquals(2 * day, store.sync().lastSuccess)

            // Offline time is not refreshed until a foreground network returns.
            model.setNetwork(true, true)
            model.setNetwork(false, false)
            advanceTimeBy(2 * day)
            runCurrent()
            assertEquals(2, calls)
            model.setNetwork(true, true)
            runCurrent()
            assertEquals(3, calls)
            model.onBackground()
        } finally {
            Dispatchers.resetMain()
        }
    }
}

private class FakeDailyPreference(enabled: Boolean = false) : DailyRefreshPreference {
    private var value = enabled
    override val enabled get() = value
    override fun setEnabled(enabled: Boolean) {
        value = enabled
    }
}

private class DailyCache : PageCache {
    private var snapshot: Book? = null
    private val pages = mutableMapOf<SearchKey, PhonebookPage>()
    private val favorites = linkedMapOf<String, Entry>()
    private var event = ""
    val groupCalls = mutableListOf<Triple<String, String, String>>()

    override suspend fun book() = snapshot

    override suspend fun saveBook(book: Book) {
        if (event.isNotEmpty() && event != book.event) {
            pages.clear()
            favorites.clear()
        }
        event = book.event
        snapshot = book
    }

    override suspend fun setFavoriteGroup(event: String, extension: String, group: String) {
        groupCalls += Triple(event, extension, group)
    }

    override suspend fun moveFavorite(event: String, extension: String, targetExtension: String) {
        if (event != this.event) return
        val keys = favorites.keys.toMutableList()
        val from = keys.indexOf(extension)
        val to = keys.indexOf(targetExtension)
        if (from < 0 || to < 0 || from == to) return
        val movedKey = keys.removeAt(from)
        keys.add(to, movedKey)
        val reordered = keys.associateWith { favorites.getValue(it) }
        favorites.clear()
        favorites.putAll(reordered)
    }

    override suspend fun cachedEvents(): Set<String> =
        if (snapshot != null || pages.isNotEmpty() || favorites.isNotEmpty()) setOf(event) else emptySet()

    override suspend fun activateEvent(event: String): Boolean {
        if (event !in cachedEvents()) return false
        this.event = event
        return true
    }

    override suspend fun discardEvent(event: String): Boolean {
        if (event != this.event || event.isEmpty()) return false
        pages.clear()
        snapshot = null
        favorites.clear()
        this.event = ""
        return true
    }

    override suspend fun library() = Library(
        event,
        snapshot?.entries ?: pages.values.flatMap { it.entries }.distinctBy { it.extension },
        favorites.values.toList(),
        snapshot?.savedAt,
        snapshot?.entries?.size ?: 0
    )

    override suspend fun toggleFavorite(event: String, entry: Entry) {
        if (event == this.event && favorites.remove(entry.extension) == null)
            favorites[entry.extension] = entry
    }

    override suspend fun read(key: SearchKey) = pages[key]

    override suspend fun clear() {
        pages.clear()
        snapshot = null
    }

    override suspend fun save(page: PhonebookPage): Boolean {
        val changed = event.isNotEmpty() && event != page.event
        if (changed) {
            pages.clear()
            favorites.clear()
        }
        event = page.event
        pages[page.key] = page
        return changed
    }
}
