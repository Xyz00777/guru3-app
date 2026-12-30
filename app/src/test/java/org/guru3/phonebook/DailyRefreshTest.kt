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

    @Test fun favoriteGroupDelegatesWithLockAndBackgroundChangeEmits() = runTest {
        cache.saveBook(book)
        val directory = Directory(cache, source)
        val entry = Entry("0012", "Reception", "DECT", "Hall")
        directory.setFavoriteGroup(book.event, entry, "Crew")
        assertEquals(listOf(Triple(book.event, "0012", "Crew")), cache.groupCalls)

        val updates = mutableListOf<Unit>()
        val collecting = launch { directory.backgroundUpdates.collect { updates += it } }
        runCurrent()
        directory.notifyBackgroundChange()
        runCurrent()
        assertEquals(1, updates.size)
        collecting.cancel()
        collecting.join()
    }

    @Test fun dailyRefreshIsOptInAndClearDisablesIt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val settings = object : RefreshSchedule {
                override var enabled = false
                override fun setEnabled(enabled: Boolean): Boolean {
                    this.enabled = enabled
                    return true
                }
            }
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
}

private class DailyCache : PageCache {
    private var snapshot: Book? = null
    private val pages = mutableMapOf<SearchKey, PhonebookPage>()
    private val favorites = mutableMapOf<String, Entry>()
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
