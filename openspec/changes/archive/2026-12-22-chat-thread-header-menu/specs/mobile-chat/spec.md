## ADDED Requirements

### Requirement: The thread header reads its conversation and shows the partner's city

`ChatFlow` SHALL offer `loadPartner(conversationId): ThreadPartnerOutcome`, implemented by `ChatRepository` over the existing `ConversationsApiClient.getConversation` (`GET /api/v1/conversations/{id}`):
- `200` → `Loaded(ThreadPartner(userId, username, displayName, isPremium, locationCity))`, where `locationCity` is `partner.location_city` (null when the key is absent);
- any non-200, a transport failure or an unparseable body → `Unavailable`.

`ChatThreadViewModel` SHALL take the route's display fields as constructor arguments and call `loadPartner` once when it is created, again on every `retry()`, and again after a successful block from the menu. The latest read SHALL win: a new read cancels the one in flight, so an older answer can never overwrite a newer one. It SHALL keep the partner's `userId` in a private field and expose ONE `chrome: StateFlow<ThreadChrome>` for the thread's header, menu and prompt signals. `ThreadChrome.header` is a `ThreadHeader` (`displayName`, `username`, `isPremium`, `city`, `hasMenu`), which never contains the user id:
- until the first `Loaded`, the header SHALL carry the route's display fields, `city = null` and `hasMenu = false`;
- a `Loaded` of an unmasked partner SHALL replace it with the read's display fields and `city`, and `hasMenu = true`;
- an `Unavailable` SHALL leave the header as it is: a failed refresh never removes a loaded city or menu;
- a masked partner (`isMaskedPartner`: the `akun_dihapus` placeholder or a blank name) SHALL have `city = null` and `hasMenu = false`, and the ViewModel SHALL NOT keep its user id.

`ChatThreadTopBar` SHALL render from `chrome.header`. Under the name it SHALL show the filled pin (`ic_post_location`, 13dp, `locationPin`) and the city in `bodySmall` / `onSurfaceVariant` with a 4dp gap when `city` is non-null (mockup frame 5 `.st`), and the `@username` otherwise. It SHALL NOT show a distance.

#### Scenario: The partner read maps the by-id body
- **GIVEN** a Ktor MockEngine answering `GET /api/v1/conversations/{X}` with a partner that has `location_city` "Jakarta Selatan", then one without the key, then a `404`, then a transport failure
- **WHEN** `ChatRepository.loadPartner(X)` runs each time
- **THEN** the outcomes are `Loaded` with `locationCity = "Jakarta Selatan"`, `Loaded` with `locationCity = null`, `Unavailable`, `Unavailable`

#### Scenario: The header shows the route first, then the server's partner
- **GIVEN** a route with display name "Dewi L" and a partner read that returns display name "Dewi Lestari" and city "Jakarta Selatan"
- **WHEN** the thread ViewModel is created and the read returns
- **THEN** `chrome.header` first carries "Dewi L", no city and no menu, AND then "Dewi Lestari", city "Jakarta Selatan" and `hasMenu = true`

#### Scenario: A failed read keeps the route identity without a menu, and a refresh retries
- **GIVEN** a partner read that returns `Unavailable`, then `Loaded`
- **WHEN** the thread opens, then the user pulls to refresh
- **THEN** `chrome.header` carries the route fields with `hasMenu = false` after the first read AND the loaded partner with `hasMenu = true` after the refresh

#### Scenario: A failed refresh keeps the loaded partner
- **GIVEN** a partner read that returns `Loaded` with city "Bandung", then `Unavailable`
- **WHEN** the thread opens, then the user pulls to refresh
- **THEN** `chrome.header` still carries city "Bandung" and `hasMenu = true` after the refresh

#### Scenario: An older read cannot overwrite a newer one
- **GIVEN** a partner read on create that is still in flight, and a pull-to-refresh whose read returns city "Bandung" first
- **WHEN** the first read then returns city "Jakarta Selatan"
- **THEN** `chrome.header` keeps city "Bandung"

#### Scenario: A masked partner gets no city and no menu
- **GIVEN** a partner read that returns the `akun_dihapus` placeholder
- **WHEN** the read returns
- **THEN** `chrome.header` shows the `chat_account_deleted` label semantics, `city = null` and `hasMenu = false` AND calling the ViewModel's view-profile, block or report action makes no seam call and sets no profile target

