# GURU3 Phonebook for Android

Unofficial native client for the [public EVENTPHONE phonebook](https://guru3.eventphone.de/event.php/phonebook). Requires Android 8.0 or later. Public searches require neither an account nor contacts permission. **Menu → Impressum** identifies this as an independent project and links to [EVENTPHONE](https://eventphone.de/) and [GURU3](https://guru3.eventphone.de/).

## Events, options and own extensions

- **Menu → Events** lists the public event phonebooks currently advertised by EVENTPHONE CardDAV, including newly added events without an app update. Selecting another event asks before replacing local event pages, a downloaded book and favorites, then downloads that event through CardDAV. The site's ordinary search only targets its current event, so an explicitly selected event is searched on-device.
- **Menu → Options** offers: WLAN-only full sync (manual book refresh/download and the daily job wait for an unmetered connection; ordinary searches still work on mobile data); tap action for extensions (dialer, copy, or open in a SIP app such as Linphone via a `sip:` link); optional favorite groups; and language (system, English, Deutsch, Nederlands). A long press always copies the extension. The app opens apps/links; it never places a call.
- **Sync status** on the public book home shows the last successful refresh, an approximate next daily refresh, and any persistent background failure. Android may delay jobs for power or connectivity; the actual schedule is controlled by Android.
- **Menu → My extensions** is available after signing in and lists the account's own extensions for each event, including whether each is listed in the phonebook. It is read-only; edit/delete remain on the GURU3 website.

## Home and favorites

By default, with the search field empty, the app shows **Favorites** followed by **Cached entries**. This is a partial phonebook assembled from pages you have opened, not a download of the whole event. Each extension appears once, using its most recently saved details. Clear the search field to return here.

Tap the star beside an extension on either screen to pin it or remove it. Enable **Favorite groups** in Options to assign favorites to named groups (up to 40 characters) and filter the home favorites by group. Groups stay with favorites through cache clearing and expiry, and are removed on event change like the favorites themselves. Favorites are saved on this device, work offline, and survive clearing or expiring search pages. A fresh result for the extension updates its details. When the app detects a different event, it removes old favorites as well as cached pages because extensions can be reassigned. Until then, saved details may be out of date.

## Optional full phonebook

Choose **Menu → Download full phonebook** to save an event for offline use. Public downloads check the current event with one regular phonebook page, then use [EVENTPHONE CardDAV](https://eventphone.de/doku/carddav_phonebook) to fetch contacts in batches. CardDAV supplies names, numbers and locations but not extension types. Subsequent refreshes check the contact list and ETags and fetch only new or changed cards. Existing 1.2 downloads have no ETags, so the first refresh needs all cards. The app does not import anything into Android Contacts.

- **Refresh now** updates the full download immediately. Keep the app open during a manual update; cancel from the progress bar or by leaving the app.
- **Daily refresh** is off by default. After downloading a public book, enable the switch on the home screen. Android schedules a network-connected job roughly once a day, including after a reboot. Android can delay it for power or connectivity. A recent manual update skips redundant work. A job only refreshes the downloaded public event, never signs in, and never starts a first download. It may use mobile data unless WLAN-only full sync is enabled. Disable the switch to stop it.
- **Refresh cache** on a search result checks only that page online. A newer exact page takes precedence over that part of a download. Searching a download, sorting and pagination otherwise run locally. Local matching includes names, locations, extensions and telephone keypad matches. On-device sorting can differ from the server.
- **Clear cache** removes the download and saved search pages, disables daily refresh for the public book and keeps stars. Incomplete updates do not replace the previous snapshot. Each download expires after seven days without a successful refresh, separate from the 100-page search cache.

Signed-in full downloads use the session’s HTML phonebook (20 listings per page), never public CardDAV. They require explicit confirmation and may make hundreds of requests paced one second apart. No private data is scheduled for refresh.

## Optional login

**Menu → Log in** uses your GURU3 username (not email) and password for events that require authentication. The app sends them directly to `https://guru3.eventphone.de/accounts/login` using Django’s CSRF-protected form. It does not save the password or follow login redirects. The session cookie and a separate signed-in database are held in memory. Private searches, downloads and stars disappear when you log out, close the activity or the app process ends. They are never merged with the public cache. **Log out** restores public data and attempts server logout if connected. If a session expires, log out and sign in again.

## Search and save pages

- Enter a name, extension or location. Search starts after a 500 ms pause with at least three characters. Press Search for shorter terms. Launching the app makes no directory request.
- Tap a column heading or use **Sort**. On narrow screens the type and location appear below each name. Tap a numeric extension to open the system dialer; the app never places a call. If no dialer is available, or for service codes, it offers to copy the extension instead.
- Without a full download, repeat a public search, even after restarting offline, to see a saved page. The query (case and internal spaces included), sort direction and page must match. Unvisited pages aren't available offline. An offline miss is not a zero-result search.
- **Refresh cache** requests only the displayed page. Failed refreshes leave the old results and timestamp intact. Ordinary searches never enable daily refresh or prefetch other pages.
- The menu's **Clear cache** deletes all saved pages after confirmation. Clearing the search field alone does not delete them.

The app keeps up to 100 recently used pages in an app-private Room database, including search terms and empty results. Pages older than seven days are removed on cache access. Favorites are stored separately from this limit. The database is excluded from backup. Only cache misses and explicit refreshes send the search to EVENTPHONE over HTTPS.

Check the event heading and saved time. The app learns about a new event only from a successful network response. A changed event name replaces the previous event's pages; if two events share a name, clear the cache and remove old stars manually. An unavailable event, login redirect, or unexpected page layout can prevent new searches. Yellow Pages, registration and account administration are not included.

## Build and verify

Install JDK 17, Android SDK Platform 36, Build Tools 36.0.0 and platform-tools. Set `JAVA_HOME` and `ANDROID_HOME`. Use a test device or emulator for connected tests. Debug builds have a `.debug` application ID suffix and separate storage from the signed app.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
./gradlew connectedDebugAndroidTest
./gradlew installDebug
```

GitHub Actions builds debug and release APKs for branches and pull requests, and publishes a signed GitHub Release when a `v*` tag is pushed. Configure repository secrets `ANDROID_KEYSTORE_BASE64` (base64 of the private PKCS12 keystore) and `ANDROID_KEYSTORE_PASSWORD` (alias `guru3`). Without secrets, branch builds produce an unsigned release artifact; tag release publishing fails rather than distributing an unsigned update. Dependabot checks Gradle and GitHub Actions dependencies weekly.

Tests use synthetic listings and a local HTTP server. If upstream markup changes, update `LiveSource.kt` and the fixtures in `LiveSourceTest.kt` together. Never commit directory dumps. See the [implementation checklist](IMPLEMENTATION-PLAN.md) and [mobile design](UI-DESIGN.md).

## Release

Supply `GURU3_KEYSTORE` (absolute path to a private keystore with alias `guru3`) and `GURU3_STORE_PASSWORD` (also the key password) via a secure environment. Without these, the release is unsigned. Keep the keystore and password outside git and back them up securely; updates must use the same key and a higher `versionCode`.

```sh
./gradlew clean assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
java -jar "$ANDROID_HOME/build-tools/36.0.0/lib/apksigner.jar" verify --verbose "$apk"
adb install -r "$apk"
```

On NixOS, if the Maven AAPT2 executable won't launch, use a compatible glibc environment or pass `-Pandroid.aapt2FromMavenOverride=/absolute/path/to/aapt2` pointing to a launcher for the **matching** Maven binary. An older SDK binary can produce an invalid release even if Gradle reports success. Always verify the APK before distribution.
