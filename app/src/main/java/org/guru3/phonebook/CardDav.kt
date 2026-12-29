package org.guru3.phonebook

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext

private const val DAV = "DAV:"
private const val CARD = "urn:ietf:params:xml:ns:carddav"
private const val NS = "xmlns:d=\"$DAV\" xmlns:c=\"$CARD\""
private val number = Regex("[0-9*#]+")
private val success = Regex("""HTTP/\d+(?:\.\d+)? 200(?: .*)?""")

class CardDav(internal val root: HttpUrl = "https://guru3.eventphone.de/dav".toHttpUrl()) : BookSync, EventCatalog {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun events(): List<String> = withContext(Dispatchers.Default) {
        val names = mutableListOf<String>()
        val unique = mutableSetOf<String>()
        for ((url, prop) in propfind(root, "<d:displayname/><d:resourcetype/>")) {
            currentCoroutineContext().ensureActive()
            val name = prop.one("displayname").value()
            val segment = url.pathSegments.lastOrNull { it.isNotEmpty() }
            if (!safeEventName(name) || segment != name ||
                prop.one("resourcetype").children("addressbook", CARD).size != 1 ||
                !unique.add(name.lowercase(Locale.ROOT))) throw InconsistentBook()
            names.add(name)
        }
        names.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    override suspend fun sync(
        event: String, previous: Book?, report: (DownloadProgress) -> Unit
    ): Book {
        val caller = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext
        return withContext(Dispatchers.Default) {
            download(event, previous) { progress -> withContext(caller) { report(progress) } }
        }
    }

    private suspend fun download(
        event: String, previous: Book?, report: suspend (DownloadProgress) -> Unit
    ): Book {
        if (event.isBlank()) throw InconsistentBook()
        val books = propfind(root, "<d:displayname/><d:resourcetype/>")
        val collection = books.singleOrNull { (url, prop) ->
            url.pathSegments.last() == event && prop.one("displayname").value() == event &&
                prop.one("resourcetype").children("addressbook", CARD).size == 1
        }?.url ?: throw InconsistentBook()

        val tags = linkedMapOf<String, String>()
        val old = previous?.takeIf { it.event == event }
        val known = old?.entries.orEmpty().associateBy { it.extension }
        val entries = mutableMapOf<String, Entry>()
        val changed = mutableListOf<HttpUrl>()
        for ((url, prop) in propfind(collection, "<d:getetag/>")) {
            currentCoroutineContext().ensureActive()
            val extension = url.pathSegments.last()
            val tag = prop.one("getetag").value()
            if (!number.matches(extension) || tag.isBlank() || tags.put(extension, tag) != null)
                throw InconsistentBook()
            val cached = known[extension]
            if (cached != null && old?.tags?.get(extension) == tag) entries[extension] = cached
            else changed.add(url)
        }
        if (tags.size !in 1..100_000) throw InconsistentBook()
        report(DownloadProgress(entries.size, tags.size))
        for (batch in changed.chunked(250)) {
            currentCoroutineContext().ensureActive()
            val hrefs = batch.joinToString("") {
                "<d:href>${it.encodedPath.replace("&", "&amp;")}</d:href>"
            }
            val xml = """<c:addressbook-multiget $NS><d:prop><d:getetag/><c:address-data/></d:prop>$hrefs</c:addressbook-multiget>"""
            val pending = batch.toMutableSet()
            for ((url, prop) in request(collection, "REPORT", xml)) {
                currentCoroutineContext().ensureActive()
                val extension = url.pathSegments.last()
                if (!pending.remove(url) || prop.one("getetag").value() != tags[extension])
                    throw InconsistentBook()
                val card = prop.one("address-data", CARD).value()
                entries[extension] = parseCard(card, extension, known[extension]?.type.orEmpty())
            }
            if (pending.isNotEmpty()) throw InconsistentBook()
            report(DownloadProgress(entries.size, tags.size))
        }
        currentCoroutineContext().ensureActive()
        return Book(event, tags.keys.map { entries.getValue(it) }, System.currentTimeMillis(), tags)
    }

    private suspend fun propfind(url: HttpUrl, properties: String) =
        request(url, "PROPFIND", "<d:propfind $NS><d:prop>$properties</d:prop></d:propfind>")

    private data class Resource(val url: HttpUrl, val prop: Element)

