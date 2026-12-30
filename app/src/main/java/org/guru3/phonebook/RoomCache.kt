package org.guru3.phonebook

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase

// Points at the event currently shown in the UI. Cached data is stored per event.
@Entity
internal data class CacheEvent(val name: String, @PrimaryKey val id: Int = 1)

@Entity(indices = [Index(value = ["event", "term", "sort", "number"], unique = true)])
internal data class CachedPage(
    val event: String,
    val term: String,
    val sort: String,
    val number: Int,
    val total: Int,
    val pages: Int,
    val savedAt: Long,
    val accessed: Long,
    @PrimaryKey(autoGenerate = true) val id: Long = 0
)

@Entity(
    primaryKeys = ["pageId", "position"],
    foreignKeys = [ForeignKey(
        entity = CachedPage::class,
        parentColumns = ["id"],
        childColumns = ["pageId"],
        onDelete = ForeignKey.CASCADE
    )]
)
internal data class CachedEntry(val pageId: Long, val position: Int, @Embedded val entry: Entry)

// Favorites are scoped to one event and never merged with another event.
@Entity(primaryKeys = ["event", "extension"])
internal data class Favorite(
    val event: String,
    @Embedded val entry: Entry,
    val savedAt: Long,
    val groupName: String = "",
    val position: Int? = null
)

// A timestamp without rows represents a successful empty download.
@Entity
internal data class CachedBook(@PrimaryKey val event: String, val savedAt: Long)

@Entity(primaryKeys = ["event", "position"])
internal data class BookEntry(val event: String, val position: Int, @Embedded val entry: Entry)

@Entity(primaryKeys = ["event", "extension"])
internal data class BookTag(val event: String, val extension: String, val etag: String)

@Dao
internal interface CacheDao {
    @Query("SELECT name FROM CacheEvent WHERE id = 1")
    suspend fun event(): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setEvent(event: CacheEvent)

    @Query("DELETE FROM CacheEvent")
    suspend fun deleteEvent()

    @Query("SELECT * FROM CachedPage WHERE event = :event AND term = :term AND sort = :sort AND number = :number")
    suspend fun page(event: String, term: String, sort: String, number: Int): CachedPage?

    @Query("SELECT extension, name, type, location FROM CachedEntry WHERE pageId = :id ORDER BY position")
    suspend fun entries(id: Long): List<Entry>

    // A logical sequence orders hits even within the same millisecond.
    @Query("SELECT COALESCE(MAX(accessed), 0) + 1 FROM CachedPage")
    suspend fun nextAccess(): Long

    @Query("UPDATE CachedPage SET accessed = :access WHERE id = :id")
    suspend fun touch(id: Long, access: Long)

    // Replacing a key deletes its previous rows through the foreign key.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(page: CachedPage): Long

    @Insert
    suspend fun putEntries(entries: List<CachedEntry>)

    @Query("DELETE FROM CachedPage WHERE savedAt < :cutoff")
    suspend fun expire(cutoff: Long)

    @Query("DELETE FROM CachedPage WHERE id IN (SELECT id FROM CachedPage ORDER BY accessed DESC LIMIT -1 OFFSET 100)")
    suspend fun trim()

    @Query("DELETE FROM CachedPage")
    suspend fun deletePages()

    @Query("DELETE FROM CachedPage WHERE event = :event")
    suspend fun deletePagesForEvent(event: String)

    @Query("SELECT DISTINCT event FROM CachedPage")
    suspend fun pageEvents(): List<String>

    @Query("SELECT savedAt FROM CachedBook WHERE event = :event")
    suspend fun bookTime(event: String): Long?

    @Query("SELECT * FROM CachedBook")
    suspend fun allBooks(): List<CachedBook>

    @Query("SELECT DISTINCT event FROM CachedBook")
    suspend fun bookEvents(): List<String>

    @Query("SELECT extension, name, type, location FROM BookEntry WHERE event = :event ORDER BY position")
    suspend fun bookEntries(event: String): List<Entry>

    @Query("SELECT * FROM BookTag WHERE event = :event")
    suspend fun bookTags(event: String): List<BookTag>

    @Query("SELECT extension, name, type, location FROM BookEntry WHERE event = :event AND extension = :extension ORDER BY position LIMIT 1")
    suspend fun bookEntry(event: String, extension: String): Entry?

    @Insert
    suspend fun putBook(book: CachedBook)

    @Insert
    suspend fun putBookEntries(entries: List<BookEntry>)

    @Insert
    suspend fun putBookTags(tags: List<BookTag>)

    @Query("DELETE FROM BookTag WHERE event = :event")
    suspend fun deleteBookTags(event: String)

    @Query("DELETE FROM BookEntry WHERE event = :event")
    suspend fun deleteBookEntries(event: String)

