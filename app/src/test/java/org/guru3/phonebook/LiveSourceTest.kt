package org.guru3.phonebook

import kotlinx.coroutines.CoroutineStart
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

class LiveSourceTest {
    private val key = SearchKey("desk")

    private fun row(number: String = "0007", location: String? = "Halle Süd") = """
        <tr><td><a href="tel:$number">$number</a></td>
        <td>Zoë &amp; 李</td><td>DECT handset</td>
        ${location?.let { "<td>$it</td>" }.orEmpty()}</tr>
    """

    private fun html(total: Int = 1, rows: String = row(), pager: String? = null) = """
        <main><h1>Phonebook of Test &amp; Camp</h1>
        <p class="text-info">$total extensions found.</p>
        <table id="phonebook"><thead><tr><th>Extension</th><th>Name</th>
        <th>Type</th><th>Location</th></tr></thead><tbody>$rows</tbody></table>
        ${pager?.let { """<ul class="pagination"><li><a>Previous</a></li>
            <li><a class="page-link"> $it</a></li><li><a>Next</a></li></ul>""" }.orEmpty()}
        </main>
    """

    @Test fun singlePagePreservesTextNumbersAndRowOrder() {
        val rows = row() + row("0010", null) + row("0011", "")
        val page = parsePhonebook(key, html(3, rows))
        assertEquals("Test & Camp", page.event)
        assertEquals(1, page.pages)
        assertEquals(3, page.total)
        assertEquals(Entry("0007", "Zoë & 李", "DECT handset", "Halle Süd"), page.entries.first())
        assertEquals(listOf("0007", "0010", "0011"), page.entries.map { it.extension })
        assertTrue(page.entries.drop(1).all { it.location.isEmpty() })
        assertTrue(page.savedAt > 0)
    }

    @Test fun emptyRequiresExplicitCountAndEmptyTable() {
        val empty = html(0, "")
        val page = parsePhonebook(key, empty)
        assertEquals(0, page.total)
        assertEquals(1, page.pages)
        assertTrue(page.entries.isEmpty())
        listOf(
            "<h1>Login</h1><form><input type=password></form>",
            "<h1>No active event</h1>",
            empty.replace("Phonebook of Test &amp; Camp", "Phonebook of "),
            empty.replace("0 extensions found.", "Unavailable"),
            empty.replace("phonebook", "other"),
            html(0), html(1, ""), html(rows = row().replace("tel:", "https:")),
            html(rows = row().replace("tel:0007", "tel:1234"))
        ).forEach { assertThrows(IOException::class.java) { parsePhonebook(key, it) } }
    }

    @Test fun paginationMustMatchRequestedPageCountAndRows() {
        val rows = (1..20).joinToString("") { row(it.toString()) }
        val first = parsePhonebook(key, html(21, rows, "1 / 2"))
        assertEquals(2, first.pages)
        assertEquals(20, first.entries.size)
        val second = key.copy(page = 2)
        listOf(
            html(21), html(21, pager = "1 / 2"), html(21, pager = "2 / 3"),
            html(21, pager = "broken"), html(22, pager = "2 / 2"), html()
        ).forEach { assertThrows(IOException::class.java) { parsePhonebook(second, it) } }
    }

    @Test fun repeatedSearchNextBackAndRefreshUseThreeGets() {
        MockWebServer().use { server ->
            val first = html(21, (1..20).joinToString("") { row(it.toString()) }, "1 / 2")
            for (body in listOf(first, html(21, pager = "2 / 2"), first))
                server.enqueue(MockResponse().setBody(body))
            val directory = Directory(FakeCache(), LiveSource(server.url("/event.php/phonebook")))
            runBlocking {
                for (number in listOf(1, 1, 2, 1)) {
                    directory.lookup(key.copy(page = number), refresh = false, offline = false)
                }
                directory.lookup(key, refresh = true, offline = false)
            }
            assertEquals(3, server.requestCount)
            assertEquals(listOf("1", "2", "1"), List(3) {
                server.takeRequest().requestUrl!!.queryParameter("page")
            })
        }
    }

