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
class PhonebookTest {
    private val requests = mutableListOf<SearchKey>()
    private var fail = false
    private val cache = FakeCache()
    private val model = PhonebookViewModel(Directory(cache) { key ->
        requests.add(key)
        if (fail) throw IOException()
        DemoSource.fetch(key)
    })

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun teardown() = Dispatchers.resetMain()

    @Test fun exactPagesAndRefresh() = runTest {
        model.handle(Action.Edit(" desk "))
        advanceTimeBy(499)
        assertTrue(requests.isEmpty())
        model.handle(Action.Submit)
        runCurrent()
        model.handle(Action.Submit)
        advanceUntilIdle()
        assertEquals(3, model.state.value.page?.pages)
        listOf(Action.Submit, Action.Go(2), Action.Go(1), Action.Refresh).forEach {
            model.handle(it)
            advanceUntilIdle()
        }
        assertEquals(listOf(1, 2, 1), requests.map { it.page })
        val saved = model.state.value.page
        fail = true
        model.handle(Action.Refresh)
        advanceUntilIdle()
        assertSame(saved, model.state.value.page)
        assertNotNull(model.state.value.error)
        model.handle(Action.Go(2))
        advanceUntilIdle()
        assertEquals(2, model.state.value.page?.key?.page)
        assertEquals(4, requests.size)
    }

    @Test fun shortSearchAndClear() = runTest {
        model.handle(Action.Edit("desk"))
        model.handle(Action.Edit("42"))
        advanceUntilIdle()
        assertTrue(requests.isEmpty())
        model.handle(Action.Submit)
        advanceUntilIdle()
        assertEquals("0042", model.state.value.page?.entries?.first()?.extension)
        model.handle(Action.ClearCache)
        advanceUntilIdle()
        assertNull(model.state.value.page)
        assertTrue(model.state.value.library.entries.isEmpty())
        model.handle(Action.Edit("42"))
        model.handle(Action.Submit)
        advanceUntilIdle()
        assertEquals(2, requests.size)
    }

    @Test fun emptyResultsAndSorting() = runTest {
        repeat(2) {
            model.handle(Action.Edit("absent"))
            advanceUntilIdle()
            assertEquals(0, model.state.value.page?.total)
        }
        assertEquals(1, requests.size)
        model.handle(Action.Edit("desk"))
        advanceUntilIdle()
        model.handle(Action.Sort("-extension"))
        advanceUntilIdle()
        assertEquals("1045", model.state.value.page?.entries?.first()?.extension)
        assertEquals(3, requests.size)
    }

    @Test fun offlineHitsAndMisses() = runTest {
        model.handle(Action.Edit("desk"))
        advanceUntilIdle()
        model.setNetwork(false, false)
        model.handle(Action.Edit("desk"))
        advanceUntilIdle()
        assertEquals(46, model.state.value.page?.total)
        model.handle(Action.Go(2))
        advanceUntilIdle()
        assertEquals(Code.OFFLINE_PAGE, model.state.value.error?.code)
        assertEquals(1, model.state.value.page?.key?.page)
        model.setNetwork(true, false)
        advanceUntilIdle()
        assertEquals(1, requests.size)
        model.handle(Action.Retry)
        advanceUntilIdle()
        assertEquals(2, model.state.value.page?.key?.page)
    }

    @Test fun eventChangeResetsNavigation() = runTest {
        val vm = PhonebookViewModel(Directory(cache) {
            DemoSource.fetch(it).copy(event = if (it.page == 1) "First" else "Second")
        })
        vm.handle(Action.Edit("desk"))
        advanceUntilIdle()
        vm.handle(Action.Go(2))
        advanceUntilIdle()
        assertNull(vm.state.value.page)
        assertNull(cache.read(SearchKey("desk")))
        assertEquals(Code.EVENT_CHANGED, vm.state.value.error?.code)
    }

    @Test fun homeAndFavoritesNeedNoExtraRequests() = runTest {
        model.loadLibrary()
        advanceUntilIdle()
        assertTrue(requests.isEmpty())
        model.handle(Action.Edit("desk"))
        advanceUntilIdle()
        val page = model.state.value.page!!
        val star = Action.ToggleFavorite(page.event, page.entries.first())
        model.handle(star)
        model.handle(Action.Edit(""))
        advanceUntilIdle()
        assertEquals(page.entries, model.state.value.library.entries)
        assertEquals(listOf(star.entry), model.state.value.library.favorites)
        model.handle(Action.ClearCache)
        advanceUntilIdle()
        assertTrue(model.state.value.library.entries.isEmpty())
        assertEquals(listOf(star.entry), model.state.value.library.favorites)
        model.handle(star)
        advanceUntilIdle()
        assertTrue(model.state.value.library.favorites.isEmpty())
        assertEquals(1, requests.size)
    }

    @Test fun rapidEditsDuringRefreshKeepOnlyFinalQueryAndStar() = runTest {
        model.handle(Action.Edit("desk"))
        advanceUntilIdle()
        val page = model.state.value.page!!
        model.handle(Action.Refresh)
        advanceTimeBy(100)
        model.handle(Action.Refresh)
        model.handle(Action.ToggleFavorite(page.event, page.entries.first()))
        for (text in listOf("C", "Ca", "Caf", "Café")) {
            model.handle(Action.Edit(text))
            advanceTimeBy(100)
        }
        advanceUntilIdle()
        assertEquals(listOf("desk", "desk", "Café"), requests.map { it.query })
        assertEquals("Café", model.state.value.page?.key?.query)
        assertEquals(listOf(page.entries.first()), model.state.value.library.favorites)
    }