    @Query("DELETE FROM CachedBook WHERE event = :event")
    suspend fun deleteBook(event: String)

    @Query("DELETE FROM BookTag")
    suspend fun deleteAllBookTags()

    @Query("DELETE FROM BookEntry")
    suspend fun deleteAllBookEntries()

    @Query("DELETE FROM CachedBook")
    suspend fun deleteAllBooks()

    @Query("""
        SELECT p.event AS event, e.extension, e.name, e.type, e.location,
               p.savedAt, '' AS groupName, NULL AS position
        FROM CachedEntry e JOIN CachedPage p ON p.id = e.pageId
        WHERE p.event = :event
          AND (:after IS NULL OR p.savedAt > :after)
          AND (:extension IS NULL OR e.extension = :extension)
        ORDER BY p.savedAt DESC, p.id DESC, e.position
    """)
    suspend fun snapshots(event: String, after: Long?, extension: String?): List<Favorite>

    @Query("SELECT * FROM Favorite WHERE event = :event")
    suspend fun favorites(event: String): List<Favorite>

    @Query("SELECT DISTINCT event FROM Favorite")
    suspend fun favoriteEvents(): List<String>

    @Query("SELECT CASE WHEN MAX(position) IS NULL THEN NULL ELSE MAX(position) + 1 END FROM Favorite WHERE event = :event")
    suspend fun nextFavoritePosition(event: String): Int?

    @Query("UPDATE Favorite SET position = :position WHERE event = :event AND extension = :extension")
    suspend fun setFavoritePosition(event: String, extension: String, position: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putFavorites(favorites: List<Favorite>)

    @Query("UPDATE Favorite SET groupName = :group WHERE event = :event AND extension = :extension")
    suspend fun setFavoriteGroup(event: String, extension: String, group: String): Int

    @Query("DELETE FROM Favorite WHERE event = :event AND extension = :extension")
    suspend fun removeFavorite(event: String, extension: String): Int

    @Query("DELETE FROM Favorite WHERE event = :event")
    suspend fun deleteFavorites(event: String)
}

@Database(
    entities = [CacheEvent::class, CachedPage::class, CachedEntry::class, Favorite::class,
        CachedBook::class, BookEntry::class, BookTag::class],
    version = 7,
    exportSchema = false
)
internal abstract class CacheDatabase : RoomDatabase() {
    abstract fun cacheDao(): CacheDao