    @Test fun sendsOneEncodedGetForLastPage() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(html(21, pager = "2 / 2")))
            val source = LiveSource(server.url("/event.php/phonebook"))
            val search = SearchKey("00 +&?#  東京", "-location", 2)
            val page = runBlocking { source.fetch(search.copy(query = " ${search.query} ")) }
            assertEquals(search, page.key)
            assertEquals(21, page.total)
            assertEquals(1, page.entries.size)
            assertEquals(1, server.requestCount)
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            val url = request.requestUrl!!
            assertEquals("/event.php/phonebook", url.encodedPath)
            assertEquals(3, url.querySize)
            assertEquals(search.query, url.queryParameter("q"))
            assertEquals("-location", url.queryParameter("order"))
            assertEquals("2", url.queryParameter("page"))
        }
    }

    @Test fun rejectsRedirectErrorsAndInvalidHtmlWithoutFollowUps() {
        listOf(
            MockResponse().setResponseCode(302).setHeader("Location", "/login"),
            MockResponse().setResponseCode(503).setHeader("Retry-After", "0"),
            MockResponse().setResponseCode(500).setBody(html()),
            MockResponse().setBody("<h1>Login</h1>")
        ).forEach { response ->
            MockWebServer().use { server ->
                server.enqueue(response)
                server.enqueue(MockResponse().setBody(html()))
                val source = LiveSource(server.url("/event.php/phonebook"))
                assertThrows(IOException::class.java) { runBlocking { source.fetch(key) } }
                assertEquals(1, server.requestCount)
            }
        }
    }

    private fun loginForm() = MockResponse()
        .setHeader("Set-Cookie", "csrftoken=initial; Path=/; HttpOnly")
        .addHeader("Set-Cookie", "sessionid=anonymous; Path=/; HttpOnly")
        .setBody("""<form method="POST" class="form-signin">
            <input type="hidden" name="csrfmiddlewaretoken" value="masked">
            <input name="username"><input name="password" type="password">
            <input type="hidden" name="next" value=""></form>""")

    private fun ownRow(
        number: String, name: String, type: String, listed: Boolean, actions: String = ""
    ): String {
        val icon = if (listed) {
            """<span class="oi oi-eye" title="Listed in Phonebook" aria-hidden="true"></span>"""
        } else {
            """<span class="oi oi-shield" title="Not in Phonebook" aria-hidden="true"></span>"""
        }
        return """<tr><td>$icon<a href="tel:$number">$number</a></td>
            <td>$name</td><td>$type</td><td>$actions</td></tr>"""
    }

    private fun ownPage(groups: List<Pair<String, String>>, user: String? = "testuser"): String {
        val heading = if (user == null) "Extension overview" else "Extension overview for $user"
        val tables = groups.joinToString("") { (event, rows) ->
            """<h3>$event</h3><table class="table table-striped">
                <thead><tr><th>Extension</th><th>Name</th><th>Type</th>
                <th>Actions</th></tr></thead><tbody>$rows</tbody></table>"""
        }
        return """<!DOCTYPE html><html><body><main><h1>$heading</h1>$tables
            <script>$('[data-toggle="popover"]').popover()</script></main></body></html>"""
    }

    private fun signedIn(id: String) = MockResponse().setResponseCode(302)
        .setHeader("Location", "/event.php/phonebook")
        .addHeader("Set-Cookie", "sessionid=$id; Path=/; HttpOnly")
        .addHeader("Set-Cookie", "csrftoken=rotated; Path=/; HttpOnly")

    @Test fun loginUsesFormTokenAndIsolatesSessionsEvenWhenLogoutFails() {
        MockWebServer().use { server ->
            val guest = LiveSource(server.url("/event.php/phonebook"))
            for (id in listOf("first", "second")) {
                server.enqueue(loginForm())
                server.enqueue(signedIn(id))
            }
            server.enqueue(MockResponse().setBody(html()))
            server.enqueue(MockResponse().setBody(html()))
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(MockResponse().setBody(html()))
            runBlocking {
                val first = guest.login("test+user", "a&b")
                val second = guest.login("other", "example")
                guest.fetch(key)
                first.fetchDirectoryPage(1)
                assertThrows(IOException::class.java) { runBlocking { first.logout() } }
                first.logout()
                second.fetch(key)
                assertThrows(LoginRequired::class.java) { runBlocking { first.fetch(key) } }
            }
            assertEquals(8, server.requestCount)
            repeat(2) { index ->
                val get = server.takeRequest()
                assertEquals("GET", get.method)
                assertEquals("/accounts/login", get.path)
                assertNull(get.getHeader("Cookie"))
                val post = server.takeRequest()
                assertEquals("POST", post.method)
                assertEquals(get.path, post.path)
                assertEquals(get.requestUrl.toString(), post.getHeader("Referer"))
                assertEquals("csrftoken=initial; sessionid=anonymous", post.getHeader("Cookie"))
                val form = post.body.readUtf8()
                assertTrue(form.contains("csrfmiddlewaretoken=masked"))
                if (index == 0) {
                    assertTrue(form.contains("username=test%2Buser"))
                    assertTrue(form.contains("password=a%26b"))
                }
            }
            assertNull(server.takeRequest().getHeader("Cookie"))
            assertTrue(server.takeRequest().getHeader("Cookie")!!.contains("sessionid=first"))
            val logout = server.takeRequest()
            assertEquals("POST", logout.method)
            assertEquals("/accounts/logout/", logout.path)
            assertTrue(logout.getHeader("Cookie")!!.contains("sessionid=first"))
            assertEquals("csrfmiddlewaretoken=rotated", logout.body.readUtf8())
            assertTrue(server.takeRequest().getHeader("Cookie")!!.contains("sessionid=second"))
        }
    }

    @Test fun accountSessionLeavesPublicPhonebookUsableWithoutSessionCookies() {
        MockWebServer().use { server ->
            server.enqueue(loginForm())
            server.enqueue(signedIn("test-session"))
            server.enqueue(MockResponse().setBody(ownPage(listOf(
                "Test Camp" to ownRow("0007", "Desk", "DECT", true)
            ))))
            server.enqueue(MockResponse().setBody(html()))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/"))
            val public = FakeCache()
            val guest = Directory(public, LiveSource(server.url("/event.php/phonebook")))
            runBlocking {
                val session = guest.login("tester", "example")
                assertEquals(listOf(
                    OwnExtension("Test Camp", Entry("0007", "Desk", "DECT", ""), true)
                ), session.ownExtensions())
                val page = guest.lookup(key, refresh = false, offline = false)
                assertEquals("0007", page.entries.single().extension)
                assertEquals("Test & Camp", public.library().event)
                assertEquals(listOf("0007"), public.library().entries.map { it.extension })
                session.logout(online = true)
                assertNull(public.book())
                assertEquals(listOf("0007"), public.library().entries.map { it.extension })
            }
            assertEquals(5, server.requestCount)
            repeat(2) { server.takeRequest() }
            val own = server.takeRequest()
            assertEquals("GET", own.method)
            assertEquals("/extension/my", own.path)
            assertTrue(own.getHeader("Cookie")!!.contains("sessionid=test-session"))
            val publicRequest = server.takeRequest()
            assertEquals("GET", publicRequest.method)
            assertEquals("/event.php/phonebook", publicRequest.requestUrl!!.encodedPath)
            assertEquals("desk", publicRequest.requestUrl!!.queryParameter("q"))
            assertNull(publicRequest.getHeader("Cookie"))
            val logout = server.takeRequest()
            assertEquals("POST", logout.method)
            assertEquals("/accounts/logout/", logout.path)
            assertTrue(logout.getHeader("Cookie")!!.contains("sessionid=test-session"))
        }
    }

    @Test fun rejectsWrongPasswordMissingSessionAndForeignRedirect() {
        MockWebServer().use { server ->
            val source = LiveSource(server.url("/event.php/phonebook"))
            val foreign = server.url("/").newBuilder().scheme("https").build()
            for (failure in listOf(
                loginForm(),
                signedIn("anonymous"),
                MockResponse().setResponseCode(302).setHeader("Location", "/"),
                signedIn("unused").setHeader("Location", foreign),
                signedIn("unused").setHeader("Location", "/accounts/login")
            )) {
                server.enqueue(loginForm())
                server.enqueue(failure)
                assertThrows(IOException::class.java) { runBlocking { source.login("test", "wrong") } }
            }
            server.enqueue(MockResponse().setBody("<form method=post></form>"))
            assertThrows(IOException::class.java) { runBlocking { source.login("test", "wrong") } }
            assertEquals(11, server.requestCount)
        }
    }

    @Test fun onlyLocalLoginRedirectsSignalLoginRequired() {
        MockWebServer().use { server ->
            val source = LiveSource(server.url("/event.php/phonebook"))
            for (path in listOf("/accounts/login/?next=/event.php/phonebook", "/accounts/login.lsp")) {
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", path))
                assertThrows(LoginRequired::class.java) { runBlocking { source.fetch(key) } }
            }
            server.enqueue(MockResponse().setResponseCode(302)
                .setHeader("Location", server.url("/accounts/login/").newBuilder().scheme("https").build()))
            val failure = assertThrows(IOException::class.java) { runBlocking { source.fetch(key) } }
            assertFalse(failure is LoginRequired)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun onlyExplicitDirectoryPageAllowsEmptyQuery() {
        MockWebServer().use { server ->
            val source = LiveSource(server.url("/event.php/phonebook"))
            assertThrows(IOException::class.java) { runBlocking { source.fetch(SearchKey(" ")) } }
            assertThrows(IOException::class.java) { runBlocking { source.fetchDirectoryPage(0) } }
            server.enqueue(MockResponse().setBody(html(21, pager = "2 / 2")))
            val page = runBlocking { source.fetchDirectoryPage(2) }
            assertEquals(SearchKey("", "extension", 2), page.key)
            assertEquals(1, server.requestCount)
            assertEquals("/event.php/phonebook?q=&order=extension&page=2", server.takeRequest().path)
        }
    }

    @Test fun ownExtensionsRequiresLoginAndParsesGroupedRowsWithSessionCookie() {
        MockWebServer().use { server ->
            val firstEvent = ownRow("0007", "Zoë &amp; 李", "DECT &amp; SIP", true,
                """<a href="/extension/1"><span class="oi oi-pencil" title="Edit"></span></a>""")
            val secondEvent = ownRow("0010", "Desk", "SIP", false) +
                ownRow("0011", "Gate", "DECT", true)
            server.enqueue(loginForm())
            server.enqueue(signedIn("test-session"))
            server.enqueue(MockResponse().setBody(ownPage(listOf(
                "Test &amp; Camp" to firstEvent,
                "Other Event" to secondEvent
            ))))
            val guest = LiveSource(server.url("/event.php/phonebook"))
            assertThrows(LoginRequired::class.java) { runBlocking { guest.ownExtensions() } }
            assertEquals(0, server.requestCount)
            val session = runBlocking { guest.login("tester", "example") }
            val list = runBlocking { (session as AccountSource).ownExtensions() }
            assertEquals(listOf(
                OwnExtension("Test & Camp", Entry("0007", "Zoë & 李", "DECT & SIP", ""), true),
                OwnExtension("Other Event", Entry("0010", "Desk", "SIP", ""), false),
                OwnExtension("Other Event", Entry("0011", "Gate", "DECT", ""), true)
            ), list)
            assertEquals(3, server.requestCount)
            repeat(2) { server.takeRequest() }
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/extension/my", request.path)
            assertNull(request.requestUrl!!.query)
            assertNull(request.getHeader("Authorization"))
            assertTrue(request.getHeader("Cookie")!!.contains("sessionid=test-session"))
            assertTrue(request.getHeader("Cookie")!!.contains("csrftoken=rotated"))
            session.discardSession()
            assertThrows(LoginRequired::class.java) {
                runBlocking { (session as AccountSource).ownExtensions() }
            }
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun ownExtensionsMapsLoginRedirectsToLoginRequiredAndRejectsOthers() {
        val cases = listOf(
            MockResponse().setResponseCode(302).setHeader("Location", "/accounts/login/?next=/extension/my") to true,
            MockResponse().setResponseCode(302).setHeader("Location", "/accounts/login.lsp") to true,
            MockResponse().setResponseCode(302).setHeader("Location", "/") to false,
            MockResponse().setResponseCode(302).setHeader("Location", "https://example.invalid/extension/my") to false,
            MockResponse().setResponseCode(503).setHeader("Retry-After", "0") to false,
            MockResponse().setResponseCode(200).setBody("<h1>Login</h1>") to false
        )
        for ((response, loginRequired) in cases) {
            MockWebServer().use { server ->
                server.enqueue(loginForm())
                server.enqueue(signedIn("test-session"))
                server.enqueue(response)
                server.enqueue(MockResponse().setBody(ownPage(emptyList())))
                val guest = LiveSource(server.url("/event.php/phonebook"))
                val session = runBlocking { guest.login("tester", "example") }
                val failure = assertThrows(IOException::class.java) {
                    runBlocking { (session as AccountSource).ownExtensions() }
                }
                assertEquals(loginRequired, failure is LoginRequired)
                assertEquals(3, server.requestCount)
                repeat(2) { server.takeRequest() }
                val own = server.takeRequest()
                assertEquals("GET", own.method)
                assertEquals("/extension/my", own.path)
                assertTrue(own.getHeader("Cookie")!!.contains("sessionid=test-session"))
                assertTrue(own.getHeader("Cookie")!!.contains("csrftoken=rotated"))
            }
        }
    }

    @Test fun ownExtensionsEmptyStateAndInvalidMarkup() {
        assertTrue(parseOwnExtensions(ownPage(emptyList())).isEmpty())
        assertTrue(parseOwnExtensions(ownPage(emptyList(), user = null)).isEmpty())
        val icon = """<span class="oi oi-eye" title="Listed in Phonebook" aria-hidden="true"></span>"""
        val row = ownRow("0007", "Zoë &amp; 李", "DECT", true)
        val page = ownPage(listOf("Test &amp; Camp" to row))
        assertEquals(listOf(OwnExtension("Test & Camp", Entry("0007", "Zoë & 李", "DECT", ""), true)),
            parseOwnExtensions(page))
        val duplicateHeading = ownPage(listOf(
            "Event" to row,
            "Event" to ownRow("0008", "B", "SIP", false)
        ))
        val invalid = listOf(
            "<h1>Login</h1>",
            "<h1>Extension overview for </h1>",
            "<h1>Extension overview</h1><table><tbody>$row</tbody></table>",
            "<h1>Extension overview</h1><h3>Event</h3>",
            page.replace("<tbody>", "").replace("</tbody>", ""),
            page.replace("<h3>Test &amp; Camp</h3>", "<h3> </h3>"),
            page.replace("</h3>", "</h3><p>between</p>"),
            page.replace("</h3>", "</h3><h3>Other</h3>"),
            page.replace(row, row.replace("<td></td>", "")),
            page.replace(row, row.replace("</tr>", "<td>extra</td></tr>")),
            page.replace(row, row.replace("tel:0007", "mailto:0007")),
            page.replace(row, row.replace(">0007</a>", ">0008</a>")),
            page.replace(row, row.replace(icon, "")),
            page.replace(row, row.replace("Listed in Phonebook", "Not in Phonebook")),
            page.replace(row, row.replace(icon,
                icon + """<span class="oi oi-shield" title="Not in Phonebook"></span>""")),
            page.replace(row, row.replace("<td>DECT</td>", "<td> </td>")),
            page.replace("<tbody>", "<tbody>stray"),
            ownPage(listOf("Event" to "")),
            duplicateHeading,
            """<!DOCTYPE html [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>""" + page
        )
        invalid.forEach { html ->
            assertThrows(IOException::class.java) { parseOwnExtensions(html) }
        }
    }

    @Test fun cancelsPendingFetch() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val source = LiveSource(server.url("/event.php/phonebook"))
            runBlocking {
                val job = launch(start = CoroutineStart.UNDISPATCHED) { source.fetch(key) }
                assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                job.cancelAndJoin()
                assertTrue(job.isCancelled)
            }
            assertEquals(1, server.requestCount)
        }
    }
}
