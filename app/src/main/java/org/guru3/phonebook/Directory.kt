package org.guru3.phonebook

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

interface PageCache {
    suspend fun book(): Book?
    suspend fun saveBook(book: Book)
    suspend fun setFavoriteGroup(event: String, extension: String, group: String)
    suspend fun moveFavorite(event: String, extension: String, targetExtension: String)
    fun close() {}
    suspend fun library(): Library
    suspend fun toggleFavorite(event: String, entry: Entry)
    suspend fun cachedEvents(): Set<String>
    suspend fun activateEvent(event: String): Boolean
    suspend fun discardEvent(event: String): Boolean
    suspend fun read(key: SearchKey): PhonebookPage?
    /** Returns true when the previous event was replaced. */
    suspend fun save(page: PhonebookPage): Boolean
    suspend fun clear()
}

class EventChanged : IOException()
class EventMissing : IOException()
class NotSaved : IOException()
class LoginRequired : IOException()
class InconsistentBook : IOException()

interface AccountSource {
    suspend fun login(username: String, password: String): PhonebookSource
    suspend fun ownExtensions(): List<OwnExtension> = throw IOException()
}

interface AccountSession {
    suspend fun ownExtensions(): List<OwnExtension>
    suspend fun logout(online: Boolean)
    fun discard()
}

fun interface BookSync {
    suspend fun sync(event: String, previous: Book?, report: (DownloadProgress) -> Unit): Book
}

class SyncRunning : IOException()

