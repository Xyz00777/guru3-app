package org.guru3.phonebook

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class CardDavTest {
    private fun response(href: String, prop: String) = """
        <response><href>$href</href><propstat><prop>$prop</prop>
        <status>HTTP/1.1 200 OK</status></propstat></response>
    """

    private fun discovery(href: String, name: String = "40C3") = response(href,
        "<displayname>$name</displayname><resourcetype><collection/><a:addressbook/></resourcetype>")

    private fun item(id: String, tag: String = "123", data: Boolean = false): String {
        val card = if (!data) "" else """<a:address-data>BEGIN:VCARD
VERSION:4.0
FN:Zoë\, A &amp; B
TEL;VALUE=uri:tel:$id
ADR:Room\; North\\South
 wing
END:VCARD</a:address-data>"""
        return response("/dav/40C3/$id", "<getetag>$tag</getetag>$card")
    }

    private fun MockWebServer.multi(body: String) {
        enqueue(MockResponse().setResponseCode(207).setBody(
            """<multistatus xmlns="DAV:" xmlns:a="urn:ietf:params:xml:ns:carddav">$body</multistatus>"""
        ))
    }

    @Test fun deltaReusesUnchangedDropsDeletedAndPreservesTypes() {
        MockWebServer().use { server ->
            val dav = CardDav(server.url("/dav"))
            val keep = Entry("01", "Keep", "DECT", "West")
            val previous = Book("40C3", listOf(keep, Entry("02", "Old", "SIP", ""),
                Entry("03", "Deleted", "SIP", "")), 1, mapOf("01" to "123", "02" to "122", "03" to "123"))
            val discovery = discovery("/dav/39C3", "39C3") + discovery(server.url("/dav/40C3").toString())
            val listing = response("/dav/40C3/", "<getetag>collection</getetag>") +
                item("01") + item("02") + item("04", "&quot;opaque&amp;tag&quot;")
            server.multi(discovery)
            server.multi(listing)
            server.multi(item("04", "&quot;opaque&amp;tag&quot;", true) + item("02", data = true))
            val progress = mutableListOf<DownloadProgress>()
            val book = runBlocking { dav.sync("40C3", previous) { progress.add(it) } }
            assertEquals(listOf(keep, Entry("02", "Zoë, A & B", "SIP", "Room; North\\Southwing"),
                Entry("04", "Zoë, A & B", "", "Room; North\\Southwing")), book.entries)
            assertEquals(mapOf("01" to "123", "02" to "123", "04" to "\"opaque&tag\""), book.tags)
            assertEquals(listOf(DownloadProgress(1, 3), DownloadProgress(3, 3)), progress)
            for (path in listOf("/dav", "/dav/40C3")) {
                val request = server.takeRequest()
                assertEquals("PROPFIND", request.method)
                assertEquals(path, request.path)
                assertEquals("1", request.getHeader("Depth"))
                assertNull(request.getHeader("Authorization"))
                assertNull(request.getHeader("Cookie"))
            }
            val report = server.takeRequest()
            assertEquals("REPORT", report.method)
            assertEquals("/dav/40C3", report.path)
            val xml = report.body.readUtf8()
            assertTrue("addressbook-multiget" in xml && "/dav/40C3/02" in xml && "/dav/40C3/04" in xml)
            assertFalse("/01" in xml || "/03" in xml)

            server.multi(discovery)
            server.multi(listing)
            val same = runBlocking { dav.sync("40C3", book) {} }
            assertEquals(book.entries, same.entries)
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun splitLargeReportsAndCountContacts() {
        MockWebServer().use { server ->
            server.multi(discovery("/dav/40C3"))
            server.multi((1..251).joinToString("") { item("$it") })
            server.multi((1..250).joinToString("") { item("$it", data = true) })
            server.multi(item("251", data = true))
            val counts = mutableListOf<DownloadProgress>()
            val result = runBlocking {
                CardDav(server.url("/dav")).sync("40C3", null) { counts.add(it) }
            }
            assertEquals(251, result.entries.size)
            assertEquals(listOf(0, 250, 251).map { DownloadProgress(it, 251) }, counts)
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun discoveryRequiresUniqueExactAddressBookWithinRoot() {
        val valid = discovery("/dav/40C3")
        for (body in listOf(discovery("/dav/40C3", "40c3"), discovery("/dav/other"),
            discovery("https://example.invalid/dav/40C3"), discovery("/other/40C3"),
            valid.replace("<a:addressbook/>", ""), valid + valid)) {
            MockWebServer().use { server ->
                server.multi(body)
                server.enqueue(MockResponse().setResponseCode(500))
                assertThrows(IOException::class.java) {
                    runBlocking { CardDav(server.url("/dav")).sync("40C3", null) {} }
                }
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun invalidListingNeverStartsAReport() {
        val valid = item("01")
        for (body in listOf("", valid + valid, valid.replace("123", ""),
            valid.replace("200 OK", "404 Not Found"), valid.replace("/40C3/", "/40C3/../40C3/"),
            valid.replace("/dav/", "https://example.invalid/dav/"))) {
            MockWebServer().use { server ->
                server.multi(discovery("/dav/40C3"))
                server.multi(body)
                server.enqueue(MockResponse().setResponseCode(500))
                assertThrows(IOException::class.java) {
                    runBlocking { CardDav(server.url("/dav")).sync("40C3", null) {} }
                }
                assertEquals(2, server.requestCount)
            }
        }
    }

    @Test fun rejectPartialDuplicateOrInconsistentReports() {
        val valid = item("01", data = true)
        for (body in listOf("", valid + valid, item("02", data = true), item("01", "changed", true),
            valid.replace("tel:01", "tel:02"), valid.replace("END:VCARD", ""),
            valid.replace("200 OK", "404 Not Found"), valid.replace("/40C3/", "/39C3/"))) {
            MockWebServer().use { server ->
                server.multi(discovery("/dav/40C3"))
                server.multi(item("01"))
                server.multi(body)
                assertThrows(IOException::class.java) {
                    runBlocking { CardDav(server.url("/dav")).sync("40C3", null) {} }
                }
            }
        }
    }

    @Test fun eventsDiscoversDynamicAddressBooksAndSortsCaseInsensitively() {
        MockWebServer().use { server ->
            server.multi(
                discovery("/dav/EPVPN", "EPVPN") +
                    discovery("/dav/NewEvent27", "NewEvent27") +
                    discovery("/dav/40C3") +
                    discovery("/dav/alpha", "alpha")
            )
            val names = runBlocking { CardDav(server.url("/dav")).events() }
            assertEquals(listOf("40C3", "alpha", "EPVPN", "NewEvent27"), names)
            assertEquals(1, server.requestCount)
            val request = server.takeRequest()
            assertEquals("PROPFIND", request.method)
            assertEquals("/dav", request.path)
            assertEquals("1", request.getHeader("Depth"))
            assertNull(request.getHeader("Authorization"))
            assertNull(request.getHeader("Cookie"))
            val xml = request.body.readUtf8()
            assertTrue("displayname" in xml && "resourcetype" in xml)
        }
    }

    @Test fun invalidEventListingsAreRejected() {
        val valid = discovery("/dav/40C3")
        val malformed = listOf(
            valid.replace("<displayname>40C3</displayname>", "<displayname>   </displayname>"),
            valid.replace("<displayname>40C3</displayname>", "<displayname>41C3</displayname>"),
            discovery("/dav/40c3", "40c3") + valid,
            valid + valid,
            discovery("/dav/other"),
            discovery("https://example.invalid/dav/40C3"),
            discovery("/dav/../40C3"),
            discovery("/dav/a%2Fb", "a/b"),
            valid.replace("<a:addressbook/>", "")
        )
        for (body in malformed) {
            MockWebServer().use { server ->
                server.multi(body)
                server.enqueue(MockResponse().setResponseCode(500))
                assertThrows(IOException::class.java) {
                    runBlocking { CardDav(server.url("/dav")).events() }
                }
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun missingSelectedEventIsReportedDistinctly() {
        MockWebServer().use { server ->
            server.multi(discovery("/dav/Other", "Other"))
            try {
                runBlocking { CardDav(server.url("/dav")).sync("40C3", null) {} }
                fail("Expected EventMissing")
            } catch (_: EventMissing) { }
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun cancellationStopsInFlightDiscovery() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            runBlocking {
                val job = launch(kotlinx.coroutines.Dispatchers.Default) {
                    CardDav(server.url("/dav")).sync("40C3", null) { fail() }
                }
                assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                job.cancelAndJoin()
                assertTrue(job.isCancelled)
            }
            assertEquals(1, server.requestCount)
        }
    }
}
