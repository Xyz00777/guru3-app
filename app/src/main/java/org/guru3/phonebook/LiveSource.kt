package org.guru3.phonebook

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class LiveSource private constructor(
    private val endpoint: HttpUrl,
    private val session: SessionCookies?
) : PhonebookSource, AccountSource {
    internal constructor(endpoint: HttpUrl) : this(endpoint, null)
    constructor() : this("https://guru3.eventphone.de/event.php/phonebook".toHttpUrl())

    private val client = OkHttpClient.Builder()
        .cookieJar(session ?: CookieJar.NO_COOKIES)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .addNetworkInterceptor { chain ->
            // Reject errors before OkHttp can follow up a 503 with Retry-After: 0.
            val response = chain.proceed(chain.request())
            if (response.code != 200 && !response.isRedirect) {
                response.close()
                throw IOException("Phonebook HTTP ${response.code}")
            }
            response
        }
        .build()

    override suspend fun login(username: String, password: String): PhonebookSource {
        val cookies = SessionCookies(endpoint)
        val source = LiveSource(endpoint, cookies)
        var authenticated = false
        try {
            val login = endpoint.resolve("/accounts/login")!!
            val token = source.execute(Request.Builder().url(login).build()) { response ->
                if (response.isRedirect || cookies.value(login, "csrftoken") == null) loginFailed()
                val form = Jsoup.parse(response.body?.string() ?: loginFailed())
                    .select("form[method=post] input[name=csrfmiddlewaretoken]").singleOrNull()
                form?.attr("value")?.takeIf { it.isNotBlank() } ?: loginFailed()
            }
            val anonymousSession = cookies.value(endpoint, "sessionid")
            val body = FormBody.Builder()
                .add("csrfmiddlewaretoken", token)
                .add("username", username)
                .add("password", password)
                .add("next", endpoint.encodedPath)
                .build()
            val request = Request.Builder().url(login).header("Referer", login.toString()).post(body).build()
            source.execute(request) { response ->
                if (response.code !in listOf(302, 303) ||
                    response.redirectPath() !in listOf("/", endpoint.encodedPath) ||
                    response.headers("Set-Cookie").none { it.startsWith("sessionid=") } ||
                    cookies.value(endpoint, "sessionid").let { it == null || it == anonymousSession }
                ) loginFailed()
            }
            authenticated = true
            return source
        } finally {
            if (!authenticated) cookies.discard()
        }
    }

    override fun discardSession() { session?.discard() }

    override suspend fun logout() {
        val cookies = session ?: return
        try {
            val logout = endpoint.resolve("/accounts/logout/")!!
            if (cookies.value(logout, "sessionid") == null) return
            val csrf = cookies.value(logout, "csrftoken") ?: throw IOException()
            val body = FormBody.Builder().add("csrfmiddlewaretoken", csrf).build()
            val request = Request.Builder().url(logout).header("Referer", logout.toString()).post(body).build()
            execute(request) { response ->
                if (response.isRedirect) response.redirectPath()
                Unit
            }
        } finally {
            cookies.discard()
        }
    }

    override suspend fun ownExtensions(): List<OwnExtension> {
        val cookies = session ?: throw LoginRequired()
        if (cookies.value(endpoint, "sessionid") == null) throw LoginRequired()
        val url = endpoint.resolve("/extension/my") ?: throw IOException("Invalid extension page URL")
        return execute(Request.Builder().url(url).build()) { response ->
            if (response.isRedirect) {
                if (loginPath.matches(response.redirectPath())) throw LoginRequired()
                invalidOwnExtensions()
            }
            parseOwnExtensions(response.body?.string() ?: invalidOwnExtensions())
        }
    }

    override suspend fun fetch(key: SearchKey): PhonebookPage {
        val search = key.copy(query = key.query.trim())
        if (search.query.isEmpty() ||
            search.order.removePrefix("-") !in setOf("extension", "name", "type", "location")
        ) throw IOException("Invalid phonebook search")
        return fetchPage(search)
    }

    override suspend fun fetchDirectoryPage(number: Int): PhonebookPage =
        fetchPage(SearchKey("", "extension", number))

    private suspend fun fetchPage(search: SearchKey): PhonebookPage {
        if (search.page < 1) throw IOException("Invalid phonebook page number")
        if (session != null && session.value(endpoint, "sessionid") == null) throw LoginRequired()
        val url = endpoint.newBuilder()
            .addQueryParameter("q", search.query)
            .addQueryParameter("order", search.order)
            .addQueryParameter("page", search.page.toString())
            .build()
        return execute(Request.Builder().url(url).build()) { response ->
            if (response.isRedirect) {
                if (loginPath.matches(response.redirectPath())) throw LoginRequired()
                invalidPage()
            }
            parsePhonebook(search, response.body?.string() ?: invalidPage())
        }
    }

    private fun Response.redirectPath(): String {
        val location = headers("Location").singleOrNull() ?: invalidPage()
        val target = request.url.resolve(location) ?: invalidPage()
        if (!endpoint.sameOrigin(target) || target.username.isNotEmpty() || target.password.isNotEmpty()) {
            invalidPage()
        }
        return target.encodedPath
    }

    private suspend fun <T> execute(request: Request, read: (Response) -> T): T {
        val call = client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use(read)
                    } catch (e: IOException) {
                        return continuation.resumeWithException(e)
                    } catch (e: RuntimeException) {
                        return continuation.resumeWithException(IOException("Invalid phonebook response", e))
                    }
                    continuation.resume(result)
                }
            })
        }
    }
}

