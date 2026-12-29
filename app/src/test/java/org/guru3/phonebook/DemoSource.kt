package org.guru3.phonebook

import kotlinx.coroutines.delay

object DemoSource : PhonebookSource {
    private const val PAGE_SIZE = 20
    private val directory = List(46) { i ->
        val service = listOf("Welcome desk", "Help desk", "Info desk", "Registration desk")[i % 4]
        Entry(
            (1000 + i).toString(), "$service ${i / 4 + 1}",
            listOf("DECT handset", "SIP telephone", "Callgroup")[i % 3],
            if (i % 5 == 0) "" else "Hall ${'A' + i % 6}"
        )
    } + Entry("0042", "Café", "SIP telephone", "Atrium")

    override suspend fun fetch(key: SearchKey): PhonebookPage {
        delay(300)
        val matches = directory.filter {
            it.extension.contains(key.query) || it.name.contains(key.query, true) ||
                it.location.contains(key.query, true)
        }
        val byField = compareBy<Entry> {
            when (key.order.removePrefix("-")) {
                "name" -> it.name
                "location" -> it.location
                "type" -> it.type
                else -> it.extension
            }
        }
        val sorted = matches.sortedWith(if (key.order.startsWith("-")) byField.reversed() else byField)
        return PhonebookPage(
            key, sorted.drop((key.page - 1) * PAGE_SIZE).take(PAGE_SIZE),
            matches.size, maxOf(1, (matches.size + PAGE_SIZE - 1) / PAGE_SIZE),
            System.currentTimeMillis(), "Example Camp"
        )
    }
}
