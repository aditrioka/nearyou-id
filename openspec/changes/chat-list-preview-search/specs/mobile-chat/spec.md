## ADDED Requirements

### Requirement: Conversation rows render a last-message preview

The list DTO SHALL parse the item-level `last_message` (`content`, `created_at`, `is_own`, `is_redacted`; the whole object optional) and the projected `ConversationRow` SHALL carry a display-only preview. The row's second line SHALL be, per mockup frame 2:

| Case | Second line |
|---|---|
| Redacted message | `stringResource(Res.string.chat_message_redacted)`, without a prefix |
| Text | The text with each run of whitespace collapsed to one space, so a line break cannot end the line early |
| No text and not redacted (a shared post) | `stringResource(Res.string.chat_shared_post_label)` |
| No `last_message` | The partner's `@username`; nothing for a masked partner |

- The caller's own text and shared post SHALL be prefixed through `stringResource(Res.string.chat_preview_own, …)` ("Kamu: …").
- The line SHALL be one line with an ellipsis, in `bodyMedium`. It is `onSurface` and bold while `unreadCount > 0`, and `onSurfaceVariant` at normal weight otherwise.
- The row's time SHALL be the preview message's `created_at`. A row without `last_message` SHALL show no time.
- The preview text SHALL NOT be logged.

The share-to-chat picker reuses the same row composable and projection, so it shows the same preview.

#### Scenario: The DTO parses last_message and tolerates its absence

- **WHEN** `GET /api/v1/conversations` returns one item with a `last_message` object and one without the key
- **THEN** the first parsed item carries all four fields AND the second carries `null`

#### Scenario: The partner's text is shown as it is

- **GIVEN** a read row whose last message is the partner's "Nanti aku kabari"
- **WHEN** `ConversationListScreen` renders
- **THEN** the second line is "Nanti aku kabari" in `onSurfaceVariant` at normal weight AND the row shows no `@username`

#### Scenario: The caller's own text has the prefix

- **GIVEN** a row whose last message is the caller's "Oke"
- **WHEN** the screen renders
- **THEN** the second line is "Kamu: Oke"

#### Scenario: An unread row's preview is emphasised

- **GIVEN** a row with `unreadCount = 2` and a partner text
- **WHEN** the screen renders
- **THEN** the second line is bold and `onSurface`

#### Scenario: A redacted message shows the neutral placeholder

- **GIVEN** a row whose last message has `is_redacted = true`, once from the partner and once the caller's own
- **WHEN** the screen renders
- **THEN** both second lines are `chat_message_redacted` without the "Kamu:" prefix

#### Scenario: A shared post without text is labelled

- **GIVEN** a row whose last message has no content and `is_redacted = false`
- **WHEN** the screen renders
- **THEN** the second line is `chat_shared_post_label` for the partner's message AND "Kamu: " plus that label for the caller's own

#### Scenario: A row without a message shows the handle and no time

- **GIVEN** a row with no `last_message`
- **WHEN** the screen renders
- **THEN** the second line is the partner's `@username` AND the row has no time label

#### Scenario: A masked partner without a visible message shows only the placeholder name

- **GIVEN** a row with the `akun_dihapus` identity and no `last_message`
- **WHEN** the screen renders
- **THEN** the row shows `chat_account_deleted` AND no handle, preview or time

#### Scenario: A line break does not cut the preview

- **GIVEN** a partner message "Halo\n\nApa kabar?"
- **WHEN** the row is projected
- **THEN** the preview text is "Halo Apa kabar?"

#### Scenario: The time belongs to the preview message

- **GIVEN** an item whose `conversation.last_message_at` is newer than its `last_message.created_at`
- **WHEN** the row is projected
- **THEN** the row's time source is `last_message.created_at`

### Requirement: The conversation list searches by person

`ConversationListScreen` SHALL show the shared `SearchField` (`ui/components/SearchField.kt`, also used by the search screen) under the top bar, fixed above the list, with the placeholder `stringResource(Res.string.chat_list_search_hint)` ("Cari percakapan") and a clear button while it holds text. The wording names conversations, because message text is not searched.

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

### Requirement: The conversation list loads further pages

