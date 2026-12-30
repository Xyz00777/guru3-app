# EVENTPHONE GURU3 · Mobile phonebook

Build one read-only Android Material 3 Compose screen following the mobile GURU3 website’s Bootstrap 4 layout. Only the regular phonebook is in scope. No editing, other directories, automatic initial downloads or scheduled private sync.

## Wireframes

**First launch · no network activity**

```text
┌─────────────────────────────────────┐
│ ☎  EVENTPHONE GURU3            [☰] │
└─────────────────────────────────────┘

  Phonebook

  ┌─────────────────────────────┬───┐
  │ Numbers, Names, Locations…  │ ⌕ │
  └─────────────────────────────┴───┘
  Type 3 characters to search
  automatically, or press Search.

  ▌ Favorites
  Tap a star to keep an extension here.

  ▌ Cached entries
  No saved searches yet. Results you
  open will appear here.
```

**Results · illustrative data, compact width**

```text
┌─────────────────────────────────────┐
│ ☎  Example Camp                [☰] │
└─────────────────────────────────────┘

  Phonebook of Example Camp

  ┌─────────────────────────────┬───┐
  │ desk                      × │ ⌕ │
  └─────────────────────────────┴───┘
  42 extensions found.
  Saved 14:32        ↻ Refresh cache

  Extension ↑   Name ↕        Sort ▾
  ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
  1234          Welcome desk      ★
                DECT · Entrance
  ───────────────────────────────────
  5678          Help desk         ☆
                SIP · Hall A
  ───────────────────────────────────
                …
  ┌─────┬─────┬───────────┬─────┬─────┐
  │ |‹  │  ‹  │   2 / 3   │  ›  │  ›| │
  └─────┴─────┴───────────┴─────┴─────┘
```

**When all columns and labels fit**

```text
  Extension ↑    Name ↕           Type ↕    Location ↕
  ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
  1234           Welcome desk     DECT      Entrance
  ─────────────────────────────────────────────────────
  5678           Help desk        SIP       Hall A

  [ « First | Previous | 2 / 3 | Next | Last » ]
```

## Visual treatment