    @Test fun defaultSortControlsInitialSearchOrder() = runTest {
        model.handle(Action.SetDefaultSort(SortField.NAME))
        assertEquals(SortField.NAME, model.state.value.settings.defaultSort)
        model.handle(Action.Edit("desk"))
        advanceTimeBy(550)
        advanceUntilIdle()
        assertEquals(1, requests.size)
        assertEquals("name", requests.single().order)
        model.handle(Action.Sort("-extension"))
        advanceUntilIdle()
        assertEquals("-extension", requests.last().order)
    }

    @Test fun clearCancelsPendingResult() = runTest {
        model.handle(Action.Edit("desk"))
        advanceTimeBy(550)
        model.handle(Action.ClearCache)
        advanceUntilIdle()
        assertEquals(1, requests.size)
        assertEquals(SearchUiState(), model.state.value)
        assertNull(cache.read(SearchKey("desk")))
    }
}

class FakeCache : PageCache {
    private data class EventData(
        var snapshot: Book? = null,
        val pages: MutableMap<SearchKey, PhonebookPage> = mutableMapOf(),
        val favorites: MutableMap<String, Entry> = mutableMapOf(),
        val groups: MutableMap<String, String> = mutableMapOf(),
        val favoritePositions: MutableMap<String, Int> = mutableMapOf()
    )
    private val events = mutableMapOf<String, EventData>()
    private var event = ""
    private fun data(name: String = event): EventData = events.getOrPut(name) { EventData() }
    private fun resetFavorites(data: EventData) {
        data.favorites.clear()
        data.groups.clear()
        data.favoritePositions.clear()
    }
    override suspend fun book() = if (event.isEmpty()) null else data().snapshot
    override suspend fun saveBook(book: Book) {
        selectEvent(book.event)
        val data = data(book.event)
        data.snapshot = book
    }
    private fun selectEvent(name: String): Boolean {
        val changed = event.isNotEmpty() && event != name
        event = name
        return changed
    }
    override suspend fun setFavoriteGroup(event: String, extension: String, group: String) {
        if (event != this.event) return
        val data = data()
        if (extension !in data.favorites) return
        val name = group.trim().take(40)
        if (name.isEmpty()) data.groups.remove(extension) else data.groups[extension] = name
    }
    private fun orderedFavorites(data: EventData): List<Entry> =
        if (data.favorites.isNotEmpty() && data.favorites.keys.all { it in data.favoritePositions })
            data.favorites.keys.sortedBy { data.favoritePositions.getValue(it) }.map { data.favorites.getValue(it) }
        else data.favorites.values.sortedWith(compareByName)
    override suspend fun library(): Library {
        val data = if (event.isEmpty()) null else data(event)
        if (data == null) return Library()
        val ordered = orderedFavorites(data)
        return Library(event, data.snapshot?.entries ?: data.pages.values.flatMap { it.entries }
            .distinctBy { it.extension }, ordered, data.snapshot?.savedAt, data.snapshot?.entries?.size ?: 0,
            data.groups.entries.groupBy({ it.value }, { data.favorites.getValue(it.key) })
                .map { (name, entries) ->
                    FavoriteGroup(name, ordered.filter { it.extension in entries.map { e -> e.extension } })
                }.sortedBy { it.name },
            favoritesCustomOrder = data.favorites.isNotEmpty() &&
                data.favorites.keys.all { it in data.favoritePositions })
    }
    override suspend fun toggleFavorite(event: String, entry: Entry) {
        if (event != this.event) return
        val data = data()
        if (data.favorites.remove(entry.extension) != null) {
            data.favoritePositions.remove(entry.extension)
        } else {
            val custom = data.favorites.isNotEmpty() && data.favorites.keys.all { it in data.favoritePositions }
            data.favorites[entry.extension] = entry
            if (custom) data.favoritePositions[entry.extension] =
                (data.favoritePositions.values.maxOrNull() ?: -1) + 1
        }
    }
    override suspend fun moveFavorite(event: String, extension: String, targetExtension: String) {
        if (event != this.event) return
        val data = data()
        val ordered = orderedFavorites(data).map { it.extension }.toMutableList()
        val from = ordered.indexOf(extension)
        val to = ordered.indexOf(targetExtension)
        if (from < 0 || to < 0 || from == to) return
        val moved = ordered.removeAt(from)
        ordered.add(to, moved)
        ordered.forEachIndexed { index, ext -> data.favoritePositions[ext] = index }
    }
    override suspend fun cachedEvents(): Set<String> = events.filterValues {
        it.snapshot != null || it.pages.isNotEmpty() || it.favorites.isNotEmpty()
    }.keys
    override suspend fun activateEvent(event: String): Boolean {
        if (event !in cachedEvents()) return false
        this.event = event
        return true
    }
    override suspend fun discardEvent(event: String): Boolean {
        if (event !in cachedEvents() && this.event != event) return false
        events.remove(event)
        if (this.event == event) this.event = ""
        return true
    }
    override suspend fun read(key: SearchKey) = if (event.isEmpty()) null else data().pages[key]
    override suspend fun clear() {
        events.values.forEach { it.pages.clear(); it.snapshot = null }
    }
    override suspend fun save(page: PhonebookPage): Boolean {
        val changed = selectEvent(page.event)
        data().pages[page.key] = page
        return changed
    }
}