#### Scenario: The city line replaces the handle, with no distance
- **WHEN** the top bar renders a header with city "Jakarta Selatan", and then one with no city
- **THEN** the first shows the pin icon and "Jakarta Selatan" and no `@username` and no distance text, AND the second shows `@username` and no pin

#### Scenario: The header never holds the partner id
- **WHEN** inspecting `ThreadHeader` and `ChatThreadRoute`
- **THEN** neither declares a user-id property AND the only user id in `ThreadChrome` is the one-shot `openProfileUserId`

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
- **GIVEN** a back stack `[…, ProfileRoute(P), ChatThreadRoute(X)]`, and separately `[…, ConversationListRoute, ChatThreadRoute(X)]`
- **WHEN** `openProfile(P)` runs on each
- **THEN** the first becomes `[…, ProfileRoute(P)]` AND the second becomes `[…, ConversationListRoute, ChatThreadRoute(X), ProfileRoute(P)]`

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

## MODIFIED Requirements

### Requirement: ChatThreadScreen renders the 1:1 thread

The mobile app SHALL ship a Compose Multiplatform screen `ChatThreadScreen` reached via the `ChatThreadRoute` NavKey. It SHALL render a top bar with the partner identity (first from the route, then from the conversation read of § "The thread header reads its conversation and shows the partner's city"), a scrollable message list with own-vs-other alignment (own = sent by the viewer), and a bottom input bar (`chat_thread_input_placeholder` + a send action). The initial-load vs refresh behavior SHALL follow the `mobile-design-system` canonical pattern. The screen SHALL render under `NearYouTheme`.

The `ChatThreadRoute`-scoped `ChatThreadViewModel` SHALL expose exactly ONE content `uiState: StateFlow<ChatThreadUiState>` produced via `combine(_historyOutcome, initialLoad, _rows) { … }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatThreadUiState.Loading)`, whose projection delegates to the unchanged pure `chatThreadUiState(outcome, isInitialLoad, rows)` function (reused, not reimplemented) — so the (history-outcome + initial-load + merged-rows)→state mapping is owned by the ViewModel and is NOT recomputed in the composable (docs/11 §2.2). The initial-load flag SHALL be an INTERNAL (private) `MutableStateFlow` reflected only through `uiState` (which projects to `Loading` until the first history outcome arrives); it SHALL NOT be a separate public flow. The raw `historyOutcome` (a `StateFlow<ChatThreadOutcome?>`) AND the realtime-merged `rows` (a `StateFlow<List<ChatMessageRow>>` — the REST + optimistic + realtime id-deduped list) SHALL remain exposed as the ViewModel's domain-state seams that the white-box realtime/merge tests read. `ChatThreadScreen` SHALL collect that single `uiState` via `collectAsStateWithLifecycle()` and SHALL NOT recompute `chatThreadUiState(...)` in the composable over separately-collected `historyOutcome` / `isInitialLoad` / `rows` flows. The orthogonal send-bar sub-state (`sendBarState(sendOutcome, sendInFlight)`), the report one-shots (`reportTargetMessageId` / `reportMessage`) and the `chrome` flow (header, menu one-shots, `hasStoredMessage`) SHALL stay SEPARATE signals (independently-varying / nullable one-shots, per docs/11 §2.2) and SHALL NOT be folded into the content `uiState`.

#### Scenario: Own vs other alignment
- **GIVEN** a thread with one message from the viewer and one from the partner
- **WHEN** the thread renders
- **THEN** the viewer's message and the partner's message are distinguishable (alignment/treatment) based on `senderId == viewerId`, AND no sender user-UUID is rendered as text

#### Scenario: Thread fetch shape and pagination
- **GIVEN** a Ktor MockEngine
- **WHEN** the thread loads its first page then loads older messages on scroll-up
- **THEN** the first request is `GET /api/v1/chat/{conversation_id}/messages` with NO `cursor`, and the older-page request carries the `cursor` returned by the first page

#### Scenario: Input bar renders and loading uses a single indicator
- **WHEN** the thread renders loaded history, then a refresh is in flight
- **THEN** the bottom input bar (`chat_thread_input_placeholder` + send action) is present in both cases AND exactly one progress indicator shows at a time (initial-load skeleton vs the `PullToRefreshBox` `isRefreshing` indicator over retained content), per `mobile-design-system` § "Canonical list loading and refresh pattern"