- Use a full-width yellow navbar (#FFD528), charcoal event name (#252522), inverted in dark mode, an original generic handset glyph and a right-aligned outlined hamburger. Tapping the event name opens the event selector; the hamburger expands a dark menu panel, and Back collapses it. Do not copy event artwork or expose unavailable web features.
- Use the **event name from the displayed response**, including cached pages, in both navbar and “Phonebook of …” heading. Without a name, use the launch labels. Never show an event ID.
- Use a warm #FFFEF9 background, charcoal text, 16 dp gutters and 24 dp gap below navigation. Use system sans, a 32–40 sp medium heading and 16 sp body. Avoid cards, floating actions and pill-shaped fields.
- Join a white search field and yellow magnifier button with a shared seam and 4 dp outer corners. Show Clear inside the field when populated. Use a high-contrast gold result count and refresh action with subdued save time.
- Alternate light gray and page-colored rows with thin #DEE2E6 horizontal rules and a heavier header rule. Use underlined dark gold extensions and pager actions in light mode, yellow in dark mode. A filled star on yellow indicates a favorite; the outlined star adds one.

## Behavior

1. **Launch and search:** Never fetch on launch, restore or reconnect. Restore existing state locally only. Trim outer whitespace. For 3+ characters, search 500 ms after the last edit. The magnifier or keyboard Search immediately submits any nonblank term, including 1–2 characters, canceling the timer. Ignore blank submissions. Edits invalidate pending work and hide unrelated results; Clear resets to launch. Ignore late responses.
2. **Exact-page cache (without a full download):** Start new searches on page 1. Match the submitted term (preserve case and internal spacing), sort column and direction, page, page size and applicable directory/event context. Show a hit without fetching. On a miss request only that page. Save successful responses, including empty results, with event name, totals, paging metadata and timestamp. Never infer results by filtering or combining cached pages.
3. **Results:** Show the response total, not the visible row count. Tapping a numeric extension opens the system dialer with that number, never places a call. Keep the dialer and star targets separate. If no dialer is available, offer Copy extension.
4. **Sorting:** Default to Extension ascending unless Options selects registered name as the default. Extensions sort numerically by value and digit length, so the order is 1248, 2103, 13003, 13006 rather than text order. Names sort case-insensitively with extension as the tie-breaker. Tap a header to select ascending order or reverse the active column. Show neutral chevrons or the active direction. Request page 1 of that ordering through the same cache rules; never sort only the visible rows. Compact Sort exposes all four columns and both directions.
5. **Pagination:** Place five joined segments after the table. First, Previous, Next and Last navigate directly to the target page through the cache. The center reports current / total pages. Disable unavailable directions. Scroll to the table heading on success. Never prefetch.
6. **Refresh cache:** Available only for a displayed page, including empty results. Bypass the cache for that exact search, sort and page only. Keep old data, scroll position and timestamp until success. Disable duplicate refresh, sort and paging during the request. Replace the saved page only on success.

7. **Clear cache:** In Options, offer “Clear cache” separately from clearing the search field. Ask “Delete all saved phonebook pages from this device?” with Cancel and Delete actions. After deletion return to launch without fetching.

8. **Home and favorites:** With no query, show the event’s starred entries first, then all other cached extensions. Until favorites are manually reordered, both follow the default sort preference (extension or name), then keep the user’s custom favorite order. Long-pressing a favorite row offers Move up and Move down; long-pressing the extension number still copies it. Use the newest cached details per extension and label the list as partial. Stars work on either screen without a request, survive page eviction and Clear cache with their order, and are stored separately per event so switching events restores each event’s own favorites without merging.

## Feedback and recovery

| State | In-place feedback |
|---|---|
| Initial search | Linear progress below search and “Searching…” |
| Paging, sorting or refreshing | Keep current rows and controls visible. Show progress and the pending action. Commit the new page and sort indicators only on success. |
| Empty result | “0 extensions found.” Keep search and refresh; omit table and pager. |
| Offline hit | “Offline · Saved yesterday at 14:32.” Cached searches and pages remain usable. |
| Offline miss | “Offline. This page isn’t saved.” Retry only the requested page. |
| Request failed | Name the failed action, e.g. “Couldn’t load page 2.” Keep any previous page and offer Retry. For refresh: “Couldn’t refresh. Showing saved results.” Keep the old timestamp and refresh button. |

Use local dates and times. Keep errors inline until resolved or dismissed.

## Narrow screens and accessibility

- Switch table and pager layouts independently based on available width and font scale. In compact rows, keep the extension first and stack type and location below the name. Wrap long values and headings. At large text sizes, move Sort and refresh to separate lines, shorten the placeholder to “Search phonebook” and place the page count above the four navigation buttons if necessary.
- Maintain 48 dp touch targets, 4.5:1 normal text contrast and visible focus. Keep controls reachable above the keyboard and system bars. Never rely on color alone.
- Give search a persistent accessible label. Label icon actions, including each pager destination. Expose menu expansion, disabled states, column headings and sort direction to TalkBack. Announce extension digits individually and identify the dialer action. Politely announce page changes, counts and errors, not keystrokes.

## Menu additions in 1.2

- **Impressum** explains the unofficial status and links to the official EVENTPHONE and GURU3 sites in the browser.
- **Download full phonebook** requires confirmation of request volume and retention. Keep page progress and Cancel visible above scrolling results. On completion, display the event, timestamp, count and local search status. Clear cache removes the download too.
- **Log in** opens a screenshot-protected username and masked password dialog with destination and retention information. Replace it with the account name and **Log out** once signed in. Keep account notices dismissible. The account session stores only in-memory cookies for My extensions; the public phonebook, events, favorites, downloads and saved pages remain available and unchanged while signed in.

## 1.3 — Public refresh controls

- Show the full book’s saved time and **Refresh now** in Options. Keep **Refresh cache** next to the active search only. The menu also offers a full refresh. Progress counts contacts.
- **Daily refresh** is an opt-in switch in Options for a downloaded public phonebook. It runs only while the app is in the foreground, about every 24 hours when connected, and never schedules background work. Keep it operable offline so users can disable it. Clearing public data turns it off.
- Use the existing progress and cancel UI for foreground requests. Daily refresh shares the sync lock with manual downloads, never runs while the app is closed, and updates the public library without interrupting typing.


## 1.4 — Events, options, groups and languages

- **Events:** tapping the event name in the top-left navbar opens the event selector and loads the dynamic CardDAV list. Never bake event names into the app. Show the current event distinctly. Store downloaded phonebook, cached pages and favorites per event; switching to a cached event activates it locally without confirmation or download, while an uncached event confirms before downloading. Other events stay cached. If a cached event is no longer offered by GURU3, discard only that event's downloaded phonebook, cached pages and favorites; stale-event discovery during a refresh does the same.
- **Options:** separate menu point for the public full-book status and refresh controls, daily refresh, Clear cache, default sort (extension number or registered name), WLAN-only full sync, extension tap action (dialer, copy, SIP app), optional favorite groups, and language (system/English/Deutsch/Nederlands). Keep these controls reachable at compact widths and 200% text. Long-press copy remains available regardless of tap setting.
- **Sync status:** in Options, beneath the public full-book summary, show last successful refresh, approximate next refresh while open when enabled, and any failure. Make clear that automatic refresh runs only while the app is open and catches up next time it opens if due.
- **Favorite groups:** optional. Home shows group filter chips and a per-favorite group editor; ungrouped favorites remain available. Clear keeps groups with favorites; each event keeps its own groups and switching restores them.
- **My extensions:** signed-in-only menu destination with loading/error/empty/list states grouped by event, showing listed-in-phonebook status and obeying the number action setting. Signing in leaves the public phonebook, event selector, favorites and downloads in place.
- **Localization:** every visible label uses resources; ship complete English, German and Dutch strings. Dates follow the selected locale. Unknown dynamic message codes remain readable rather than disappearing.
- **Copy/SIP:** copying puts the extension on the clipboard and confirms with a toast. SIP opens a chooser for `sip:` applications (e.g. Linphone if installed); missing handlers offer copy. Never call directly.

## 1.1.0 — Favorite ordering, default sort and stale events

- Favorites can be reordered up or down from a long-press dialog. The order survives cache clears, reloads and database migration, and newly added favorites append after a custom order.
- Options offers a default sort field: extension number (natural numeric/digit-length order) or registered name. It applies to new searches, cached entries and favorites that have not been manually reordered; result headers still override the active search.
- Cached data is never merged across events: every event keeps its own downloaded phonebook, cached pages, favorites, groups and favorite order. Switching to a cached event restores everything locally without asking to download again. When an event is no longer returned by GURU3, only that event’s data is deleted, both when loading the event list and when a refresh discovers the event is missing.