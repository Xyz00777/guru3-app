package org.guru3.phonebook

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ExtensionSortTest {
    private val entries = listOf("1248", "13003", "13006", "2103", "1066", "10482")
        .map { Entry(it, "Name $it", "DECT", "") }
    private val book = Book("Test Camp", entries, 100)

    @Test fun localExtensionSortUsesNumberAndLength() = runBlocking {
        val ascending = book.search(SearchKey(""))
        assertEquals(
            listOf("1066", "1248", "2103", "10482", "13003", "13006"),
            ascending.entries.map { it.extension }
        )
        val descending = book.search(SearchKey("", "-extension"))
        assertEquals(
            listOf("13006", "13003", "10482", "2103", "1248", "1066"),
            descending.entries.map { it.extension }
        )
    }

    @Test fun leadingZerosDoNotTurnNumbersIntoText() {
        assertEquals(
            listOf("42", "0042", "999", "1000"),
            listOf("1000", "0042", "999", "42").sortedWith(Comparator(::compareExtensions))
        )
    }

    @Test fun defaultSortFieldChoosesExtensionOrName() {
        val mixed = listOf(
            Entry("0102", "Zulu", "SIP", ""),
            Entry("0042", "alpha", "DECT", ""),
            Entry("1000", "Beta", "SIP", "")
        )
        assertEquals(listOf("0042", "0102", "1000"),
            sortEntries(mixed, SortField.EXTENSION).map { it.extension })
        assertEquals(listOf("alpha", "Beta", "Zulu"),
            sortEntries(mixed, SortField.NAME).map { it.name })
    }
}
