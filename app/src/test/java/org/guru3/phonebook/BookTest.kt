package org.guru3.phonebook

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class BookTest {
    private val cache = FakeCache()
    private val requests = mutableListOf<Int>()
    private var failPage = 0
    private var duplicate = false
    private var signedOut = false
    private val entries = (1..41).map {
        Entry(it.toString().padStart(4, '0'), "Desk $it", "DECT", "Café")
    } + Entry("4357", "Information", "SIP", "Entrance")
    private val source = object : PhonebookSource, AccountSource {
        override suspend fun fetch(key: SearchKey): PhonebookPage = throw IOException()
        override suspend fun fetchDirectoryPage(number: Int): PhonebookPage {
            requests += number
            if (number == failPage) throw IOException()
            val offset = if (duplicate) 0 else (number - 1) * 20
            return PhonebookPage(SearchKey("", page = number), entries.drop(offset).take(20),
                entries.size, 3, 500L, "Test")
        }
        override suspend fun login(username: String, password: String): PhonebookSource {
            if (password != "ok") throw IOException()
            return object : PhonebookSource {
                override suspend fun fetch(key: SearchKey) = DemoSource.fetch(key)
                override suspend fun logout() { signedOut = true }
            }
        }
    }
    private val directory = Directory(cache, source)
    private val model = PhonebookViewModel(directory)

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun teardown() = Dispatchers.resetMain()

    @Test fun pacedAtomicDownloadAndLocalSearch() = runTest {
        model.handle(Action.DownloadBook)
        model.handle(Action.DownloadBook)
        advanceTimeBy(999)
        assertEquals(listOf(1), requests)
        assertEquals(DownloadProgress(1, 3), model.state.value.download)
        assertNull(cache.book())
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 3), requests)
        assertEquals(42, model.state.value.library.bookCount)
        assertNull(model.state.value.download)
        suspend fun local(key: SearchKey) = directory.lookup(key, refresh = false, offline = true)
        assertEquals("4357", local(SearchKey("help")).entries.single().extension)
        assertEquals("0041", local(SearchKey("CAFÉ", "-extension")).entries.first().extension)
        assertEquals("0021", local(SearchKey("desk", page = 2)).entries.first().extension)
        assertEquals(0, local(SearchKey("missing")).total)
        assertEquals(41, directory.lookup(SearchKey("0"), false, false).total)
        assertEquals(3, requests.size)
    }

    @Test fun cancelFailureAndDuplicateNeverReplacePriorBook() = runTest {
        val original = Book("Old", entries.take(1), 1)
        cache.saveBook(original)
        model.handle(Action.DownloadBook)
        runCurrent()
        model.handle(Action.CancelDownload)
        advanceUntilIdle()
        assertEquals(listOf(1), requests)
        assertEquals(original, cache.book())
        failPage = 2
        model.handle(Action.DownloadBook)
        advanceUntilIdle()
        assertEquals(listOf(1, 1, 2), requests)
        assertEquals(original, cache.book())
        failPage = 0
        duplicate = true
        model.handle(Action.DownloadBook)
        advanceUntilIdle()
        assertEquals(original, cache.book())
        assertNull(model.state.value.download)
        model.handle(Action.DownloadBook)
        runCurrent()
        model.handle(Action.ClearCache)
        advanceUntilIdle()
        assertNull(cache.book())
    }

    @Test fun loginKeepsPublicLibraryFavoritesAndDownload() = runTest {
        val favorite = entries.first()
        cache.saveBook(Book("Test", entries, 100))
        cache.toggleFavorite("Test", favorite)
        model.loadLibrary()
        advanceUntilIdle()
        assertEquals(listOf(favorite), model.state.value.library.favorites)
        model.handle(Action.Login("tester", "bad"))
        advanceUntilIdle()
        assertNull(model.state.value.account)
        assertEquals(42, model.state.value.library.bookCount)
        assertEquals(listOf(favorite), model.state.value.library.favorites)
        model.handle(Action.Login("tester", "ok"))
        advanceUntilIdle()
        assertEquals("tester", model.state.value.account)
        assertEquals("Test", model.state.value.library.event)
        assertEquals(42, model.state.value.library.bookCount)
        assertEquals(listOf(favorite), model.state.value.library.favorites)
        model.handle(Action.DownloadBook)
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 3), requests)
        assertEquals(Code.DOWNLOADED, model.state.value.notice?.code)
        assertEquals("Test", model.state.value.library.event)
        assertEquals(42, model.state.value.library.bookCount)
        assertEquals(listOf(favorite), model.state.value.library.favorites)
        model.handle(Action.ToggleFavorite("Test", entries[1]))
        advanceUntilIdle()
        assertEquals(setOf(favorite.extension, entries[1].extension),
            model.state.value.library.favorites.map { it.extension }.toSet())
        model.handle(Action.Logout)
        advanceUntilIdle()
        assertTrue(signedOut)
        assertNull(model.state.value.account)
        assertEquals("Test", model.state.value.library.event)
        assertEquals(42, model.state.value.library.bookCount)
        assertEquals(setOf(favorite.extension, entries[1].extension),
            model.state.value.library.favorites.map { it.extension }.toSet())
    }
}
