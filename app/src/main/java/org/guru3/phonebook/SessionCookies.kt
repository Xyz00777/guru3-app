package org.guru3.phonebook

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

internal fun HttpUrl.sameOrigin(other: HttpUrl) =
    scheme == other.scheme && host == other.host && port == other.port

/** One Django login. Late responses cannot repopulate a discarded jar. */
internal class SessionCookies(private val origin: HttpUrl) : CookieJar {
    private val values = mutableMapOf<String, Cookie>()
    private var discarded = false

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (discarded || !origin.sameOrigin(url)) return
        for (cookie in cookies) {
            if (cookie.name == "sessionid" || cookie.name == "csrftoken") {
                values[cookie.name] = cookie
            }
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!origin.sameOrigin(url)) return emptyList()
        val now = System.currentTimeMillis()
        return values.values.filter { it.expiresAt > now && it.value.isNotEmpty() && it.matches(url) }
    }

    fun value(url: HttpUrl, name: String) = loadForRequest(url).firstOrNull { it.name == name }?.value

    @Synchronized
    fun discard() {
        discarded = true
        values.clear()
    }
}
