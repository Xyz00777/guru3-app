# GURU3 Android phonebook — implementation plan

**First release:** Find an extension by name, number or location, open it in the dialer, and revisit the same results offline. A repeated search must make **zero network requests** until the user asks for an update or the entry has been evicted.

Use [the UI design](UI-DESIGN.md) alongside this checklist. Each numbered milestone can be reviewed and merged independently. Check off work only after its acceptance check passes.

## Original 1.0 decisions (see 1.1 and 1.2 changes below)

- Start with the regular [EVENTPHONE phonebook](https://guru3.eventphone.de/event.php/phonebook). It includes type and location and returns 20 results per page. Do not query Yellow Pages in parallel, download the directory, prefetch adjacent pages, or schedule background work.
- **Refresh cache** updates just the displayed search page. It never clears other searches. This narrows the earlier suggestion to invalidate an entire event: that would cause unnecessary misses. **Clear cache** is a separate, confirmed, local-only action.
- No login, API keys, contact import, direct calling, or call-group administration in v1. A phonebook listing is not proof of live availability.
- Offline results are exact saved pages, not an index of all matching people. A cache miss offline is different from a successful search with zero results.

## Default search-only request and storage contract

| Action | Expected phonebook requests |
|---|---:|
| Launch, resume, rotate, clear the field or clear cache | 0 |
| Type fewer than 3 characters without submitting | 0 |
| Pause 500 ms after typing 3+ characters, or submit any nonblank query | 1 on miss, 0 on hit |
| Submit while the same search is pending | 0 additional |
| Open another page or change sort | 1 on miss, 0 on hit |
| Return to a saved page, including after process restart | 0 |
| Refresh displayed page, including a cached empty result | 1 per completed attempt; ignore taps while busy |

Use Kotlin, Compose Material 3, a ViewModel with StateFlow, Room, OkHttp and Jsoup in one `:app` module. Keep HTTP and HTML parsing behind a `PhonebookSource` interface. The UI only talks to the ViewModel; the repository owns cache policy and the ViewModel owns the active request.

1. **Identify the page.** Key by event namespace, trimmed query, order (including direction) and one-based page. Preserve punctuation, leading zeros and internal spaces. Use the same query for the request and key. Default to `extension`; allow `name`, `type`, `location` and descending `-` variants. Reset to page 1 on query or order change.
2. **Resolve locally first.** Use the last observed event namespace if known. No separate event discovery request. On a miss, issue one HTTPS GET with encoded `q`, `order`, `page`. Coalesce identical requests, cancel pending debounce on submit, and ignore late responses from superseded searches. Do not automatically retry failures.
3. **Validate before writing.** Parse the event heading, count, `table#phonebook`, `tel:` numbers, names, types, optional locations and pagination. Store extensions as strings. Accept zero results only with explicit evidence of an empty directory result. Treat login redirects, unavailable events, unexpected markup and inconsistent pagination as errors, not empty results.
4. **Save a snapshot.** In one Room transaction replace the page metadata (including retrieval time and total count) and ordered rows keyed by page and position. Never retain raw HTML. On failure keep the old snapshot and timestamp. Use a generation counter to prevent late writes after clearing.
5. **Handle event rollover.** The public heading provides a name, not a stable ID. A cached hit cannot detect a new event. Label results with their observed event and timestamp; refresh checks the current event. On a valid response with a changed name, start a new namespace, discard old event pages and reset navigation. If discovered on page 2+, prompt for a page 1 search rather than silently fetching twice. Identical event names cannot be distinguished reliably; clear cache manually in that case.
6. **Limit retention.** Keep up to 100 pages, evict least-recently-used pages first and delete snapshots older than 7 days on access. No automatic network refresh on expiry. Keep data app-private, exclude it from backups and avoid logging names, numbers, search terms or response bodies.

## Work breakdown

### 1. Runnable shell and UI prototype
- [x] Bootstrap a Gradle wrapper, Kotlin Android project and Compose theme. Pin compatible dependencies; document SDK/JDK setup and build commands in `README.md`.
- [x] Recreate the [mobile web phonebook](https://guru3.eventphone.de/event.php/phonebook) in native Compose, not a WebView. Style the dark event bar, joined search field and button, result count, striped table and segmented pager to match the site. Keep the initial directory empty so launch stays network-free.
- [x] Build launch and results previews. Define `SearchKey`, `PhonebookPage`, `Entry` and `SearchUiState`. Keep draft text distinct from the displayed search.
- [x] Add loading, empty, offline and failure previews alongside the source integration.
- [x] **Check:** install a debug build on an emulator. Exercise typing, clearing, pagination and refresh with a fake source; no live traffic.

### 2. Source adapter and local storage (parallel after 1)
- [x] **2A — Data source:** implement request construction and parser. Use synthetic HTML fixtures based on the [upstream template](https://github.com/eventphone/guru3/blob/ee116196c02b368c2063c62b8260aa4538d00252/core/templates/phonebook/list.html) and [routes](https://github.com/eventphone/guru3/blob/ee116196c02b368c2063c62b8260aa4538d00252/core/urls/events.py). No real directory dumps in git.
- [x] **2B — Storage:** implement Room entities, DAO transactions, namespace changes, eviction, backup exclusion and clear. Inject a clock for deterministic expiry tests.
- [x] **Check:** parser tests cover missing locations, Unicode, leading zeros, empty/single/multiple pages and login/error HTML. Room tests cover persistence across reopen, independent sort/page keys, rollback and eviction.

### 3. Cache-first integration
- [x] Connect both adapters to the repository and ViewModel. Implement the request table above, including debounce, duplicate suppression, stale-response handling and manual refresh.
- [x] Bind event, timestamp, loading, saved, empty, offline and error states. Wire sortable headers and First/Previous/Next/Last to the same cache lookup; jumping to Last must not fetch intervening pages. Tapping the blue extension opens `ACTION_DIAL` after number validation. Handle a missing dialer without crashing.
- [x] **Check:** use MockWebServer request counts and a virtual clock. Search → repeat → next → back → refresh should total **3 GETs**. A failed refresh must leave the page readable after restart. A late response cannot restore cleared records or replace a newer search.

### 4. Release candidate
- [x] Clean build of debug and release, `testDebugUnitTest`, `lintDebug` and `connectedDebugAndroidTest`: 13 JVM and 7 Android 15 emulator tests passed. Lint: 0 errors, 17 version notices.
- [x] Verify event rollover, cancellation, duplicate suppression and three-GET navigation with synthetic data. Compose tests cover refresh and pager access at 360 dp with 200% text.
- [x] Document cache limits, clear/refresh behavior, unsupported events and parser maintenance. Build with signing material outside git. Verify v1.0.0 with `apksigner` (v2), inspect package metadata, install and cold-launch on Android 15.
- [x] Live release smoke test: `Infodesk` returned 9 results at 40C3. With Wi-Fi and mobile data disabled after restart, the same search showed the same count and timestamp at 360 dp in dark mode. An unsaved search showed an offline miss. After a failed offline refresh and another restart, the saved page still opened at 412 dp.

### Additional manual QA
- [x] Compare at 360 and 412 dp with the mobile template rendered in the emulator’s Chromium WebView shell using synthetic listings. Review the dark home screen at 200% text. Compose tests exercise large-text sorting and long extensions; virtual-time tests cover rapid edits during refresh.
- [ ] Check TalkBack reading order and throttled refresh on a physical device. No physical device or TalkBack service was available.

## 1.1 — Home and favorites

- [x] Apply yellow and charcoal to navigation, search, section markers, stars and launcher artwork. Keep high contrast in dark mode.
- [x] On launch and with an empty query, browse local data only. Show favorites first, then other cached extensions alphabetically. Deduplicate overlapping pages by extension, preferring the latest snapshot. Keep exact searches separate from partial browsing.
- [x] Add an event-scoped favorite snapshot table with a Room 1→2 migration. A star persists independently of page expiry, eviction and cache clearing. Update details on fresh results and remove stale favorites when the event changes.
- [x] Separate the debug application ID from the release so connected tests cannot replace a signed installation.
- [x] 15 JVM and 12 Android 15 emulator tests passed. Lint: 0 errors, 17 warnings. Verified APK v2 signature and installed 1.1.0 over 1.0.0 without uninstalling. The existing nine-result search retained its timestamp offline, and a starred entry stayed at the top after a cold start without connectivity.

## 1.2 — Impressum, full phonebook and login

- [x] Add an independent-project notice and fixed HTTPS links to both official sites.
- [x] Require confirmation for full download. Pace requests, show progress and cancellation, reject inconsistent pages and commit only a complete snapshot. Preserve the previous book on failure. Enable local search, sorting and pagination while saved.
- [x] Add Room 2→3 migration and test the 1→3 path, 10,000 rows, expiry, replacement, rollback, event changes and session separation.
- [x] Implement CSRF-protected GURU3 username/password login, in-memory account cookies isolated from public data. Test synthetic success, failure, redirect rejection, cookie separation and logout.
- [x] `assembleRelease testDebugUnitTest lintDebug assembleDebug connectedDebugAndroidTest`: 23 JVM and 24 Android 15 tests passed, lint 0 errors and 17 version notices. APK v2 signature verified. Installed over 1.1.0 with existing favorite and cached entries intact. Checked Impressum and canceled the download confirmation on the signed build.
- [ ] Optional live acceptance with a consenting account and permission for a bulk request. Only the public login form was inspected; no real credentials were submitted or live bulk requests issued.

## 1.3 — Incremental CardDAV and daily refresh

- [x] Discover the matching public event under `/dav`, compare per-extension ETags, fetch changed contacts in batches of 250, and commit the book and ETags together (Room 3→4). Keep HTML searches and CardDAV downloads independent of account login.
- [x] Keep page refresh independent from **Refresh now**. After public download offer an opt-in, network-constrained 24-hour Android job. It shares the foreground sync lock, skips fresh books and never starts a new event download. Clear cancels it.
- [x] Verified discovery and a single public service multiget on the live service (HTTP 207). MockWebServer verified an unchanged scheduled sync uses two metadata requests and zero contact batches. No live bulk download performed.
- [x] Gradle `assembleRelease testDebugUnitTest lintDebug assembleDebug connectedDebugAndroidTest` passed (32 JVM and 29 emulator tests; 0 lint errors). Checked Android job registration, interval, constraints, persistence flag and opt-out, not a 24-hour wall-clock run. Verified signed 1.3.0 upgrade and launch over 1.2.0 on Android 15.


## 1.4 — Dynamic events, options, groups and localization

- [x] Discover event addressbooks dynamically via CardDAV (no baked-in event names); selecting one confirms replacement of local event data and downloads it atomically. HTML searches never replace a differently selected CardDAV book.
- [x] Add Options: WLAN-only full sync, tap action (dialer/copy/SIP URI app), optional favorite groups, language (system/English/Deutsch/Nederlands). Long press copies. Room v5 stores groups with favorites and preserves them on detail refresh, clear and expiry.
- [x] Add sync status with last success/attempt/failure and approximate next daily refresh; background job records failures and wakes the foreground library. Add read-only My extensions for signed-in accounts using `/extension/my`.
- [x] Add English/German/Dutch string resources and custom composition-local localization so menus/dialogs/popups inherit the selected language. Date formatting uses selected locale.
- [x] Add Dependabot and GitHub Actions workflow (branch/PR builds, lint, JVM and API 35 emulator tests, artifacts, tag-gated signed GitHub Release, secret isolation). Local repository has no remote configured, so pushes/tags remote are not performed. MIT license and prominent unofficial/LLM-assisted disclaimers added in README/LICENSE.
- [x] Verification: `testDebugUnitTest lintDebug assembleDebug assembleRelease connectedDebugAndroidTest` passed (45 JVM + 43 Android 15 tests; 0 lint errors). During internal iteration this was versionCode 6; the first public GitHub release is reset to **1.0.0 (versionCode 1)** without changing functionality.
- [x] Live public validation: CardDAV event menu showed 40C3 and EPVPN; full live 40C3 download saved 9840 contacts, delta refresh completed, local search worked, and switching to EPVPN downloaded 3730 contacts and replaced the event data. WLAN-only blocked a metered refresh; daily job registered NOT_METERED/persisted 24h; copy action placed 45434 on clipboard. Live login/My extensions were not attempted because no real credentials were provided; covered by synthetic MockWebServer/UI tests.

## 1.0.1 — Signed-in public phonebook fixes

- [x] Keep the public directory and Room cache for searches, favorites, events, downloads and daily refresh. Signing in now creates only an isolated in-memory account cookie session for **My extensions** and logout; it no longer swaps the directory, resets the library or hides Events.
- [x] Remove the signed-in HTML page-by-page download path. Full download, refresh and event downloads while signed in continue through transparent public CardDAV and count contacts; login/logout no longer cancel an active download.
- [x] Update the login/session/help text and UI so public phonebook, favorites, saved pages, downloads and Events remain available while signed in, with localized English, German and Dutch strings.
- [x] Regression coverage: signed-in download preserves public favorites and library, public requests while signed in never carry account cookies, signed-in home keeps favorites and the public event, signed-in menu exposes Events and public download controls, and background refreshes reload the public library while signed in.
- [x] Verification: `testDebugUnitTest` (45 tests), `lintDebug` (0 errors, 17 version notices), `assembleDebug`, `assembleRelease` (v2-signed, 1.0.1 / versionCode 8) and `connectedDebugAndroidTest` (44 tests on API 35) passed. The signed release installed over versionCode 7 on the emulator and kept the existing 40C3 data. Live signed-in acceptance still requires real credentials.

## 1.0.2 — Foreground-only daily refresh, event switcher and numeric sorting

- [x] Daily refresh runs only while the app is in the foreground. Removed the background JobScheduler service, periodic job, boot permission and background-update channel. The app checks on foreground start and while visible, cancels a running refresh or wait timer on stop, records failed attempts, and catches up on the next foreground start when due. A legacy scheduled job is canceled on upgrade and an existing opt-in is preserved.
- [x] Move full-phonebook status, **Refresh now**, daily refresh, sync status and **Clear cache** into Options. Tapping the navbar event name opens and switches events; Events is removed from the hamburger menu.
- [x] Sort extensions naturally (1248, 2103, 13003, 13006) across search, cache tie-breaks and **My extensions**. Updated English, German, Dutch and UI design text for the new behavior.
- [x] Verification: `testDebugUnitTest` (50 tests), `lintDebug` (0 errors, 17 version notices), `assembleDebug`, `assembleRelease` (v2-signed, 1.0.2 / versionCode 9) and `connectedDebugAndroidTest` (44 tests on API 35) passed. Focused tests cover the foreground timer, cancellation on background, failure throttling, network/WLAN gating, natural sorting, Options placement and legacy-job-free preference persistence.

## 1.1.0 — Favorite ordering, default sort and stale events

- [x] Add manual favorite ordering with long-press Move up / Move down, persisted with Room 5→6 migration and preserved across refresh, restart and Clear cache.
- [x] Add Options default sort preference (extension number or registered name) for new searches, cached entries and unordered favorites, with localized labels and help.
- [x] Discard cached event phonebook, pages and favorites when CardDAV no longer lists the current event, both on event-list load and when refresh reports EventMissing; different events remain strictly separated.
- [x] Store downloaded phonebooks, cached pages, favorites, favorite order and groups per event with Room 6→7 migration. Switching to a cached event restores its book and favorites locally without a download prompt; switching away preserves the previous event. Stale-event cleanup removes only events no longer returned by GURU3.
- [x] Verification: `testDebugUnitTest` (58 tests), `lintDebug` (0 errors, 17 version notices), `assembleDebug`, `assembleRelease` (v2-signed, 1.1.0 / versionCode 10) and `connectedDebugAndroidTest` (51 tests on API 35) passed. Coverage includes per-event book/page/favorite isolation and local switching, Room 5→6 and 6→7 migrations, favorite ordering, default sort, stale-event cleanup and natural extension/name ordering.