The conversation list SHALL load every page of `GET /api/v1/conversations`, following `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern" through its own `LoadMoreController` instance (§ "Shared generic load-more controller"), `LoadMoreOnScrollEnd` and `LoadMoreFooter`. A silent re-read is not a refresh for that pattern's trigger: a load-more may start while one runs, because the re-read covers or re-issues it (§ "The conversation list clears the opened row and re-reads on return"). Appended rows SHALL be de-duplicated by conversation id, the list key. The list SHALL keep free space under its last row so the new-message button does not cover it.

#### Scenario: Scrolling to the end loads the next page

- **GIVEN** a loaded first page with `nextCursor = "c2"`
- **WHEN** the user scrolls near the end
- **THEN** one request with `cursor = "c2"` is issued AND its rows are appended below the loaded ones

#### Scenario: A row that moved between pages appears once

- **GIVEN** a loaded first page that holds conversation X
- **WHEN** the next page holds X again
- **THEN** X is in the list once

#### Scenario: The button does not cover the last row

- **GIVEN** a list longer than the screen
- **WHEN** the user scrolls to the end
- **THEN** the last row ends above the new-message button

#### Scenario: The last page ends the list

- **GIVEN** a further page that returns no cursor
- **WHEN** the user scrolls to the end again
- **THEN** no further request is issued AND no footer indicator is shown

#### Scenario: A failed page keeps the list and offers a retry

- **GIVEN** a loaded first page
- **WHEN** loading the next page fails
- **THEN** the loaded rows stay AND the retry footer is shown AND tapping it repeats the request with the same cursor

#### Scenario: Pull-to-refresh returns to the first page

- **GIVEN** a list with two loaded pages
- **WHEN** the user pulls to refresh
- **THEN** the list shows the fresh first page only AND the next load-more uses its cursor

### Requirement: A new-message button starts a conversation with a followed person

`ConversationListScreen` SHALL show an icon-only M3 `FloatingActionButton` (mockup frame 2, the `edit_square` glyph) with `contentDescription = stringResource(Res.string.chat_new_message)` ("Pesan baru"). Tapping it SHALL push `NewMessageRoute`.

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
- **THEN** the back stack's top entry is `ChatThreadRoute("conv-1")` with Rina's display identity AND the entry below it is `ConversationListRoute`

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

## MODIFIED Requirements

### Requirement: ConversationListScreen renders the Pesan surface

The mobile app SHALL ship a Compose Multiplatform screen `ConversationListScreen` (file under `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/chat/`) that renders the authenticated conversation list, reached via the `ConversationListRoute` NavKey. It SHALL display a top bar titled `stringResource(Res.string.chat_list_title)` ("*Pesan*") over the search field (§ "The conversation list searches by person") and a scrollable list of conversation rows wrapped in a pull-to-refresh container, with the new-message button above the list's bottom end (§ "A new-message button starts a conversation with a followed person"), with the loading / empty / error states per § "Conversation list fetches the canonical endpoint and projects six states". The screen SHALL render under `NearYouTheme` (light/dark). No hardcoded UI string literal SHALL appear in the screen source.

#### Scenario: Initial render shows the Pesan title
- **WHEN** a test composes `ConversationListScreen` under `NearYouTheme` with a fake flow emitting a loaded list of conversations
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.chat_list_title)`

#### Scenario: No hardcoded UI strings in the chat screens
- **WHEN** inspecting the chat screen sources (`ConversationListScreen`, `ChatThreadScreen`, `NewMessageScreen`)
- **THEN** every `Text(...)` / `contentDescription = ...` / placeholder call site sources its text via `stringResource(Res.string.<name>)`; zero literal UI-string arguments appear

### Requirement: Conversation list fetches the canonical endpoint and projects six states

`ConversationsApiClient` SHALL issue `GET /api/v1/conversations` (cursor-paginated), with `q` when a search is active and `cursor` for a further page. The seam is `ConversationsFlow.loadPage(query, cursor)`, both `null` for the plain first page. `ConversationsRepository` SHALL map the HTTP **status** to a sealed `ConversationListOutcome` (`Loaded(conversations, nextCursor)`, `NetworkError`, `Error`, `SessionExpired`) with no generic fallthrough; a terminal 401 SHALL map to `SessionExpired` (delegated to the shipped `Auth` plugin / `SessionInvalidator`, not reimplemented). A pure Compose-free `conversationListUiState(outcome, isInitialLoad, query)` projection SHALL map to `Loading` / `Content` / `Empty` / `NoMatches(query)` / `Error` / `SessionRedirect`. `query` is the search the held outcome belongs to, `null` for none; an empty result is `NoMatches` when it is set and `Empty` when it is not. The loading/refresh behavior SHALL follow `mobile-design-system` § "Canonical list loading and refresh pattern" (initial-load skeleton vs refresh-over-retained-content; never two indicators; non-`Content` states rendered inside a scrollable).

