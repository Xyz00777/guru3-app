package org.guru3.phonebook

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ScreenTest {
    @get:Rule val ui = createComposeRule()
    private val page = PhonebookPage(SearchKey("test"),
        listOf(Entry("0042", "Test information desk", "DECT handset", "Main hall")),
        21, 2, 0, "Test Camp")

    private fun reveal(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.onNodeWithTag("phonebook").performScrollToNode(matcher)
        return ui.onNode(matcher).performScrollTo().assertIsDisplayed()
    }

    private fun menu(label: String) {
        ui.onNodeWithContentDescription("Phonebook menu").performClick()
        ui.onNodeWithText(label).performScrollTo().performClick()
    }

    @Test fun impressumLinksAreExplicit() {
        val actions = mutableListOf<Action>()
        ui.setContent { PhonebookScreen(SearchUiState(), actions::add) }
        menu("Impressum")
        ui.onNodeWithText("unofficial, independent", substring = true).assertExists()
        ui.onNodeWithText("EVENTPHONE").performScrollTo().performClick()
        ui.onNodeWithText("GURU3").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(listOf(Action.OpenSite("https://eventphone.de/"), Action.OpenSite("https://guru3.eventphone.de/")), actions)
        }
    }

    @Test fun loginRequiresExplicitSubmissionAndReopensEmpty() {
        val actions = mutableListOf<Action>()
        ui.setContent { PhonebookScreen(SearchUiState(), actions::add) }
        menu("Log in")
        ui.onNodeWithTag("username").performTextInput("campuser")
        ui.onNodeWithTag("password").performTextInput("sample")
        ui.runOnIdle { assertEquals(0, actions.size) }
        ui.onNodeWithText("Log in").performClick()
        ui.onNodeWithTag("password").assertDoesNotExist()
        ui.runOnIdle {
            val login = actions.single() as Action.Login
            assertEquals("campuser", login.username)
            assertEquals("sample", login.password)
        }
        menu("Log in")
        ui.onNodeWithText("Log in").assertIsNotEnabled()
        ui.onNodeWithText("Cancel").performClick()
    }

    @Test fun accountAndNotice() {
        val actions = mutableListOf<Action>()
        ui.setContent {
            PhonebookScreen(SearchUiState(account = "campuser",
                notice = UiNotice(Code.SIGNED_IN, "campuser")), actions::add)
        }
        ui.onNodeWithText("Signed in as campuser.").assertIsDisplayed()
        ui.onNodeWithContentDescription("Dismiss notice").performClick()
        ui.onNodeWithContentDescription("Phonebook menu").performClick()
        ui.onNodeWithText("Signed in as campuser").assertIsDisplayed()
        ui.onNodeWithText("Log out").performClick()
        ui.runOnIdle { assertEquals(listOf(Action.DismissNotice, Action.Logout), actions) }
    }

    @Test fun confirmDownloadThenCancelWhileScrolled() {
        val actions = mutableListOf<Action>()
        val library = Library(event = page.event, entries = List(50) { page.entries.single().copy(extension = "$it") })
        val state = mutableStateOf(SearchUiState(library = library))
        ui.setContent { PhonebookScreen(state.value, actions::add) }
        menu("Download full phonebook")
        ui.onNodeWithText("CardDAV", substring = true).assertExists()
        ui.runOnIdle { assertEquals(0, actions.size) }
        ui.onNodeWithText("Download").performClick()
        ui.runOnIdle { state.value = state.value.copy(download = DownloadProgress(4, 300)) }
        ui.onNodeWithTag("phonebook").performScrollToIndex(35)
        ui.onNodeWithText("4 / 300 contacts", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle { assertEquals(listOf(Action.DownloadBook, Action.CancelDownload), actions) }
    }

    @Test fun publicBookRefreshAndDailyOptInAreSeparate() {
        val actions = mutableListOf<Action>()
        val library = Library(event = page.event, bookSavedAt = 1234L, bookCount = 42)
        val state = mutableStateOf(SearchUiState(library = library))
        ui.setContent { PhonebookScreen(state.value, actions::add) }
        ui.onNodeWithText("Refresh now").assertDoesNotExist()
        ui.onNodeWithText("Daily refresh").assertDoesNotExist()
        ui.onNodeWithText("Last successful refresh", substring = true).assertDoesNotExist()
        menu("Options")
        ui.onNodeWithTag("syncStatus").performScrollTo().assertExists()
        ui.onNodeWithText("Refresh now").performScrollTo().performClick()
        ui.onNodeWithText("Options").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf(Action.RefreshBook), actions) }
        menu("Options")
        val daily = ui.onNodeWithTag("dailyRefresh").performScrollTo()
        daily.assertIsOff().performClick()
        ui.runOnIdle {
            assertEquals(listOf(Action.RefreshBook, Action.SetDailyRefresh(true)), actions)
            state.value = state.value.copy(dailyRefresh = true, offline = true)
        }
        ui.onNodeWithTag("dailyRefresh").performScrollTo().assertIsOn().performClick()
        ui.runOnIdle { assertEquals(Action.SetDailyRefresh(false), actions.last()) }
    }

    @Test fun signedInUsesPublicDownloadAndKeepsPublicControls() {
        val actions = mutableListOf<Action>()
        val library = Library(event = page.event, bookSavedAt = 1234L, bookCount = 42)
        val state = mutableStateOf(SearchUiState(library = library, account = "campuser"))
        ui.setContent { PhonebookScreen(state.value, actions::add) }
        ui.onNodeWithText("Daily refresh").assertDoesNotExist()
        ui.onNodeWithText("Refresh now").assertDoesNotExist()
        ui.onNodeWithTag("eventSwitcher").assertExists()
        menu("Options")
        ui.onNodeWithText("Refresh now").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(listOf(Action.RefreshBook), actions) }

        state.value = state.value.copy(library = Library(event = page.event))
        actions.clear()
        ui.onNodeWithContentDescription("Phonebook menu").performClick()
        ui.onNodeWithText("Events").assertDoesNotExist()
        ui.onNodeWithText("Download full phonebook").performScrollTo().performClick()
        ui.onNodeWithText("CardDAV", substring = true).assertExists()
        ui.onNodeWithText("hundreds of requests", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Download").performClick()
        ui.runOnIdle {
            assertEquals(listOf(Action.DownloadBook), actions)
            state.value = state.value.copy(download = DownloadProgress(4, 300))
        }
        ui.onNodeWithText("4 / 300 contacts", substring = true).assertIsDisplayed()
    }

    @Test fun signedInHomeKeepsFavoritesAndPublicPhonebook() {
        val favorite = Entry("0042", "Public desk", "DECT", "Hall")
        val library = Library(event = "40C3", entries = listOf(favorite), favorites = listOf(favorite))
        ui.setContent { PhonebookScreen(SearchUiState(library = library, account = "campuser")) {} }
        ui.onNodeWithText("Phonebook of 40C3").assertExists()
        reveal(hasText("Favorites"))
        reveal(hasContentDescription("Remove 0042 from favorites")).assertIsOn()
    }

    @Test fun offlineBookSupportsLocalSearchButNotDownload() {
        val library = Library(event = page.event, bookSavedAt = 1234L, bookCount = 42)
        ui.setContent { PhonebookScreen(SearchUiState(library = library, offline = true)) {} }
        ui.onNodeWithText("Full phonebook · 42 extensions", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Refresh now").assertDoesNotExist()
        menu("Options")
        ui.onNodeWithText("Refresh now").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithContentDescription("Phonebook menu").performClick()
        ui.onNodeWithText("Refresh full phonebook").assertIsNotEnabled()
    }

    @Test fun actionsAndConfirmation() {
        val actions = mutableListOf<Action>()
        val library = Library(event = page.event, bookSavedAt = 1234L, bookCount = 42)
        ui.setContent { PhonebookScreen(SearchUiState("test", page, library = library), actions::add) }
        ui.onNodeWithText("Refresh now").assertDoesNotExist()
        ui.onNodeWithText("Daily refresh").assertDoesNotExist()
        ui.onNodeWithText("Refresh cache").performScrollTo().performClick()
        reveal(hasContentDescription("Extension 0 0 4 2")).performClick()
        reveal(hasContentDescription("Next page")).performClick()
        ui.onNodeWithContentDescription("Phonebook menu").performClick()
        ui.onNodeWithText("Events").assertDoesNotExist()
        ui.onNodeWithText("Clear cache").assertDoesNotExist()
        ui.onNodeWithText("Options").performClick()
        ui.onNodeWithTag("optionClearCache").performScrollTo().performClick()
        ui.onNodeWithText("Delete").performClick()
        ui.runOnIdle {
            assertEquals(listOf(Action.Refresh, Action.Dial("0042"), Action.Go(2), Action.ClearCache), actions)
        }
    }

    @Test fun offlineLargeText() {
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(360.dp)) {
                    PhonebookScreen(SearchUiState("test", page, offline = true)) {}
                }
            }
        }
        ui.onNodeWithText("Offline").assertIsDisplayed()
        ui.onNodeWithText("Refresh cache").performScrollTo().assertIsDisplayed()
        reveal(hasContentDescription("Next page"))
    }

    @Test fun homeShowsFavoritesOnceAndSendsEventScopedActions() {
        val favorite = page.entries.single()
        val other = Entry("0102", "Reception", "SIP", "Lobby")
        val library = Library(event = page.event, entries = listOf(favorite, other), favorites = listOf(favorite))
        val actions = mutableListOf<Action>()
        ui.setContent { PhonebookScreen(SearchUiState(library = library, offline = true), actions::add) }
        ui.onNodeWithText("Phonebook of Test Camp").assertExists()
        reveal(hasText("Favorites"))
        reveal(hasContentDescription("Remove 0042 from favorites")).assertIsOn().performClick()
        reveal(hasText("Cached entries"))
        reveal(hasContentDescription("Add 0102 to favorites")).assertIsOff().performClick()
        reveal(hasContentDescription("Extension 0 1 0 2")).performClick()
        ui.onNodeWithContentDescription("Add 0042 to favorites").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf(Action.ToggleFavorite(page.event, favorite),
                Action.ToggleFavorite(page.event, other), Action.Dial("0102")), actions)
        }
    }

    @Test fun largeTextSortAndLongExtension() {
        val entry = page.entries.single().copy(extension = "001234567890123456")
        val actions = mutableListOf<Action>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(360.dp)) {
                    PhonebookScreen(SearchUiState("test", page.copy(entries = listOf(entry))), actions::add)
                }
            }
        }
        reveal(hasTestTag("sortMenu")).performClick()
        ui.onNodeWithText("Name · Descending").performScrollTo().performClick()
        reveal(hasContentDescription("Extension ${entry.extension.toList().joinToString(" ")}")).performClick()
        reveal(hasContentDescription("Add ${entry.extension} to favorites")).performClick()
        ui.runOnIdle {
            assertEquals(listOf(Action.Sort("-name"), Action.Dial(entry.extension),
                Action.ToggleFavorite(page.event, entry)), actions)
        }
    }

    @Test fun numberTapFollowsSettingAndLongPressCopies() {
        val actions = mutableListOf<Action>()
        val state = mutableStateOf(SearchUiState("test", page, offline = true,
            settings = AppSettings(numberAction = NumberAction.SIP)))
        ui.setContent { PhonebookScreen(state.value, actions::add) }
        reveal(hasContentDescription("Extension 0 0 4 2")).performClick()
        ui.onNodeWithContentDescription("Extension 0 0 4 2").performTouchInput { longClick() }
        ui.runOnIdle {
            assertEquals(listOf(Action.Sip("0042"), Action.Copy("0042")), actions)
            state.value = state.value.copy(settings = AppSettings(numberAction = NumberAction.COPY))
        }
        ui.onNodeWithContentDescription("Extension 0 0 4 2").performClick()
        ui.runOnIdle {
            assertEquals(Action.Copy("0042"), actions.last())
            state.value = state.value.copy(settings = AppSettings(numberAction = NumberAction.DIAL))
        }
        ui.onNodeWithContentDescription("Extension 0 0 4 2").performClick()
        ui.runOnIdle { assertEquals(Action.Dial("0042"), actions.last()) }
    }

    @Test fun optionsChangeWifiNumberActionGroupsAndLanguage() {
        val actions = mutableListOf<Action>()
        ui.setContent { PhonebookScreen(SearchUiState(offline = true), actions::add) }
        menu("Options")
        ui.onNodeWithText("Searches are not affected", substring = true).assertExists()
        ui.onNodeWithTag("optionWifiOnly").performScrollTo().assertIsOff().performClick()
        ui.onNodeWithTag("optionNumber-SIP").performScrollTo().performClick()
        ui.onNodeWithTag("optionFavoriteGroups").performScrollTo().performClick()
        ui.onNodeWithTag("optionLanguage-de").performScrollTo().performClick()
        for (label in listOf("Open dialer", "Copy extension", "Open SIP app (e.g. Linphone)",
            "System", "English", "Deutsch", "Nederlands")) {
            ui.onNodeWithText(label).performScrollTo().assertExists()
        }
        ui.runOnIdle {
            assertEquals(listOf(Action.SetWifiOnly(true), Action.SetNumberAction(NumberAction.SIP),
                Action.SetFavoriteGroups(true), Action.SetLanguage("de")), actions)
        }
    }

    @Test fun eventsListRetrySwitchAndSameEvent() {
        val actions = mutableListOf<Action>()
        val state = mutableStateOf(SearchUiState(
            library = Library(event = "Test Camp", bookSavedAt = 1234L, bookCount = 10)))
        ui.setContent { PhonebookScreen(state.value, actions::add) }
        ui.onNodeWithTag("eventSwitcher").performClick()
        ui.runOnIdle {
            assertEquals(Action.LoadEvents, actions.single())
            state.value = state.value.copy(eventsBusy = true)
        }
        ui.onNodeWithText("Loading events…").assertExists()
        ui.runOnIdle { state.value = state.value.copy(eventsBusy = false, eventsFailed = true) }
        ui.onNodeWithText("Couldn’t load the events.").assertExists()
        ui.onNodeWithText("Retry").performClick()
        ui.runOnIdle {
            assertEquals(Action.LoadEvents, actions.last())
            state.value = state.value.copy(eventsFailed = false, events = listOf("Test Camp", "Other Camp"))
        }
        ui.onNodeWithText("Current event: Test Camp").assertExists()
        ui.onNodeWithTag("eventCurrent-Test Camp", useUnmergedTree = true).assertExists()
        // The current event with a saved book just closes the dialog.
        ui.onNodeWithTag("eventRow-Test Camp").performClick()
        ui.onNodeWithText("Current event: Test Camp").assertDoesNotExist()
        ui.runOnIdle { assertEquals(2, actions.size) }
        // An uncached event confirms before downloading; other events stay cached.
        ui.onNodeWithTag("eventSwitcher").performClick()
        ui.runOnIdle { state.value = state.value.copy(events = listOf("Test Camp", "Other Camp")) }
        ui.onNodeWithTag("eventRow-Other Camp").performClick()
        ui.onNodeWithText("Switch to Other Camp?").assertExists()
        ui.onNodeWithText("other events stay on this device", substring = true).assertExists()
        ui.onNodeWithText("CardDAV", substring = true).assertExists()
        ui.onNodeWithText("Switch and download").performClick()
        ui.runOnIdle {
            assertEquals(4, actions.size)
            assertEquals(Action.DownloadEvent("Other Camp"), actions.last())
        }
    }

    @Test fun eventsCachedEventSwitchesWithoutDownloadPrompt() {
        val actions = mutableListOf<Action>()
        val state = mutableStateOf(SearchUiState(
            library = Library(event = "Test Camp", bookSavedAt = 1234L, bookCount = 10),
            cachedEvents = setOf("Test Camp", "Other Camp")))
        ui.setContent { PhonebookScreen(state.value, actions::add) }
        ui.onNodeWithTag("eventSwitcher").performClick()
        ui.runOnIdle { state.value = state.value.copy(events = listOf("Test Camp", "Other Camp")) }
        ui.onNodeWithTag("eventRow-Other Camp").performClick()
        ui.onNodeWithText("Switch to Other Camp?").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf(Action.LoadEvents, Action.SwitchEvent("Other Camp")), actions)
        }
    }

    @Test fun eventsSameEventWithoutBookAsksDownload() {
        val actions = mutableListOf<Action>()
        val state = mutableStateOf(SearchUiState(library = Library(event = "Test Camp")))
        ui.setContent { PhonebookScreen(state.value, actions::add) }
        ui.onNodeWithTag("eventSwitcher").performClick()
        ui.runOnIdle { state.value = state.value.copy(events = listOf("Test Camp")) }
        ui.onNodeWithTag("eventRow-Test Camp").performClick()
        ui.onNodeWithText("Download phonebook for Test Camp?").assertExists()
        ui.onNodeWithText("CardDAV", substring = true).assertExists()
        ui.onNodeWithText("Download").performClick()
        ui.runOnIdle { assertEquals(Action.DownloadEvent("Test Camp"), actions.last()) }
    }

    @Test fun favoriteLongPressOpensMoveUpAndDown() {
        val first = Entry("0042", "Info desk", "DECT", "Hall")
        val second = Entry("0102", "Reception", "SIP", "Lobby")
        val library = Library(event = page.event, entries = listOf(first, second),
            favorites = listOf(first, second))
        val actions = mutableListOf<Action>()
        ui.setContent { PhonebookScreen(SearchUiState(library = library, offline = true), actions::add) }

        // Long-pressing the extension number still copies it.
        ui.onNodeWithContentDescription("Extension 0 0 4 2").performTouchInput { longClick() }
        ui.runOnIdle { assertEquals(listOf(Action.Copy("0042")), actions) }
        actions.clear()

        ui.onNodeWithText("Info desk").performTouchInput { longClick() }
        ui.onNodeWithText("Move 0042").assertExists()
        ui.onNodeWithTag("favoriteMoveUp").assertIsNotEnabled()
        ui.onNodeWithTag("favoriteMoveDown").performClick()
        ui.runOnIdle {
            assertEquals(listOf(Action.MoveFavorite(page.event, "0042", "0102")), actions)
        }
        ui.onNodeWithText("Move 0042").assertDoesNotExist()

        ui.onNodeWithText("Reception").performTouchInput { longClick() }
        ui.onNodeWithTag("favoriteMoveUp").performClick()
        ui.runOnIdle {
            assertEquals(Action.MoveFavorite(page.event, "0102", "0042"), actions.last())
        }
    }

    @Test fun optionsChangeDefaultSort() {
        val actions = mutableListOf<Action>()
        ui.setContent { PhonebookScreen(SearchUiState(offline = true), actions::add) }
        menu("Options")
        ui.onNodeWithTag("optionSort-NAME").performScrollTo().performClick()
        ui.onNodeWithTag("optionSort-EXTENSION").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(listOf(Action.SetDefaultSort(SortField.NAME),
                Action.SetDefaultSort(SortField.EXTENSION)), actions)
        }
    }

    @Test fun favoriteGroupsFilterAssignAndKeepStars() {
        val first = Entry("0042", "Info desk", "DECT", "Hall")
        val second = Entry("0102", "Reception", "SIP", "Lobby")
        val other = Entry("0203", "Kitchen", "DECT", "Cabin")
        val library = Library(event = page.event, entries = listOf(first, second, other),
            favorites = listOf(first, second),
            favoriteGroups = listOf(FavoriteGroup("Friends", listOf(first))))
        val actions = mutableListOf<Action>()
        val state = mutableStateOf(SearchUiState(library = library, offline = true,
            settings = AppSettings(favoriteGroups = true)))
        ui.setContent { PhonebookScreen(state.value, actions::add) }

        reveal(hasTestTag("groupChip-all")).assertIsSelected()
        ui.onNodeWithTag("groupChip-Friends").performScrollTo().performClick()
        ui.onNodeWithText("Group: None").assertDoesNotExist()
        reveal(hasText("Group: Friends"))
        ui.onNodeWithTag("groupChip-ungrouped").performScrollTo().performClick()
        ui.onNodeWithText("Group: Friends").assertDoesNotExist()
        ui.onNodeWithText("Group: None").assertExists()
        ui.onNodeWithTag("groupChip-all").performScrollTo().performClick()
        // Entries that are not favorites stay available below the favorites.
        reveal(hasText("Cached entries"))
        reveal(hasText("Kitchen"))

        reveal(hasTestTag("groupButton-0102")).performClick()
        ui.onNodeWithText("Group for 0102").assertExists()
        ui.onNodeWithTag("groupChoice-Friends").performScrollTo().performClick()
        reveal(hasTestTag("groupButton-0102")).performClick()
        ui.onNodeWithTag("groupChoice-none").performScrollTo().performClick()
        reveal(hasTestTag("groupButton-0102")).performClick()
        ui.onNodeWithTag("newGroup").performScrollTo().performTextInput("x".repeat(45))
        ui.onNodeWithTag("saveGroup").performScrollTo().performClick()

        reveal(hasContentDescription("Remove 0042 from favorites")).assertIsOn().performClick()
        reveal(hasContentDescription("Extension 0 1 0 2")).performClick()
        ui.runOnIdle {
            assertEquals(listOf(
                Action.SetFavoriteGroup(page.event, second, "Friends"),
                Action.SetFavoriteGroup(page.event, second, ""),
                Action.SetFavoriteGroup(page.event, second, "x".repeat(40)),
                Action.ToggleFavorite(page.event, first),
                Action.Dial("0102")
            ), actions)
        }
    }

    @Test fun syncStatusShowsLastRefreshErrorAndNextRun() {
        val library = Library(event = page.event, bookSavedAt = 1234L, bookCount = 42)
        val state = mutableStateOf(SearchUiState(library = library, dailyRefresh = true,
            sync = SyncStatus(lastAttempt = 1234L, lastSuccess = 1234L, lastError = Code.NETWORK)))
        ui.setContent { PhonebookScreen(state.value) {} }
        ui.onNodeWithText("Last successful refresh", substring = true).assertDoesNotExist()
        menu("Options")
        ui.onNodeWithText("Last successful refresh", substring = true).performScrollTo().assertExists()
        ui.onNodeWithText("Last error: Network error").performScrollTo().assertExists()
        ui.onNodeWithText("Next refresh while open: around", substring = true).performScrollTo().assertExists()
        ui.onNodeWithText("only while the app is open", substring = true).performScrollTo().assertExists()
        ui.runOnIdle { state.value = state.value.copy(dailyRefresh = false) }
        ui.onNodeWithText("Automatic refresh while open: off").performScrollTo().assertExists()
        ui.runOnIdle { state.value = state.value.copy(account = "campuser") }
        menu("Options")
        ui.onNodeWithText("Last successful refresh", substring = true).performScrollTo().assertExists()
        ui.onNodeWithText("Automatic refresh while open", substring = true).performScrollTo().assertExists()
    }

    @Test fun myExtensionsForSignedInAccountSupportRetryNumbersAndClose() {
        val actions = mutableListOf<Action>()
        val state = mutableStateOf(SearchUiState(
            account = "campuser", settings = AppSettings(numberAction = NumberAction.SIP)))
        ui.setContent { PhonebookScreen(state.value, actions::add) }
        ui.onNodeWithContentDescription("Phonebook menu").performClick()
        ui.onNodeWithText("Events").assertDoesNotExist()
        ui.onNodeWithText("Clear cache").assertDoesNotExist()
        ui.onNodeWithText("My extensions").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(listOf<Action>(Action.ShowMyExtensions), actions)
            state.value = state.value.copy(myBusy = true)
        }
        ui.onNodeWithText("Loading your extensions…").assertExists()
        ui.runOnIdle { state.value = state.value.copy(myBusy = false, myError = Code.MY_LOAD_FAILED) }
        ui.onNodeWithText("Couldn’t load your extensions.").assertExists()
        ui.onNodeWithText("Retry").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(2, actions.size)
            assertEquals(Action.ShowMyExtensions, actions.last())
            state.value = state.value.copy(myBusy = false, myError = null, myExtensions = listOf(
                OwnExtension("Test Camp", Entry("0042", "Info desk", "DECT", "Hall"), listed = true),
                OwnExtension("Test Camp", Entry("0102", "Reception", "SIP", "Lobby"), listed = false),
                OwnExtension("Other Camp", Entry("0203", "Kitchen", "DECT", "Cabin"), listed = true)
            ))
        }
        ui.onAllNodesWithText("Listed in phonebook").assertCountEquals(2)
        ui.onNodeWithText("Not listed in phonebook").assertExists()
        ui.onNodeWithText("Test Camp").assertExists()
        ui.onNodeWithText("Other Camp").assertExists()

        ui.onNodeWithContentDescription("Extension 0 1 0 2").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Extension 0 1 0 2").performTouchInput { longClick() }
        ui.runOnIdle {
            assertEquals(listOf<Action>(Action.ShowMyExtensions, Action.ShowMyExtensions,
                Action.Sip("0102"), Action.Copy("0102")), actions)
        }
        ui.onNodeWithTag("closeMyExtensions").performClick()
        ui.runOnIdle { assertEquals(Action.HideMyExtensions, actions.last()) }
    }

    @Test fun germanAndDutchRenderingAndLanguageSwitch() {
        val actions = mutableListOf<Action>()
        val state = mutableStateOf(SearchUiState(
            query = "test", page = page,
            library = Library(event = page.event, bookSavedAt = 1234L, bookCount = 42),
            offline = true, error = UiNotice(Code.OFFLINE_PAGE),
            settings = AppSettings(language = "de")))
        ui.setContent { PhonebookScreen(state.value, actions::add) }

        ui.onNodeWithText("Telefonbuch von Test Camp").assertExists()
        ui.onNodeWithText("21 Durchwahlen gefunden.").assertExists()
        ui.onNodeWithText("Diese Seite ist nicht gespeichert.").assertExists()
        reveal(hasContentDescription("Durchwahl 0 0 4 2"))
        ui.onNodeWithContentDescription("Telefonbuch-Menü").performClick()
        ui.onNodeWithText("Optionen").performScrollTo().performClick()
        ui.onNodeWithText("Sprache").performScrollTo().assertExists()
        ui.onNodeWithTag("optionLanguage-nl").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(Action.SetLanguage("nl"), actions.last())
            state.value = state.value.copy(settings = AppSettings(language = "nl"))
        }
        ui.onNodeWithText("Taal").performScrollTo().assertExists()
        ui.onNodeWithText("Sluiten").performClick()
        ui.onNodeWithText("Telefoonboek van Test Camp").assertExists()
        ui.onNodeWithText("Deze pagina is niet opgeslagen.").assertExists()
        reveal(hasContentDescription("Toestel 0 0 4 2"))
        ui.onNodeWithContentDescription("Telefoonboekmenu").performClick()
        ui.onNodeWithText("Opties").assertExists()
        ui.onNodeWithText("Colofon").assertExists()
        ui.onNodeWithText("Mijn toestellen").assertDoesNotExist()
    }
}