class Directory(
    private val cache: PageCache,
    private val sync: BookSync?,
    private val source: PhonebookSource
) {
    constructor(cache: PageCache, source: PhonebookSource) : this(cache, null, source)
    private val lock = Mutex()
    private val downloading = Mutex()
    private var generation = 0L

    suspend fun login(username: String, password: String): AccountSession {
        val account = source as? AccountSource ?: throw IOException()
        val authenticated = account.login(username, password)
        val accountApi = authenticated as? AccountSource
        return object : AccountSession {
            override suspend fun ownExtensions(): List<OwnExtension> =
                accountApi?.ownExtensions() ?: throw IOException()

            override suspend fun logout(online: Boolean) {
                try {
                    if (online) authenticated.logout()
                } finally {
                    authenticated.discardSession()
                }
            }

            override fun discard() { authenticated.discardSession() }
        }
    }

    fun close() {
        source.discardSession()
        cache.close()
    }

    suspend fun download(report: (DownloadProgress) -> Unit): Book =
        syncBook(null, report) ?: throw SyncRunning()

    suspend fun downloadEvent(event: String, report: (DownloadProgress) -> Unit): Book {
        if (event.isBlank()) throw IOException()
        val bookSync = sync ?: throw IOException()
        if (!downloading.tryLock()) throw SyncRunning()
        try {
            val (started, previous) = lock.withLock { generation to cache.book() }
            val result = try {
                bookSync.sync(event, previous?.takeIf { it.event == event }, report)
            } catch (e: EventMissing) {
                lock.withLock {
                    if (generation == started && cache.discardEvent(event)) generation++
                }
                throw e
            }
            if (result.event != event || result.entries.isEmpty()) throw InconsistentBook()
            lock.withLock {
                currentCoroutineContext().ensureActive()
                if (generation != started) throw EventChanged()
                cache.saveBook(result)
                generation++
            }
            return result
        } finally {
            downloading.unlock()
        }
    }

    suspend fun events(): List<String> =
        (sync as? EventCatalog)?.events() ?: throw IOException()

    suspend fun setFavoriteGroup(event: String, entry: Entry, group: String) = lock.withLock {
        cache.setFavoriteGroup(event, entry.extension, group)
    }

    suspend fun moveFavorite(event: String, extension: String, targetExtension: String) = lock.withLock {
        cache.moveFavorite(event, extension, targetExtension)
    }

    suspend fun cachedEvents(): Set<String> = lock.withLock {
        cache.cachedEvents()
    }

    suspend fun activateEvent(event: String): Boolean = lock.withLock {
        val activated = cache.activateEvent(event)
        if (activated) generation++
        activated
    }

    suspend fun discardEvent(event: String): Boolean = lock.withLock {
        val removed = cache.discardEvent(event)
        if (removed) generation++
        removed
    }

    // Automatic daily refreshes run only while the app is in the foreground.
    // Never start a new download or fall back to HTML pagination here.
    suspend fun refreshIfDue(
        now: Long,
        lastAttempt: Long? = null,
        report: (DownloadProgress) -> Unit = {}
    ): Boolean {
        if (sync == null) return false
        syncBook(now, report, lastAttempt) ?: return false
        return true
    }

    private suspend fun syncBook(
        now: Long?,
        report: (DownloadProgress) -> Unit,
        lastAttempt: Long? = null
    ): Book? {
        if (!downloading.tryLock()) return null
        try {
            val (started, previous) = lock.withLock { generation to cache.book() }
            // Skip a recent manual or attempted refresh.
            if (now != null && (previous == null ||
                now - maxOf(previous.savedAt, lastAttempt ?: 0L) < DAILY_REFRESH_INTERVAL_MS))
                return null
            val book = if (sync == null) downloadPages(report) else {
                // A manual download discovers the current event; automatic work
                // stays bound to the exact event the user already downloaded.
                val event = if (now == null) source.fetchDirectoryPage(1).event else previous!!.event
                val result = try {
                    sync.sync(event, previous?.takeIf { it.event == event }, report)
                } catch (e: EventMissing) {
                    lock.withLock {
                        if (generation == started && cache.discardEvent(event)) generation++
                    }
                    throw e
                }
                if (result.event != event || result.entries.isEmpty()) throw InconsistentBook()
                result
            }
            lock.withLock {
                currentCoroutineContext().ensureActive()
                if (generation != started) throw EventChanged()
                cache.saveBook(book)
                generation++
            }
            return book
        } finally {
            downloading.unlock()
        }
    }

    private suspend fun downloadPages(report: (DownloadProgress) -> Unit): Book {
        val first = source.fetchDirectoryPage(1)
        if (first.pages !in 1..5000 || first.total !in 0..100_000 ||
            first.pages != maxOf(1, (first.total + 19) / 20)) throw InconsistentBook()
        val entries = linkedMapOf<String, Entry>()
        for (number in 1..first.pages) {
            val page = if (number == 1) first else {
                delay(1000)
                source.fetchDirectoryPage(number)
            }
            if (page.event != first.event || page.total != first.total || page.pages != first.pages ||
                page.key.page != number || page.entries.size != minOf(20, first.total - entries.size))
                throw InconsistentBook()
            for (entry in page.entries) {
                if (entries.put(entry.extension, entry) != null) throw InconsistentBook()
            }
            report(DownloadProgress(number, first.pages))
        }
        return Book(first.event, entries.values.toList(), first.savedAt)
    }

    suspend fun library() = lock.withLock { cache.library() }

    suspend fun toggleFavorite(event: String, entry: Entry) = lock.withLock {
        cache.toggleFavorite(event, entry)
    }

    suspend fun clear() = lock.withLock {
        generation++
        cache.clear()
    }

    suspend fun lookup(key: SearchKey, refresh: Boolean, offline: Boolean): PhonebookPage {
        val started = lock.withLock {
            if (!refresh) {
                val hit = cache.read(key)
                val book = cache.book()
                if (book != null && (hit == null || hit.savedAt <= book.savedAt))
                    return book.search(key)
                if (hit != null) return hit
            }
            generation
        }
        if (offline) throw NotSaved()
        val page = source.fetch(key)
        currentCoroutineContext().ensureActive()
        lock.withLock {
            if (generation != started) throw EventChanged()
            // HTML searches only target the site's current event. Never let one
            // replace a different event explicitly selected through CardDAV.
            if (cache.book()?.event?.let { it != page.event } == true) throw EventChanged()
            if (cache.save(page)) {
                generation++
                if (key.page != 1) throw EventChanged()
            }
        }
        return page
    }
}