The `ConversationListRoute`-scoped `ConversationListViewModel` SHALL expose exactly ONE `uiState: StateFlow<ConversationListUiState>` produced via `combine(_outcome, initialLoad, activeQuery) { … }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConversationListUiState.Loading)`, whose projection delegates to the pure `conversationListUiState(outcome, isInitialLoad, query)` function (reused, not reimplemented) — so the outcome→state mapping is owned by the ViewModel and is NOT recomputed in the composable (docs/11 §2.2). The initial-load flag SHALL be an INTERNAL (private) `MutableStateFlow` reflected only through `uiState` (which projects to `Loading` until the first outcome arrives); it SHALL NOT be a separate public flow. The raw fetched `ConversationListOutcome` SHALL remain exposed as the ViewModel's domain-state seam (a `StateFlow<ConversationListOutcome?>`, not a `ConversationListUiState`; the raw `Loaded` carries the partner UUID the PII-free `Content` rows strip). The pull-to-refresh indicator SHALL be a SEPARATE `isRefreshing` flag, NOT folded into `uiState`. `ConversationListScreen` SHALL collect that single `uiState` via `collectAsStateWithLifecycle()` and SHALL NOT recompute `conversationListUiState(...)` in the composable over separately-collected `outcome` / `isInitialLoad` flows.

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

### Requirement: Conversation rows render partner display identity with the deleted-partner placeholder

Each conversation row SHALL render the OTHER participant's display identity (`displayName`, `isPremium` badge, and `username` on a row without a preview) sourced from the shipped list-conversations response, plus the last-message preview and its time (§ "Conversation rows render a last-message preview"). It SHALL also carry the row's `unread_count` (§ "Conversation rows render an unread badge"). When the backend returns the `COALESCE` placeholder for a shadow-banned/deleted partner (`username = "akun_dihapus"`, `displayName = "Akun Dihapus"`), the row SHALL render that placeholder (via `chat_account_deleted`) rather than a blank or a crash. The projected row SHALL NOT carry the partner's user UUID (display fields only).

#### Scenario: Deleted/shadow-banned partner renders the placeholder
- **GIVEN** a conversation row whose partner fields are the backend placeholders (`displayName = "Akun Dihapus"`)
- **WHEN** the row renders
- **THEN** the rendered tree shows the `chat_account_deleted` ("*Akun Dihapus*") label AND contains no partner user-UUID node

#### Scenario: Conversation row projection carries no UUID PII
- **WHEN** inspecting the projected `ConversationListUiState.Content` rows
- **THEN** each row exposes only display fields (username / displayName / isPremium / last-message preview / relative-time source / unread count) AND no partner user-id UUID property exists on the projected row type

### Requirement: Create-or-return opens or resumes a conversation

`ConversationsApiClient.createOrReturnConversation(recipientUserId)` SHALL `POST /api/v1/conversations { recipient_user_id }` and distinguish the shipped responses: `201` (new) and `200` (existing) both yield the conversation id to navigate to; `403` yields a blocked result; `400` (self) and `404` (unknown recipient) yield distinct error results. The path is exposed through the `ChatFlow` seam (`ChatFlow.createOrReturn` → `CreateConversationOutcome`). It has exactly three shipped callers, each of which maps the outcome and emits the returned conversation id for the host to push `ChatThreadRoute`:

- the other-user profile "Kirim pesan" action (`mobile-profile` § "\"Kirim pesan\" opens or resumes a 1:1 conversation from the other-user profile"), through `ProfileViewModel`;
- the post-card send action (`mobile-chat-embedded-posts` § "A post card's send action opens the author's chat with the post pending"), through the shared `TimelineChatController` each card host ViewModel instantiates;
- the "Pesan baru" screen (§ "A new-message button starts a conversation with a followed person"), through `NewMessageViewModel`.

`ChatThreadViewModel` SHALL NOT carry a create-or-return entry: it is keyed on an existing conversation id and is never a create-or-return caller.

#### Scenario: New and existing both return a conversation id
- **WHEN** create-or-return returns `201` (or `200`)
- **THEN** the result carries the conversation id AND the caller can navigate to `ChatThreadRoute(conversationId = …)`

#### Scenario: Block, self, and unknown are distinct results
- **WHEN** create-or-return returns `403` / `400` / `404`
- **THEN** the result maps to `Blocked` / `SelfConversation` / `RecipientNotFound` respectively (distinct, no generic fallthrough)

#### Scenario: The thread ViewModel carries no create-or-return entry
- **WHEN** inspecting `ChatThreadViewModel`
- **THEN** it declares no `startConversation` / `startedConversationId` / `startOutcome` member AND no `ChatFlow.createOrReturn` call (the profile ViewModel, the timeline chat controller and the new-message ViewModel are the only callers)