#### Scenario: Shadow-banned/deleted partner top-bar is masked, not a stale real name
- **GIVEN** the partner is shadow-banned or deleted (the conversation list masked them as `Akun Dihapus`)
- **WHEN** the thread top bar renders the partner identity
- **THEN** it shows the `Akun Dihapus` placeholder semantics rather than a stale real name carried on the route payload (the shadow-ban mask is not bypassed via `ChatThreadRoute`)

#### Scenario: ChatThread VM exposes one content uiState StateFlow via stateIn delegating to the pure projection
- **WHEN** inspecting `ChatThreadViewModel`
- **THEN** it exposes a single `uiState: StateFlow<ChatThreadUiState>` produced via `combine(_historyOutcome, initialLoad, _rows) { … }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatThreadUiState.Loading)` AND for the held `(historyOutcome, isInitialLoad, rows)` its value equals `chatThreadUiState(historyOutcome, isInitialLoad, rows)` (the pure function is reused, not reimplemented) AND the initial-load flag is NOT exposed as a separate public flow

#### Scenario: ChatThreadScreen observes the entry-scoped ViewModel's single uiState, not a composition-local projection
- **WHEN** inspecting the chat-thread composable in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/chat/ChatThreadScreen.kt`
- **THEN** the screen collects the ViewModel's single `uiState` via `collectAsStateWithLifecycle()` AND does NOT recompute `chatThreadUiState(...)` in the composable over separately-collected `historyOutcome` / `isInitialLoad` / `rows` flows

#### Scenario: uiState retains the resolved state across a fresh collector (configuration-change proxy)
- **GIVEN** a `ChatThreadViewModel` whose first-page resync resolved to a `Loaded` history outcome with merged rows so `uiState.value` is `Content`
- **WHEN** the screen composition is recreated (the configuration-change case) and a fresh collector re-collects the same entry-scoped ViewModel's `uiState`
- **THEN** the re-collected `uiState.value` is still `Content` (the outcome + rows were retained by the entry-scoped ViewModel, not reset to `Loading`)

#### Scenario: The top bar follows the header signal
- **WHEN** inspecting `ChatThreadScreen`
- **THEN** the top bar's identity, city and menu come from the ViewModel's `chrome` collected via `collectAsStateWithLifecycle()`, not from the route directly

### Requirement: First-message notification-permission prompt

The first time a user successfully sends a message in a thread, AND the first time a thread shows a stored message (a per-install one-shot for both), the app SHALL show the `notif_permission_rationale` rationale and then the platform notification-permission request, when the OS status is `NOT_DETERMINED`.

A stored message is one the REST history or the realtime stream holds, whoever sent it: a received message, a post shared through the share picker, or an earlier message of the user. An optimistic row that the server has not accepted SHALL NOT count. The ViewModel SHALL expose this as `chrome.hasStoredMessage`.

This SHALL reuse the app's existing permission seam (`NotificationPermissionController` + `NotificationPromptOneShot`, no duplicate permission machinery) and SHALL be independent of FCM token registration. A denied permission SHALL NOT block sending.

#### Scenario: Prompt shown once on first send
- **GIVEN** a fresh install that has never seen the prompt and an empty conversation
- **WHEN** the user sends their first message successfully
- **THEN** the notification-permission rationale + request is shown once; a subsequent send does not re-prompt

#### Scenario: Prompt shown on opening a thread with a received message
- **GIVEN** a fresh install that has never seen the prompt, and a conversation whose history holds a message from the partner
- **WHEN** the user opens the thread
- **THEN** the rationale is shown once AND opening another thread does not show it again

#### Scenario: Prompt shown when the first message arrives live
- **GIVEN** a fresh install that has never seen the prompt, and an open thread with no messages
- **WHEN** a partner message arrives through realtime
- **THEN** the rationale is shown once

#### Scenario: Prompt shown on the thread a share opens
- **GIVEN** a fresh install that has never seen the prompt
- **WHEN** the user shares a post to a conversation through the share picker and the thread opens with that message
- **THEN** the rationale is shown once

#### Scenario: An optimistic row does not trigger it
- **GIVEN** an empty conversation and a send that is still in flight
- **WHEN** the optimistic bubble appears
- **THEN** `chrome.hasStoredMessage` is false AND no rationale is shown until the send succeeds

#### Scenario: Permission denial does not block chat
- **WHEN** the user denies the notification permission
- **THEN** the message still sends and the thread remains fully usable

## RENAMED Requirements

- FROM: `### Requirement: First-send notification-permission prompt`
- TO: `### Requirement: First-message notification-permission prompt`
