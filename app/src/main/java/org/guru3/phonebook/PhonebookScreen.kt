package org.guru3.phonebook

import android.content.Context
import android.content.res.Configuration
import android.view.View
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val charcoal = Color(0xFF252522)
private val yellow = Color(0xFFFFD528)
private val controlShape = RoundedCornerShape(4.dp)
private val columns = listOf("extension", "name", "type", "location")
private val widths = listOf(1.25f, 2f, 1f, 1.65f)
private const val maxGroupLength = 40

private val LocalStrings = staticCompositionLocalOf<Context> {
    error("Missing localized strings context")
}

@Composable
private fun localString(id: Int, vararg args: Any): String =
    LocalStrings.current.getString(id, *args)

private fun localizedContext(base: Context, language: String): Context {
    if (language !in setOf("en", "de", "nl")) return base
    val config = Configuration(base.resources.configuration)
    config.setLocale(Locale.forLanguageTag(language))
    return base.createConfigurationContext(config)
}

@Composable
fun PhonebookScreen(state: SearchUiState, onAction: (Action) -> Unit) {
    val base = LocalContext.current
    val language = state.settings.language
    val context = remember(base, language) { localizedContext(base, language) }
    val configuration = remember(context) { context.resources.configuration }
    val direction = if (configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(
        LocalContext provides context,
        LocalConfiguration provides configuration,
        LocalLayoutDirection provides direction,
        LocalStrings provides context
    ) {
        PhonebookContent(state) { action -> if (!state.accountBusy) onAction(action) }
    }
}

@Composable
private fun PhonebookContent(state: SearchUiState, onAction: (Action) -> Unit) {
    val colors = if (isSystemInDarkTheme()) darkColorScheme(
        primary = yellow, onPrimary = charcoal, secondary = Color(0xFFFFE997),
        background = Color(0xFF191917), surface = charcoal,
        surfaceVariant = Color(0xFF2C2B26), outline = Color(0xFFA8A699),
        outlineVariant = Color(0xFF514F45), onBackground = Color(0xFFFAF8EF),
        onSurface = Color(0xFFFAF8EF), onSurfaceVariant = Color(0xFFD4D1C4)
    ) else lightColorScheme(
        primary = Color(0xFF694C00), secondary = Color(0xFF705200),
        background = Color(0xFFFFFEF9), surface = Color.White,
        surfaceVariant = Color(0xFFF7F5EB), outline = Color(0xFF777367),
        outlineVariant = Color(0xFFD9D6C9), onBackground = charcoal,
        onSurface = charcoal, onSurfaceVariant = Color(0xFF555348)
    )
    MaterialTheme(colorScheme = colors) {
        val home = state.query.isBlank()
        val page = state.page.takeUnless { home }
        val library = state.library
        val hasBook = library.bookSavedAt != null
        val canDownload = !state.offline && state.download == null && !state.accountBusy
        var confirmBook by remember(state.accountBusy, hasBook) { mutableStateOf(false) }
        val requestBook: () -> Unit = {
            if (hasBook) onAction(Action.RefreshBook)
            else confirmBook = true
        }
        if (confirmBook) {
            BookDialog(hasBook, canDownload, { confirmBook = false }, onAction)
        }
        var groupTarget by remember(library.event) { mutableStateOf<Entry?>(null) }
        val target = groupTarget
        if (target != null) {
            val currentGroup = library.favoriteGroups
                .firstOrNull { group -> group.entries.any { it.extension == target.extension } }?.name.orEmpty()
            GroupDialog(target, library.favoriteGroups.map { it.name }, currentGroup, library.event,
                close = { groupTarget = null }, action = onAction)
        }
        val event = page?.event ?: library.event
        val favorites = remember(library.favorites, library.event, event) {
            if (event == library.event) library.favorites.mapTo(mutableSetOf()) { it.extension }
            else emptySet<String>()
        }
        val cached = remember(library.entries, favorites, state.settings.defaultSort) {
            sortEntries(library.entries.filterNot { it.extension in favorites },
                state.settings.defaultSort)
        }
        var groupFilter by remember(library.event) { mutableStateOf<String?>(null) }
        val groupNames = remember(library.favoriteGroups) { library.favoriteGroups.map { it.name } }
        val activeGroup = groupFilter?.takeIf { it.isEmpty() || it in groupNames }
        val shownFavorites = remember(library.favorites, library.favoriteGroups, activeGroup,
            state.settings.favoriteGroups, state.settings.defaultSort, library.favoritesCustomOrder) {
            val visible = if (!state.settings.favoriteGroups || activeGroup == null) library.favorites
            else library.favorites.filter { entry ->
                val group = library.favoriteGroups
                    .firstOrNull { it.entries.any { fav -> fav.extension == entry.extension } }?.name.orEmpty()
                group == activeGroup
            }
            if (library.favoritesCustomOrder) visible else sortEntries(visible, state.settings.defaultSort)
        }
        var favoriteMove by remember(library.event) { mutableStateOf<String?>(null) }
        val movingIndex = favoriteMove?.let { extension ->
            shownFavorites.indexOfFirst { it.extension == extension }
        } ?: -1
        LaunchedEffect(favoriteMove, movingIndex) {
            if (favoriteMove != null && movingIndex < 0) favoriteMove = null
        }
        if (movingIndex >= 0) {
            val moving = shownFavorites[movingIndex]
            FavoriteOrderDialog(
                moving,
                canMoveUp = movingIndex > 0,
                canMoveDown = movingIndex < shownFavorites.lastIndex,
                close = { favoriteMove = null },
                move = { delta ->
                    val other = shownFavorites[movingIndex + delta]
                    favoriteMove = null
                    onAction(Action.MoveFavorite(library.event, moving.extension, other.extension))
                }
            )
        }
        val list = rememberLazyListState()
        val showFooterStatus by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
        var previousKey by remember { mutableStateOf(page?.key) }
        LaunchedEffect(page?.key) {
            val key = page?.key
            if (previousKey != key) {
                val navigating = previousKey != null && previousKey?.query == key?.query
                list.scrollToItem(if (navigating && page?.entries?.isNotEmpty() == true) 1 else 0)
                previousKey = key
            }
        }
        Surface(color = colors.background, contentColor = colors.onBackground) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Navbar(event, state, canDownload, requestBook, onAction)
                SessionStatus(state, onAction)
                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val width = (maxWidth.value.coerceAtMost(960f) - 32) / LocalDensity.current.fontScale
                    val wide = width >= 640
                    val tiny = width < 310
                    val enabled = state.busy == null && !state.accountBusy
                    LazyColumn(
                        modifier = Modifier.widthIn(max = 960.dp).fillMaxSize().testTag("phonebook"),
                        state = list,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 24.dp)
                    ) {
                        item {
                            Text(
                                if (event.isBlank()) localString(R.string.phonebook)
                                else localString(R.string.phonebook_of, event),
                                Modifier.semantics { heading() },
                                fontSize = when { wide -> 40.sp; width < 205 -> 24.sp; else -> 32.sp },
                                lineHeight = when { wide -> 48.sp; width < 205 -> 30.sp; else -> 39.sp },
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(16.dp))
                            QueryField(state.query, width < 330, onAction)
                            Spacer(Modifier.height(12.dp))
                            if (!home && library.bookSavedAt != null) {
                                SectionHint(localString(R.string.section_search_hint))
                            }
                            if (page == null && enabled && state.error == null && (!home || library.entries.isEmpty() && favorites.isEmpty())) {
                                Text(localString(R.string.type_to_search_hint),
                                    color = colors.onSurfaceVariant)
                            }
                            RequestStatus(state, onAction)
                            if (page != null) {
                                Text(
                                    pluralStringResource(R.plurals.results_found, page.total, page.total),
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    color = colors.secondary
                                )
                                val saved = localDateTime(page.savedAt)
                                val refresh: @Composable () -> Unit = {
                                    TextButton(onClick = { onAction(Action.Refresh) }, enabled = enabled) {
                                        Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(localString(R.string.refresh_cache))
                                    }
                                }
                                if (width < 340) {
                                    Text(localString(R.string.saved_at, saved), color = colors.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall)
                                    refresh()
                                } else {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(localString(R.string.saved_at, saved), Modifier.weight(1f),
                                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                        refresh()
                                    }
                                }
                            }
                        }
                        if (home) {
                            if (state.settings.favoriteGroups) {
                                item {
                                    GroupFilters(groupNames, activeGroup) { groupFilter = it }
                                }
                            }
                            item { SectionTitle(localString(R.string.favorites)) }
                            if (favorites.isEmpty()) {
                                item { SectionHint(localString(R.string.favorites_empty)) }
                            } else if (shownFavorites.isEmpty()) {
                                item { SectionHint(localString(R.string.group_filter_empty)) }
                            }
                            items(shownFavorites.size) { index ->
                                val entry = shownFavorites[index]
                                val group = library.favoriteGroups
                                    .firstOrNull { it.entries.any { fav -> fav.extension == entry.extension } }?.name.orEmpty()
                                DirectoryRow(entry, wide, tiny, index % 2 == 0, true, event, onAction,
                                    numberAction = state.settings.numberAction,
                                    showGroup = state.settings.favoriteGroups, groupName = group,
                                    onGroup = { groupTarget = it },
                                    onLongPress = { favoriteMove = entry.extension })
                                HorizontalDivider()
                            }
                            item {
                                SectionTitle(localString(
                                    if (library.bookSavedAt != null) R.string.downloaded_entries else R.string.cached_entries))
                                SectionHint(localString(when {
                                    library.bookSavedAt != null -> R.string.hint_book
                                    library.entries.isEmpty() -> R.string.hint_no_saved
                                    cached.isEmpty() -> R.string.hint_all_favorites
                                    else -> R.string.hint_cached_partial
                                }))
                            }
                            items(cached.size) { index ->
                                DirectoryRow(cached[index], wide, tiny, index % 2 == 0, false, event, onAction,
                                    numberAction = state.settings.numberAction)
                                HorizontalDivider()
                            }
                        } else if (page != null && page.entries.isNotEmpty()) {
                            item {
                                TableHeader(page.key.order, wide, tiny, enabled) { onAction(Action.Sort(it)) }
                                HorizontalDivider(thickness = 2.dp)
                            }
                            items(page.entries.size) { index ->
                                val entry = page.entries[index]
                                DirectoryRow(entry, wide, tiny, index % 2 == 0, entry.extension in favorites, event, onAction,
                                    numberAction = state.settings.numberAction)
                                HorizontalDivider()
                            }
                            item {
                                Spacer(Modifier.height(18.dp))
                                if (showFooterStatus) RequestStatus(state, onAction)
                                Pager(page.key.page, page.pages, width, enabled) { onAction(Action.Go(it)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun localDateTime(time: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(time, locale) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(time))
    }
}

@Composable
private fun noticeText(notice: UiNotice): String = when (notice.code) {
    Code.SEARCHING -> localString(R.string.notice_searching)
    Code.REFRESHING -> localString(R.string.notice_refreshing)
    Code.SORTING -> localString(R.string.notice_sorting)
    Code.LOADING_PAGE -> localString(R.string.notice_loading_page, notice.arg)
    Code.EVENT_CHANGED -> localString(R.string.notice_event_changed)
    Code.SESSION_EXPIRED -> localString(R.string.notice_session_expired)
    Code.LOGIN_REQUIRED -> localString(R.string.notice_login_required)
    Code.REFRESH_FAILED -> localString(R.string.notice_refresh_failed)
    Code.OFFLINE_PAGE -> localString(R.string.notice_offline_page)
    Code.SEARCH_FAILED -> localString(R.string.notice_search_failed, notice.arg)
    Code.STORAGE_PAGES -> localString(R.string.notice_storage_pages)
    Code.STORAGE_SAVED -> localString(R.string.notice_storage_saved)
    Code.SIGNED_IN -> localString(R.string.notice_signed_in, notice.arg)
    Code.LOGIN_FAILED -> localString(R.string.notice_login_failed)
    Code.SIGNED_OUT -> localString(R.string.notice_signed_out)
    Code.SIGNED_OUT_LOCAL -> localString(R.string.notice_signed_out_local)
    Code.DOWNLOADED -> localString(R.string.notice_downloaded, notice.arg, notice.arg2)
    Code.CANCELED -> localString(R.string.notice_download_canceled)
    Code.OFFLINE_STOPPED -> localString(R.string.notice_offline_stopped)
    Code.WIFI_REQUIRED -> localString(R.string.notice_wifi_required)
    Code.ALREADY_SYNCING -> localString(R.string.notice_already_syncing)
    Code.LOGIN_FOR_DOWNLOAD -> localString(R.string.notice_login_for_download)
    Code.DOWNLOAD_CHANGED -> localString(R.string.notice_download_changed)
    Code.DOWNLOAD_FAILED -> localString(R.string.notice_download_failed)
    Code.DOWNLOAD_STORAGE -> localString(R.string.notice_download_storage)
    Code.EVENT_REMOVED -> localString(R.string.notice_event_removed, notice.arg)
    Code.MY_LOAD_FAILED -> localString(R.string.notice_my_load_failed)
    Code.MY_SESSION_EXPIRED -> localString(R.string.notice_my_session_expired)
    else -> notice.code
}

@Composable
private fun syncErrorText(code: String): String = when (code) {
    Code.NETWORK -> localString(R.string.sync_error_network)
    Code.AUTH -> localString(R.string.sync_error_auth)
    Code.LAYOUT -> localString(R.string.sync_error_layout)
    Code.EVENT -> localString(R.string.sync_error_event)
    Code.STORAGE -> localString(R.string.sync_error_storage)
    else -> code
}

@Composable
private fun numberClickLabel(action: NumberAction): String = when (action) {
    NumberAction.DIAL -> localString(R.string.action_open_dialer)
    NumberAction.COPY -> localString(R.string.copy_extension)
    NumberAction.SIP -> localString(R.string.action_open_sip)
}

private fun numberTapAction(action: NumberAction, number: String): Action = when (action) {
    NumberAction.DIAL -> Action.Dial(number)
    NumberAction.COPY -> Action.Copy(number)
    NumberAction.SIP -> Action.Sip(number)
}

@Composable
private fun BookSummary(count: Int, saved: String, tiny: Boolean, enabled: Boolean, refresh: () -> Unit) {
    val summary: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(pluralStringResource(R.plurals.book_summary, count, count), style = MaterialTheme.typography.titleSmall)
            Text(localString(R.string.book_saved_hint, saved), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val button: @Composable () -> Unit = {
        TextButton(onClick = refresh, enabled = enabled) {
            Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
            Spacer(Modifier.width(5.dp))
            Text(localString(R.string.refresh_now))
        }
    }
    if (tiny) {
        summary(Modifier)
        button()
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            summary(Modifier.weight(1f))
            button()
        }
    }
}

@Composable
private fun SyncSummary(sync: SyncStatus, dailyRefresh: Boolean) {
    val colors = MaterialTheme.colorScheme
    val successTime = sync.lastSuccess
    val success = if (successTime != null) localDateTime(successTime) else null
    val errorCode = sync.lastError
    val error = if (errorCode != null) syncErrorText(errorCode) else null
    val base = listOfNotNull(sync.lastSuccess, sync.lastAttempt).maxOrNull()
    val next = if (dailyRefresh && base != null)
        localDateTime(base + DAILY_REFRESH_INTERVAL_MS) else null
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).testTag("syncStatus")) {
        Text(
            if (success != null) localString(R.string.sync_last_success, success)
            else localString(R.string.sync_no_success),
            style = MaterialTheme.typography.bodySmall
        )
        if (error != null) {
            Text(localString(R.string.sync_last_error, error),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
        Text(
            if (next != null) localString(R.string.sync_next, next)
            else localString(R.string.sync_next_off),
            style = MaterialTheme.typography.bodySmall
        )
        Text(localString(R.string.sync_timing_note), style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant)
    }
}

@Composable
private fun SwitchRow(
    title: String, help: String, checked: Boolean, tag: String, enabled: Boolean = true,
    onToggle: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(controlShape)
        .background(MaterialTheme.colorScheme.surfaceVariant)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onToggle)
        .testTag(tag)
        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
        .testTag(tag)
        .padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun OptionHeading(text: String) {
    Text(text, Modifier.padding(top = 14.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun DailyRefresh(checked: Boolean, enabled: Boolean, action: (Action) -> Unit) {
    Box(Modifier.padding(top = 8.dp)) {
        SwitchRow(
            title = localString(R.string.daily_refresh),
            help = localString(R.string.daily_refresh_help),
            checked = checked, tag = "dailyRefresh", enabled = enabled
        ) { action(Action.SetDailyRefresh(it)) }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp, 24.dp).background(yellow))
        Text(title, Modifier.padding(start = 10.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SectionHint(text: String) {
    Text(text, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun GroupFilters(groups: List<String>, selected: String?, onSelect: (String?) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val all = localString(R.string.group_all)
        val ungrouped = localString(R.string.group_ungrouped)
        FilterChip(selected = selected == null, onClick = { onSelect(null) },
            label = { Text(all) }, modifier = Modifier.testTag("groupChip-all"))
        FilterChip(selected = selected == "", onClick = { onSelect("") },
            label = { Text(ungrouped) }, modifier = Modifier.testTag("groupChip-ungrouped"))
        groups.forEach { name ->
            FilterChip(selected = selected == name, onClick = { onSelect(name) },
                label = { Text(name) }, modifier = Modifier.testTag("groupChip-$name"))
        }
    }
}

@Composable
private fun RequestStatus(state: SearchUiState, onAction: (Action) -> Unit) {
    val busy = state.busy
    if (busy != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(noticeText(busy), Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
    }
    val error = state.error
    if (error != null) {
        Text(noticeText(error), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error)
        TextButton(onClick = { onAction(Action.Retry) }, enabled = state.busy == null) {
            Text(localString(R.string.retry))
        }
    }
}

@Composable
private fun SessionStatus(state: SearchUiState, action: (Action) -> Unit) {
    val bar = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(horizontal = 16.dp)
    val progress = state.download
    if (progress != null) {
        val unit = localString(R.string.unit_contacts)
        val status = localString(if (state.library.bookSavedAt == null) R.string.downloading else R.string.refreshing_book)
        val text = if (progress.pages == 0) localString(R.string.progress_start, status)
        else localString(R.string.progress_count, status, progress.loaded, progress.pages, unit)
        Row(bar, verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { action(Action.CancelDownload) }, enabled = !state.accountBusy) {
                Text(localString(R.string.cancel))
            }
        }
        if (progress.pages == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { progress.loaded.toFloat() / progress.pages },
            modifier = Modifier.fillMaxWidth())
    }
    val notice = state.notice
    if (notice != null) {
        Row(bar, verticalAlignment = Alignment.CenterVertically) {
            Text(noticeText(notice), Modifier.weight(1f).heightIn(max = 112.dp).verticalScroll(rememberScrollState())
                .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = { action(Action.DismissNotice) }, enabled = !state.accountBusy) {
                Icon(Icons.Default.Close, localString(R.string.dismiss_notice))
            }
        }
    }
    if (state.accountBusy) {
        AlertDialog(onDismissRequest = {}, confirmButton = {}, text = {
            Column {
                Text(
                    localString(if (state.account == null) R.string.logging_in else R.string.logging_out),
                    Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }
                )
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        })
    }
}

private enum class Panel { Login, Clear, Help, Impressum, Events, Options, MyExtensions }

@Composable
private fun Navbar(event: String, state: SearchUiState, canDownload: Boolean, requestBook: () -> Unit, action: (Action) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var panel by remember(state.account, state.accountBusy) { mutableStateOf<Panel?>(null) }
    var eventPrompt by remember { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val dark = isSystemInDarkTheme()
    val ink = if (dark) yellow else charcoal
    val itemColor: (Boolean) -> Color = { enabled -> if (enabled) Color.White else Color.LightGray.copy(alpha = .65f) }
    val title = if (event.isBlank()) localString(R.string.app_title) else event
    val menuState = localString(if (menu) R.string.menu_expanded else R.string.menu_collapsed)
    Surface(color = if (dark) charcoal else yellow, contentColor = ink) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Phone, null)
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(controlShape)
                    .clickable(enabled = !state.accountBusy, role = Role.Button,
                        onClickLabel = localString(R.string.events_choose, title)) {
                        focus.clearFocus()
                        menu = false
                        action(Action.LoadEvents)
                        panel = Panel.Events
                    }
                    .testTag("eventSwitcher")
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, Modifier.weight(1f),
                    fontSize = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Default.ArrowDropDown, null, tint = ink)
            }
            if (state.offline) {
                Text(localString(R.string.offline), Modifier.background(ink, controlShape)
                    .padding(horizontal = 6.dp, vertical = 3.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (dark) charcoal else yellow,
                    style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.width(10.dp))
            }
            Box {
                IconButton(onClick = { focus.clearFocus(); menu = true }, enabled = !state.accountBusy,
                    modifier = Modifier.border(1.dp, ink.copy(alpha = .65f), controlShape)
                    .semantics { stateDescription = menuState }) {
                    Icon(Icons.Default.Menu, localString(R.string.menu), tint = ink)
                }
                DropdownMenu(expanded = menu && !state.accountBusy, onDismissRequest = { menu = false }, containerColor = charcoal) {
                    if (state.account != null) {
                        Text(localString(R.string.signed_in_as, state.account),
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            color = yellow, style = MaterialTheme.typography.labelLarge)
                        DropdownMenuItem(text = { Text(localString(R.string.log_out), color = Color.White) },
                            onClick = { menu = false; action(Action.Logout) })
                        DropdownMenuItem(text = { Text(localString(R.string.menu_my_extensions), color = Color.White) },
                            onClick = {
                                menu = false
                                action(Action.ShowMyExtensions)
                                panel = Panel.MyExtensions
                            })
                    }
                    DropdownMenuItem(text = { Text(localString(R.string.menu_options), color = Color.White) },
                        onClick = { menu = false; panel = Panel.Options })
                    if (state.account == null) {
                        val loginEnabled = !state.offline && state.download == null
                        DropdownMenuItem(text = { Text(localString(R.string.log_in), color = itemColor(loginEnabled)) },
                            enabled = loginEnabled, onClick = { menu = false; panel = Panel.Login })
                    }
                    val bookTitle = localString(
                        if (state.library.bookSavedAt != null) R.string.menu_refresh_book else R.string.menu_download_book)
                    DropdownMenuItem(text = { Text(bookTitle, color = itemColor(canDownload)) },
                        enabled = canDownload, onClick = {
                            menu = false
                            requestBook()
                        })
                    DropdownMenuItem(text = { Text(localString(R.string.menu_help), color = Color.White) },
                        onClick = { menu = false; panel = Panel.Help })
                    DropdownMenuItem(text = { Text(localString(R.string.menu_impressum), color = Color.White) },
                        onClick = { menu = false; panel = Panel.Impressum })
                }
            }
        }
    }
    val activePanel = panel
    when (activePanel) {
        Panel.Login -> LoginDialog(close = { panel = null },
            enabled = !state.offline && !state.accountBusy, action = action)
        Panel.Events -> EventsDialog(state, close = { panel = null },
            prompt = { target -> panel = null; eventPrompt = target }, action = action)
        Panel.Options -> OptionsDialog(state, canDownload, close = { panel = null },
            clear = { panel = Panel.Clear }, action = action)
        Panel.MyExtensions -> MyExtensionsDialog(state,
            close = { panel = null; action(Action.HideMyExtensions) }, action = action)
        Panel.Clear, Panel.Help, Panel.Impressum -> InfoDialog(activePanel, state, close = { panel = null }, action = action)
        null -> Unit
    }
    val pending = eventPrompt
    if (pending != null) {
        EventDownloadDialog(
            event = pending,
            switching = pending != state.library.event,
            enabled = !state.offline && state.download == null && !state.accountBusy,
            dismiss = { eventPrompt = null },
            action = action
        )
    }
}

@Composable
private fun InfoDialog(panel: Panel, state: SearchUiState, close: () -> Unit, action: (Action) -> Unit) {
    val confirm = panel == Panel.Clear
    val title = when (panel) {
        Panel.Clear -> localString(R.string.clear_cache_title)
        Panel.Help -> localString(R.string.menu_help)
        Panel.Impressum -> localString(R.string.menu_impressum)
        else -> ""
    }
    val dailyNote = if (state.dailyRefresh) " " + localString(R.string.clear_cache_daily_note) else ""
    val clearMessage = localString(R.string.clear_cache_message_public) + dailyNote
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (panel) {
                    Panel.Clear -> Text(clearMessage)
                    Panel.Help -> Text(localString(R.string.help_text))
                    Panel.Impressum -> {
                        Text(localString(R.string.impressum_text))
                        for ((name, url) in listOf("EVENTPHONE" to "https://eventphone.de/", "GURU3" to "https://guru3.eventphone.de/")) {
                            TextButton(onClick = { action(Action.OpenSite(url)) }) {
                                Text(name, textDecoration = TextDecoration.Underline)
                            }
                        }
                    }
                    else -> Unit
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                close()
                if (panel == Panel.Clear) action(Action.ClearCache)
            }) {
                if (panel == Panel.Clear) Text(localString(R.string.delete), color = MaterialTheme.colorScheme.error)
                else Text(localString(R.string.ok))
            }
        },
        dismissButton = { if (confirm) TextButton(onClick = close) { Text(localString(R.string.cancel)) } }
    )
}

@Composable
private fun EventsDialog(state: SearchUiState, close: () -> Unit, prompt: (String) -> Unit, action: (Action) -> Unit) {
    val current = state.library.event
    val hasBook = state.library.bookSavedAt != null
    val marker = localString(R.string.events_current_marker)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(localString(R.string.events_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (state.eventsBusy) {
                    Text(localString(R.string.events_loading),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
                if (state.eventsFailed) {
                    Text(localString(R.string.events_failed),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { action(Action.LoadEvents) }, enabled = !state.eventsBusy && !state.offline) {
                        Text(localString(R.string.retry))
                    }
                }
                if (current.isNotBlank()) {
                    Text(localString(R.string.events_current, current),
                        Modifier.padding(top = 8.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.labelLarge)
                }
                if (state.events.isEmpty() && !state.eventsBusy && !state.eventsFailed) {
                    Text(localString(R.string.events_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                state.events.forEach { name ->
                    val isCurrent = name == current
                    val choose = localString(R.string.events_choose, name)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClickLabel = choose) {
                                when {
                                    isCurrent && hasBook -> close()
                                    !isCurrent && name in state.cachedEvents -> {
                                        close()
                                        action(Action.SwitchEvent(name))
                                    }
                                    else -> prompt(name)
                                }
                            }
                            .testTag("eventRow-$name")
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal)
                            if (isCurrent) {
                                Text(marker, Modifier.testTag("eventCurrent-$name"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(localString(R.string.close)) } }
    )
}

@Composable
private fun EventDownloadDialog(event: String, switching: Boolean, enabled: Boolean, dismiss: () -> Unit, action: (Action) -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = {
            Text(localString(if (switching) R.string.events_switch_title else R.string.events_download_title, event))
        },
        text = {
            Text(localString(if (switching) R.string.events_switch_message else R.string.events_download_message, event),
                Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = {
            TextButton(enabled = enabled, onClick = {
                dismiss()
                action(Action.DownloadEvent(event))
            }) {
                Text(localString(if (switching) R.string.events_switch_confirm else R.string.download))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(localString(R.string.cancel)) } }
    )
}

@Composable
private fun OptionsDialog(
    state: SearchUiState,
    canDownload: Boolean,
    close: () -> Unit,
    clear: () -> Unit,
    action: (Action) -> Unit
) {
    val settings = state.settings
    val library = state.library
    val bookSavedAt = library.bookSavedAt
    AlertDialog(
        onDismissRequest = close,
        title = { Text(localString(R.string.options_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OptionHeading(localString(R.string.phonebook))
                if (bookSavedAt != null) {
                    BookSummary(library.bookCount, localDateTime(bookSavedAt), true, canDownload) {
                        close()
                        action(Action.RefreshBook)
                    }
                }
                if (bookSavedAt != null || state.dailyRefresh) {
                    DailyRefresh(state.dailyRefresh, !state.accountBusy, action)
                }
                if (bookSavedAt != null) {
                    SyncSummary(state.sync, state.dailyRefresh)
                }
                TextButton(
                    onClick = clear,
                    enabled = state.download == null && !state.accountBusy,
                    modifier = Modifier.testTag("optionClearCache")
                ) {
                    Text(localString(R.string.menu_clear_cache))
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                OptionHeading(localString(R.string.options_sort_title))
                SortField.entries.forEach { option ->
                    val label = when (option) {
                        SortField.EXTENSION -> localString(R.string.options_sort_extension)
                        SortField.NAME -> localString(R.string.options_sort_name)
                    }
                    ChoiceRow(label, settings.defaultSort == option, "optionSort-${option.name}") {
                        action(Action.SetDefaultSort(option))
                    }
                }
                Text(localString(R.string.options_sort_help),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                SwitchRow(
                    title = localString(R.string.options_wifi_title),
                    help = localString(R.string.options_wifi_help),
                    checked = settings.wifiOnly, tag = "optionWifiOnly"
                ) { action(Action.SetWifiOnly(it)) }
                OptionHeading(localString(R.string.options_number_title))
                NumberAction.entries.forEach { option ->
                    val label = when (option) {
                        NumberAction.DIAL -> localString(R.string.options_number_dial)
                        NumberAction.COPY -> localString(R.string.copy_extension)
                        NumberAction.SIP -> localString(R.string.options_number_sip)
                    }
                    ChoiceRow(label, settings.numberAction == option, "optionNumber-${option.name}") {
                        action(Action.SetNumberAction(option))
                    }
                }
                Text(localString(R.string.options_number_help),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                SwitchRow(
                    title = localString(R.string.options_groups_title),
                    help = localString(R.string.options_groups_help),
                    checked = settings.favoriteGroups, tag = "optionFavoriteGroups"
                ) { action(Action.SetFavoriteGroups(it)) }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                OptionHeading(localString(R.string.options_language_title))
                val languages = listOf(
                    "system" to R.string.options_language_system,
                    "en" to R.string.options_language_en,
                    "de" to R.string.options_language_de,
                    "nl" to R.string.options_language_nl
                )
                languages.forEach { (lang, res) ->
                    ChoiceRow(localString(res), settings.language == lang, "optionLanguage-$lang") {
                        action(Action.SetLanguage(lang))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(localString(R.string.close)) } }
    )
}

@Composable
private fun GroupChoice(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
        .testTag(tag)
        .padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun FavoriteOrderDialog(
    entry: Entry, canMoveUp: Boolean, canMoveDown: Boolean, close: () -> Unit, move: (Int) -> Unit
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(localString(R.string.favorite_order_title, entry.extension)) },
        text = {
            Column {
                Text(entry.name.ifBlank { entry.extension },
                    Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(
                    onClick = { move(-1) }, enabled = canMoveUp,
                    modifier = Modifier.fillMaxWidth().testTag("favoriteMoveUp")
                ) { Text(localString(R.string.favorite_move_up)) }
                TextButton(
                    onClick = { move(1) }, enabled = canMoveDown,
                    modifier = Modifier.fillMaxWidth().testTag("favoriteMoveDown")
                ) { Text(localString(R.string.favorite_move_down)) }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(localString(R.string.close)) } }
    )
}

@Composable
private fun GroupDialog(entry: Entry, groups: List<String>, current: String, event: String, close: () -> Unit, action: (Action) -> Unit) {
    var typed by remember { mutableStateOf("") }
    val none = localString(R.string.group_none)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(localString(R.string.group_dialog_title, entry.extension)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(localString(R.string.group_dialog_help, entry.name.ifBlank { entry.extension }),
                    Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                GroupChoice(none, current.isEmpty(), "groupChoice-none") {
                    close()
                    action(Action.SetFavoriteGroup(event, entry, ""))
                }
                groups.forEach { name ->
                    GroupChoice(name, current == name, "groupChoice-$name") {
                        close()
                        action(Action.SetFavoriteGroup(event, entry, name))
                    }
                }
                OutlinedTextField(
                    typed, { typed = it.take(maxGroupLength) },
                    Modifier.fillMaxWidth().padding(top = 8.dp).testTag("newGroup"),
                    singleLine = true,
                    label = { Text(localString(R.string.group_new_label)) }
                )
                TextButton(enabled = typed.isNotBlank(), onClick = {
                    close()
                    action(Action.SetFavoriteGroup(event, entry, typed.trim()))
                }, modifier = Modifier.testTag("saveGroup")) {
                    Text(localString(R.string.group_save))
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(localString(R.string.close)) } }
    )
}

@Composable
private fun MyExtensionsDialog(state: SearchUiState, close: () -> Unit, action: (Action) -> Unit) {
    val myError = state.myError
    val list = state.myExtensions
    AlertDialog(
        onDismissRequest = close,
        title = { Text(localString(R.string.my_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (state.myBusy) {
                    Text(localString(R.string.my_loading),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
                if (myError != null) {
                    Text(noticeText(UiNotice(myError)),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { action(Action.ShowMyExtensions) }, enabled = !state.myBusy) {
                        Text(localString(R.string.retry))
                    }
                }
                if (list != null && !state.myBusy && myError == null && list.isEmpty()) {
                    Text(localString(R.string.my_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (list != null) {
                    val grouped = list.groupBy { it.event }
                    grouped.forEach { (eventName, items) ->
                        val ordered = items.sortedWith(Comparator { first, second ->
                            compareExtensions(first.entry.extension, second.entry.extension)
                        })
                        Text(eventName, Modifier.padding(top = 10.dp, bottom = 2.dp).semantics { heading() },
                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary)
                        ordered.forEachIndexed { index, own ->
                            OwnExtensionRow(own, state.settings.numberAction, index % 2 == 0, action)
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close, modifier = Modifier.testTag("closeMyExtensions")) { Text(localString(R.string.close)) } }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OwnExtensionRow(own: OwnExtension, numberAction: NumberAction, striped: Boolean, onAction: (Action) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val entry = own.entry
    val spoken = localString(R.string.extension_spoken, entry.extension.toList().joinToString(" "))
    val clickLabel = numberClickLabel(numberAction)
    val longLabel = localString(R.string.copy_extension)
    val background = if (striped) colors.surfaceVariant else colors.background
    Column(Modifier.fillMaxWidth().background(background).padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.heightIn(min = 48.dp).combinedClickable(
                role = Role.Button,
                onClickLabel = clickLabel,
                onLongClickLabel = longLabel,
                onLongClick = { onAction(Action.Copy(entry.extension)) },
                onClick = { onAction(numberTapAction(numberAction, entry.extension)) }
            ).testTag("myExtension-${entry.extension}").padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart) {
                Text(entry.extension, Modifier.clearAndSetSemantics { contentDescription = spoken },
                    color = colors.primary, textDecoration = TextDecoration.Underline, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.name.ifBlank { "—" })
                if (entry.type.isNotBlank()) {
                    Text(entry.type, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
        Text(
            localString(if (own.listed) R.string.my_listed else R.string.my_unlisted),
            Modifier.padding(start = 4.dp, top = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (own.listed) colors.secondary else colors.onSurfaceVariant
        )
    }
}

@Composable
private fun BookDialog(refresh: Boolean, enabled: Boolean, close: () -> Unit, action: (Action) -> Unit) {
    val verb = localString(if (refresh) R.string.refresh else R.string.download)
    val keepCopy = if (refresh) " " + localString(R.string.book_dialog_keep_copy) else ""
    val message = localString(R.string.book_dialog_public) + keepCopy
    AlertDialog(
        onDismissRequest = close,
        title = { Text(localString(if (refresh) R.string.book_refresh_title else R.string.book_download_title)) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(enabled = enabled, onClick = {
                close()
                action(if (refresh) Action.RefreshBook else Action.DownloadBook)
            }) { Text(verb) }
        },
        dismissButton = { TextButton(onClick = close) { Text(localString(R.string.cancel)) } }
    )
}

@Composable
private fun LoginDialog(close: () -> Unit, enabled: Boolean, action: (Action) -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val dismiss = { username = ""; password = ""; close() }
    val ready = enabled && username.isNotBlank() && password.isNotEmpty()
    val submit = {
        if (ready) {
            val request = Action.Login(username.trim(), password)
            dismiss()
            action(request)
        }
    }
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = dismiss,
        title = { Text(localString(R.string.login_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(localString(R.string.login_intro))
                OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth().testTag("username"),
                    singleLine = true, label = { Text(localString(R.string.username)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next, autoCorrectEnabled = false))
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth().testTag("password"),
                    singleLine = true, label = { Text(localString(R.string.password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }))
                Text(localString(R.string.session_help))
            }
        },
        confirmButton = { TextButton(enabled = ready, onClick = submit) { Text(localString(R.string.log_in)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(localString(R.string.cancel)) } }
    )
}

@Composable
private fun QueryField(query: String, compact: Boolean, action: (Action) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val submit = {
        if (query.isNotBlank()) {
            focus.clearFocus()
            action(Action.Submit)
        }
    }
    val fieldLabel = localString(R.string.search_phonebook)
    Row(
        Modifier.fillMaxWidth().clip(controlShape).background(colors.surface)
            .border(if (focused) 2.dp else 1.dp, if (focused) colors.primary else colors.outline, controlShape)
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = query, onValueChange = { action(Action.Edit(it)) },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = fieldLabel },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary), singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            decorationBox = { input ->
                Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(
                        localString(if (compact) R.string.search_phonebook else R.string.search_hint),
                        Modifier.clearAndSetSemantics {},
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                    input()
                }
            }
        )
        if (query.isNotEmpty()) IconButton(onClick = { action(Action.Edit("")) }) {
            Icon(Icons.Default.Close, localString(R.string.clear_search))
        }
        VerticalDivider(color = colors.outline)
        Box(Modifier.width(54.dp).fillMaxHeight().background(yellow)
            .clickable(enabled = query.isNotBlank(), role = Role.Button, onClick = submit),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Search, localString(R.string.search), tint = charcoal)
        }
    }
}

@Composable
private fun TableHeader(order: String, wide: Boolean, tiny: Boolean, enabled: Boolean, sort: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val active = order.removePrefix("-")
    val descending = order.startsWith("-")
    val separateSort = tiny || (!wide && active !in columns.take(2))
    val labels = mapOf(
        "extension" to localString(R.string.column_extension),
        "name" to localString(R.string.column_name),
        "type" to localString(R.string.column_type),
        "location" to localString(R.string.column_location)
    )
    fun label(key: String) = labels[key] ?: key
    fun arrow(key: String) = when {
        key != active -> "↕"
        descending -> "↓"
        else -> "↑"
    }
    val ascending = localString(R.string.sort_ascending)
    val descendingText = localString(R.string.sort_descending)
    val notSorted = localString(R.string.sort_not_sorted)
    val stateText = localString(R.string.sort_state, label(active), if (descending) descendingText else ascending)
    val chooser: @Composable () -> Unit = {
        Box {
            TextButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.testTag("sortMenu").semantics {
                stateDescription = stateText
            }) {
                Text(if (separateSort) localString(R.string.sort_active, label(active), arrow(active))
                    else localString(R.string.sort_compact))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (key in columns) {
                    for (reverse in listOf(false, true)) {
                        val value = if (reverse) "-$key" else key
                        DropdownMenuItem(
                            text = { Text(localString(R.string.sort_menu_item, label(key),
                                if (reverse) descendingText else ascending)) },
                            modifier = Modifier.semantics { selected = value == order },
                            onClick = { open = false; if (value != order) sort(value) }
                        )
                    }
                }
            }
        }
    }
    if (separateSort) chooser()
    Row(verticalAlignment = Alignment.CenterVertically) {
        columns.take(if (wide) 4 else 2).forEachIndexed { index, key ->
            val cell = when {
                wide -> Modifier.weight(widths[index])
                index == 0 -> Modifier.fillMaxWidth(0.39f)
                else -> Modifier.weight(1f)
            }
            val columnState = when {
                active != key -> notSorted
                descending -> descendingText
                else -> ascending
            }
            val sortLabel = localString(R.string.sort_by, label(key))
            val headerText = localString(R.string.column_header,
                if (tiny && index == 0) localString(R.string.column_ext_short) else label(key), arrow(key))
            Box(cell.heightIn(min = 48.dp).semantics {
                heading()
                stateDescription = columnState
            }.clickable(enabled = enabled, role = Role.Button, onClickLabel = sortLabel) {
                sort(if (order == key) "-$key" else key)
            }.padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
                Text(headerText, Modifier.clearAndSetSemantics { contentDescription = label(key) },
                    fontWeight = FontWeight.Bold)
            }
        }
        if (!wide && !separateSort) chooser()
        if (wide) Spacer(Modifier.width(48.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DirectoryRow(
    entry: Entry, wide: Boolean, tiny: Boolean, striped: Boolean, favorite: Boolean,
    event: String, onAction: (Action) -> Unit,
    numberAction: NumberAction = NumberAction.DIAL,
    showGroup: Boolean = false, groupName: String = "",
    onGroup: (Entry) -> Unit = {},
    onLongPress: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val moveLabel = localString(R.string.favorite_move_action, entry.extension)
    val rowGesture = if (onLongPress != null) Modifier
        .pointerInput(entry.extension, onLongPress) {
            detectTapGestures(onLongPress = { onLongPress() })
        }
        .semantics {
            customActions = listOf(CustomAccessibilityAction(moveLabel) { onLongPress(); true })
        }
        .testTag("favoriteRow-${entry.extension}")
    else Modifier
    val background = Modifier.fillMaxWidth().background(if (striped) colors.surfaceVariant else colors.background)
        .then(rowGesture)
    val spokenExtension = localString(R.string.extension_spoken, entry.extension.toList().joinToString(" "))
    val clickLabel = numberClickLabel(numberAction)
    val longLabel = localString(R.string.copy_extension)
    val number: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier.heightIn(min = 48.dp).combinedClickable(
            role = Role.Button,
            onClickLabel = clickLabel,
            onLongClickLabel = longLabel,
            onLongClick = { onAction(Action.Copy(entry.extension)) },
            onClick = { onAction(numberTapAction(numberAction, entry.extension)) }
        ).padding(6.dp), contentAlignment = Alignment.CenterStart) {
            Text(entry.extension, Modifier.clearAndSetSemantics {
                contentDescription = spokenExtension
            }, color = colors.primary, textDecoration = TextDecoration.Underline, fontWeight = FontWeight.SemiBold)
        }
    }
    val star: @Composable () -> Unit = {
        val label = localString(if (favorite) R.string.favorite_remove else R.string.favorite_add, entry.extension)
        IconToggleButton(
            checked = favorite, onCheckedChange = { onAction(Action.ToggleFavorite(event, entry)) },
            modifier = Modifier.size(48.dp).semantics { contentDescription = label }
        ) {
            Box(Modifier.size(34.dp).background(if (favorite) yellow else Color.Transparent, controlShape),
                contentAlignment = Alignment.Center) {
                Text(if (favorite) "★" else "☆", Modifier.clearAndSetSemantics {},
                    color = if (favorite) charcoal else colors.onSurfaceVariant,
                    fontSize = with(LocalDensity.current) { 24.dp.toSp() },
                    lineHeight = with(LocalDensity.current) { 30.dp.toSp() })
            }
        }
    }
    val name: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.padding(horizontal = 6.dp, vertical = if (tiny) 2.dp else 10.dp)) {
            Text(entry.name.ifBlank { "—" })
            if (!wide) {
                val details = listOf(entry.type, entry.location).filter { it.isNotBlank() }
                if (details.isNotEmpty()) Text(details.joinToString(if (tiny) "\n" else " · "),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            if (showGroup && favorite) {
                val shownGroup = if (groupName.isBlank()) localString(R.string.group_none) else groupName
                val groupLabel = localString(R.string.group_row_label, shownGroup)
                TextButton(
                    onClick = { onGroup(entry) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("groupButton-${entry.extension}")
                        .semantics { contentDescription = groupLabel },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)
                ) {
                    Text(groupLabel)
                }
            }
        }
    }
    if (tiny) {
        Column(background.padding(bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                number(Modifier.weight(1f))
                star()
            }
            name(Modifier.fillMaxWidth())
        }
    } else {
        Row(background, verticalAlignment = Alignment.CenterVertically) {
            number(if (wide) Modifier.weight(widths[0]) else Modifier.fillMaxWidth(0.39f))
            name(Modifier.weight(if (wide) widths[1] else 1f))
            if (wide) {
                Text(entry.type, Modifier.weight(widths[2]).padding(6.dp))
                Text(entry.location, Modifier.weight(widths[3]).padding(6.dp))
            }
            star()
        }
    }
}

@Composable
private fun Pager(page: Int, pages: Int, width: Float, enabled: Boolean, go: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val labels = listOf(
        localString(R.string.pager_first), localString(R.string.pager_previous),
        localString(R.string.pager_next), localString(R.string.pager_last)
    )
    val compact = listOf("|‹", "‹", "›", "›|")
    val targets = listOf(1, page - 1, page + 1, pages)
    val availableWidth = minOf(width, 520f / LocalDensity.current.fontScale)
    val split = availableWidth < 310 || (pages > 999 && availableWidth < 380)
    val useLabels = availableWidth >= 420
    val pageOf = localString(R.string.pager_page_of, page, pages)
    val count: @Composable () -> Unit = {
        Text(localString(R.string.pager_count, page, pages), Modifier.padding(8.dp).clearAndSetSemantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = pageOf
        })
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (split) count()
        Row(Modifier.widthIn(max = 520.dp).fillMaxWidth().clip(controlShape).background(colors.surface)
            .border(1.dp, colors.outlineVariant, controlShape).height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically) {
            labels.forEachIndexed { index, label ->
                if (index > 0) VerticalDivider()
                if (index == 2 && !split) {
                    count()
                    VerticalDivider()
                }
                val available = enabled && targets[index] in 1..pages && targets[index] != page
                val goLabel = localString(R.string.pager_go, label)
                Box(Modifier.weight(if (useLabels && index == 1) 1.5f else 1f).heightIn(min = 48.dp)
                    .clickable(enabled = available, role = Role.Button) { go(targets[index]) },
                    contentAlignment = Alignment.Center) {
                    Text(if (useLabels) label else compact[index],
                        Modifier.clearAndSetSemantics { contentDescription = goLabel },
                        color = if (available) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.6f))
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 720)
@Composable
private fun LaunchPreview() {
    PhonebookScreen(SearchUiState()) {}
}

@Preview(widthDp = 360, heightDp = 760)
@Preview(widthDp = 390, heightDp = 800, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HomePreview() {
    val entries = previewResults().page!!.entries
    val now = System.currentTimeMillis()
    PhonebookScreen(SearchUiState(
        library = Library(event = "Example Camp", entries = entries, favorites = entries.take(1),
            bookSavedAt = now, bookCount = entries.size),
        dailyRefresh = true, sync = SyncStatus(lastAttempt = now, lastSuccess = now),
        settings = AppSettings(favoriteGroups = true)
    )) {}
}

private fun previewResults() = SearchUiState(
    query = "desk",
    page = PhonebookPage(
        SearchKey("desk", page = 2),
        listOf(Entry("1234", "Welcome desk", "DECT", "Entrance"), Entry("5678", "Help desk", "SIP", "Hall A")),
        total = 42, pages = 3, savedAt = System.currentTimeMillis(), event = "Example Camp"
    )
)

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Preview(showBackground = true, widthDp = 800, heightDp = 600, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(showBackground = true, widthDp = 320, heightDp = 800, fontScale = 1.4f)
@Composable
private fun ResultsPreview() {
    PhonebookScreen(previewResults()) {}
}

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun LoadingPreview() {
    PhonebookScreen(SearchUiState(query = "desk", busy = UiNotice(Code.SEARCHING))) {}
}

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun EmptyPreview() {
    val page = PhonebookPage(SearchKey("studio"), emptyList(), 0, 1, System.currentTimeMillis(), "Example Camp")
    PhonebookScreen(SearchUiState(query = "studio", page = page)) {}
}

@Preview(widthDp = 360, heightDp = 760, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(widthDp = 320, heightDp = 900, fontScale = 1.8f)
@Composable
private fun OfflineSavedPreview() {
    PhonebookScreen(previewResults().copy(offline = true)) {}
}

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun OfflineMissPreview() {
    PhonebookScreen(SearchUiState(query = "studio", offline = true, error = UiNotice(Code.OFFLINE_PAGE))) {}
}

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun FailurePreview() {
    PhonebookScreen(SearchUiState(query = "desk", error = UiNotice(Code.SEARCH_FAILED, "1"))) {}
}

@Preview(widthDp = 390, heightDp = 820)
@Composable
private fun RefreshFailurePreview() {
    PhonebookScreen(previewResults().copy(error = UiNotice(Code.REFRESH_FAILED))) {}
}

@Preview(widthDp = 360, heightDp = 760)
@Composable
private fun EventsPreview() {
    PhonebookScreen(SearchUiState(
        library = Library(event = "Example Camp", bookSavedAt = 1234L, bookCount = 42),
        events = listOf("Example Camp", "Other Camp")
    )) {}
}

@Preview(widthDp = 360, heightDp = 760)
@Composable
private fun MyExtensionsPreview() {
    PhonebookScreen(SearchUiState(
        account = "campuser",
        myExtensions = listOf(
            OwnExtension("Example Camp", Entry("1234", "Welcome desk", "DECT", "Entrance"), true),
            OwnExtension("Example Camp", Entry("5678", "Help desk", "SIP", "Hall A"), false)
        )
    )) {}
}