### Requirement: Chat navigation uses serializable root-stack routes with no PII

`ConversationListRoute` and `NewMessageRoute` (parameterless `@Serializable data object`s) and `ChatThreadRoute` SHALL be declared in `NavKeys.kt` and registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (the iOS-saveable back stack). `ChatThreadRoute` is a `@Serializable data class` carrying:

- `conversationId: String`;
- the partner display fields `partnerUsername` / `partnerDisplayName` (defaulted `""`);
- the display-only Premium badge flag `partnerIsPremium: Boolean` (defaulted `false`, so a back stack saved before it existed still decodes);
- an optional `pendingEmbed: PendingPostEmbed?` (defaulted `null`), set only by the post-card send path. `PendingPostEmbed` is a nested `@Serializable data class` holding the post id and the coordinate-free `EmbeddedPostSnapshot` built from the card's public display fields (author handle and display name, content, `cityName`, `createdAt`, `editedAt`) — the same class of data `PostDetailRoute` already carries. It is not a `NavKey`, so it needs no `SerializersModule` entry.

All three routes SHALL be pushed onto the ROOT back stack (overlaying the section shell), mirroring `PostDetailRoute`. `ChatThreadRoute` (including its `pendingEmbed`) SHALL NOT declare a partner or author user-UUID property or any coordinate property (PII must not enter the serialized back stack).

#### Scenario: ChatThreadRoute carries no PII
- **WHEN** inspecting `ChatThreadRoute` and `PendingPostEmbed`
- **THEN** they hold a `conversationId` (a conversation UUID, not user PII), partner display fields, and an optional post id plus coordinate-free display snapshot only; there is NO partner or author user-id, latitude, or longitude property

#### Scenario: Routes are registered for the saveable back stack
- **WHEN** inspecting the `navSavedStateConfiguration` `SerializersModule`
- **THEN** `ConversationListRoute`, `NewMessageRoute` and `ChatThreadRoute` are all registered (so the back stack restores after process death on iOS)

#### Scenario: A route with a pending embed survives the saved-state round trip
- **GIVEN** a `ChatThreadRoute` carrying a `pendingEmbed`
- **WHEN** it is encoded and decoded through `navSavedStateConfiguration`
- **THEN** the decoded route equals the original, pending embed included

### Requirement: The conversation list clears the opened row and re-reads on return

`ConversationListViewModel` SHALL expose:
- `onThreadOpened(conversationId)`: rewrites the retained `Loaded` outcome so that row's `unreadCount` is 0. `ConversationListScreen` calls it on a row tap, before the hoisted `onOpenThread`. If a list read (any page of it) is in flight at the tap, that read predates the thread's mark-read, so when it lands the row stays at 0.
- `onResumed()`: the screen forwards every `ON_RESUME` via `LifecycleEventEffect`. The first call is skipped, because the construction load covers it. Each later call runs a silent re-read of the active search (or of the plain list): `isRefreshing` stays false and the list stays mounted. The re-read covers everything on screen: it starts at page 1 and follows the cursor until it holds at least as many rows as the retained `Loaded` list, or the list ends. It then replaces the retained list in one step, so no row keeps a preview, name or count from before the re-read. A load-more still in flight at that moment is dropped and issued again for the new cursor. A page that had failed is requested again too, so its retry footer does not outlive the re-read. When a list that had ended has a further page now, that page is requested without a new scroll, because the end-of-list trigger has already fired. A `NetworkError` or retryable `Error` result on any of its pages keeps the retained `Loaded` list: a background re-read never swaps content for the error state. At most one such read runs at a time (construction, pull-to-refresh, a search or a silent re-read): a resume or a pull while one is in flight is absorbed, so results never land out of order. A changed search is the one exception: it cancels the read in flight and starts its own (§ "The conversation list searches by person").

The single `uiState` (`combine(_outcome, initialLoad, activeQuery).stateIn(...)` over the pure `conversationListUiState`) SHALL stay the only screen state. The local clear SHALL edit `_outcome` rather than add a flow.

#### Scenario: Tapping a row clears its badge immediately

- **GIVEN** a loaded list where row X has `unreadCount = 2`
- **WHEN** the user taps row X
- **THEN** `onOpenThread` fires with X AND the ViewModel's `uiState` row X has `unreadCount = 0` AND other rows keep their counts

#### Scenario: Returning to the list re-reads silently

- **GIVEN** a `ConversationListViewModel` that has loaded once and received its first `onResumed()`
- **WHEN** `onResumed()` is called again
- **THEN** the flow's first-page `loadPage(query = null, cursor = null)` is invoked a second time AND `isRefreshing` never becomes true AND `uiState` never returns to `Loading`

