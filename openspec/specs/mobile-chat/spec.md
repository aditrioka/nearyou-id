# mobile-chat Specification

## Purpose
The `:mobile:app` 1:1 chat surface — the messaging half of the social loop — consuming the backend chat data plane (V15: `chat-conversations`, `chat-realtime-broadcast`, `auth-realtime`). `ConversationListScreen`, the body of the shell's Pesan section (`mobile-home-tab-host`), lists conversations (`GET /api/v1/conversations`, partner display identity + the `Akun Dihapus` deleted/shadow-banned placeholder) with a per-row unread badge from the server's `unread_count` ("99+" past 99, primary time on unread rows) and a last-message preview ("Kamu: " on own messages, fixed copy for a removed message and a shared post), searches by person, pages past the first 50 rows, opens `NewMessageScreen` (the people the viewer follows) from its floating button, and clears the opened row locally and re-reads the list on return. In a wide tablet window the list and the open thread stand side by side. `ChatThreadScreen` renders the 1:1 thread (cursor history, own-vs-other alignment, redacted-message neutral placeholder) with an optimistic send (`POST /api/v1/chat/{id}/messages`, 1–2000-char client guard, block-403 send-blocked state) and a create-or-return entry; a thread marks the conversation read (`PATCH /api/v1/chat/{id}/read`) after its first page loads and on each partner realtime message, but only while it is shown: a message that arrives under another screen or in the background waits for the return. The thread is a reversed list, so the newest message stays above the input when the keyboard opens; messages in a row from one person share one time (`flat-chat-and-notifications`). Own messages the other person has read show a double tick from `partner_read_through`, kept live by `read_receipt` events (`chat-read-receipts`). The thread header reads its conversation by id and shows the partner's city under the name (the handle when there is none); a header menu opens the partner's profile, blocks them (the thread stays open with only "Laporkan" left) and reports them through the shared dialogs; and the one-time notification-permission prompt follows the first stored message in a thread as well as the first send. A live Supabase Realtime subscribe (HS256-token-authed channel `realtime:conversation:<uuid>`, inbound merged by message `id` against REST history + optimistic sends, REST resync on (re)subscribe and on a rejoin the SDK makes on its own after a drop, REST-only degrade on failure; message and read-receipt events share one join) makes two devices see messages without a manual refresh; the vendor supabase-kt SDK is fenced to `:infra:supabase-realtime` behind the vendor-free `ChatRealtimeSubscriber` seam (invariant #16). PII discipline is enforced: the `ChatThreadRoute` carries display identity only (no user UUIDs, no coordinates), shadow-ban filtering stays server-authoritative (the client carries no viewer-ban signal), redaction is honored at render (`content: null` → placeholder), and no message content or token is ever logged.
## Requirements
### Requirement: ConversationListScreen renders the Pesan surface

The mobile app SHALL ship a Compose Multiplatform screen `ConversationListScreen` (file under `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/chat/`) that renders the authenticated conversation list as the body of the Pesan bottom-nav section (`mobile-home-tab-host` § "The Pesan section hosts the conversation list with an unread number on its nav item"); it is not a route of its own. As a section body it SHALL declare no `Scaffold` and call no Material `TopAppBar` (`mobile-design-system` § single shell Scaffold), and SHALL take no back callback. It SHALL start with the shared top bar (`mobile-design-system` § "One 48 dp top bar for every screen") titled `stringResource(Res.string.chat_list_title)` ("*Pesan*"), with no navigation icon and no actions (mockup frame 2), over the search field (§ "The conversation list searches by person") and a scrollable list of conversation rows wrapped in a pull-to-refresh container, with the new-message button overlaid at the body's bottom end (§ "A new-message button starts a conversation with a followed person"), with the loading / empty / error states per § "Conversation list fetches the canonical endpoint and projects six states". The screen SHALL render under `NearYouTheme` (light/dark). No hardcoded UI string literal SHALL appear in the screen source.

#### Scenario: Initial render shows the Pesan title
- **WHEN** a test composes `ConversationListScreen` under `NearYouTheme` with a fake flow emitting a loaded list of conversations
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.chat_list_title)`

#### Scenario: No hardcoded UI strings in the chat screens
- **WHEN** inspecting the chat screen sources (`ConversationListScreen`, `ChatThreadScreen`, `NewMessageScreen`)
- **THEN** every `Text(...)` / `contentDescription = ...` / placeholder call site sources its text via `stringResource(Res.string.<name>)`; zero literal UI-string arguments appear

#### Scenario: The list is a section body without back or app-bar actions
- **WHEN** a test composes `ConversationListScreen` under `NearYouTheme` with a fake flow
- **THEN** the tree holds no back-navigation node (no `contentDescription` matching `stringResource(Res.string.cta_back)` or the former `CONVERSATION_LIST_BACK_TAG`) AND the top bar holds the title only, with no clickable action
- **AND WHEN** inspecting `screens/chat/ConversationListScreen.kt` with comments stripped
- **THEN** it declares no `Scaffold(` and calls no Material `TopAppBar(`; its bar is `NearYouTopBar`

#### Scenario: The search field lifts above the keyboard inside the shell
- **WHEN** inspecting `ConversationListScreen.kt` and `AppShellScreen.kt` with comments stripped
- **THEN** the shell body applies `consumeWindowInsets(padding)` around the section bodies AND the list's root applies `imePadding()`, so the keyboard inset is added once, less the consumed bottom bar (checked on a device with the keyboard up in task 7.3)

#### Scenario: The first conversation starts high on the screen
- **WHEN** the loaded list is composed at font scale 1.0 without system bars
- **THEN** the first avatar starts at most 110 dp from the top (the 48 dp bar, the search field and the row's own padding)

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

### Requirement: Conversation rows render partner display identity with the deleted-partner placeholder

Each conversation row SHALL render the OTHER participant's display identity (`displayName`, `isPremium` badge, and `username` on a row without a preview) sourced from the shipped list-conversations response, plus the last-message preview and its time (§ "Conversation rows render a last-message preview"). It SHALL also carry the row's `unread_count` (§ "Conversation rows render an unread badge"). When the backend returns the `COALESCE` placeholder for a shadow-banned/deleted partner (`username = "akun_dihapus"`, `displayName = "Akun Dihapus"`), the row SHALL render that placeholder (via `chat_account_deleted`) rather than a blank or a crash. The projected row SHALL NOT carry the partner's user UUID (display fields only).

#### Scenario: Deleted/shadow-banned partner renders the placeholder
- **GIVEN** a conversation row whose partner fields are the backend placeholders (`displayName = "Akun Dihapus"`)
- **WHEN** the row renders
- **THEN** the rendered tree shows the `chat_account_deleted` ("*Akun Dihapus*") label AND contains no partner user-UUID node

#### Scenario: Conversation row projection carries no UUID PII
- **WHEN** inspecting the projected `ConversationListUiState.Content` rows
- **THEN** each row exposes only display fields (username / displayName / isPremium / last-message preview / relative-time source / unread count) AND no partner user-id UUID property exists on the projected row type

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

### Requirement: Redacted messages render a neutral placeholder

A message whose `content` is `null` with `redacted_at` set (the shipped redaction wire — `redaction_reason` is never present) SHALL render the neutral `stringResource(Res.string.chat_message_redacted)` ("*Pesan ini telah dihapus*") placeholder, never an empty bubble, a literal `"null"`, or the original content. This SHALL hold whether the redaction arrives via REST history or via realtime.

#### Scenario: Redacted REST message renders the placeholder
- **GIVEN** a fetched message with `content = null`, `redacted_at` set
- **WHEN** it renders
- **THEN** the bubble shows the `chat_message_redacted` text AND no empty bubble / `"null"` literal appears

#### Scenario: redaction_reason is never parsed onto the model
- **WHEN** a message body that (hypothetically) carries a `redaction_reason` field is parsed
- **THEN** the message DTO/model exposes no `redaction_reason` property and the value never reaches the UI

### Requirement: Send message with client-side guard, optimistic append, and reconcile

The send path SHALL `POST /api/v1/chat/{conversation_id}/messages`. For a **plain text send from the message input bar** (no pending embed) the body SHALL be `{ content }` only (no `embedded_*` fields). The **same send client method MAY additionally carry an `embedded_post_id`** when invoked by the share-to-chat picker or by the input bar while a pending post embed is set (`mobile-chat-embedded-posts` § "The thread shows a pending post embed above the input and the next send carries it"); in that case `content` is optional and the client guard SHALL require at least one of a non-empty `content` or an `embedded_post_id`. For the text-bar path with no pending embed the client SHALL reject empty/whitespace-only content, and every path SHALL reject content longer than 2000 characters, BEFORE issuing the request. On a successful `201`, the optimistically-appended message SHALL be reconciled to the server-assigned `id` from the response.

The repository SHALL map a `429` (the Free 50/day cap — `chat-conversations` § daily send-rate cap; the Premium tiers skip the limiter, so a `429` is a Free cap hit) to `SendOutcome.RateLimited(retryAfterSeconds)`, carrying the parsed `Retry-After` seconds (absent/unparseable → `0`). A `429` MUST NOT fall into the retryable `Error` fallthrough. The `Retry-After` SHALL be parsed in `ChatMessagesApiClient` (on the `SendMessageApiResult.HttpError` it returns) and mapped once in the shared `ChatRepository`, so every send caller — the thread input bar AND the share-to-chat picker — receives the same outcome.

The send-state projection SHALL map `SendOutcome` to the input-bar states with no generic fallthrough:
- idle;
- sending;
- blocked;
- too-long;
- network-retry;
- a `RateLimited` outcome → **idle**. The cap is surfaced by the chat cap dialog (§ "A rate-limited send shows the chat cap upsell"), not by the input bar, so the bar stays usable.

#### Scenario: Plain text-bar send carries no embedded fields
- **WHEN** the user sends a message from the text input bar with no pending embed
- **THEN** the request body contains a `content` field and NONE of `embedded_post_id` / `embedded_post_snapshot` / `embedded_post_edit_id`

#### Scenario: Share-to-chat send carries embedded_post_id
- **WHEN** the share-to-chat flow sends a post embed
- **THEN** the request body carries `embedded_post_id` (and optionally `content`), and the client guard permits an absent/empty `content` because the embed is present

#### Scenario: Over-length content blocked client-side
- **WHEN** the user attempts to send content of 2001 characters, with or without a pending embed
- **THEN** no request is issued AND the input bar shows the too-long state

#### Scenario: Empty or whitespace-only content is not sent
- **WHEN** the user attempts to send `""` or a whitespace-only string (e.g. `"   "`) from the text input bar with no embed
- **THEN** no request is issued AND the send action stays idle/disabled (no optimistic append)

#### Scenario: Optimistic append reconciles to the server id
- **GIVEN** an optimistic message appended on send
- **WHEN** the `201` returns the inserted row with its server `id`
- **THEN** the optimistic row is reconciled to that `id` (one row, not two) so a subsequent realtime echo or resync of the same `id` does not duplicate it

#### Scenario: A 429 send maps to RateLimited carrying Retry-After
- **GIVEN** a `MockEngine` returning `429 {"error":{"code":"rate_limited"}}` with `Retry-After: 3600` for the send
- **WHEN** the repository processes the response
- **THEN** the outcome is `SendOutcome.RateLimited(retryAfterSeconds = 3600)` AND NOT `SendOutcome.Error`; AND a `429` with no `Retry-After` yields `RateLimited(0)`

#### Scenario: The send-state projection maps RateLimited to idle
- **WHEN** the send-state projection is invoked with `SendOutcome.RateLimited(60)` and `inFlight = false`
- **THEN** it returns the idle state (the cap dialog, not the bar, surfaces the cap)

### Requirement: Block in either direction renders a send-blocked state

When the send returns `403` with body `{ "error": "Tidak dapat mengirim pesan ke user ini" }` (a `user_blocks` row in either direction), the `SendOutcome` SHALL be `Blocked` and the UI SHALL render the `stringResource(Res.string.chat_send_blocked)` banner (the docs-verbatim string) — not a crash and not a generic error. Existing message history SHALL remain visible (the shipped read path keeps history after a block).

#### Scenario: 403 send maps to the blocked banner
- **WHEN** the send returns `403` with the canonical block error body
- **THEN** the outcome is `SendOutcome.Blocked` AND the rendered tree shows the `chat_send_blocked` banner AND the previously-loaded messages remain visible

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

### Requirement: ChatRealtimeSubscriber is a vendor-SDK-free seam

The KMP module `:infra:supabase-realtime` commonMain SHALL declare a vendor-SDK-free `ChatRealtimeSubscriber` interface exposing `fun subscribe(conversationId: Uuid): Flow<ChatRealtimeEvent>`, a sealed `ChatRealtimeEvent` interface with exactly three implementations, a `ChatMessageInbound` data class (`id`, `conversationId`, `senderId`, `content: String?`, `embeddedPostId: Uuid?`, `embeddedPostSnapshot: EmbeddedPostSnapshot?`, `embeddedPostEditId: Uuid?`, `createdAt: Instant`, `redactedAt: Instant?`) for the `chat_message` broadcast event and a `ReadReceiptInbound` data class (`conversationId`, `readerId`, `readThrough: Instant`) for the `read_receipt` broadcast event (`chat-realtime-broadcast` § "Read-receipt event on the conversation channel"), a `ChatRealtimeRejoined` object that the implementation emits each time the channel is subscribed again after the first join, and on a first join that came late because the socket could not be opened at once (the caller's first load is then old, or failed), and a `RealtimeTokenProvider` fun-interface (`suspend fun fetchToken(): String`). The `EmbeddedPostSnapshot` model and the three `embedded_*` fields SHALL be plain, vendor-SDK-free data (a typed Kotlin data class decoded from the snapshot JSON, or a `kotlinx.serialization.json.JsonElement` — never a Supabase/vendor type) so the chat thread can render the embedded-post context card. The interface source file SHALL NOT import any Supabase / vendor SDK symbol — the supabase-kt import is confined to the `SupabaseChatRealtimeSubscriber` implementation in the same module (CLAUDE.md critical invariant — vendor SDK imports only in `:infra:*`). The `redaction_reason` payload key SHALL still NOT appear on `ChatMessageInbound` (parsed-and-dropped at the infra boundary). The implementation SHALL listen for both events on the ONE channel it joins (no second subscription) and emit them in arrival order on the one flow. The per-event decode and the merge SHALL be a pure function over the two raw payload flows, with no vendor type, so it is unit-testable without a channel. So SHALL the rejoin detection, a pure function over a flow of joined/not-joined states. A `read_receipt` payload that does not parse SHALL be dropped and logged without its values, and SHALL NOT end the flow or stop `chat_message` events.

#### Scenario: Interface source file has no vendor import
- **WHEN** a static scan runs over the `ChatRealtimeSubscriber` interface source file for `io.github.jan.supabase.*` (or any vendor Supabase import)
- **THEN** zero matches are found (the import lives only in the `SupabaseChatRealtimeSubscriber` impl)

#### Scenario: Inbound model surfaces embedded fields and omits redaction-reason
- **WHEN** inspecting `ChatMessageInbound`
- **THEN** it exposes `embeddedPostId`, `embeddedPostSnapshot`, and `embeddedPostEditId` as plain vendor-SDK-free properties AND it has no `redactionReason` property

#### Scenario: Embedded snapshot decodes to a vendor-free model
- **WHEN** a realtime payload carrying a populated `embedded_post_snapshot` is parsed at the infra boundary
- **THEN** the `embeddedPostSnapshot` on `ChatMessageInbound` is a plain Kotlin model (no Supabase/vendor symbol) carrying the snapshot's author/content/city fields and no coordinate

#### Scenario: Both event kinds arrive on one subscription
- **GIVEN** the pure merge function fed one flow of `chat_message` payloads and one flow of `read_receipt` payloads
- **WHEN** a `chat_message` payload and then a `read_receipt` payload arrive
- **THEN** the merged flow emits a `ChatMessageInbound` and then a `ReadReceiptInbound` carrying `readerId` and `readThrough` from the payload

#### Scenario: A malformed read-receipt payload is dropped
- **WHEN** the merge function receives a `read_receipt` payload whose `read_through` is not an ISO-8601 time, then a `chat_message` payload and a valid `read_receipt` payload
- **THEN** no event is emitted for the bad payload AND the two later events are emitted

#### Scenario: Only a join after a drop is a rejoin
- **WHEN** the rejoin function is fed the joined states not joined, joined, joined, not joined, not joined, joined, not joined, joined
- **THEN** it emits `ChatRealtimeRejoined` exactly twice, and a flow that only ever reaches its first join emits nothing; and when the input starts with an extra leading joined state (a first join that came late), that first join emits one too

### Requirement: Realtime subscribe is token-authed against the canonical channel in an :infra module

A new Gradle module `:infra:supabase-realtime` (Android + iOS targets) SHALL provide the only `ChatRealtimeSubscriber` implementation, using the supabase-kt Realtime client. Before joining, it SHALL fetch a fresh HS256 token via `GET /api/v1/realtime/token`. The token-endpoint client DTO SHALL mirror the SHIPPED `RealtimeTokenResponse` envelope `{ "token": "<jws>", "expires_in": <seconds> }` (snake_case `expires_in`) — NOT a bare string — and no TTL SHALL be hardcoded in the app. The subscriber SHALL NOT schedule a refresh: when the token expires, the server closes the channel, and the subscription starts again with a fresh token (§ "A failed token or join ends the realtime subscription"). It SHALL join the channel named exactly `realtime:conversation:<conversation_id>` where `<conversation_id>` is the lowercase canonical UUID (per `chat-realtime-broadcast` § Channel name format). The SDK's own log SHALL be off, so that neither message text nor a token can reach the device log. The vendor Supabase import SHALL appear ONLY in this module. The module SHALL be registered in `settings.gradle.kts` and `dev/module-descriptions.txt`, and `dev/scripts/sync-readme.sh --check` SHALL be clean.

#### Scenario: Channel name uses the canonical lowercase form
- **GIVEN** `conversationId` `11111111-2222-3333-4444-555555555555`
- **WHEN** the subscriber joins
- **THEN** the channel name is exactly `"realtime:conversation:11111111-2222-3333-4444-555555555555"` (lowercase canonical UUID)

#### Scenario: Token fetched before join
- **WHEN** a subscription begins
- **THEN** `GET /api/v1/realtime/token` is invoked and its HS256 token is used to authenticate the channel join (the token is never persisted to disk, never logged, and never captured into a `@Serializable` NavKey / saved-state holder)

#### Scenario: Token endpoint envelope is parsed (not a bare string)
- **GIVEN** the shipped response body `{ "token": "<jws>", "expires_in": 3600 }`
- **WHEN** the realtime-token client parses it
- **THEN** the DTO yields the token string AND `expiresIn = 3600` (the snake_case `expires_in` is mapped), AND a body shaped as a bare JSON string would NOT satisfy the DTO

#### Scenario: Reconnect re-fetches a fresh token
- **GIVEN** an active subscription whose transport drops
- **WHEN** the subscriber rejoins the channel
- **THEN** it invokes `GET /api/v1/realtime/token` again (a fresh token) rather than reusing the prior, possibly-near-expiry token

#### Scenario: Vendor SDK confined to the infra module
- **WHEN** a static scan runs over `:mobile:app` and `:core:domain` for the supabase-kt import
- **THEN** zero matches are found (the import lives only in `:infra:supabase-realtime`)

#### Scenario: The SDK writes no log
- **GIVEN** a socket on which sending the join message fails
- **WHEN** the SDK handles the failure and tries again
- **THEN** the SDK's log has received no line

### Requirement: Realtime messages merge into the thread deduplicated by id

The `ChatThreadViewModel` SHALL collect the inbound realtime flow within its scope and merge each `ChatMessageInbound` into the message list **keyed by message `id`**: a new id appends; an already-present id is updated in place (so a realtime redaction flips an existing row's `content` to null rather than duplicating it). The merged list SHALL be ordered by `(createdAt, id)`. The merge function SHALL be pure and unit-tested over REST + optimistic + realtime inputs.

#### Scenario: New inbound id appends
- **GIVEN** a thread with messages loaded
- **WHEN** a realtime `ChatMessageInbound` with an id not yet present arrives
- **THEN** it is appended once, ordered by `(createdAt, id)`

#### Scenario: Existing id collapses (no duplicate)
- **GIVEN** an optimistic/REST message already present with id X
- **WHEN** a realtime message with id X arrives
- **THEN** the list still contains exactly one row for id X

#### Scenario: Realtime redaction flips the existing row
- **GIVEN** a rendered message row with id X and non-null content
- **WHEN** a realtime inbound with id X and `content = null`, `redactedAt` set arrives
- **THEN** row X updates in place to the redacted placeholder (no second row)

### Requirement: Reconnect resyncs via REST and realtime failure degrades to REST-only

On every (re)subscribe the ViewModel SHALL trigger a REST first-page resync and merge by id (the no-outbox recovery path per `chat-realtime-broadcast`). A reconnect after a transport drop SHALL re-fetch a fresh HS256 token before rejoining. After a drop of a joined channel the SDK reconnects the socket and rejoins on its own, so such a drop alone does not fail the subscription. What the SDK does not repair ends it (§ "A failed token or join ends the realtime subscription"), and the ViewModel then resyncs and subscribes again after the pause below, without any user action. Events broadcast while the socket was down are lost (Android cuts a background app's network, for one). Every `ChatRealtimeRejoined`, a late first join included, SHALL therefore also trigger a REST first-page resync, merged by id, without resubscribing; it is a first-page load like any other, so its `Loaded` outcome is a mark-read trigger (§ "An open thread marks the conversation read"). While reconnecting keeps failing, the pause before the next resync and subscribe SHALL start at 3 seconds, double after every turn and stop growing at 60 seconds, so that an open thread does not use up the server's per-IP limit on token refreshes. Any realtime event that arrives and can be read (a message, a read receipt per `chat-read-receipts`, or a rejoin) proves that the connection works and SHALL set the next pause back to 3 seconds. A realtime/token failure SHALL NOT break the screen: the thread SHALL remain usable in REST-only mode (send via REST + pull-to-refresh), the failure SHALL be logged without content or token, and no realtime-specific error chrome SHALL be shown. The subscription SHALL be torn down (channel unsubscribed) when the route is popped / the ViewModel is cleared.

#### Scenario: Subscription cancelled on clear
- **GIVEN** an active thread subscription
- **WHEN** the `ChatThreadRoute` is popped (ViewModel `onCleared`)
- **THEN** the inbound-flow collection is cancelled and the channel is unsubscribed

#### Scenario: Realtime failure leaves the thread REST-usable
- **GIVEN** the realtime token fetch (or channel join) fails
- **WHEN** the user sends a message and pulls to refresh
- **THEN** the send still goes via REST and the refresh resyncs history; no realtime error banner is shown

#### Scenario: The reconnect pause grows while reconnecting fails
- **GIVEN** an open thread whose every subscribe attempt fails
- **WHEN** the ViewModel keeps reconnecting
- **THEN** the pauses between the attempts are 3, 6, 12, 24, 48, 60 and 60 seconds, and each attempt does exactly one first-page resync

#### Scenario: A message that arrives resets the pause
- **GIVEN** a thread whose pause has grown to 60 seconds
- **WHEN** the next subscription delivers a message and then fails
- **THEN** the following pause is 3 seconds and grows again from there

#### Scenario: A read receipt that arrives resets the pause
- **GIVEN** a thread whose pause has grown to 60 seconds
- **WHEN** the next subscription delivers a read-receipt event and then fails
- **THEN** the following pause is 3 seconds and grows again from there

#### Scenario: A rejoin resets the pause
- **GIVEN** a thread whose pause has grown to 60 seconds
- **WHEN** the next subscription reports a rejoin and then fails
- **THEN** the following pause is 3 seconds and grows again from there

#### Scenario: A rejoin after a drop reloads what was missed
- **GIVEN** an open, shown thread whose socket dropped and whose partner sent a message meanwhile, and the SDK has rejoined the channel on its own
- **WHEN** the subscription reports the rejoin
- **THEN** the first page is loaded once more without a new subscription, the missed message is in the rows, and mark-read follows that load

#### Scenario: A rejoin while the thread is hidden loads but does not mark
- **GIVEN** an open thread that is not shown
- **WHEN** the subscription reports a rejoin
- **THEN** the first page is loaded and no mark-read is sent; the next `ON_RESUME` loads the first page and marks read

#### Scenario: A failed subscription recovers by itself
- **GIVEN** an open thread whose first subscription failed (a refused join, or a failed token)
- **WHEN** the pause has passed and the next subscription delivers a message
- **THEN** the message is in the rows, and the user did nothing: no pull-to-refresh and no reopening of the thread

### Requirement: Shadow-ban filtering is server-authoritative; the client does not gate on ban state

The client SHALL NOT re-implement shadow-ban filtering and SHALL NOT gate any merge/render decision on the viewer's own shadow-ban state (shadow-ban status is deliberately not surfaced to the banned user, so the client has no such signal). Shadow-ban correctness is the server's: the publish-side skip means a shadow-banned sender's messages are never broadcast, and the read-path filter excludes shadow-banned other senders. Any own-message echo that does arrive via realtime (the normal non-banned case, or an admin-flip mid-flight race) SHALL be reconciled by the id-keyed dedupe (per § "Realtime messages merge into the thread deduplicated by id") onto the already-present optimistic/REST row — not special-cased.

#### Scenario: Own-message realtime echo collapses, not dropped
- **GIVEN** the viewer has sent a message (present optimistically with server id X)
- **WHEN** a realtime inbound arrives with `senderId == viewerId` and `id == X`
- **THEN** it collapses onto the existing row by id-dedupe (exactly one row), with no shadow-ban-state gate applied

#### Scenario: Client carries no viewer-shadow-ban signal
- **WHEN** inspecting the chat merge/render code paths
- **THEN** no branch reads a "viewer is shadow-banned" flag (the client has no such signal; filtering is server-side)

### Requirement: First-message notification-permission prompt

The first time a user successfully sends a message in a thread, AND the first time a thread shows a stored message (a per-install one-shot for both), the app SHALL show the `notif_permission_rationale` rationale and then the platform notification-permission request, when the OS status is `NOT_DETERMINED`.

A stored message is one the REST history or the realtime stream holds, whoever sent it: a received message, a post shared through the share picker, or an earlier message of the user. An optimistic row that the server has not accepted SHALL NOT count. The ViewModel SHALL expose this as `chrome.hasStoredMessage`.

On iOS the app SHALL skip the rationale and SHALL show the system prompt straight away, at the same moments. iOS lists an app under Settings > Notifications only after the system prompt was shown, so a user who closed the rationale could never switch notifications on. The difference SHALL sit in the permission seam (`NotificationPermissionController.asksWithoutRationale`), not in the screen.

This SHALL reuse the app's existing permission seam (`NotificationPermissionController` + `NotificationPromptOneShot`, no duplicate permission machinery). It is the only place in the app that asks for the notification permission, on Android and on iOS. When the user allows it, the app SHALL register the push token right away through `FcmTokenRegistrar.registerCurrentToken()` (`mobile-fcm-token-registration`), without waiting for it. A denied permission SHALL NOT block sending and SHALL NOT start a registration.

#### Scenario: Prompt shown once on first send
- **GIVEN** a fresh install on Android that has never seen the prompt and an empty conversation
- **WHEN** the user sends their first message successfully
- **THEN** the notification-permission rationale + request is shown once; a subsequent send does not re-prompt

#### Scenario: Prompt shown on opening a thread with a received message
- **GIVEN** a fresh install on Android that has never seen the prompt, and a conversation whose history holds a message from the partner
- **WHEN** the user opens the thread
- **THEN** the rationale is shown once AND opening another thread does not show it again

#### Scenario: Prompt shown when the first message arrives live
- **GIVEN** a fresh install on Android that has never seen the prompt, and an open thread with no messages
- **WHEN** a partner message arrives through realtime
- **THEN** the rationale is shown once

#### Scenario: Prompt shown on the thread a share opens
- **GIVEN** a fresh install on Android that has never seen the prompt
- **WHEN** the user shares a post to a conversation through the share picker and the thread opens with that message
- **THEN** the rationale is shown once

#### Scenario: An optimistic row does not trigger it
- **GIVEN** an empty conversation and a send that is still in flight
- **WHEN** the optimistic bubble appears
- **THEN** `chrome.hasStoredMessage` is false AND no rationale is shown until the send succeeds

#### Scenario: Permission denial does not block chat
- **WHEN** the user denies the notification permission
- **THEN** the message still sends and the thread remains fully usable

#### Scenario: Allowing registers the push token
- **GIVEN** the rationale is shown
- **WHEN** the user confirms it and the platform reports the permission as granted
- **THEN** `FcmTokenRegistrar.registerCurrentToken()` runs once from the thread

#### Scenario: Refusing registers nothing
- **GIVEN** the rationale is shown
- **WHEN** the user confirms it and then refuses the platform prompt
- **THEN** the thread starts no token registration

#### Scenario: The iPhone asks the system without the rationale
- **GIVEN** a fresh install on iOS and an empty conversation
- **WHEN** the user sends their first message successfully
- **THEN** the system prompt is requested once AND the rationale is not shown

#### Scenario: Refusing on the iPhone leaves the switch in Settings
- **GIVEN** the system prompt at the first chat message on iOS
- **WHEN** the user refuses it
- **THEN** the app is listed with a Notifications row in the iOS Settings AND switching it on there registers the push token on the next return to the app (`mobile-fcm-token-registration`)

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

### Requirement: A rate-limited send shows the chat cap upsell

When a thread send returns `SendOutcome.RateLimited`, `ChatThreadScreen` SHALL:
- show the shared `DailyCapUpsellDialog` (`mobile-cap-upsell-dialog`, mockup frame 18), with the body `stringResource(Res.string.chat_cap_upsell)` formatted with the live countdown derived from `retryAfterSeconds`;
- drop the optimistic bubble (the message was not accepted);
- keep the typed text in the input field, so the user loses nothing.

Dialog state and CTAs:
- The dialog's visibility is the ViewModel's existing nullable `sendOutcome` one-shot state (docs/11 §2.2). It is not a new event stream.
- "Tutup" / scrim / back / the countdown auto-dismiss SHALL clear it via `clearSendOutcome()`.
- "Aktifkan Premium" SHALL clear it AND invoke the screen's hoisted `onActivatePremium`. `appEntryProvider` wires that to push `PaywallRoute(PaywallEntry.CHAT_CAP)` onto the root back stack.

The screen stays navigation-free.

#### Scenario: A 429 send shows the chat cap dialog and keeps the input
- **GIVEN** `ChatThreadScreen` over a `ChatFlow` whose `send(...)` returns `SendOutcome.RateLimited(retryAfterSeconds = 1140)`
- **WHEN** the user types "halo" and taps send
- **THEN** the cap dialog is shown with the `chat_cap_upsell` body formatted with "19 mnt" AND no message bubble for "halo" remains in the list AND the input field still contains "halo"

#### Scenario: Dismissing the chat cap dialog clears the one-shot
- **GIVEN** the chat cap dialog is shown after a rate-limited send
- **WHEN** "Tutup" is tapped
- **THEN** the dialog disappears AND the ViewModel's `sendOutcome` is `null` AND no `PaywallRoute` is pushed

#### Scenario: The chat cap CTA opens the paywall as CHAT_CAP
- **GIVEN** the chat cap dialog shown on a thread under the real `appEntryProvider`
- **WHEN** "Aktifkan Premium" is tapped
- **THEN** the dialog is dismissed AND the root back stack's top entry is `PaywallRoute(entry = PaywallEntry.CHAT_CAP)`

### Requirement: Conversation rows render an unread badge

The list DTO SHALL parse the item-level `unread_count` (`@SerialName("unread_count")`, defaulting to `0` when absent) and the projected `ConversationRow` SHALL carry it as `unreadCount`. A row with `unreadCount > 0` SHALL render, per mockup frame 2:
- an M3 `Badge` with `containerColor = primary` / `contentColor = onPrimary`, at least 20 dp high, at the end of the preview line, showing the count (or `stringResource(Res.string.chat_unread_overflow)` "99+" when the count exceeds 99), with `contentDescription = stringResource(Res.string.chat_unread_count_a11y, count)`, or `stringResource(Res.string.chat_unread_count_overflow_a11y)` ("Lebih dari 99 pesan belum dibaca") over 99 so the spoken label matches the visible "99+";
- the last-message time in `primary`.

The row is one clickable element, so a screen reader hears it as one: its merged semantics node SHALL carry the badge's description, and not the badge's number, which the description already says. The avatar initials SHALL be hidden from screen readers: Compose for iOS passes VoiceOver only the first five text parts of such an element, and a Premium partner's row (name, Premium badge, time, preview, unread count) holds exactly five without them. The row SHALL NOT gain a sixth.

A row with `unreadCount = 0` SHALL render no badge and the time in `onSurfaceVariant`. Every badge string SHALL come from CMP Resources. The share-to-chat picker reuses the same row composable and projection, so it shows the same badge.

#### Scenario: The DTO parses unread_count and tolerates its absence

- **WHEN** `GET /api/v1/conversations` returns one item with `"unread_count": 4` and one item without the field
- **THEN** the parsed items carry `unreadCount = 4` and `unreadCount = 0` respectively

#### Scenario: An unread row shows the count badge

- **GIVEN** a loaded list whose row has `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row shows a badge node with text "3" AND content description `chat_unread_count_a11y` formatted with 3 AND its time label is `primary`

#### Scenario: A screen reader hears the unread count of a Premium partner

- **GIVEN** a loaded list whose row has a Premium partner "Dewi Lestari" and `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row's merged semantics node carries the content descriptions of the Premium badge and of `chat_unread_count_a11y` with 3 AND does not contain the avatar initials "DL"

#### Scenario: A screen reader hears the unread number once
- **GIVEN** a loaded list whose row has a partner without Premium and `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row's merged semantics node carries the content description `chat_unread_count_a11y` with 3 AND has no text part "3"

#### Scenario: A read row shows no badge

- **GIVEN** a loaded list whose row has `unreadCount = 0`
- **WHEN** the screen renders
- **THEN** the row shows no badge node AND its time label is `onSurfaceVariant`

#### Scenario: A count over 99 renders 99+

- **GIVEN** a row with `unreadCount = 100`
- **WHEN** the screen renders
- **THEN** the badge text is `chat_unread_overflow` ("99+") AND its content description is `chat_unread_count_overflow_a11y`

### Requirement: An open thread marks the conversation read

`ChatFlow` SHALL expose `markRead(conversationId)`. `ChatMessagesApiClient` SHALL issue `PATCH /api/v1/chat/{conversation_id}/read` with no body, and the repository SHALL treat `204` as success. Any other status or a transport failure SHALL be logged by status only, never body, token or UUID, and SHALL NOT surface in the UI.

`ChatThreadViewModel` SHALL have a trigger when either of these happens:
- After every history load that yields `ChatThreadOutcome.Loaded`: the initial load, a resubscribe resync, or a pull-to-refresh.
- After every realtime inbound whose `senderId` is not the viewer, so a message that arrives while the thread is open is not left unread.

A trigger SHALL call `markRead` only while the thread is shown. Mark-read moves the read cursor that the other person sees as a double tick (`chat-read-receipts`), so a message the viewer has not had on screen must not be marked read.

The thread counts as shown between a lifecycle `ON_RESUME` that `ChatThreadScreen` forwards and the next `ON_PAUSE`. Leaving composition also ends it: another root-stack entry pushed on top, or the thread popped. Coming back into composition while the lifecycle is resumed counts as a resume, because `LifecycleEventEffect` delivers `ON_RESUME` when it starts observing a resumed lifecycle. It starts as not shown.

While the thread is not shown, a trigger SHALL NOT call `markRead`, not even as the trailing call of one in flight. It SHALL set one pending flag instead. A trailing call that was queued while the thread was shown SHALL also become the pending flag when the thread stops being shown, so it never runs on the next resume ahead of that resume's first-page load. On the next `ON_RESUME` with the flag set:
- if the thread has never been shown before (the initial load finished before the first resume), it SHALL call `markRead` once, because nothing was hidden in between;
- otherwise it SHALL first load the first page (the same load as a resubscribe resync) and mark read only from that load's `Loaded` outcome, as every first-page load does. If a first-page load is already in flight, it SHALL let that load do it rather than start a second one.

Mark-read moves the cursor to the server's time, not to the newest message the app holds. Messages can reach the server while the app is away without reaching the app, for example after the OS suspends it and the socket drops. They must be loaded before the mark is sent, or the other person sees "Dibaca" for messages that were never on screen.

The flag SHALL be cleared only when `markRead` is actually called. If the load on resume fails, the flag stays, and the next resume or the next successful first-page load while shown sends the mark. A resume with nothing pending SHALL NOT call `markRead` and SHALL NOT load.

The realtime subscription and the message merge keep running while the thread is not shown.

It SHALL NOT call `markRead` after a failed history load, after an older-page load, or for the viewer's own message echo once the viewer id is known. Until the viewer id resolves, an inbound counts as the partner's: a spare idempotent mark-read, never a missed one.

Calls SHALL be conflated: while one is in flight, further triggers collapse into at most one trailing call. The network leg SHALL run under `withContext(NonCancellable)` (docs/11 §2.2 must-complete writes), so leaving the thread right after the load still lands the write.

#### Scenario: Mark-read request shape

- **GIVEN** a Ktor MockEngine capturing outbound requests
- **WHEN** `ChatMessagesApiClient.markRead("<conv-id>")` runs
- **THEN** the captured request is `PATCH /api/v1/chat/<conv-id>/read` with no body, AND a `204` maps to success while a `404` / `500` / transport failure maps to a logged, non-throwing failure

#### Scenario: A successful initial load marks the thread read

- **GIVEN** a fake `ChatFlow` whose history load returns `Loaded`
- **WHEN** a `ChatThreadViewModel` is constructed for conversation X and the screen reports `ON_RESUME`
- **THEN** `markRead(X)` is called once after the load, whichever of the load and the resume comes first, AND no second history load is made

#### Scenario: A failed load does not mark read

- **GIVEN** a fake `ChatFlow` whose history load returns `NetworkError`
- **WHEN** the ViewModel is constructed
- **THEN** `markRead` is never called

#### Scenario: A partner realtime message on an open thread marks it read

- **GIVEN** an open thread whose initial load already marked it read
- **WHEN** a realtime inbound from the partner arrives
- **THEN** `markRead(X)` is called again

#### Scenario: The viewer's own echo does not mark read

- **GIVEN** an open thread whose initial load already marked it read
- **WHEN** a realtime inbound whose `senderId` is the viewer arrives
- **THEN** no further `markRead` call is made

#### Scenario: A burst of partner messages conflates

- **GIVEN** a `markRead` call is in flight
- **WHEN** three partner inbounds arrive before it completes
- **THEN** exactly one more `markRead` call follows the in-flight one

#### Scenario: A partner message while the app is in the background waits for the return

- **GIVEN** a shown thread whose initial load already marked it read
- **WHEN** the screen reports `ON_PAUSE`, a realtime inbound from the partner arrives, and later the screen reports `ON_RESUME`
- **THEN** no `markRead` call is made while paused AND the resume starts one first-page load AND exactly one `markRead` follows that load's `Loaded` outcome

#### Scenario: A partner message while another screen is on top is not marked read

- **GIVEN** a shown thread, and then the partner's profile is pushed on top so the thread leaves composition
- **WHEN** a realtime inbound from the partner arrives and a resubscribe resync loads
- **THEN** no `markRead` call is made AND, when the thread is shown again, one first-page load runs and exactly one `markRead` follows its `Loaded` outcome

#### Scenario: Messages that only the server has are loaded before the mark

- **GIVEN** a shown thread, then `ON_PAUSE`, a partner inbound M1 (the flag is set), and then the realtime flow stops delivering while the server's first page gains M2 and M3
- **WHEN** the screen reports `ON_RESUME`
- **THEN** a first-page load runs before any `markRead` call AND M2 and M3 are in the rows when the one `markRead` call is made

#### Scenario: A trailing mark queued before the thread was hidden waits for the resume's load

- **GIVEN** a shown thread with a `markRead` call in flight, a partner inbound that queued the trailing call, then `ON_PAUSE` and another partner inbound
- **WHEN** the screen reports `ON_RESUME` and the in-flight call returns before the resume's first-page load does
- **THEN** no `markRead` call is made before that load's `Loaded` outcome AND exactly one follows it

#### Scenario: A failed load on resume keeps the pending mark

- **GIVEN** a thread with the pending flag set after it had been shown
- **WHEN** the screen reports `ON_RESUME` and that first-page load returns `NetworkError`
- **THEN** no `markRead` call is made AND the flag stays, so the next resume (or the next successful first-page load while shown) sends exactly one

#### Scenario: A resume during a first-page load lets that load mark read

- **GIVEN** a thread with the pending flag set after it had been shown, and a resubscribe resync already in flight
- **WHEN** the screen reports `ON_RESUME`
- **THEN** no second history load starts AND exactly one `markRead` follows the in-flight load's `Loaded` outcome

#### Scenario: A resume with nothing pending marks nothing

- **GIVEN** a shown thread whose initial load already marked it read
- **WHEN** the screen reports `ON_PAUSE` and then `ON_RESUME` with no trigger in between
- **THEN** no further `markRead` call is made AND no history load starts

#### Scenario: The screen forwards its lifecycle

- **WHEN** inspecting `ChatThreadScreen`
- **THEN** it forwards `ON_RESUME` and `ON_PAUSE` to the ViewModel and reports leaving composition, using the `LifecycleEventEffect` idiom that `ConversationListScreen` uses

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

### Requirement: Conversation rows render a last-message preview

The list DTO SHALL parse the item-level `last_message` (`content`, `created_at`, `is_own`, `is_redacted`; the whole object optional) and the projected `ConversationRow` SHALL carry a display-only preview. The row's second line SHALL be, per mockup frame 2:

| Case | Second line |
|---|---|
| Redacted message | `stringResource(Res.string.chat_message_redacted)`, without a prefix |
| Text | The text with each run of whitespace collapsed to one space, so a line break cannot end the line early |
| No text and not redacted (a shared post) | `stringResource(Res.string.chat_shared_post_label)` |
| No `last_message` | The partner's `@username`; nothing for a masked partner |

- The caller's own text and shared post SHALL be prefixed through `stringResource(Res.string.chat_preview_own, …)` ("Kamu: …").
- The line SHALL be one line with an ellipsis, in the `rowMeta` text style. It is `onSurface` and semibold while `unreadCount > 0`, and `onSurfaceVariant` at normal weight otherwise.
- The row's time SHALL be the preview message's `created_at`, at the end of the name line and always whole: a long name ends in an ellipsis before it. A row without `last_message` SHALL show no time.
- The avatar SHALL be 44 dp, and rows SHALL have no line between them.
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
- **THEN** the second line is semibold and `onSurface`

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

#### Scenario: A long name leaves the time whole
- **GIVEN** a Premium partner with a name wider than the row, once at font scale 1.0 and once at 2.0
- **WHEN** the row renders
- **THEN** the name is one line with an ellipsis AND the Premium badge and the time are whole and on the name's line

### Requirement: The conversation list searches by person

`ConversationListScreen` SHALL show the shared `SearchField` (`ui/components/SearchField.kt`, also used by the search screen) under the top bar, fixed above the list. The field SHALL look like a 40 dp high pill on `surfaceContainerHigh`, inside a touch target of at least 48 dp, and grow with the text size. It SHALL have the placeholder `stringResource(Res.string.chat_list_search_hint)` ("Cari percakapan") and a clear button while it holds text. The wording names conversations, because message text is not searched.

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

#### Scenario: The field is a full touch target
- **WHEN** the search field with text is composed at font scale 1.0
- **THEN** the field is 48 dp high AND its clear button is at least 48 dp wide and high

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

`ConversationListScreen` SHALL show an icon-only M3 `FloatingActionButton` (mockup frame 2: a 56 dp `primary` circle with the `edit_square` glyph in `onPrimary`, like the composer button) with `contentDescription = stringResource(Res.string.chat_new_message)` ("Pesan baru"). Tapping it SHALL invoke the hoisted `onNewMessage`, which `appEntryProvider` wires to a root-stack `NewMessageRoute` push. In a tablet window the list SHALL NOT show the button: the side bar's button takes its place, with the same glyph, name and push (`mobile-home-tab-host` § "A side bar replaces the bottom bar on a tablet").

`NewMessageScreen` SHALL show the shared top bar titled `chat_new_message` with a back arrow and a line below it, and the people the caller follows as shared `UserRow`s, newest follow first, read through the shipped `FollowListFlow` (`FollowListTab.Following`, the caller's own id from `SelfUserIdProvider`) and paged with the shared `LoadMoreController`. Loading, empty and error states SHALL be the shared list-state kit inside a pull-to-refresh container; the empty copy is `chat_new_message_empty` ("Kamu belum mengikuti siapa pun. Buka profil seseorang untuk mengikuti atau mengirim pesan."). A failed pull-to-refresh SHALL keep the loaded people. A missing own id and a not-found read SHALL show the error state. It SHALL offer no search over other users: finding people the caller does not follow stays with `premium-search`.

Tapping a person SHALL call `ChatFlow.createOrReturn(userId)`:
- `Ready` SHALL pop the screen and push `ChatThreadRoute` with the returned id and the row's display identity, so back from the thread returns to the Pesan list; on a wide tablet the thread replaces the one that is open beside the list (§ "Pesan shows the list and the conversation side by side on a wide tablet"). An answer that arrives after the user left the screen SHALL change nothing, and a second back tap SHALL NOT close the list.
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

#### Scenario: A tablet has the button in the side bar only

- **GIVEN** Pesan in a window of 1280 x 800 dp
- **THEN** the list has no button of its own AND the side bar's button is named "Pesan baru"

### Requirement: The thread header reads its conversation and shows the partner's city

`ChatFlow` SHALL offer `loadPartner(conversationId): ThreadPartnerOutcome`, implemented by `ChatRepository` over the existing `ConversationsApiClient.getConversation` (`GET /api/v1/conversations/{id}`):
- `200` → `Loaded(ThreadPartner(userId, username, displayName, isPremium, locationCity))`, where `locationCity` is `partner.location_city` (null when the key is absent);
- any non-200, a transport failure or an unparseable body → `Unavailable`.

`ChatThreadViewModel` SHALL take the route's display fields as constructor arguments and call `loadPartner` once when it is created, again on every `retry()`, and again after a successful block from the menu. While no read has returned `Loaded` yet, a successful load of the first page of messages SHALL also trigger one: it waits for the read in flight, if any, and reads once more only if that one did not return `Loaded` either. A thread opened without a connection thus gets its city and menu when the connection returns, with no action from the user. The latest read SHALL win: a new read cancels the one in flight, so an older answer can never overwrite a newer one. It SHALL keep the partner's `userId` in a private field and expose ONE `chrome: StateFlow<ThreadChrome>` for the thread's header, menu and prompt signals. `ThreadChrome.header` is a `ThreadHeader` (`displayName`, `username`, `isPremium`, `city`, `hasMenu`), which never contains the user id:
- until the first `Loaded`, the header SHALL carry the route's display fields, `city = null` and `hasMenu = false`;
- a `Loaded` of an unmasked partner SHALL replace it with the read's display fields and `city`, and `hasMenu = true`;
- an `Unavailable` SHALL leave the header as it is: a failed refresh never removes a loaded city or menu;
- a masked partner (`isMaskedPartner`: the `akun_dihapus` placeholder or a blank name) SHALL have `city = null` and `hasMenu = false`, and the ViewModel SHALL NOT keep its user id.

`ChatThreadTopBar` SHALL be the shared 48 dp top bar with a line below it, and render from `chrome.header`: a 32 dp avatar, the name in bold with the Premium star, and a second line. That line SHALL show the filled pin (`ic_post_location`, 12 dp, `locationPin`) and the city in `onSurfaceVariant` when `city` is non-null (mockup frame 5), and the `@username` otherwise. It SHALL NOT show a distance. Because the bar keeps its height at every text size, the two lines SHALL grow with the text size up to 1.35 times and no further.

#### Scenario: The partner read maps the by-id body
- **GIVEN** a Ktor MockEngine answering `GET /api/v1/conversations/{X}` with a partner that has `location_city` "Jakarta Selatan", then one without the key, then a `404`, then a transport failure
- **WHEN** `ChatRepository.loadPartner(X)` runs each time
- **THEN** the outcomes are `Loaded` with `locationCity = "Jakarta Selatan"`, `Loaded` with `locationCity = null`, `Unavailable`, `Unavailable`

#### Scenario: The header shows the route first, then the server's partner
- **GIVEN** a route with display name "Dewi L" and a partner read that returns display name "Dewi Lestari" and city "Jakarta Selatan"
- **WHEN** the thread ViewModel is created and the read returns
- **THEN** `chrome.header` first carries "Dewi L", no city and no menu, AND then "Dewi Lestari", city "Jakarta Selatan" and `hasMenu = true`

#### Scenario: A failed read keeps the route identity without a menu, and a refresh retries
- **GIVEN** a thread opened without a connection: the partner read returns `Unavailable` and the first page fails
- **WHEN** the user pulls to refresh and the partner read returns `Loaded`
- **THEN** `chrome.header` carries the route fields with `hasMenu = false` before the refresh AND the loaded partner with `hasMenu = true` after it

#### Scenario: A thread opened offline gets its city when the connection returns
- **GIVEN** a thread opened without a connection: the partner read returns `Unavailable` and the first page fails
- **WHEN** the automatic reload of the first page succeeds and the partner read now returns city "Jakarta Selatan"
- **THEN** `chrome.header` carries city "Jakarta Selatan" and `hasMenu = true` without any user action AND a later reload of the first page reads the partner no more

#### Scenario: A read in flight is awaited, not repeated
- **GIVEN** a partner read still in flight when the first page loads
- **WHEN** it returns `Loaded`
- **THEN** the partner was read once; AND **GIVEN** it returns `Unavailable` instead **THEN** the partner is read exactly once more

#### Scenario: A masked partner found by the second read shows no city
- **GIVEN** a first partner read that returned `Unavailable`
- **WHEN** the read after the first page loads returns the `akun_dihapus` placeholder with a city
- **THEN** `chrome.header` has `city = null` and `hasMenu = false`

#### Scenario: A failed refresh keeps the loaded partner
- **GIVEN** a partner read that returns `Loaded` with city "Bandung", then `Unavailable`
- **WHEN** the thread opens, then the user pulls to refresh
- **THEN** `chrome.header` still carries city "Bandung" and `hasMenu = true` after the refresh

#### Scenario: An older read cannot overwrite a newer one
- **GIVEN** a partner read on create that is still in flight, and a pull-to-refresh whose read returns city "Bandung" first
- **WHEN** the first read then returns city "Jakarta Selatan"
- **THEN** `chrome.header` keeps city "Bandung" AND the partner has been read twice, not a third time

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

#### Scenario: Both header lines are whole at the largest text size
- **WHEN** the top bar renders a header with a city at font scale 1.0 and 2.0
- **THEN** the bar is 48 dp high both times AND the name and the city lie inside it, one line each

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

### Requirement: Own messages that the partner has read show a double tick

`ChatThreadViewModel` SHALL hold the partner read-through as an `Instant?`:
- every first-page history load that yields `ChatThreadOutcome.Loaded` (the initial load, a resubscribe resync, a pull-to-refresh) SHALL set it from the response. An absent `partner_read_through` clears it to null, for example after a switch was turned off, unless a read-receipt event was applied after that load's request started; then the held value stays. A present value raises it to the later of the held value and the response. The server value never moves backwards, so a response that was in flight while a live event arrived cannot take back a newer tick;
- a block from the thread menu that the server confirms (`BlockOutcome.Blocked`) SHALL clear it to null at once. The server shares no read state across a block, so every first-page load that starts after the block agrees. A first-page load that was already in flight when the block landed SHALL be treated as having no value;
- an older-page load SHALL NOT change it.

A pure function SHALL fold the value into the rows: `ChatMessageRow.isRead` is true only for a row that meets all of these:
- it is the viewer's own;
- it is confirmed by the server, so not an optimistic row that still has its client id and not a failed send;
- its `createdAt <= partnerReadThrough`.

A redacted own message follows the same rule: the value is only a time bound.

The pinned `combine(_historyOutcome, initialLoad, _rows)` shape of § "ChatThreadScreen renders the 1:1 thread" SHALL stay as it is.

The time below a message group (§ "Messages of one person form a group with one time") SHALL be followed by `painterResource(Res.drawable.ic_done_all)`, at the time label's size and color, when the group's messages have `isRead`. A group never mixes read and unread messages, so the tick stands below the last message that was read. Its content description SHALL be `stringResource(Res.string.chat_message_read)` ("Dibaca"). No other group SHALL draw a receipt icon, and there SHALL be no single "sent" tick: an unread message and a message nobody may see receipts for look the same. The conversation list SHALL show no receipt.

#### Scenario: Own messages up to the read-through show the tick

- **GIVEN** a thread whose first page returns own messages M1 (T1) and M2 (T3) and a partner message P (T2), with `partner_read_through = T1`
- **WHEN** the thread renders
- **THEN** the time below M1 has the `done_all` icon with content description "Dibaca" AND the times below M2 and P have no receipt icon

#### Scenario: No field means no ticks

- **GIVEN** a first page without `partner_read_through`
- **WHEN** the thread renders
- **THEN** no row shows a receipt icon

#### Scenario: A resync without the field clears the ticks

- **GIVEN** a rendered thread with ticked own messages
- **WHEN** a pull-to-refresh returns a first page without `partner_read_through`
- **THEN** no row shows a receipt icon

#### Scenario: A refresh does not take back a newer live tick

- **GIVEN** a held read-through of T3, set by a live event while a pull-to-refresh was in flight
- **WHEN** that refresh returns `partner_read_through = T1` (T1 < T3)
- **THEN** the held value stays T3

#### Scenario: A refresh without the field does not clear a tick that arrived during it

- **GIVEN** a thread with no held read-through, a pull-to-refresh in flight, and then a live event that sets T1
- **WHEN** that refresh returns a first page without `partner_read_through`
- **THEN** the held value stays T1

#### Scenario: A block from the thread menu clears the ticks at once

- **GIVEN** a thread with ticked own messages
- **WHEN** the viewer blocks the partner from the thread menu and the block succeeds
- **THEN** no row shows a receipt icon, before any further history load

#### Scenario: A load in flight during the block does not bring the ticks back

- **GIVEN** a thread with ticked own messages and a pull-to-refresh in flight whose response carries `partner_read_through`
- **WHEN** the viewer blocks the partner from the thread menu, the block succeeds, and then that refresh returns
- **THEN** no row shows a receipt icon

#### Scenario: An older page keeps the value

- **GIVEN** a thread whose first page set `partner_read_through = T1`
- **WHEN** an older page loads (its response carrying any value or none)
- **THEN** the value is still T1 AND own messages from the older page with `createdAt <= T1` show the tick

#### Scenario: A pending or failed own message never shows the tick

- **GIVEN** `partner_read_through` later than every message, an optimistic own row still carrying its client id, and a failed send
- **WHEN** the thread renders
- **THEN** neither of those rows shows a receipt icon

#### Scenario: The fold is pure and tested

- **WHEN** the row-fold function is called with a row list and a read-through value (including null)
- **THEN** it returns rows whose `isRead` follows the rule above without any Compose or ViewModel dependency

#### Scenario: Two own messages in a row, only the first one read

- **GIVEN** own messages M1 and M2 sent one minute apart, with a read-through between them
- **WHEN** the thread renders
- **THEN** M1 has its own time with the receipt icon below it AND M2 has its own time without one

### Requirement: Read-receipt events move the ticks while the thread is open

`ChatThreadViewModel` SHALL apply a `ReadReceiptInbound` from its realtime flow only when the viewer id is known AND the event's `readerId` is not the viewer. It SHALL then set the read-through to the later of the held value and `readThrough`, so the value never moves backwards from an event. It SHALL ignore:
- the viewer's own event, whose value refers to the partner's messages;
- every event that arrives before the viewer id resolves.

A receipt event SHALL NOT trigger `markRead`, a history load, or any request.

#### Scenario: A partner read event ticks a message live

- **GIVEN** an open thread with own message M (T1) showing no tick
- **WHEN** a `ReadReceiptInbound(readerId = partner, readThrough = T1)` arrives
- **THEN** M shows the `done_all` icon without any network request

#### Scenario: The viewer's own event is ignored

- **GIVEN** an open thread with own message M (T1) showing no tick
- **WHEN** a `ReadReceiptInbound(readerId = viewer, readThrough = T1)` arrives
- **THEN** M still shows no tick

#### Scenario: An event before the viewer id resolves is ignored

- **GIVEN** a thread whose viewer id has not resolved yet
- **WHEN** a `ReadReceiptInbound` arrives
- **THEN** the held read-through does not change

#### Scenario: An older event does not untick

- **GIVEN** the held read-through is T3
- **WHEN** a partner event with `readThrough = T1` (T1 < T3) arrives
- **THEN** the held value stays T3

### Requirement: A failed token or join ends the realtime subscription

`SupabaseChatRealtimeSubscriber` SHALL end its flow with an exception in each of these cases, so that the ViewModel's reconnect loop starts over (§ "Reconnect resyncs via REST and realtime failure degrades to REST-only"):
- the realtime token cannot be fetched, on the first join or on a rejoin, whatever the token provider throws (a timeout of its own included);
- the server refuses a join, on the first join or on a rejoin;
- the socket is connected and a join, its token request included, is not completed within 30 seconds;
- the socket drops before the first join, or a rejoin, is completed; the flow then ends when the SDK asks for the next token;
- the server closes the channel or reports an error on it, for example when the token expires;
- a `chat_message` event cannot be decoded.

The exception SHALL NOT be a `CancellationException`, because the ViewModel takes that for its own cancellation, and SHALL have a fixed text and no cause, so that nothing from the token provider or the server travels with it.

When it ends the flow this way, the subscriber SHALL log exactly one line, to the app's diagnostic sink, that names the reason with a fixed word: `token`, `refused`, `no_answer`, `dropped_before_join`, `closed` or `unreadable`. A token that is not there within the 30 seconds counts as `token`. The line SHALL carry no value from the server or the token provider. With the SDK's log off, it is the only record of the cause.

No exception from the token provider SHALL reach a coroutine scope of the SDK. It has no handler there, and an unhandled exception ends the app on Android and on iOS. After a failed token fetch no join SHALL be sent.

A socket that drops after the join, or that cannot be opened, is not such a case. The SDK SHALL keep trying to open it, without a request to our server until it is open. While the socket is down the flow SHALL stay active. When a subscription begins and the socket cannot be opened, the subscriber SHALL log one line with a fixed text.

A thread that was opened without a network SHALL send one join when the socket opens, not one from the subscriber and one from the SDK: a second join for the same topic makes the server close the first one.

#### Scenario: A failed token on a rejoin ends the flow, not the app
- **GIVEN** a joined channel whose socket drops
- **WHEN** the SDK has reconnected and the token provider throws
- **THEN** the flow ends with an exception, no join was sent, and no exception is left unhandled in the SDK's scope

#### Scenario: A token request that times out ends the flow
- **GIVEN** a joined channel whose socket drops
- **WHEN** the SDK has reconnected and the token provider throws a `TimeoutCancellationException`
- **THEN** the flow ends with an exception that is not a `CancellationException`; and so does a flow whose first token request times out

#### Scenario: A failed token on the first join ends the flow
- **WHEN** a subscription begins and the token provider throws
- **THEN** the flow ends with an exception and no join was sent

#### Scenario: The failure carries nothing from the token provider
- **WHEN** the token provider throws an exception with a text of its own
- **THEN** that text appears nowhere in the exception that ends the flow, its causes included

#### Scenario: The log names the reason
- **WHEN** the flow ends because of a failed token, a refused join, a join without an answer, a drop before the join was done, a closed channel, or a message that cannot be decoded
- **THEN** one line was logged, with the reason `token`, `refused`, `no_answer`, `dropped_before_join`, `closed` or `unreadable` in that order of cases, and nothing else

#### Scenario: A refused first join ends the flow and the next subscription is live
- **GIVEN** a server that refuses the first join
- **WHEN** the subscription begins
- **THEN** the flow ends within 2 seconds with an exception, after exactly one join, and its socket is closed; and a new subscription whose join is accepted delivers the next broadcast message

#### Scenario: A refused rejoin ends the flow
- **GIVEN** a joined channel whose socket drops, and a server that now refuses joins
- **WHEN** the SDK has reconnected and sent the join
- **THEN** the flow ends with an exception

#### Scenario: A join without an answer ends the flow
- **GIVEN** a server that does not answer the join
- **WHEN** a subscription begins
- **THEN** the flow is still active after 20 seconds and has ended with an exception after 40 seconds

#### Scenario: A token that never comes ends the flow
- **GIVEN** a token provider that never answers
- **WHEN** a subscription begins
- **THEN** the flow has ended with an exception after 40 seconds, with the reason `token`, and no join was sent

#### Scenario: A drop before the first join ends the flow
- **GIVEN** a subscription whose first token request is still running, or whose first join is not answered yet
- **WHEN** the socket drops and the SDK has opened a new one
- **THEN** the flow ends with an exception, so that the caller loads the first page again, and no join was sent on the new socket

#### Scenario: A drop before a rejoin is answered ends the flow
- **GIVEN** a joined channel whose socket dropped, and a rejoin that is not answered yet
- **WHEN** the socket drops again and the SDK has opened a new one
- **THEN** the flow ends with an exception, and no join was sent on the new socket

#### Scenario: A slow token is waited for
- **GIVEN** a token provider that takes 20 seconds
- **WHEN** a subscription begins
- **THEN** the flow stays active and the join is sent with that token

#### Scenario: A channel closed at token expiry ends the flow
- **GIVEN** a joined channel
- **WHEN** the server sends its error message for an expired token and closes the channel
- **THEN** the flow ends with an exception within 5 seconds

#### Scenario: A channel closed without a message ends the flow
- **GIVEN** a joined channel
- **WHEN** the server closes the channel and sends nothing else
- **THEN** the flow ends with an exception within 5 seconds

#### Scenario: A channel error ends the flow
- **GIVEN** a joined channel
- **WHEN** the server reports an error on the channel (`phx_error`) and the socket stays open
- **THEN** the flow ends with an exception within 5 seconds

#### Scenario: An unreadable message ends the flow without quoting it
- **GIVEN** a joined channel
- **WHEN** a `chat_message` event arrives that cannot be decoded
- **THEN** the flow ends with an exception, and no part of the event appears in it, its causes included

#### Scenario: A dropped socket stays on one subscription
- **GIVEN** a joined channel whose socket drops
- **WHEN** the SDK reconnects, the token provider returns a new token and the server accepts the join
- **THEN** the same flow emits one `ChatRealtimeRejoined` and then the next broadcast message, and the rejoin used the new token

#### Scenario: A thread opened offline joins once and reloads
- **GIVEN** a subscription that begins while the socket cannot be opened
- **WHEN** the socket opens after a minute
- **THEN** no token was requested before that, exactly one join is sent, the flow emits one `ChatRealtimeRejoined`, and the next broadcast message is delivered; one line with a fixed text was logged; and the ViewModel then loads the first page that had failed

#### Scenario: Cancelling the collector stops the SDK
- **GIVEN** a joined channel
- **WHEN** the collection is cancelled
- **THEN** the socket is closed and is not opened again; a cancellation while a token request is running does the same and is not reported as a failure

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

### Requirement: Messages of one person form a group with one time

Messages that follow each other and come from the same person SHALL form a group (mockup frame 5). Only the last message of a group SHALL have the time label below its bubble, on the sender's side, and only its bubble SHALL have the small tail corner. Every other message SHALL show no time.

A pure function SHALL decide whether a message is the last of its group from the message and the next newer one. It is the last when at least one of these holds:
- there is no newer message;
- the newer message is from the other person;
- the newer message starts a local calendar day;
- the newer message has another read state;
- the newer message was sent more than 15 minutes later.

A redacted message SHALL count like any other. A bubble SHALL be at most 76% of the list's width.

The side and the color of a bubble alone SHALL NOT say who wrote it. For a screen reader the text, the placeholder and the shared-post card of an own message SHALL carry the state "Pesan kamu" (`chat_message_own`), and the partner's messages carry none. On a partner's message that is not redacted, a screen reader SHALL hear both the long press and the single action named "Laporkan" (`profile_report_action`), and both SHALL open the report menu; a finger's tap SHALL do nothing.

#### Scenario: Two messages in a row share one time
- **GIVEN** partner messages at 09.10 and 09.12, then an own message at 09.13
- **WHEN** the thread renders
- **THEN** exactly two time labels are shown: "09.12" and "09.13"

#### Scenario: A screen reader hears which messages are the reader's own
- **GIVEN** a partner message "SATU" and an own message "TIGA"
- **WHEN** the thread renders
- **THEN** "TIGA" has the state "Pesan kamu" AND "SATU" has no state AND its long press is named "Laporkan"
- **WHEN** a screen reader performs the single action on "SATU"
- **THEN** the menu with "Laporkan" opens

#### Scenario: Every cause ends a group
- **WHEN** the function is called with no newer message, with a newer message of the other person, of a new day, of another read state, and 16 minutes later
- **THEN** it returns true each time AND it returns false for a newer message of the same person, day and read state 15 minutes later

#### Scenario: A long message leaves room on the other side
- **GIVEN** a thread on a 411 dp wide screen
- **WHEN** a message of several lines renders
- **THEN** its bubble is at most 76% of the list's content width

### Requirement: The newest message stays visible above the input

The message list SHALL keep its lower edge in place when its height changes. When the keyboard, a banner or the shared-post preview takes space from it, the message that stood directly above the input SHALL still stand there, and the messages above it move up. When the space comes back, the same message SHALL stay above the input.

A thread SHALL open at its newest message. A thread that does not fill the screen SHALL start at the top, below the header, and SHALL NOT move while it still fits. Loading an older page SHALL NOT move the messages on screen, and a new newest message SHALL be scrolled into view, also for a reader further up.

#### Scenario: The keyboard does not cover the newest message
- **GIVEN** a thread longer than the screen, opened at its newest message
- **WHEN** the height of the list shrinks by 300 dp
- **THEN** the newest message is fully visible directly above the input

#### Scenario: A reader further up keeps the same lower edge
- **GIVEN** a reader who has scrolled up in a long thread
- **WHEN** the height of the list shrinks and grows back
- **THEN** the message at the lower edge is the same as before, at the same distance from the edge

#### Scenario: A short thread starts at the top
- **GIVEN** a thread with two messages
- **WHEN** it renders
- **THEN** the older message is directly below the header AND the newer one below it

#### Scenario: A short thread stands still when the keyboard opens
- **GIVEN** a thread with two messages
- **WHEN** the height of the list shrinks by 300 dp and grows back
- **THEN** both messages stand at the same place in every frame

### Requirement: The thread input is one pill with the send button inside

The input bar SHALL be one pill on `surfaceContainerHigh`, at least 48 dp high, with the text field and the send button inside it, and a line above the bar (mockup frame 5). The send button SHALL be `primary` while a message can be sent and `onSurfaceVariant` otherwise, with a touch target of at least 48 dp and `contentDescription = stringResource(Res.string.chat_send)`. The field SHALL grow with its text up to five lines and scroll inside itself after that, with the button at the lower end.

#### Scenario: The button is inside the pill
- **WHEN** the thread renders with an empty input and with text
- **THEN** the send button lies inside the bounds of the input's pill both times AND is at least 48 dp wide and high AND is enabled only with text

#### Scenario: A long draft does not push the thread away
- **WHEN** the draft has ten lines
- **THEN** the field is five lines high AND the send button is fully visible

### Requirement: Leaving the thread removes only the thread

The thread's back arrow SHALL remove the thread's own entry from the back stack and nothing below it, however often it is pressed. The arrow stays pressable while the thread slides away, and an empty back stack closes the app.

#### Scenario: Quick presses on the back arrow
- **WHEN** the back arrow of a thread is pressed four times before the thread has left the screen
- **THEN** the screen the thread was opened from is shown
- **AND** its entry is still on the back stack

### Requirement: Empty chat lists show an icon and the next step

The empty states of the conversation list, a search without a match, "Pesan baru" and the conversation picker SHALL use the shared list state (`mobile-design-system` § "List states share one centered look") with an icon. The empty conversation list SHALL also have a button labelled `stringResource(Res.string.chat_new_message)` that does the same as the new-message button. The other three SHALL have no button.

#### Scenario: The empty list offers a new message
- **WHEN** the caller has no conversation
- **THEN** `chat_list_empty` is shown with a button "Pesan baru" below it AND tapping the button invokes the hoisted `onNewMessage`

### Requirement: Pesan shows the list and the conversation side by side on a wide tablet

In a tablet window (`mobile-app-scaffold` § "A tablet window shows pages in one column") of at least 840 dp, the Pesan section SHALL use the whole space beside the side bar: the conversation list in a column of 400 dp, a 1 dp line, and the open conversation in the rest. In a narrower window the list and the thread SHALL be pages of their own, as on a phone.

- **Open.** A tap on a row SHALL open the conversation in the right column and keep the list in place. With a conversation open, a tap on another row SHALL replace it: the root back stack never holds two threads one above the other through the list. A tap on the row of the open conversation SHALL change nothing.
- **Marked row.** The row of the open conversation SHALL have a tinted background and be marked as selected for a screen reader.
- **Reading order.** A screen reader SHALL read each column as one group, the list first.
- **Nothing open.** The right column SHALL show a short text (`chat_pane_empty`) with an icon, centered.
- **Close.** The thread SHALL show no back button there. System back SHALL close the conversation, and a second one follows the section rule (Beranda).
- **New message.** A person picked in "Pesan baru" SHALL open in the right column, in place of the conversation that was open.
- **Push notification.** A tap on the push notification of a message SHALL do the same: another conversation replaces the open one, and the same one stays as it is.
- **Fresh list.** The list SHALL be read again, silently, when the open conversation changes or closes, when it was marked as read, and when a message was sent in it, because there is no return to the list that would do it. The Pesan count SHALL be read again with it while a conversation is open. The row of the open conversation SHALL have no unread badge.

A thread that was opened from another place (a post, a profile, a notification while another section is selected) SHALL stand in the one column, with its back button. Another page over the thread (a post, a profile) SHALL stand in the one column too, and closing it SHALL bring back both columns.

#### Scenario: A row opens beside the list

- **GIVEN** Pesan in a window of 1280 x 800 dp with two conversations
- **THEN** the list is 400 dp wide and the right column shows the text of `chat_pane_empty`
- **WHEN** the first row is tapped
- **THEN** the thread is shown at the right without a back button AND the list is still shown AND its first row is marked as selected

#### Scenario: A screen reader reads the columns one after the other

- **GIVEN** a conversation open beside the list
- **THEN** a screen reader reads the side bar, then the whole list, then the whole conversation

#### Scenario: Another row replaces the conversation

- **GIVEN** the first conversation open beside the list
- **WHEN** the second row is tapped
- **THEN** the root back stack is `HomeRoute` and the second `ChatThreadRoute` AND the thread of the second conversation is shown

#### Scenario: Back closes the conversation first

- **GIVEN** a conversation open beside the list on Android
- **WHEN** the user goes back **THEN** the list stays and the right column shows the text of `chat_pane_empty`; AND **WHEN** the user goes back again **THEN** Beranda is selected

#### Scenario: The list follows the open conversation

- **GIVEN** a conversation open beside the list
- **WHEN** the user sends a message
- **THEN** the list is read again without a loading state AND the row shows that message

#### Scenario: A person from "Pesan baru" replaces the conversation

- **GIVEN** a conversation open beside the list
- **WHEN** "Pesan baru" is opened from the side bar and a person is picked
- **THEN** the root back stack is `HomeRoute` and the thread of that person AND both columns are shown

#### Scenario: A push notification of a message

- **GIVEN** a conversation open beside the list
- **WHEN** the push notification of another conversation is tapped
- **THEN** the root back stack is `HomeRoute` and the other `ChatThreadRoute` AND both columns are shown

#### Scenario: A turned tablet keeps the conversation

- **GIVEN** a conversation open beside the list, with a typed text that is not sent
- **WHEN** the window becomes 800 dp wide and then 1280 dp wide again
- **THEN** the thread alone is shown, then both columns, each time with the typed text

#### Scenario: A narrower tablet shows one column

- **GIVEN** Pesan in a window of 800 x 1280 dp
- **WHEN** a row is tapped
- **THEN** the thread is shown in the one column with its back button

#### Scenario: A profile over the thread

- **GIVEN** a conversation open beside the list
- **WHEN** "Lihat profil" is chosen and the profile is closed again
- **THEN** the profile stood alone in the one column AND the list and the same conversation are shown side by side again

### Requirement: A message on its way is sent although the thread closes

Beside the list one tap opens another conversation, so a thread can close right after a send. The send request SHALL run to its end then (`docs/11` § 2.2); the closed thread shows no result.

#### Scenario: Another row is tapped right after a send

- **GIVEN** a message whose send request is still running
- **WHEN** the thread closes
- **THEN** the request ends normally and the message is sent