    private suspend fun request(base: HttpUrl, method: String, xml: String): List<Resource> {
        val request = Request.Builder().url(base)
            .header("Depth", if (method == "PROPFIND") "1" else "0")
            .method(method, xml.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .build()
        val text = execute(request)
        // Parse the same characters checked here, without allowing a DTD or external entities.
        if ("<!DOCTYPE" in text) throw InconsistentBook()
        val document = try {
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                .newDocumentBuilder().parse(InputSource(StringReader(text))).documentElement
        } catch (e: Exception) {
            throw IOException("Invalid DAV XML", e)
        }
        if (document.namespaceURI != DAV || document.localName != "multistatus") throw InconsistentBook()
        val resources = mutableListOf<Resource>()
        for (response in document.children()) {
            if (response.namespaceURI != DAV || response.localName != "response" ||
                response.children("status").isNotEmpty()) throw InconsistentBook()
            val url = base.member(response.one("href").value())
            val stat = response.one("propstat")
            if (!success.matches(stat.one("status").value())) throw InconsistentBook()
            val prop = stat.one("prop")
            if (method == "PROPFIND" && url == base) continue
            resources.add(Resource(url, prop))
        }
        return resources
    }

    private suspend fun execute(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val text = try {
                    response.use {
                        if (it.code != 207) throw IOException("CardDAV HTTP ${it.code}")
                        val source = it.body?.source() ?: throw InconsistentBook()
                        if (source.request(16L * 1024 * 1024)) throw InconsistentBook()
                        source.readByteArray().decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
                    }
                } catch (e: IOException) {
                    return continuation.resumeWithException(e)
                }
                continuation.resume(text)
            }
        })
    }
}

private fun safeEventName(name: String): Boolean =
    name.isNotBlank() && name == name.trim() && name != "." && name != ".." &&
        '/' !in name && '\\' !in name && name.none { it.isISOControl() }

private fun HttpUrl.member(href: String): HttpUrl {
    if (href.isBlank() || '\\' in href || href.any { it.isISOControl() } ||
        href.split('/').any { it.replace("%2e", ".", ignoreCase = true) in listOf(".", "..") })
        throw InconsistentBook()
    val url = resolve(href) ?: throw InconsistentBook()
    if (!sameOrigin(url) || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null) throw InconsistentBook()
    val path = url.encodedPath.removeSuffix("/")
    val parent = encodedPath.removeSuffix("/")
    if (path == parent) return this
    if (path.endsWith('/')) throw InconsistentBook()
    val name = url.pathSegments.last { it.isNotEmpty() }
    if (path.substringBeforeLast('/') != parent || '/' in name || '\\' in name ||
        name.any { it.isISOControl() }) throw InconsistentBook()
    return url.newBuilder().encodedPath(path).build()
}

private fun Element.children(name: String? = null, ns: String = DAV) = buildList<Element> {
    var child = firstChild
    while (child != null) {
        if (child is Element && (name == null || child.localName == name && child.namespaceURI == ns))
            add(child)
        child = child.nextSibling
    }
}

private fun Element.one(name: String, ns: String = DAV) =
    children(name, ns).singleOrNull() ?: throw InconsistentBook()

private fun Element.value(): String {
    if (children().isNotEmpty()) throw InconsistentBook()
    return textContent.trim()
}

private val fold = Regex("""\r?\n[ \t]""")
private val escape = Regex("""\\([nN\\,;])""")

private fun parseCard(text: String, extension: String, type: String): Entry {
    val lines = text.replace(fold, "").lines()
    if (!lines.first().equals("BEGIN:VCARD", true) || !lines.last().equals("END:VCARD", true))
        throw InconsistentBook()
    val fields = mutableMapOf<String, String>()
    for (line in lines.subList(1, lines.lastIndex)) {
        val colon = line.indexOf(':')
        if (colon < 1) throw InconsistentBook()
        val key = line.substring(0, colon).substringBefore(';').substringAfterLast('.').uppercase()
        when (key) {
            "BEGIN", "END" -> throw InconsistentBook()
            "VERSION", "FN", "TEL", "ADR" -> {
                val value = line.substring(colon + 1).replace(escape) {
                    val char = it.groupValues[1]
                    if (char.equals("n", true)) "\n" else char
                }
                if (fields.put(key, value) != null) throw InconsistentBook()
            }
        }
    }
    val tel = fields["TEL"] ?: throw InconsistentBook()
    if (fields["VERSION"] !in listOf("3.0", "4.0") ||
        (if (tel.startsWith("tel:", true)) tel.drop(4) else tel) != extension) throw InconsistentBook()
    return Entry(extension, fields["FN"] ?: throw InconsistentBook(), type, fields["ADR"].orEmpty())
}
