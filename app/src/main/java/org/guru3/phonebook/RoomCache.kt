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

// Keep the namespace even when the last page expires.
@Entity
internal data class CacheEvent(val name: String, @PrimaryKey val id: Int = 1)

@Entity(indices = [Index(value = ["term", "sort", "number"], unique = true)])
internal data class CachedPage(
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

// Shares the single active CacheEvent, but never depends on a cached page.
@Entity(primaryKeys = ["extension"])
internal data class Favorite(@Embedded val entry: Entry, val savedAt: Long, val groupName: String = "")

// A timestamp without rows represents a successful empty download.
@Entity
internal data class CachedBook(val savedAt: Long, @PrimaryKey val id: Int = 1)

@Entity
internal data class BookEntry(@PrimaryKey val position: Int, @Embedded val entry: Entry)

@Entity
internal data class BookTag(@PrimaryKey val extension: String, val etag: String)

@Dao
internal interface CacheDao {
    @Query("SELECT name FROM CacheEvent WHERE id = 1")
    suspend fun event(): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setEvent(event: CacheEvent)

    @Query("SELECT * FROM CachedPage WHERE term = :term AND sort = :sort AND number = :number")
    suspend fun page(term: String, sort: String, number: Int): CachedPage?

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

    @Query("SELECT savedAt FROM CachedBook WHERE id = 1")
    suspend fun bookTime(): Long?

    @Query("SELECT extension, name, type, location FROM BookEntry ORDER BY position")
    suspend fun bookEntries(): List<Entry>

    @Query("SELECT * FROM BookTag")
    suspend fun bookTags(): List<BookTag>

    @Query("SELECT extension, name, type, location FROM BookEntry WHERE extension = :extension ORDER BY position LIMIT 1")
    suspend fun bookEntry(extension: String): Entry?

    @Insert
    suspend fun putBook(book: CachedBook)

    @Insert
    suspend fun putBookEntries(entries: List<BookEntry>)

    @Insert
    suspend fun putBookTags(tags: List<BookTag>)

    @Query("DELETE FROM BookTag")
    suspend fun deleteBookTags()

    @Query("DELETE FROM BookEntry")
    suspend fun deleteBookEntries()

    @Query("DELETE FROM CachedBook")
    suspend fun deleteBook()

    @Query("""
        SELECT e.extension, e.name, e.type, e.location, p.savedAt, '' AS groupName
        FROM CachedEntry e JOIN CachedPage p ON p.id = e.pageId
        WHERE (:after IS NULL OR p.savedAt > :after)
          AND (:extension IS NULL OR e.extension = :extension)
        ORDER BY p.savedAt DESC, p.id DESC, e.position
    """)
    suspend fun snapshots(after: Long?, extension: String?): List<Favorite>

    @Query("SELECT * FROM Favorite")
    suspend fun favorites(): List<Favorite>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putFavorites(favorites: List<Favorite>)

    @Query("UPDATE Favorite SET groupName = :group WHERE extension = :extension")
    suspend fun setFavoriteGroup(extension: String, group: String): Int

    @Query("DELETE FROM Favorite WHERE extension = :extension")
    suspend fun removeFavorite(extension: String): Int

    @Query("DELETE FROM Favorite")
    suspend fun deleteFavorites()

}

@Database(
    entities = [CacheEvent::class, CachedPage::class, CachedEntry::class, Favorite::class,
        CachedBook::class, BookEntry::class, BookTag::class],
    version = 5,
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

        @Synchronized
        fun get(context: Context): CacheDatabase =
            instance ?: Room.databaseBuilder(
                context.applicationContext, CacheDatabase::class.java, "phonebook.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build().also { instance = it }
    }
}

private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
private val byName = compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
    .thenBy { it.extension }

class RoomCache private constructor(
    private val db: CacheDatabase,
    private val now: () -> Long,
    private val ownsDatabase: Boolean
) : PageCache {
    internal constructor(db: CacheDatabase, now: () -> Long) : this(db, now, false)
    constructor(context: Context) : this(CacheDatabase.get(context), System::currentTimeMillis)

    companion object {
        fun privateSession(context: Context): RoomCache = RoomCache(
            Room.inMemoryDatabaseBuilder(context.applicationContext, CacheDatabase::class.java).build(),
            System::currentTimeMillis,
            ownsDatabase = true
        )
    }

    override fun close() {
        if (ownsDatabase) db.close()
    }

    private val dao = db.cacheDao()

    private suspend fun deleteBook() {
        dao.deleteBookTags()
        dao.deleteBookEntries()
        dao.deleteBook()
    }

    private suspend fun expire(): Long? {
        val cutoff = now() - WEEK_MS
        dao.expire(cutoff)
        val time = dao.bookTime() ?: return null
        if (time >= cutoff) return time
        deleteBook()
        return null
    }

    override suspend fun read(key: SearchKey): PhonebookPage? = db.withTransaction {
        expire()
        val page = dao.page(key.query, key.order, key.page) ?: return@withTransaction null
        dao.touch(page.id, dao.nextAccess())
        PhonebookPage(
            key, dao.entries(page.id), page.total, page.pages, page.savedAt, checkNotNull(dao.event())
        )
    }

    private suspend fun selectEvent(event: String): Boolean {
        val previous = dao.event()
        val changed = previous != null && previous != event
        if (changed) {
            dao.deletePages()
            deleteBook()
            dao.deleteFavorites()
        }
        if (previous != event) dao.setEvent(CacheEvent(event))
        return changed
    }

    private suspend fun refreshFavorites(entries: List<Entry>, savedAt: Long) {
        val existing = dao.favorites().filter { it.savedAt <= savedAt }
        val groups = existing.associate { it.entry.extension to it.groupName }
        val pending = existing.mapTo(mutableSetOf()) { it.entry.extension }
        if (pending.isEmpty()) return
        val updates = entries.mapNotNull {
            if (pending.remove(it.extension)) Favorite(it, savedAt, groups[it.extension].orEmpty()) else null
        }
        if (updates.isNotEmpty()) dao.putFavorites(updates)
    }

    override suspend fun book(): Book? = db.withTransaction {
        val time = expire() ?: return@withTransaction null
        val tags = dao.bookTags().associate { it.extension to it.etag }
        Book(checkNotNull(dao.event()), dao.bookEntries(), time, tags = tags)
    }

    override suspend fun saveBook(book: Book) = db.withTransaction {
        if (!selectEvent(book.event)) deleteBook()
        dao.putBook(CachedBook(book.savedAt))
        dao.putBookEntries(book.entries.mapIndexed { index, entry -> BookEntry(index, entry) })
        dao.putBookTags(book.tags.map { (extension, etag) -> BookTag(extension, etag) })
        refreshFavorites(book.entries, book.savedAt)
        expire()
        Unit
    }

    override suspend fun save(page: PhonebookPage): Boolean = db.withTransaction {
        val changed = selectEvent(page.event)
        val key = page.key
        val id = dao.put(CachedPage(
            key.query, key.order, key.page, page.total, page.pages, page.savedAt, dao.nextAccess()
        ))
        dao.putEntries(page.entries.mapIndexed { index, entry -> CachedEntry(id, index, entry) })
        val bookTime = expire()
        if (bookTime == null || page.savedAt > bookTime) refreshFavorites(page.entries, page.savedAt)
        dao.trim()
        changed
    }

    override suspend fun clear() = db.withTransaction {
        dao.deletePages()
        deleteBook()
    }

    override suspend fun setFavoriteGroup(event: String, extension: String, group: String) = db.withTransaction {
        if (dao.event() != event) return@withTransaction
        dao.setFavoriteGroup(extension, group.trim().take(40))
    }

    override suspend fun library(): Library = db.withTransaction {
        val time = expire()
        val book = if (time == null) emptyList() else dao.bookEntries()
        val updates = dao.snapshots(time, null).map { it.entry }
        val favoriteRows = dao.favorites()
        val favoriteGroups = favoriteRows
            .filter { it.groupName.isNotBlank() }
            .groupBy { it.groupName }
            .map { (name, rows) -> FavoriteGroup(name, rows.map { it.entry }.sortedWith(byName)) }
            .sortedBy { it.name.lowercase() }
        Library(
            event = dao.event().orEmpty(),
            entries = (updates + book).distinctBy { it.extension }.sortedWith(byName),
            favorites = favoriteRows.map { it.entry }.sortedWith(byName),
            bookSavedAt = time,
            bookCount = book.size,
            favoriteGroups = favoriteGroups
        )
    }

    override suspend fun toggleFavorite(event: String, entry: Entry) = db.withTransaction {
        if (dao.event() != event) return@withTransaction
        if (dao.removeFavorite(entry.extension) == 0) {
            val time = expire()
            val latest = dao.snapshots(time, entry.extension).firstOrNull()
                ?: time?.let { savedAt -> dao.bookEntry(entry.extension)?.let { Favorite(it, savedAt) } }
                ?: Favorite(entry, Long.MIN_VALUE)
            dao.putFavorites(listOf(latest))
        }
    }
}
