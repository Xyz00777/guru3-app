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
    private var snapshot: Book? = null
    override suspend fun book() = snapshot
    override suspend fun saveBook(book: Book) {
        if (event.isNotEmpty() && event != book.event) {
            pages.clear()
            favorites.clear()
            groups.clear()
        }
        event = book.event
        snapshot = book
    }
    private val groups = mutableMapOf<String, String>()
    override suspend fun setFavoriteGroup(event: String, extension: String, group: String) {
        if (event == this.event && extension in favorites) {
            val name = group.trim().take(40)
            if (name.isEmpty()) groups.remove(extension) else groups[extension] = name
        }
    }
    private val pages = mutableMapOf<SearchKey, PhonebookPage>()
    private val favorites = mutableMapOf<String, Entry>()
    private var event = ""
    override suspend fun library() = Library(event, snapshot?.entries ?: pages.values.flatMap { it.entries }
        .distinctBy { it.extension }, favorites.values.toList(), snapshot?.savedAt, snapshot?.entries?.size ?: 0,
        groups.entries.groupBy({ it.value }, { favorites.getValue(it.key) })
            .map { FavoriteGroup(it.key, it.value.sortedBy { e -> e.name }) }.sortedBy { it.name })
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
            clear()
            favorites.clear()
            groups.clear()
        }
        event = page.event
        pages[page.key] = page
        return changed
    }
}
