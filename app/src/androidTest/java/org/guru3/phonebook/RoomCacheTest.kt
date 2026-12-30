package org.guru3.phonebook

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomCacheTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val filename = "cache-test-${UUID.randomUUID()}.db"
    private lateinit var db: CacheDatabase
    private lateinit var cache: RoomCache
    private var now = 1_800_000_000_000L
    private val first = PhonebookPage(
        SearchKey("A  B!"),
        listOf(Entry("009", "Zoë", "DECT", ""), Entry("001", "Ada", "SIP", "Hall")),
        total = 4, pages = 2, savedAt = now, event = "Winter"
    )
    private val book = Book(first.event, first.entries, now)
    private val tagged = book.copy(tags = mapOf("009" to "W/\"a,b\"", "001" to "\"V2\""))

    @Before
    fun open() {
        db = Room.databaseBuilder(context, CacheDatabase::class.java, filename)
            .addMigrations(CacheDatabase.MIGRATION_1_2, CacheDatabase.MIGRATION_2_3,
                CacheDatabase.MIGRATION_3_4, CacheDatabase.MIGRATION_4_5,
                CacheDatabase.MIGRATION_5_6, CacheDatabase.MIGRATION_6_7)
            .build()
        cache = RoomCache(db) { now }
    }

    @After
    fun cleanUp() {
        db.close()
        context.deleteDatabase(filename)
    }

    @Test
    fun snapshotsSurviveReopenAndRefreshOnlyReplacesOneKey() = runBlocking {
        val sorted = first.copy(key = first.key.copy(order = "-name"))
        val second = first.copy(key = first.key.copy(page = 2))
        val empty = first.copy(entries = emptyList(), total = 0, pages = 1, savedAt = ++now)
        assertFalse(cache.save(first))
        assertFalse(cache.save(sorted))
        assertFalse(cache.save(second))
        assertFalse(cache.save(empty))
        db.close()
        open()
        assertEquals(empty, cache.read(first.key))
        assertEquals(sorted, cache.read(sorted.key))
        assertEquals(second, cache.read(second.key))
        assertNull(cache.read(SearchKey("A B!")))
    }

    @Test
    fun eventPagesAreScopedAndClearRetainsEvent() = runBlocking {
        val other = first.copy(key = SearchKey("009"))
        val next = first.copy(event = "Summer", entries = first.entries.reversed())
        cache.save(first)
        cache.save(other)
        db.close()
        open()
        assertTrue(cache.save(next))
        assertNull(cache.read(other.key))
        assertEquals(next, cache.read(first.key))
        assertTrue(cache.activateEvent(first.event))
        assertEquals(first, cache.read(first.key))
        assertEquals(other, cache.read(other.key))
        assertTrue(cache.activateEvent(next.event))
        cache.clear()
        assertNull(cache.read(first.key))
        assertTrue(cache.save(first))
    }

    private fun reopenFrom(oldVersion: Int) {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("PRAGMA foreign_keys=OFF")
        val active = "COALESCE((SELECT name FROM CacheEvent WHERE id = 1), '')"
        if (oldVersion < 7) {
            sql.execSQL("""
                CREATE TABLE CachedPage_old (
                    term TEXT NOT NULL, sort TEXT NOT NULL, number INTEGER NOT NULL,
                    total INTEGER NOT NULL, pages INTEGER NOT NULL, savedAt INTEGER NOT NULL,
                    accessed INTEGER NOT NULL, id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL
                )
            """)
            sql.execSQL("""
                INSERT INTO CachedPage_old (term, sort, number, total, pages, savedAt, accessed, id)
                SELECT term, sort, number, total, pages, savedAt, accessed, id FROM CachedPage
            """)
            sql.execSQL("DROP TABLE CachedPage")
            sql.execSQL("ALTER TABLE CachedPage_old RENAME TO CachedPage")
            sql.execSQL("CREATE UNIQUE INDEX index_CachedPage_term_sort_number ON CachedPage(term, sort, number)")

            if (oldVersion == 1) {
                sql.execSQL("DROP TABLE Favorite")
            } else {
                val groupDef = if (oldVersion >= 5) ", groupName TEXT NOT NULL DEFAULT ''" else ""
                val posDef = if (oldVersion >= 6) ", position INTEGER" else ""
                val extraDefs = groupDef + posDef
                val groupCol = if (oldVersion >= 5) ", groupName" else ""
                val posCol = if (oldVersion >= 6) ", position" else ""
                val extraCols = groupCol + posCol
                sql.execSQL("""
                    CREATE TABLE Favorite_old (
                        extension TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        type TEXT NOT NULL,
                        location TEXT NOT NULL,
                        savedAt INTEGER NOT NULL$extraDefs
                    )
                """)
                sql.execSQL("""
                    INSERT INTO Favorite_old (extension, name, type, location, savedAt$extraCols)
                    SELECT extension, name, type, location, savedAt$extraCols
                    FROM Favorite WHERE event = $active
                """)
                sql.execSQL("DROP TABLE Favorite")
                sql.execSQL("ALTER TABLE Favorite_old RENAME TO Favorite")
            }

            if (oldVersion < 3) {
                sql.execSQL("DROP TABLE BookTag")
                sql.execSQL("DROP TABLE BookEntry")
                sql.execSQL("DROP TABLE CachedBook")
            } else {
                sql.execSQL("""
                    CREATE TABLE CachedBook_old (
                        id INTEGER NOT NULL PRIMARY KEY,
                        savedAt INTEGER NOT NULL
                    )
                """)
                sql.execSQL("""
                    INSERT INTO CachedBook_old (id, savedAt)
                    SELECT 1, savedAt FROM CachedBook WHERE event = $active
                """)
                sql.execSQL("DROP TABLE CachedBook")
                sql.execSQL("ALTER TABLE CachedBook_old RENAME TO CachedBook")

                sql.execSQL("""
                    CREATE TABLE BookEntry_old (
                        position INTEGER NOT NULL PRIMARY KEY,
                        extension TEXT NOT NULL,
                        name TEXT NOT NULL,
                        type TEXT NOT NULL,
                        location TEXT NOT NULL
                    )
                """)
                sql.execSQL("""
                    INSERT INTO BookEntry_old (position, extension, name, type, location)
                    SELECT position, extension, name, type, location
                    FROM BookEntry WHERE event = $active
                """)
                sql.execSQL("DROP TABLE BookEntry")
                sql.execSQL("ALTER TABLE BookEntry_old RENAME TO BookEntry")

                if (oldVersion < 4) {
                    sql.execSQL("DROP TABLE BookTag")
                } else {
                    sql.execSQL("""
                        CREATE TABLE BookTag_old (
                            extension TEXT NOT NULL PRIMARY KEY,
                            etag TEXT NOT NULL
                        )
                    """)
                    sql.execSQL("""
                        INSERT INTO BookTag_old (extension, etag)
                        SELECT extension, etag FROM BookTag WHERE event = $active
                    """)
                    sql.execSQL("DROP TABLE BookTag")
                    sql.execSQL("ALTER TABLE BookTag_old RENAME TO BookTag")
                }
            }
        }
        sql.execSQL("DROP TABLE room_master_table")
        sql.version = oldVersion
        db.close()
        open()
    }

    @Test
    fun migrationPreservesCachedPagesAndEnablesFavorites() = runBlocking {
        cache.save(first)
        reopenFrom(1)
        assertEquals(first, cache.read(first.key))
        cache.toggleFavorite(first.event, first.entries.first())
        assertEquals(first.entries.take(1), cache.library().favorites)
        assertEquals(emptyList<FavoriteGroup>(), cache.library().favoriteGroups)
        cache.setFavoriteGroup(first.event, first.entries.first().extension, "Friends")
        assertEquals("Friends", cache.library().favoriteGroups.single().name)
    }

    @Test
    fun migrationFromTwoPreservesFavoritesAndPagesAndEnablesBook() = runBlocking {
        cache.save(first)
        cache.toggleFavorite(first.event, first.entries.first())
        reopenFrom(2)
        assertNull(cache.book())
        assertEquals(first, cache.read(first.key))
        assertEquals(first.entries.take(1), cache.library().favorites)
        assertEquals(emptyList<FavoriteGroup>(), cache.library().favoriteGroups)
        cache.saveBook(book)
        assertEquals(book, cache.book())
    }

    @Test
    fun migrationFromThreePreservesUntaggedBookPagesAndFavorites() = runBlocking {
        cache.save(first)
        cache.saveBook(book)
        cache.toggleFavorite(book.event, book.entries.first())
        reopenFrom(3)
        assertEquals(book, cache.book())
        assertEquals(first, cache.read(first.key))
        assertEquals(book.entries.take(1), cache.library().favorites)
        assertEquals(emptyList<FavoriteGroup>(), cache.library().favoriteGroups)
        cache.saveBook(tagged)
        db.close()
        open()
        assertEquals(tagged, cache.book())
    }

    @Test
    fun replacingBookDropsDeletedAndMissingTagsAndClearDeletesTags() = runBlocking {
        cache.saveBook(tagged)
        val reduced = book.copy(entries = book.entries.take(1), tags = mapOf("009" to "\"new\""))
        cache.saveBook(reduced)
        assertEquals(reduced, cache.book())
        cache.saveBook(book)
        assertEquals(book, cache.book())
        cache.saveBook(tagged)
        cache.clear()
        assertTrue(db.cacheDao().bookTags(book.event).isEmpty())
    }

    @Test
    fun bookSurvivesReopenAndOnlyNewerSearchesOverlayTheLibrary() = runBlocking {
        cache.save(first)
        val original = first.entries.first()
        val extra = Entry("008", "Chris", "SIP", "Desk")
        val saved = book.copy(entries = listOf(original, extra), savedAt = ++now)
        cache.saveBook(saved)
        db.close()
        open()
        assertEquals(saved, cache.book())
        assertEquals(listOf(extra, original), cache.library().entries)
        cache.toggleFavorite(first.event, extra.copy(name = "Stale"))
        val changed = extra.copy(name = "Bob")
        val added = Entry("002", "Alice", "SIP", "")
        cache.save(first.copy(key = SearchKey("new"), entries = listOf(changed, added), savedAt = ++now))
        assertEquals(
            Library(first.event, listOf(added, changed, original), listOf(changed),
                bookSavedAt = saved.savedAt, bookCount = 2),
            cache.library()
        )
        assertEquals(first, cache.read(first.key))
        assertEquals(saved, cache.book())
    }

    @Test
    fun replacementRefreshesFavoritesAndClearRemovesEvenAnEmptyBook() = runBlocking {
        cache.saveBook(book)
        val original = book.entries.first()
        cache.toggleFavorite(book.event, original)
        val updated = original.copy(location = "New hall")
        val replacement = book.copy(entries = listOf(updated), savedAt = ++now)
        cache.saveBook(replacement)
        assertEquals(replacement, cache.book())
        assertEquals(listOf(updated), cache.library().favorites)
        val empty = book.copy(entries = emptyList(), savedAt = ++now)
        cache.saveBook(empty)
        assertEquals(empty, cache.book())
        assertEquals(empty.savedAt, cache.library().bookSavedAt)
        cache.clear()
        assertNull(cache.book())
        assertEquals(Library(book.event, favorites = listOf(updated)), cache.library())
    }

    @Test
    fun bookExpiryPreservesFavoritesAndNewerPages() = runBlocking {
        cache.saveBook(tagged)
        cache.toggleFavorite(book.event, book.entries.first())
        now += 7L * 24 * 60 * 60 * 1000
        assertEquals(tagged, cache.book())
        val newer = first.copy(entries = first.entries.takeLast(1), savedAt = now)
        cache.save(newer)
        now++
        assertEquals(Library(book.event, newer.entries, book.entries.take(1)), cache.library())
        assertNull(cache.book())
        assertTrue(db.cacheDao().bookTags(book.event).isEmpty())
        assertTrue(cache.save(first.copy(event = "Summer", savedAt = now)))
        assertTrue(cache.library().favorites.isEmpty())
        assertTrue(cache.activateEvent(book.event))
        assertEquals(book.entries.take(1), cache.library().favorites)
    }

    @Test
    fun eventChangesKeepEachEventsBookPagesAndFavoritesSeparate() = runBlocking {
        cache.saveBook(tagged)
        cache.save(first)
        cache.toggleFavorite(book.event, book.entries.first())
        cache.save(first.copy(event = "Summer", savedAt = ++now))
        cache.toggleFavorite("Summer", first.entries.first())
        val next = tagged.copy(event = "Summer")
        cache.saveBook(next)
        assertEquals(next, cache.book())
        assertEquals(listOf(first.entries.first()), cache.library().favorites)
        assertTrue(cache.activateEvent(book.event))
        assertEquals(tagged, cache.book())
        assertEquals(listOf(book.entries.first()), cache.library().favorites)
        assertEquals(first, cache.read(first.key))
        assertTrue(cache.activateEvent("Summer"))
        assertEquals(next, cache.book())
        assertEquals(listOf(first.entries.first()), cache.library().favorites)
        assertEquals(setOf(book.event, "Summer"), cache.cachedEvents())
    }

    @Test
    fun failedBookReplacementRollsBackEventPagesAndFavorites() = runBlocking {
        cache.saveBook(tagged)
        cache.save(first)
        cache.toggleFavorite(book.event, book.entries.first())
        db.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER reject_tag BEFORE INSERT ON BookTag
               BEGIN SELECT RAISE(ABORT, 'test failure'); END"""
        )
        try {
            cache.saveBook(book.copy(event = "Summer", entries = book.entries.reversed(),
                savedAt = ++now, tags = mapOf("001" to "\"changed\"")))
            fail("Expected the tag insert to fail")
        } catch (_: SQLiteException) {
            assertEquals(tagged, cache.book())
            assertEquals(first, cache.read(first.key))
            assertEquals(book.entries.take(1), cache.library().favorites)
        }
    }

    @Test
    fun closingSharedCacheLeavesDatabaseOpen() = runBlocking {
        cache.saveBook(book)
        cache.close()
        assertTrue(db.isOpen)
        assertEquals(book, cache.book())
    }

    @Test
    fun favoritesSurviveClearAndReopenButNeverCrossEvents() = runBlocking {
        assertEquals(Library(), cache.library())
        cache.save(first)
        first.entries.forEach { cache.toggleFavorite(first.event, it) }
        cache.clear()
        db.close()
        open()
        assertEquals(Library(first.event, favorites = first.entries.reversed()), cache.library())
        cache.toggleFavorite(first.event, first.entries.last())
        assertEquals(first.entries.take(1), cache.library().favorites)
        assertTrue(cache.save(first.copy(event = "Summer")))
        cache.toggleFavorite(first.event, first.entries.first())
        assertEquals(Library("Summer", first.entries.reversed()), cache.library())
        cache.toggleFavorite("Summer", first.entries.first())
        assertEquals(listOf(first.entries.first()), cache.library().favorites)
        assertTrue(cache.activateEvent(first.event))
        assertEquals(listOf(first.entries.first()), cache.library().favorites)
    }

    @Test
    fun libraryUsesNewestOverlappingSnapshotAndRefreshesFavoritesThroughExpiry() = runBlocking {
        cache.save(first)
        val (original, other) = first.entries
        cache.toggleFavorite(first.event, original)
        val updated = original.copy(name = "Bob", type = "SIP", location = "West")
        cache.save(first.copy(key = SearchKey("009"), entries = listOf(updated), savedAt = ++now))
        cache.save(first.copy(key = SearchKey("older")))
        assertEquals(first, cache.read(first.key))
        val expected = Library(first.event, listOf(other, updated), listOf(updated))
        assertEquals(expected, cache.library())
        now += 7L * 24 * 60 * 60 * 1000
        assertEquals(expected.copy(entries = listOf(updated)), cache.library())
        now++
        assertEquals(expected.copy(entries = emptyList()), cache.library())
    }

    @Test
    fun failedRowInsertRollsBackPagesTimestampAndEvent() = runBlocking {
        cache.save(first)
        cache.toggleFavorite(first.event, first.entries.first())
        db.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER reject_second BEFORE INSERT ON CachedEntry
               WHEN NEW.position = 1 BEGIN SELECT RAISE(ABORT, 'test failure'); END"""
        )
        try {
            cache.save(first.copy(event = "Summer", entries = first.entries.reversed(), savedAt = ++now))
            fail("Expected the second row to fail")
        } catch (_: SQLiteException) {
            assertEquals(first, cache.read(first.key))
            assertEquals(first.entries.take(1), cache.library().favorites)
        }
    }

    @Test
    fun expiryUsesRetrievalTimeAndRetainsLastKnownEvent() = runBlocking {
        cache.save(first)
        now += 7L * 24 * 60 * 60 * 1000
        assertEquals(first, cache.read(first.key))
        now++
        assertNull(cache.read(first.key))
        assertTrue(cache.save(first.copy(event = "Summer", savedAt = now)))
    }

    @Test
    fun leastRecentlyUsedPageIsEvictedEvenWithIdenticalTimestamps() = runBlocking {
        val large = book.copy(entries = List(10_000) { Entry("$it", "Desk $it", "SIP", "") })
        cache.saveBook(large)
        repeat(100) { cache.save(first.copy(key = SearchKey("$it"))) }
        assertEquals(first.entries, cache.read(SearchKey("0"))?.entries)
        cache.save(first)
        assertNull(cache.read(SearchKey("1")))
        assertEquals(large, cache.book())
        assertEquals(first.entries, cache.read(SearchKey("0"))?.entries)
        assertEquals(first, cache.read(first.key))
    }

    @Test
    fun migrationFromFourPreservesFavoritesAndAddsEmptyGroups() = runBlocking {
        cache.save(first)
        cache.toggleFavorite(first.event, first.entries.first())
        reopenFrom(4)
        assertEquals(first.entries.take(1), cache.library().favorites)
        assertEquals(emptyList<FavoriteGroup>(), cache.library().favoriteGroups)
        cache.setFavoriteGroup(first.event, first.entries.first().extension, "Work")
        assertEquals(listOf(FavoriteGroup("Work", first.entries.take(1))),
            cache.library().favoriteGroups)
    }

    @Test
    fun favoriteGroupsSurviveRoundTripAndSortEntriesAndNames() = runBlocking {
        cache.save(first)
        val (zoe, ada) = first.entries
        first.entries.forEach { cache.toggleFavorite(first.event, it) }
        cache.setFavoriteGroup(first.event, zoe.extension, "  Work  ")
        cache.setFavoriteGroup(first.event, ada.extension, " Family ")
        db.close()
        open()
        assertEquals(
            Library(first.event, entries = listOf(ada, zoe), favorites = listOf(ada, zoe), favoriteGroups = listOf(
                FavoriteGroup("Family", listOf(ada)),
                FavoriteGroup("Work", listOf(zoe))
            )),
            cache.library()
        )
    }

    @Test
    fun favoriteGroupChangesTrimClearAndUpdateOnlyExistingFavorites() = runBlocking {
        cache.save(first)
        val (zoe, ada) = first.entries
        cache.toggleFavorite(first.event, zoe)
        cache.toggleFavorite(first.event, ada)
        cache.setFavoriteGroup(first.event, zoe.extension, "Work")
        cache.setFavoriteGroup(first.event, ada.extension, "Family")
        val longName = "x".repeat(50)
        cache.setFavoriteGroup(first.event, zoe.extension, longName)
        assertEquals(listOf(FavoriteGroup("Family", listOf(ada)),
            FavoriteGroup("x".repeat(40), listOf(zoe))), cache.library().favoriteGroups)
        cache.setFavoriteGroup(first.event, zoe.extension, "Family")
        assertEquals(listOf(FavoriteGroup("Family", listOf(ada, zoe))),
            cache.library().favoriteGroups)
        cache.setFavoriteGroup(first.event, ada.extension, "   ")
        assertEquals(listOf(FavoriteGroup("Family", listOf(zoe))),
            cache.library().favoriteGroups)
        cache.setFavoriteGroup(first.event, "missing", "Other")
        cache.setFavoriteGroup("OtherEvent", zoe.extension, "Other")
        assertEquals(listOf(FavoriteGroup("Family", listOf(zoe))),
            cache.library().favoriteGroups)
        cache.clear()
        assertEquals(listOf(FavoriteGroup("Family", listOf(zoe))),
            cache.library().favoriteGroups)
        assertEquals(listOf(ada, zoe), cache.library().favorites)
    }

    @Test
    fun refreshingFavoriteDetailsPreservesGroupsFromBookAndPages() = runBlocking {
        cache.saveBook(book)
        val (zoe, ada) = book.entries
        cache.toggleFavorite(book.event, zoe)
        cache.setFavoriteGroup(book.event, zoe.extension, "Family")
        val updatedZoe = zoe.copy(location = "New hall")
        val replacement = book.copy(entries = listOf(updatedZoe), savedAt = ++now)
        cache.saveBook(replacement)
        assertEquals(listOf(updatedZoe), cache.library().favorites)
        assertEquals(listOf(FavoriteGroup("Family", listOf(updatedZoe))),
            cache.library().favoriteGroups)

        cache.toggleFavorite(first.event, ada)
        cache.setFavoriteGroup(first.event, ada.extension, "Work")
        val updatedAda = ada.copy(name = "Bob")
        cache.save(first.copy(key = SearchKey("new"), entries = listOf(updatedAda), savedAt = ++now))
        assertEquals(listOf(FavoriteGroup("Family", listOf(updatedZoe)),
            FavoriteGroup("Work", listOf(updatedAda))), cache.library().favoriteGroups)
    }

    @Test
    fun favoritesCanBeReorderedAndUpdatePersists() = runBlocking {
        cache.saveBook(book)
        val (zoe, ada) = book.entries
        cache.toggleFavorite(book.event, zoe)
        cache.toggleFavorite(book.event, ada)
        assertEquals(listOf(ada, zoe), cache.library().favorites)
        assertFalse(cache.library().favoritesCustomOrder)

        cache.moveFavorite(book.event, zoe.extension, ada.extension)
        assertEquals(listOf(zoe, ada), cache.library().favorites)
        assertTrue(cache.library().favoritesCustomOrder)
        db.close()
        open()
        assertEquals(listOf(zoe, ada), cache.library().favorites)
        assertTrue(cache.library().favoritesCustomOrder)

        val added = Entry("002", "Added", "SIP", "")
        cache.toggleFavorite(book.event, added)
        assertEquals(listOf(zoe, ada, added), cache.library().favorites)
        cache.moveFavorite(book.event, added.extension, zoe.extension)
        assertEquals(listOf(added, zoe, ada), cache.library().favorites)
    }

    @Test
    fun missingEventDiscardClearsCurrentPagesBookAndFavoritesOnly() = runBlocking {
        cache.save(first)
        cache.saveBook(book)
        cache.toggleFavorite(book.event, book.entries.first())
        assertFalse(cache.discardEvent("Other"))
        assertEquals(book, cache.book())
        assertTrue(cache.discardEvent(book.event))
        assertEquals(Library(), cache.library())
        assertNull(cache.book())
        assertNull(cache.read(first.key))
        assertTrue(db.cacheDao().favorites(book.event).isEmpty())
        assertTrue(db.cacheDao().bookTags(book.event).isEmpty())
        assertFalse(cache.discardEvent(book.event))
        assertFalse(cache.save(first.copy(event = "Summer", savedAt = ++now)))
        assertEquals("Summer", cache.library().event)
    }

    @Test
    fun migrationFromFivePreservesFavoritesAndAllowsReorder() = runBlocking {
        cache.save(first)
        val (zoe, ada) = first.entries
        first.entries.forEach { cache.toggleFavorite(first.event, it) }
        cache.setFavoriteGroup(first.event, zoe.extension, "Work")
        reopenFrom(5)
        assertEquals(listOf(ada, zoe), cache.library().favorites)
        assertFalse(cache.library().favoritesCustomOrder)
        assertEquals(listOf(FavoriteGroup("Work", listOf(zoe))),
            cache.library().favoriteGroups)
        cache.moveFavorite(first.event, zoe.extension, ada.extension)
        assertEquals(listOf(zoe, ada), cache.library().favorites)
        assertTrue(cache.library().favoritesCustomOrder)
    }

    @Test
    fun migrationFromSixPreservesActiveEventBookPagesFavoritesAndTags() = runBlocking {
        cache.saveBook(tagged)
        cache.save(first)
        cache.toggleFavorite(book.event, book.entries.first())
        cache.setFavoriteGroup(book.event, book.entries.first().extension, "Work")
        reopenFrom(6)
        assertEquals(tagged, cache.book())
        assertEquals(first, cache.read(first.key))
        assertEquals(listOf(book.entries.first()), cache.library().favorites)
        assertEquals(listOf(FavoriteGroup("Work", book.entries.take(1))),
            cache.library().favoriteGroups)
        assertEquals(setOf(book.event), cache.cachedEvents())
    }

    @Test
    fun eventChangesKeepGroupsSeparateAndToggleReaddDefaultsEmpty() = runBlocking {
        cache.save(first)
        val (zoe, ada) = first.entries
        first.entries.forEach { cache.toggleFavorite(first.event, it) }
        cache.setFavoriteGroup(first.event, zoe.extension, "Work")
        assertTrue(cache.save(first.copy(event = "Summer", savedAt = ++now)))
        assertEquals(emptyList<FavoriteGroup>(), cache.library().favoriteGroups)
        assertTrue(cache.library().favorites.isEmpty())
        cache.toggleFavorite("Summer", zoe)
        assertEquals(emptyList<FavoriteGroup>(), cache.library().favoriteGroups)
        assertEquals(listOf(zoe), cache.library().favorites)
        cache.setFavoriteGroup("Summer", zoe.extension, "Family")
        cache.toggleFavorite("Summer", zoe)
        cache.toggleFavorite("Summer", zoe)
        assertEquals(emptyList<FavoriteGroup>(), cache.library().favoriteGroups)
        assertTrue(cache.activateEvent(first.event))
        assertEquals(listOf(FavoriteGroup("Work", listOf(zoe))), cache.library().favoriteGroups)
        assertEquals(listOf(ada, zoe), cache.library().favorites)
    }
}