#### Scenario: A failed silent re-read keeps the list

- **GIVEN** a `ConversationListViewModel` showing a loaded list that has received its first `onResumed()`
- **WHEN** `onResumed()` is called again and `loadPage` returns `NetworkError`
- **THEN** `uiState` still shows the retained rows

#### Scenario: A read in flight at the tap does not restore the badge

- **GIVEN** a silent re-read is in flight, answered with the pre-tap counts
- **WHEN** the user taps row X (count 2) and then that read lands
- **THEN** row X still shows `unreadCount = 0` AND a read issued after the tap replaces it with the server's count

#### Scenario: A pull during a silent re-read is absorbed

- **GIVEN** a silent re-read in flight
- **WHEN** `reload()` is called
- **THEN** `loadPage` is not invoked again AND `isRefreshing` stays false

#### Scenario: A resume during an in-flight silent re-read is absorbed

- **GIVEN** a silent re-read still in flight
- **WHEN** `onResumed()` is called again
- **THEN** `loadPage` is not invoked again

#### Scenario: The first resume does not double-fetch

- **WHEN** a `ConversationListViewModel` is constructed and `onResumed()` is called once
- **THEN** `loadPage` has been invoked exactly once

#### Scenario: A silent re-read keeps the appended pages

- **GIVEN** a list with page 1 (rows 1–50) and page 2 (rows 51–100) loaded, and a cursor for page 3
- **WHEN** the user returns to the list after row 55 got a new message
- **THEN** pages 1 and 2 are read again AND the list shows row 55, rows 1–54, then rows 56–100, each once AND the next load-more uses the cursor of the re-read page 2

#### Scenario: A silent re-read refreshes a row on a later page

- **GIVEN** pages 1 and 2 loaded, and row 70 showing the text of its last message
- **WHEN** a moderator removes that message and the user returns to the list
- **THEN** row 70 shows `chat_message_redacted` and no longer the removed text

#### Scenario: A failure on a later page of a silent re-read keeps the list

- **GIVEN** pages 1 and 2 loaded
- **WHEN** the silent re-read gets page 1 and then `NetworkError` for page 2
- **THEN** `uiState` still shows the retained rows of both pages

#### Scenario: A load-more in flight when the silent re-read lands is issued again

- **GIVEN** a load-more in flight for the old cursor, and a silent re-read that lands first with a new cursor
- **WHEN** the old load-more answers
- **THEN** its rows are not appended AND the next page is requested for the new cursor

#### Scenario: A silent re-read repeats a page that had failed

- **GIVEN** page 1 loaded and the retry footer showing after page 2 failed
- **WHEN** the user returns to the list and the silent re-read succeeds
- **THEN** page 2 is requested again without a tap AND the retry footer is gone once it loads

#### Scenario: A new last row is loaded after a return

- **GIVEN** every conversation is loaded and the list has ended
- **WHEN** the user returns after opening a new conversation and the silent re-read reports a further page
- **THEN** that page is requested without a scroll AND the new conversation is in the list

#### Scenario: A load-more that lands during the silent re-read is covered by it

- **GIVEN** page 1 loaded, a load-more in flight, and a silent re-read that has read its page 1
- **WHEN** the load-more appends page 2 before the re-read lands
- **THEN** the re-read also reads page 2 AND the list still holds both pages

#### Scenario: A tapped row on a later page of the re-read stays cleared

- **GIVEN** pages 1 and 2 loaded, and a silent re-read answered with the pre-tap counts
- **WHEN** the user taps a row of page 2 while the re-read is in flight
- **THEN** that row shows `unreadCount = 0` after the re-read lands

#### Scenario: A new empty conversation is reachable after a return

- **GIVEN** a list of exactly 50 conversations, all loaded, so the retained cursor is `null`
- **WHEN** the user opens a conversation from "Pesan baru", sends nothing, and returns to the list
- **THEN** the list holds the cursor of its last re-read page AND the new conversation appears when the rest is loaded

#### Scenario: A silent re-read that returns the whole list replaces it

- **GIVEN** a retained list of 3 rows
- **WHEN** a silent re-read returns 2 rows and no next cursor
- **THEN** the list shows exactly those 2 rows

#### Scenario: The conversation that moved to the top is visible on return

- **GIVEN** the list at its top, showing rows 1, 2 and 3
- **WHEN** a silent re-read returns the order 3, 1, 2
- **THEN** row 3 is rendered fully inside the viewport at the top of the list
