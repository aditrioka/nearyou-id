## MODIFIED Requirements

### Requirement: ConversationListScreen renders the Pesan surface

The mobile app SHALL ship a Compose Multiplatform screen `ConversationListScreen` (file under `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/chat/`) that renders the authenticated conversation list as the body of the Pesan bottom-nav section (`mobile-home-tab-host` § "The Pesan section hosts the conversation list with an unread number on its nav item"); it is not a route of its own. As a section body it SHALL declare no `Scaffold` and no `TopAppBar` (`mobile-design-system` § single shell Scaffold), and SHALL take no back callback. It SHALL display an in-body header titled `stringResource(Res.string.chat_list_title)` ("*Pesan*") with no navigation icon and no actions (mockup frame 2 without its bell), in a header row at least 48 dp tall (the Notifikasi header's height with its "Tandai semua dibaca" button, so the title holds still across a section switch), over the search field (§ "The conversation list searches by person") and a scrollable list of conversation rows wrapped in a pull-to-refresh container, with the new-message button overlaid at the body's bottom end (§ "A new-message button starts a conversation with a followed person"), with the loading / empty / error states per § "Conversation list fetches the canonical endpoint and projects six states". The screen SHALL render under `NearYouTheme` (light/dark). No hardcoded UI string literal SHALL appear in the screen source.

#### Scenario: Initial render shows the Pesan title
- **WHEN** a test composes `ConversationListScreen` under `NearYouTheme` with a fake flow emitting a loaded list of conversations
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.chat_list_title)`

#### Scenario: No hardcoded UI strings in the chat screens
- **WHEN** inspecting the chat screen sources (`ConversationListScreen`, `ChatThreadScreen`, `NewMessageScreen`)
- **THEN** every `Text(...)` / `contentDescription = ...` / placeholder call site sources its text via `stringResource(Res.string.<name>)`; zero literal UI-string arguments appear

#### Scenario: The list is a section body without back or app-bar actions
- **WHEN** a test composes `ConversationListScreen` under `NearYouTheme` with a fake flow
- **THEN** the tree holds no back-navigation node (no `contentDescription` matching `stringResource(Res.string.cta_back)` or the former `CONVERSATION_LIST_BACK_TAG`) AND the header row holds the title only, with no clickable action
- **AND WHEN** inspecting `screens/chat/ConversationListScreen.kt` with comments stripped
- **THEN** it declares no `Scaffold(` and no `TopAppBar(`

#### Scenario: The search field lifts above the keyboard inside the shell
- **WHEN** inspecting `ConversationListScreen.kt` and `AppShellScreen.kt` with comments stripped
- **THEN** the shell body applies `consumeWindowInsets(padding)` around the section bodies AND the list's root applies `imePadding()`, so the keyboard inset is added once, less the consumed bottom bar (checked on a device with the keyboard up in task 7.3)

### Requirement: Chat navigation uses serializable root-stack routes with no PII

`NewMessageRoute` (a parameterless `@Serializable data object`) and `ChatThreadRoute` SHALL be declared in `NavKeys.kt` and registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (the iOS-saveable back stack). `ChatThreadRoute` is a `@Serializable data class` carrying:

- `conversationId: String`;
- the partner display fields `partnerUsername` / `partnerDisplayName` (defaulted `""`);
- the display-only Premium badge flag `partnerIsPremium: Boolean` (defaulted `false`, so a back stack saved before it existed still decodes);
- an optional `pendingEmbed: PendingPostEmbed?` (defaulted `null`), set only by the post-card send path. `PendingPostEmbed` is a nested `@Serializable data class` holding the post id and the coordinate-free `EmbeddedPostSnapshot` built from the card's public display fields (author handle and display name, content, `cityName`, `createdAt`, `editedAt`) — the same class of data `PostDetailRoute` already carries. It is not a `NavKey`, so it needs no `SerializersModule` entry.

Both routes SHALL be pushed onto the ROOT back stack (overlaying the section shell), mirroring `PostDetailRoute`. The conversation list has no route: it is the Pesan section of the shell (`mobile-home-tab-host`), and as of `chat-bottom-nav-section` the former `ConversationListRoute` is removed from `NavKeys.kt`, the `SerializersModule` and the entry provider. `ChatThreadRoute` (including its `pendingEmbed`) SHALL NOT declare a partner or author user-UUID property or any coordinate property (PII must not enter the serialized back stack).

#### Scenario: ChatThreadRoute carries no PII
- **WHEN** inspecting `ChatThreadRoute` and `PendingPostEmbed`
- **THEN** they hold a `conversationId` (a conversation UUID, not user PII), partner display fields, and an optional post id plus coordinate-free display snapshot only; there is NO partner or author user-id, latitude, or longitude property

#### Scenario: Routes are registered for the saveable back stack
- **WHEN** inspecting the `navSavedStateConfiguration` `SerializersModule`
- **THEN** `NewMessageRoute` and `ChatThreadRoute` are both registered (so the back stack restores after process death on iOS) AND no `ConversationListRoute` is declared or registered

#### Scenario: A route with a pending embed survives the saved-state round trip
- **GIVEN** a `ChatThreadRoute` carrying a `pendingEmbed`
- **WHEN** it is encoded and decoded through `navSavedStateConfiguration`
- **THEN** the decoded route equals the original, pending embed included

### Requirement: Conversation list fetches the canonical endpoint and projects six states

`ConversationsApiClient` SHALL issue `GET /api/v1/conversations` (cursor-paginated), with `q` when a search is active and `cursor` for a further page. The seam is `ConversationsFlow.loadPage(query, cursor)`, both `null` for the plain first page. `ConversationsRepository` SHALL map the HTTP **status** to a sealed `ConversationListOutcome` (`Loaded(conversations, nextCursor)`, `NetworkError`, `Error`, `SessionExpired`) with no generic fallthrough; a terminal 401 SHALL map to `SessionExpired` (delegated to the shipped `Auth` plugin / `SessionInvalidator`, not reimplemented). A pure Compose-free `conversationListUiState(outcome, isInitialLoad, query)` projection SHALL map to `Loading` / `Content` / `Empty` / `NoMatches(query)` / `Error` / `SessionRedirect`. `query` is the search the held outcome belongs to, `null` for none; an empty result is `NoMatches` when it is set and `Empty` when it is not. The loading/refresh behavior SHALL follow `mobile-design-system` § "Canonical list loading and refresh pattern" (initial-load skeleton vs refresh-over-retained-content; never two indicators; non-`Content` states rendered inside a scrollable).

The `HomeRoute`-scoped `ConversationListViewModel` (created inside the shell's Pesan section, so it survives section switches) SHALL expose exactly ONE `uiState: StateFlow<ConversationListUiState>` produced via `combine(_outcome, initialLoad, activeQuery) { … }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConversationListUiState.Loading)`, whose projection delegates to the pure `conversationListUiState(outcome, isInitialLoad, query)` function (reused, not reimplemented) — so the outcome→state mapping is owned by the ViewModel and is NOT recomputed in the composable (docs/11 §2.2). The initial-load flag SHALL be an INTERNAL (private) `MutableStateFlow` reflected only through `uiState` (which projects to `Loading` until the first outcome arrives); it SHALL NOT be a separate public flow. The raw fetched `ConversationListOutcome` SHALL remain exposed as the ViewModel's domain-state seam (a `StateFlow<ConversationListOutcome?>`, not a `ConversationListUiState`; the raw `Loaded` carries the partner UUID the PII-free `Content` rows strip). The pull-to-refresh indicator SHALL be a SEPARATE `isRefreshing` flag, NOT folded into `uiState`. `ConversationListScreen` SHALL collect that single `uiState` via `collectAsStateWithLifecycle()` and SHALL NOT recompute `conversationListUiState(...)` in the composable over separately-collected `outcome` / `isInitialLoad` flows.

#### Scenario: First-page request shape
- **GIVEN** a Ktor MockEngine capturing outbound requests
- **WHEN** `ConversationsApiClient` loads the first page
- **THEN** the captured request is `GET` with path `/api/v1/conversations` AND carries NO `cursor` and NO `q` parameter, AND the Bearer `Authorization` header is attached by the shipped `Auth` plugin (the client does not set it manually)

#### Scenario: Empty list projects to Empty, not Error
- **WHEN** the endpoint returns `200` with an empty conversation array
- **THEN** the outcome is `Loaded(conversations = [], nextCursor = null)` AND the projection (post-initial-load) is `ConversationListUiState.Empty` (rendering `chat_list_empty`, "Belum ada percakapan. Ketuk tombol Pesan baru untuk memulai."), distinct from `Error`

#### Scenario: Terminal 401 projects to SessionRedirect
- **WHEN** the load results in a terminal 401 after the `Auth` refresh fails
- **THEN** the outcome is `SessionExpired` AND the projection is `SessionRedirect` (a neutral placeholder, NOT the network-error/retry copy)

#### Scenario: Pull-to-refresh is available from a non-Content state
- **GIVEN** the screen is in the `Empty` or `Error` state
- **WHEN** the pull-to-refresh gesture is performed
- **THEN** the reload fetch is invoked AND the state remains the same non-`Content` state during the refresh (it does NOT flip to the initial-load skeleton)

#### Scenario: VM exposes one uiState StateFlow via stateIn delegating to the pure projection
- **WHEN** inspecting `ConversationListViewModel`
- **THEN** it exposes a single `uiState: StateFlow<ConversationListUiState>` produced via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConversationListUiState.Loading)` AND for the held `(outcome, isInitialLoad, activeQuery)` its value equals `conversationListUiState(outcome, isInitialLoad, activeQuery)` (the pure function is reused, not reimplemented) AND the initial-load flag is NOT exposed as a separate public flow

#### Scenario: ConversationListScreen observes the entry-scoped ViewModel's single uiState, not a composition-local projection
- **WHEN** inspecting the conversation-list composable in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/chat/ConversationListScreen.kt`
- **THEN** the screen collects the ViewModel's single `uiState` (plus the separate `isRefreshing`, search-text and load-more footer flows) via `collectAsStateWithLifecycle()` AND does NOT recompute `conversationListUiState(...)` in the composable over separately-collected `outcome` / `isInitialLoad` flows

#### Scenario: uiState retains the resolved state across a fresh collector (configuration-change proxy)
- **GIVEN** a `ConversationListViewModel` whose load resolved to a `Loaded` outcome so `uiState.value` is `Content`
- **WHEN** the screen composition is recreated (the configuration-change case) and a fresh collector re-collects the same entry-scoped ViewModel's `uiState`
- **THEN** the re-collected `uiState.value` is still `Content` (the outcome was retained by the entry-scoped ViewModel, not reset to `Loading`)

### Requirement: A new-message button starts a conversation with a followed person

`ConversationListScreen` SHALL show an icon-only M3 `FloatingActionButton` (mockup frame 2, the `edit_square` glyph) with `contentDescription = stringResource(Res.string.chat_new_message)` ("Pesan baru"). Tapping it SHALL invoke the hoisted `onNewMessage`, which `appEntryProvider` wires to a root-stack `NewMessageRoute` push.

`NewMessageScreen` SHALL show a top bar titled `chat_new_message` with a back arrow, and the people the caller follows as shared `UserRow`s, newest follow first, read through the shipped `FollowListFlow` (`FollowListTab.Following`, the caller's own id from `SelfUserIdProvider`) and paged with the shared `LoadMoreController`. Loading, empty and error states SHALL be the shared list-state kit inside a pull-to-refresh container; the empty copy is `chat_new_message_empty` ("Kamu belum mengikuti siapa pun. Buka profil seseorang untuk mengikuti atau mengirim pesan."). A failed pull-to-refresh SHALL keep the loaded people. A missing own id and a not-found read SHALL show the error state. It SHALL offer no search over other users: finding people the caller does not follow stays with `premium-search`.

Tapping a person SHALL call `ChatFlow.createOrReturn(userId)`:
- `Ready` SHALL pop the screen and push `ChatThreadRoute` with the returned id and the row's display identity, so back from the thread returns to the Pesan list. An answer that arrives after the user left the screen SHALL change nothing, and a second back tap SHALL NOT close the list.
- Any other outcome SHALL show the snackbar copy the post card's send action uses for it (`timelineChatMessage`) and keep the screen open.
- A tap while a call is in flight SHALL be ignored.

`NewMessageViewModel` SHALL expose one `uiState` through `stateIn`, with the navigation target and the failure message as nullable one-shots cleared by a callback. A user id SHALL only be the call argument and the list key; it SHALL NOT be rendered, logged or put in a route.

#### Scenario: The button opens the list of followed people

- **GIVEN** the conversation list under the real `appEntryProvider`
- **WHEN** the new-message button is tapped
- **THEN** the root back stack's top entry is `NewMessageRoute` AND the screen shows the people the caller follows with name and `@username`

#### Scenario: Picking a person opens the thread

- **GIVEN** `createOrReturn` answers `Ready("conv-1")`
- **WHEN** the user taps Rina's row
- **THEN** the back stack's top entry is `ChatThreadRoute("conv-1")` with Rina's display identity AND the entry below it is `HomeRoute` (the shell, with the Pesan section still selected)

#### Scenario: A refused conversation keeps the screen open

- **WHEN** `createOrReturn` answers `Blocked`, then `RecipientNotFound`, then `NetworkError`
- **THEN** the snackbar shows `chat_send_blocked`, `profile_action_user_unavailable` and `profile_action_failed` respectively AND no navigation happens

#### Scenario: A double tap opens one thread

- **GIVEN** a `createOrReturn` call in flight
- **WHEN** the user taps a row again
- **THEN** no second call is made

#### Scenario: Following nobody has its own copy

- **WHEN** the caller follows nobody
- **THEN** the screen shows `chat_new_message_empty`

#### Scenario: Further followed people load on scroll

- **GIVEN** a first page of followed people with a next cursor
- **WHEN** the user scrolls near the end
- **THEN** the next page is requested with that cursor AND appended

#### Scenario: A failed load offers a retry

- **GIVEN** nothing is loaded yet
- **WHEN** the first page fails, or the caller's own id cannot be resolved
- **THEN** the error state with a retry is shown AND retrying loads again

### Requirement: The thread menu opens the profile, blocks and reports the partner

While `chrome.header.hasMenu` is true, `ChatThreadTopBar` SHALL show an `IconButton` with `ic_more_vert` and the `profile_actions_menu_description` content description ("Opsi lainnya"). It SHALL open a `DropdownMenu` with, in this order:
- **"Lihat profil"** (`chat_menu_view_profile`): the ViewModel SHALL set the one-shot `chrome.openProfileUserId` to the partner id; the screen SHALL call `onOpenProfile(id)` and then clear it; the host SHALL call the back-stack helper `openProfile(id)`, which pops back to the entry under the thread when that entry is `ProfileRoute(id)` and pushes `ProfileRoute(id)` otherwise.
- **"Blokir @{username}"** (`profile_block_action`): the shared `BlockConfirmDialog`, then the shared `BlockSubmitter.submit(partnerId)`.
- **"Laporkan"** (`profile_report_action`): the shared `ReportDialog` titled `profile_report_reason_title`, then the shared `ReportSubmitter` with `ReportTargetType.USER` and the partner id.

There SHALL be no second block or report implementation. While a block is in flight, a second block SHALL NOT be submitted. The menu SHALL NOT depend on whether the partner has blocked the caller: the read does not say, and the thread does not reveal it. The partner id SHALL leave the ViewModel only as the block / report call argument and the one-shot profile target; it SHALL NOT be rendered, logged, or put in `ChatThreadRoute`.

The ViewModel SHALL map each result to one value of the one-shot `chrome.menuMessage`, shown as a snackbar and then cleared:

| Result | Copy |
|---|---|
| Block `Blocked` | `profile_block_success_toast` |
| Block `RateLimited` | `profile_block_rate_limited` |
| Report `Submitted` | `profile_report_success_toast` |
| Report `Duplicate` | `profile_report_duplicate` |
| Report `RateLimited` | `profile_report_rate_limited` |
| Block or report `NetworkError` | `profile_action_failed` |

After a `Blocked` result the thread SHALL stay open with its history; the ViewModel SHALL set its send outcome to `SendOutcome.Blocked`, so the send bar shows the `chat_send_blocked` banner at once (as for a blocked send); the header SHALL drop its city at once and re-read the partner; and for the rest of this visit the menu SHALL list only "Laporkan". The long-press message report SHALL keep its own dialog and mapping.

#### Scenario: The menu lists three items for a loaded partner
- **GIVEN** a header with `hasMenu = true` and username "dewi"
- **WHEN** the user taps the menu button
- **THEN** the menu shows "Lihat profil", "Blokir @dewi" and "Laporkan", in that order

#### Scenario: No menu button without a loaded partner
- **WHEN** the top bar renders a header with `hasMenu = false`
- **THEN** there is no menu button

#### Scenario: Lihat profil opens the partner's profile
- **GIVEN** a loaded partner with id P
- **WHEN** the user taps "Lihat profil"
- **THEN** `onOpenProfile` is called once with P AND `openProfileUserId` is null afterwards

#### Scenario: Blocking from the menu
- **GIVEN** a loaded partner with id P and a block seam that returns `Blocked`
- **WHEN** the user taps "Blokir @dewi" and confirms in the dialog
- **THEN** `BlockSubmitter.submit(P)` is called once, the snackbar shows "Pengguna telah diblokir", the `chat_send_blocked` banner shows without a send, the loaded messages stay visible, the header has no city even if the re-read fails, the partner is read again, AND the menu then lists only "Laporkan"

#### Scenario: Lihat profil returns to the profile the thread came from
- **GIVEN** a back stack `[…, ProfileRoute(P), ChatThreadRoute(X)]`, and separately `[…, HomeRoute, ChatThreadRoute(X)]` (opened from the Pesan section)
- **WHEN** `openProfile(P)` runs on each
- **THEN** the first becomes `[…, ProfileRoute(P)]` AND the second becomes `[…, HomeRoute, ChatThreadRoute(X), ProfileRoute(P)]`

#### Scenario: A second block while one is in flight is not sent
- **GIVEN** a loaded partner and a block seam that has not answered yet
- **WHEN** the user confirms "Blokir @dewi" twice
- **THEN** the block seam receives one call

#### Scenario: Cancelling the block dialog does nothing
- **WHEN** the user taps "Blokir @dewi" and then "Batal"
- **THEN** no block call is made

#### Scenario: A failed or rate-limited block shows its copy
- **GIVEN** a block seam that returns `RateLimited`, and separately `NetworkError`
- **WHEN** the user confirms the block
- **THEN** the snackbar shows `profile_block_rate_limited`, and `profile_action_failed`, AND no send-blocked banner shows

#### Scenario: Reporting the partner from the menu
- **GIVEN** a loaded partner with id P and a report seam
- **WHEN** the user taps "Laporkan", picks "Spam" and submits
- **THEN** the report seam receives target type `user`, target id P and reason spam, AND each of `Submitted` / `Duplicate` / `RateLimited` / `NetworkError` shows its copy from the table

#### Scenario: The message report is unchanged
- **WHEN** the user long-presses a received message and reports it
- **THEN** the dialog title is `report_title_chat_message` AND the report seam receives target type `chat_message` and the message id

### Requirement: The conversation list searches by person

`ConversationListScreen` SHALL show the shared `SearchField` (`ui/components/SearchField.kt`, also used by the search screen) under the in-body header, fixed above the list, with the placeholder `stringResource(Res.string.chat_list_search_hint)` ("Cari percakapan") and a clear button while it holds text. The wording names conversations, because message text is not searched.

`ConversationListViewModel` SHALL own the search:
- The field text SHALL be its own `StateFlow` backed by one `MutableStateFlow`, capped at 60 Unicode code points. It SHALL NOT be folded into `uiState`, so typing never lags.
- When the trimmed text differs from the active search, the ViewModel SHALL wait 300 ms for further typing, then load page 1 for it. The keyboard's search action and emptying the field SHALL skip the wait.
- Text whose trimmed value equals the active search SHALL start nothing, and SHALL cancel a wait that an earlier keystroke started.
- Starting a search SHALL cancel a list read in flight (any page of it), drop a load-more in flight with its retry footer, end a running pull-to-refresh indicator, and show the standard loading state until the result lands. Starting a search SHALL NOT show the pull-to-refresh indicator. A result of a superseded search SHALL never be shown.
- Pull-to-refresh, the silent re-read and load-more SHALL use the active search.

An empty search result SHALL render `stringResource(Res.string.chat_list_no_matches, query)` ("Tidak ada percakapan dengan '%1$s'. Coba nama atau username lain.") inside the pull-to-refresh scrollable, not the "no conversations yet" copy. The query text SHALL NOT be logged: the HTTP client's debug request log SHALL mask the value of a `q` query parameter, as it masks coordinates (`mobile-location` § "Coordinate query parameters are masked in HTTP-client logs").

#### Scenario: The debug request log does not show the search text

- **GIVEN** the shared `HttpClient` with request logging installed and a capturing logger
- **WHEN** a conversation search for "rina" is sent
- **THEN** the captured log holds no "rina"

#### Scenario: Typing loads the filtered list once

- **GIVEN** a loaded list
- **WHEN** the user types "ri", "rin", "rina" with less than 300 ms between keystrokes
- **THEN** exactly one request with `q = "rina"` and no cursor is issued AND the list then shows its rows

#### Scenario: The search action skips the wait

- **WHEN** the user types "rina" and presses the keyboard's search action at once
- **THEN** the request is issued without the 300 ms wait AND no second request follows

#### Scenario: Clearing the field restores the plain list

- **GIVEN** an active search for "rina"
- **WHEN** the user taps the clear button
- **THEN** the field is empty AND page 1 without `q` is loaded at once

#### Scenario: A superseded search result is dropped

- **GIVEN** a search for "ri" whose response has not arrived
- **WHEN** the user's next search "budi" lands first and the "ri" response arrives later
- **THEN** the list shows the result for "budi"

#### Scenario: A search replaces a silent re-read in flight

- **GIVEN** a silent re-read of the plain list in flight
- **WHEN** a search for "rina" starts
- **THEN** the search is issued AND the plain list never replaces its result

#### Scenario: A search drops a load-more of the plain list

- **GIVEN** a load-more of the plain list in flight
- **WHEN** a search for "rina" lands and the load-more answers after it
- **THEN** the list holds only the search result AND no footer is shown

#### Scenario: The field stops at 60 characters

- **WHEN** the user pastes 61 emoji
- **THEN** the field keeps the first 60 AND the search sends those 60

#### Scenario: Whitespace does not start a search

- **GIVEN** a loaded plain list
- **WHEN** the user types only spaces
- **THEN** no request is issued AND the list stays

#### Scenario: Deleting the text before the wait ends starts no search

- **GIVEN** a loaded plain list
- **WHEN** the user types "r" and deletes it within 300 ms
- **THEN** no request is issued AND the list stays

#### Scenario: A search during a pull-to-refresh shows one indicator

- **GIVEN** a pull-to-refresh in flight
- **WHEN** a search starts
- **THEN** the list shows the loading state AND `isRefreshing` is false AND it stays false when the search result lands

#### Scenario: No match has its own copy

- **WHEN** a search for "zzz" returns no conversation
- **THEN** the screen shows `chat_list_no_matches` with "zzz" AND the search field stays usable

#### Scenario: Return, refresh and paging keep the search

- **GIVEN** an active search for "rina" with a next cursor
- **WHEN** the list re-reads on return, is pulled to refresh, and loads a further page
- **THEN** every request carries `q = "rina"`

### Requirement: Conversation rows render an unread badge

The list DTO SHALL parse the item-level `unread_count` (`@SerialName("unread_count")`, defaulting to `0` when absent) and the projected `ConversationRow` SHALL carry it as `unreadCount`. A row with `unreadCount > 0` SHALL render, per mockup frame 2:
- an M3 `Badge` with `containerColor = primary` / `contentColor = onPrimary`, trailing, under the last-message time, showing the count (or `stringResource(Res.string.chat_unread_overflow)` "99+" when the count exceeds 99), with `contentDescription = stringResource(Res.string.chat_unread_count_a11y, count)`, or `stringResource(Res.string.chat_unread_count_overflow_a11y)` ("Lebih dari 99 pesan belum dibaca") over 99 so the spoken label matches the visible "99+";
- the last-message time in `primary` with bold weight.

The row is one clickable element, so a screen reader hears it as one: its merged semantics node SHALL carry the badge's description. The avatar initials SHALL be hidden from screen readers: Compose for iOS passes VoiceOver only the first five text parts of such an element, and a Premium partner's row (name, Premium badge, time, preview, unread count) holds exactly five without them. The row SHALL NOT gain a sixth.

A row with `unreadCount = 0` SHALL render no badge and the time in `onSurfaceVariant` (the shipped look). Every badge string SHALL come from CMP Resources. The share-to-chat picker reuses the same row composable and projection, so it shows the same badge.

#### Scenario: The DTO parses unread_count and tolerates its absence

- **WHEN** `GET /api/v1/conversations` returns one item with `"unread_count": 4` and one item without the field
- **THEN** the parsed items carry `unreadCount = 4` and `unreadCount = 0` respectively

#### Scenario: An unread row shows the count badge

- **GIVEN** a loaded list whose row has `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row shows a badge node with text "3" AND content description `chat_unread_count_a11y` formatted with 3 AND its time label is `primary` + bold

#### Scenario: A screen reader hears the unread count of a Premium partner

- **GIVEN** a loaded list whose row has a Premium partner "Dewi Lestari" and `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row's merged semantics node carries the content descriptions of the Premium badge and of `chat_unread_count_a11y` with 3 AND does not contain the avatar initials "DL"

#### Scenario: A read row shows no badge

- **GIVEN** a loaded list whose row has `unreadCount = 0`
- **WHEN** the screen renders
- **THEN** the row shows no badge node AND its time label is `onSurfaceVariant`, not bold

#### Scenario: A count over 99 renders 99+

- **GIVEN** a row with `unreadCount = 100`
- **WHEN** the screen renders
- **THEN** the badge text is `chat_unread_overflow` ("99+") AND its content description is `chat_unread_count_overflow_a11y`

## ADDED Requirements

### Requirement: A changed unread-conversation count that exceeds the loaded unread rows re-reads the list

`AppShellScreen` SHALL pass the shell's Pesan count (`AppShellUiState.chatUnreadCount`) to `ConversationListScreen(unreadConversationCount = …)`. The screen SHALL forward it to its `HomeRoute`-scoped ViewModel with `LaunchedEffect(viewModel, unreadConversationCount) { viewModel.onUnreadConversationCount(unreadConversationCount) }`, the shell-signal bridge of `mobile-notifications-list` § "A changed unread count that exceeds the loaded unread rows reloads the list" (docs/11 § 2.3).

`ConversationListViewModel.onUnreadConversationCount(count)` SHALL follow that rule, with the loaded rows whose `unreadCount > 0` as the baseline and the list's silent re-read (§ "The conversation list clears the opened row and re-reads on return") as the reload:
- **The first report SHALL only be recorded.** The construction load is already current.
- **On a later report, it SHALL run a silent re-read when both hold:** (a) the count differs from the previously reported count; (b) the count exceeds the number of loaded rows with `unreadCount > 0`.
- **An unchanged count, or one the loaded unread rows already cover, SHALL NOT read.**
- **A qualifying report that arrives while any list read is in flight SHALL queue exactly one trailing silent re-read** and SHALL NOT start a concurrent read. The trailing re-read runs when that read settles, and only if the last reported count still exceeds the settled list's unread rows.
- **A search or a pull-to-refresh SHALL drop a queued re-read.** Its own read is newer than the queued count, and it SHALL remain the only read in flight.

The re-read keeps the list mounted (`isRefreshing` stays false) and never swaps content for the error state, as the resume re-read does. Two limits are accepted, as for Notifikasi: a net-zero change between reports does not re-read, and under an active search the loaded rows are the search results, so a qualifying change re-reads the search.

#### Scenario: A rise while Pesan is open re-reads the list
- **GIVEN** the Pesan section open with a loaded list holding 1 unread row, and a last report of 1
- **WHEN** a push arrival makes the shell's count 2
- **THEN** the list runs one silent re-read AND shows the new unread row AND no loading skeleton or refresh indicator is shown

#### Scenario: The first report is only recorded
- **GIVEN** a freshly constructed `ConversationListViewModel` (its construction load ran)
- **WHEN** `onUnreadConversationCount(2)` is the first report
- **THEN** the first page has been read exactly once

#### Scenario: An unchanged count reads nothing
- **GIVEN** a ViewModel whose last report was 3 and whose loaded list holds 1 unread row
- **WHEN** `onUnreadConversationCount(3)` is reported again (twice)
- **THEN** no further list read is made

#### Scenario: A count the loaded unread rows cover reads nothing
- **GIVEN** a ViewModel with 2 loaded unread rows whose last report was 3
- **WHEN** `onUnreadConversationCount(2)` and then `onUnreadConversationCount(0)` are reported
- **THEN** no further list read is made

#### Scenario: A drop after reading everything here still re-reads
- **GIVEN** a ViewModel with 3 loaded unread rows, a last report of 3, and every row then cleared by `onThreadOpened`
- **WHEN** `onUnreadConversationCount(1)` is reported
- **THEN** one silent re-read runs

#### Scenario: Rises during an in-flight read queue one trailing re-read
- **GIVEN** a ViewModel with no loaded unread rows and a last report of 0, and a pull-to-refresh whose read is still in flight
- **WHEN** `onUnreadConversationCount(1)` and then `onUnreadConversationCount(2)` are reported, and then the in-flight read completes
- **THEN** no read starts while the refresh is in flight AND exactly one trailing silent re-read runs after it completes AND its result is shown

#### Scenario: A search or a pull replaces a re-read queued during a load-more
- **GIVEN** a ViewModel whose qualifying report was queued while a further page was in flight
- **WHEN** a search starts (or, separately, a pull-to-refresh) before that page answers
- **THEN** no queued plain re-read starts AND the search (or the pull) is the only page-1 read AND a search shows only its own result AND the pull's indicator ends with its one read

#### Scenario: A queued re-read is skipped when the settled list already holds the rows
- **GIVEN** a ViewModel whose construction load is still in flight, whose first report (0) was recorded, and whose next report (1) was queued
- **WHEN** the construction load settles holding 1 unread row
- **THEN** no trailing re-read runs (one first-page read in total)