private fun loginFailed(): Nothing = throw IOException("GURU3 sign-in failed")
private val loginPath = Regex("""/accounts(?:\.[a-z0-9]+)?/login(?:\.[a-z0-9]+)?/?""")
private const val PAGE_SIZE = 20
private val countPattern = Regex("""([0-9]+) extensions? found\.""")
private val pagePattern = Regex("""([0-9]+)\s*/\s*([0-9]+)""")
private val extensionPattern = Regex("""[0-9*#]+""")
private val tbodyTag = Regex("""(?i)<tbody(?:\s|>)""")

private fun invalidPage(): Nothing = throw IOException("Invalid phonebook page")
private fun invalidOwnExtensions(): Nothing = throw IOException("Invalid extension page")

internal fun parseOwnExtensions(html: String): List<OwnExtension> {
    // Jsoup does not resolve external entities; reject entity declarations as well.
    if (html.contains("<!ENTITY", ignoreCase = true)) invalidOwnExtensions()
    val document = Jsoup.parse(html)
    val heading = document.select("h1").singleOrNull()?.text() ?: invalidOwnExtensions()
    if (heading != "Extension overview" &&
        !(heading.startsWith("Extension overview for ") &&
            heading.removePrefix("Extension overview for ").isNotBlank())) invalidOwnExtensions()
    val headings = document.select("h3")
    val tables = document.select("table")
    if (headings.size != tables.size) invalidOwnExtensions()
    if (headings.isEmpty()) return emptyList()
    // Require explicit tbody elements rather than letting the HTML parser repair them.
    if (tbodyTag.findAll(html).count() != headings.size) invalidOwnExtensions()
    val result = mutableListOf<OwnExtension>()
    val seenEvents = mutableSetOf<String>()
    for (headingElement in headings) {
        val event = headingElement.text().trim()
        if (event.isEmpty() || !seenEvents.add(event)) invalidOwnExtensions()
        val table = headingElement.nextElementSibling()
        if (table == null || table.tagName() != "table") invalidOwnExtensions()
        val bodies = table.children().filter { it.tagName() == "tbody" }
        if (bodies.size != 1) invalidOwnExtensions()
        val body = bodies.single()
        if (body.ownText().isNotBlank()) invalidOwnExtensions()
        val rows = body.children()
        if (rows.isEmpty()) invalidOwnExtensions()
        for (row in rows) result.add(parseOwnExtension(row, event))
    }
    return result
}

private fun parseOwnExtension(row: Element, event: String): OwnExtension {
    val cells = row.children()
    if (row.tagName() != "tr" || cells.size != 4 || cells.any { it.tagName() != "td" }) {
        invalidOwnExtensions()
    }
    val icon = cells[0].select("span.oi-eye, span.oi-shield").singleOrNull() ?: invalidOwnExtensions()
    val eye = icon.hasClass("oi-eye")
    val shield = icon.hasClass("oi-shield")
    if (eye == shield) invalidOwnExtensions()
    val listed = if (eye) {
        if (icon.attr("title") != "Listed in Phonebook") invalidOwnExtensions()
        true
    } else {
        if (icon.attr("title") != "Not in Phonebook") invalidOwnExtensions()
        false
    }
    val link = cells[0].select("a").singleOrNull() ?: invalidOwnExtensions()
    val href = link.attr("href")
    val extension = href.removePrefix("tel:")
    if (!href.startsWith("tel:") || !extensionPattern.matches(extension) ||
        link.text() != extension) invalidOwnExtensions()
    val name = cells[1].text()
    val type = cells[2].text()
    if (type.isBlank()) invalidOwnExtensions()
    return OwnExtension(event, Entry(extension, name, type, ""), listed)
}

internal fun parsePhonebook(key: SearchKey, html: String): PhonebookPage {
    val document = Jsoup.parse(html)
    val heading = document.select("h1").singleOrNull()?.text() ?: invalidPage()
    if (!heading.startsWith("Phonebook of ")) invalidPage()
    val event = heading.removePrefix("Phonebook of ").trim()
    if (event.isEmpty()) invalidPage()

    val count = document.select("p.text-info").singleOrNull()?.text() ?: invalidPage()
    val total = countPattern.matchEntire(count)?.groupValues?.get(1)?.toIntOrNull() ?: invalidPage()
    val pages = 1 + (total - 1) / PAGE_SIZE
    if (key.page !in 1..pages) invalidPage()

    val pagers = document.select(".pagination")
    if (pages > 1 || pagers.isNotEmpty()) {
        val pager = pagers.singleOrNull() ?: invalidPage()
        val numbers = pager.select("a").mapNotNull { pagePattern.matchEntire(it.text()) }
            .singleOrNull()?.groupValues ?: invalidPage()
        if (numbers[1].toIntOrNull() != key.page || numbers[2].toIntOrNull() != pages) invalidPage()
    }

    val body = document.select("table#phonebook > tbody").singleOrNull() ?: invalidPage()
    val expected = minOf(PAGE_SIZE, total - (key.page - 1) * PAGE_SIZE)
    if (body.childrenSize() != expected || body.ownText().isNotBlank()) invalidPage()
    val entries = body.children().map(::parseEntry)
    return PhonebookPage(key, entries, total, pages, System.currentTimeMillis(), event)
}

private fun parseEntry(row: Element): Entry {
    val cells = row.children()
    if (row.tagName() != "tr" || cells.size !in 3..4 || cells.any { it.tagName() != "td" }) invalidPage()
    val link = cells[0].select("a[href^=tel:]").singleOrNull() ?: invalidPage()
    val extension = link.attr("href").removePrefix("tel:")
    if (!extensionPattern.matches(extension) || link.text() != extension) invalidPage()
    val type = cells[2].text()
    if (type.isBlank()) invalidPage()
    return Entry(extension, cells[1].text(), type, cells.getOrNull(3)?.text().orEmpty())
}