    companion object {
        private var instance: CacheDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE Favorite (
                        extension TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        type TEXT NOT NULL,
                        location TEXT NOT NULL,
                        savedAt INTEGER NOT NULL
                    )
                """)
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE CachedBook (id INTEGER NOT NULL PRIMARY KEY, savedAt INTEGER NOT NULL)")
                db.execSQL("""
                    CREATE TABLE BookEntry (
                        position INTEGER NOT NULL PRIMARY KEY,
                        extension TEXT NOT NULL,
                        name TEXT NOT NULL,
                        type TEXT NOT NULL,
                        location TEXT NOT NULL
                    )
                """)
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE BookTag (extension TEXT NOT NULL PRIMARY KEY, etag TEXT NOT NULL)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Favorite ADD COLUMN groupName TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Favorite ADD COLUMN position INTEGER")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val active = "COALESCE((SELECT name FROM CacheEvent WHERE id = 1), '')"
                db.execSQL("ALTER TABLE CachedPage ADD COLUMN event TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE CachedPage SET event = $active")
                db.execSQL("DROP INDEX IF EXISTS index_CachedPage_term_sort_number")
                db.execSQL("""CREATE UNIQUE INDEX index_CachedPage_event_term_sort_number
                    ON CachedPage(event, term, sort, number)""")

                db.execSQL("""
                    CREATE TABLE CachedBook_new (
                        event TEXT NOT NULL,
                        savedAt INTEGER NOT NULL,
                        PRIMARY KEY(event)
                    )
                """)
                db.execSQL("""
                    INSERT INTO CachedBook_new (event, savedAt)
                    SELECT $active, savedAt FROM CachedBook
                """)
                db.execSQL("DROP TABLE CachedBook")
                db.execSQL("ALTER TABLE CachedBook_new RENAME TO CachedBook")

                db.execSQL("""
                    CREATE TABLE BookEntry_new (
                        event TEXT NOT NULL,
                        position INTEGER NOT NULL,
                        extension TEXT NOT NULL,
                        name TEXT NOT NULL,
                        type TEXT NOT NULL,
                        location TEXT NOT NULL,
                        PRIMARY KEY(event, position)
                    )
                """)
                db.execSQL("""
                    INSERT INTO BookEntry_new (event, position, extension, name, type, location)
                    SELECT $active, position, extension, name, type, location FROM BookEntry
                """)
                db.execSQL("DROP TABLE BookEntry")
                db.execSQL("ALTER TABLE BookEntry_new RENAME TO BookEntry")

                db.execSQL("""
                    CREATE TABLE BookTag_new (
                        event TEXT NOT NULL,
                        extension TEXT NOT NULL,
                        etag TEXT NOT NULL,
                        PRIMARY KEY(event, extension)
                    )
                """)
                db.execSQL("""
                    INSERT INTO BookTag_new (event, extension, etag)
                    SELECT $active, extension, etag FROM BookTag
                """)
                db.execSQL("DROP TABLE BookTag")
                db.execSQL("ALTER TABLE BookTag_new RENAME TO BookTag")

                db.execSQL("""
                    CREATE TABLE Favorite_new (
                        event TEXT NOT NULL,
                        extension TEXT NOT NULL,
                        name TEXT NOT NULL,
                        type TEXT NOT NULL,
                        location TEXT NOT NULL,
                        savedAt INTEGER NOT NULL,
                        groupName TEXT NOT NULL,
                        position INTEGER,
                        PRIMARY KEY(event, extension)
                    )
                """)
                db.execSQL("""
                    INSERT INTO Favorite_new
                        (event, extension, name, type, location, savedAt, groupName, position)
                    SELECT $active, extension, name, type, location, savedAt, groupName, position
                    FROM Favorite
                """)
                db.execSQL("DROP TABLE Favorite")
                db.execSQL("ALTER TABLE Favorite_new RENAME TO Favorite")
            }
        }

        @Synchronized
        fun get(context: Context): CacheDatabase =
            instance ?: Room.databaseBuilder(
                context.applicationContext, CacheDatabase::class.java, "phonebook.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4,
                MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                .build().also { instance = it }
    }
}

private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
private val byName = compareByName

private fun orderedFavorites(rows: List<Favorite>): List<Favorite> =
    if (rows.all { it.position != null }) rows.sortedWith(
        compareBy<Favorite> { it.position }.thenComparator { first, second ->
            byName.compare(first.entry, second.entry)
        }
    ) else rows.sortedWith(Comparator { first, second -> byName.compare(first.entry, second.entry) })

class RoomCache internal constructor(
    private val db: CacheDatabase,
    private val now: () -> Long
) : PageCache {
    constructor(context: Context) : this(CacheDatabase.get(context), System::currentTimeMillis)

    // The public cache database is shared by foreground searches and daily refreshes.
    override fun close() {}

    private val dao = db.cacheDao()

    private suspend fun deleteBook(event: String) {
        dao.deleteBookTags(event)
        dao.deleteBookEntries(event)
        dao.deleteBook(event)
    }

    private suspend fun deleteAllBooks() {
        dao.deleteAllBookTags()
        dao.deleteAllBookEntries()
        dao.deleteAllBooks()
    }

    private suspend fun expire(): Long? {
        val cutoff = now() - WEEK_MS
        dao.expire(cutoff)
        for (book in dao.allBooks()) {
            if (book.savedAt < cutoff) deleteBook(book.event)
        }
        val active = dao.event() ?: return null
        return dao.bookTime(active)?.takeIf { it >= cutoff }
    }

    private suspend fun eventNames(): Set<String> =
        (dao.bookEvents() + dao.pageEvents() + dao.favoriteEvents())
            .filter { it.isNotBlank() }.toSet()

    override suspend fun cachedEvents(): Set<String> = db.withTransaction {
        expire()
        eventNames()
    }

    override suspend fun activateEvent(event: String): Boolean = db.withTransaction {
        expire()
        if (event !in eventNames()) return@withTransaction false
        if (dao.event() != event) dao.setEvent(CacheEvent(event))
        true
    }

    override suspend fun read(key: SearchKey): PhonebookPage? = db.withTransaction {
        expire()
        val event = dao.event() ?: return@withTransaction null
        val page = dao.page(event, key.query, key.order, key.page) ?: return@withTransaction null
        dao.touch(page.id, dao.nextAccess())
        PhonebookPage(key, dao.entries(page.id), page.total, page.pages, page.savedAt, event)
    }

    private suspend fun selectEvent(event: String): Boolean {
        val previous = dao.event()
        val changed = previous != null && previous != event
        if (previous != event) dao.setEvent(CacheEvent(event))
        return changed
    }

    private suspend fun refreshFavorites(event: String, entries: List<Entry>, savedAt: Long) {
        val existing = dao.favorites(event).filter { it.savedAt <= savedAt }
        val groups = existing.associate { it.entry.extension to it.groupName }
        val positions = existing.associate { it.entry.extension to it.position }
        val pending = existing.mapTo(mutableSetOf()) { it.entry.extension }
        if (pending.isEmpty()) return
        val updates = entries.mapNotNull {
            if (pending.remove(it.extension)) Favorite(event, it, savedAt,
                groups[it.extension].orEmpty(), positions[it.extension]) else null
        }
        if (updates.isNotEmpty()) dao.putFavorites(updates)
    }

    override suspend fun book(): Book? = db.withTransaction {
        val event = dao.event() ?: return@withTransaction null
        val time = expire() ?: return@withTransaction null
        val tags = dao.bookTags(event).associate { it.extension to it.etag }
        Book(event, dao.bookEntries(event), time, tags = tags)
    }

    override suspend fun saveBook(book: Book) = db.withTransaction {
        selectEvent(book.event)
        deleteBook(book.event)
        dao.putBook(CachedBook(book.event, book.savedAt))
        dao.putBookEntries(book.entries.mapIndexed { index, entry -> BookEntry(book.event, index, entry) })
        dao.putBookTags(book.tags.map { (extension, etag) -> BookTag(book.event, extension, etag) })
        refreshFavorites(book.event, book.entries, book.savedAt)
        expire()
        Unit
    }

    override suspend fun save(page: PhonebookPage): Boolean = db.withTransaction {
        val changed = selectEvent(page.event)
        val key = page.key
        val id = dao.put(CachedPage(
            page.event, key.query, key.order, key.page, page.total, page.pages,
            page.savedAt, dao.nextAccess()
        ))
        dao.putEntries(page.entries.mapIndexed { index, entry -> CachedEntry(id, index, entry) })
        val bookTime = expire()
        if (bookTime == null || page.savedAt > bookTime) refreshFavorites(page.event, page.entries, page.savedAt)
        dao.trim()
        changed
    }

    override suspend fun clear() = db.withTransaction {
        dao.deletePages()
        deleteAllBooks()
    }

    override suspend fun discardEvent(event: String): Boolean = db.withTransaction {
        val active = dao.event()
        if (event !in eventNames() && active != event) return@withTransaction false
        dao.deletePagesForEvent(event)
        deleteBook(event)
        dao.deleteFavorites(event)
        if (active == event) dao.deleteEvent()
        true
    }

    override suspend fun setFavoriteGroup(event: String, extension: String, group: String) = db.withTransaction {
        if (dao.event() != event) return@withTransaction
        dao.setFavoriteGroup(event, extension, group.trim().take(40))
    }

    override suspend fun moveFavorite(
        event: String, extension: String, targetExtension: String
    ) = db.withTransaction {
        if (dao.event() != event) return@withTransaction
        val ordered = orderedFavorites(dao.favorites(event)).toMutableList()
        val from = ordered.indexOfFirst { it.entry.extension == extension }
        val to = ordered.indexOfFirst { it.entry.extension == targetExtension }
        if (from < 0 || to < 0 || from == to) return@withTransaction
        val moved = ordered.removeAt(from)
        ordered.add(to, moved)
        ordered.forEachIndexed { index, favorite ->
            dao.setFavoritePosition(event, favorite.entry.extension, index)
        }
    }

    override suspend fun library(): Library = db.withTransaction {
        val active = dao.event().orEmpty()
        val time = expire()
        val book = if (active.isNotBlank() && time != null) dao.bookEntries(active) else emptyList()
        val updates = if (active.isNotBlank())
            dao.snapshots(active, time, null).map { it.entry } else emptyList()
        val favoriteRows = if (active.isNotBlank())
            orderedFavorites(dao.favorites(active)) else emptyList()
        val favoriteGroups = favoriteRows
            .filter { it.groupName.isNotBlank() }
            .groupBy { it.groupName }
            .map { (name, rows) -> FavoriteGroup(name, rows.map { it.entry }) }
            .sortedBy { it.name.lowercase() }
        Library(
            event = active,
            entries = (updates + book).distinctBy { it.extension }.sortedWith(byName),
            favorites = favoriteRows.map { it.entry },
            bookSavedAt = time,
            bookCount = book.size,
            favoriteGroups = favoriteGroups,
            favoritesCustomOrder = favoriteRows.any { it.position != null }
        )
    }

    override suspend fun toggleFavorite(event: String, entry: Entry) = db.withTransaction {
        if (dao.event() != event) return@withTransaction
        if (dao.removeFavorite(event, entry.extension) == 0) {
            val time = expire()
            val position = dao.nextFavoritePosition(event)
            val latest = dao.snapshots(event, time, entry.extension).firstOrNull()
                ?: time?.let { savedAt ->
                    dao.bookEntry(event, entry.extension)?.let { Favorite(event, it, savedAt) }
                }
                ?: Favorite(event, entry, Long.MIN_VALUE)
            dao.putFavorites(listOf(latest.copy(position = position)))
        }
    }
}
