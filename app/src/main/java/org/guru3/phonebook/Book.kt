package org.guru3.phonebook

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class DownloadProgress(val loaded: Int = 0, val pages: Int = 0)
data class Book(val event: String, val entries: List<Entry>, val savedAt: Long,
    val tags: Map<String, String> = emptyMap())

// Extensions sort numerically, using the significant digit length before the
// value so 1248 and 2103 come before 13003 and 13006.
internal fun compareExtensions(first: String, second: String): Int {
    val firstDigits = first.isNotEmpty() && first.all { it in '0'..'9' }
    val secondDigits = second.isNotEmpty() && second.all { it in '0'..'9' }
    if (firstDigits != secondDigits) return if (firstDigits) -1 else 1
    if (!firstDigits) return first.compareTo(second)
    val firstValue = first.trimStart('0')
    val secondValue = second.trimStart('0')
    if (firstValue.length != secondValue.length)
        return firstValue.length.compareTo(secondValue.length)
    val value = firstValue.compareTo(secondValue)
    if (value != 0) return value
    val length = first.length.compareTo(second.length)
    return if (length != 0) length else first.compareTo(second)
}

internal fun compareEntriesByName(first: Entry, second: Entry): Int {
    val byName = String.CASE_INSENSITIVE_ORDER.compare(first.name, second.name)
    return if (byName != 0) byName else compareExtensions(first.extension, second.extension)
}

internal val compareByName = Comparator<Entry>(::compareEntriesByName)

internal fun sortEntries(entries: List<Entry>, field: SortField): List<Entry> = when (field) {
    SortField.EXTENSION -> entries.sortedWith(Comparator { first, second ->
        compareExtensions(first.extension, second.extension)
    })
    SortField.NAME -> entries.sortedWith(compareByName)
}

// GURU3 also matches vanity numbers, e.g. HELP → 4357.
private fun keypad(term: String) = buildString {
    for (c in term.uppercase()) when (c) {
        in '0'..'9' -> append(c)
        in 'A'..'Z' -> append("22233344455566677778889999"[c - 'A'])
    }
}

internal suspend fun Book.search(key: SearchKey): PhonebookPage = withContext(Dispatchers.Default) {
    val term = key.query.trim()
    val digits = keypad(term)
    val matches = entries.filter {
        it.extension.contains(term) || it.name.contains(term, ignoreCase = true) ||
            it.location.contains(term, ignoreCase = true) ||
            (digits.isNotEmpty() && it.extension.contains(digits))
    }
    val field = key.order.removePrefix("-")
    val comparator = when (field) {
        "extension" -> Comparator<Entry> { first, second ->
            compareExtensions(first.extension, second.extension)
        }
        "name" -> compareByName
        else -> compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) {
            when (field) {
                "location" -> it.location
                "type" -> it.type
                else -> it.extension
            }
        }.thenComparator { first, second ->
            compareExtensions(first.extension, second.extension)
        }
    }
    val pages = maxOf(1, (matches.size + 19) / 20)
    if (key.page !in 1..pages) throw NotSaved()
    val sorted = matches.sortedWith(if (key.order.startsWith("-")) comparator.reversed() else comparator)
    PhonebookPage(key, sorted.drop((key.page - 1) * 20).take(20), matches.size, pages, savedAt, event)
}
