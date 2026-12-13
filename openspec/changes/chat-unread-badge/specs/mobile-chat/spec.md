## ADDED Requirements

### Requirement: Conversation rows render an unread badge

The list DTO SHALL parse the item-level `unread_count` (`@SerialName("unread_count")`, defaulting to `0` when absent) and the projected `ConversationRow` SHALL carry it as `unreadCount`. A row with `unreadCount > 0` SHALL render, per mockup frame 2:
- an M3 `Badge` with `containerColor = primary` / `contentColor = onPrimary`, trailing, under the last-message time, showing the count (or `stringResource(Res.string.chat_unread_overflow)` "99+" when the count exceeds 99), with `contentDescription = stringResource(Res.string.chat_unread_count_a11y, count)`, or `stringResource(Res.string.chat_unread_count_overflow_a11y)` ("Lebih dari 99 pesan belum dibaca") over 99 so the spoken label matches the visible "99+";
- the last-message time in `primary` with bold weight.

A row with `unreadCount = 0` SHALL render no badge and the time in `onSurfaceVariant` (the shipped look). Every badge string SHALL come from CMP Resources. The share-to-chat picker reuses the same row composable and projection, so it shows the same badge.

#### Scenario: The DTO parses unread_count and tolerates its absence

- **WHEN** `GET /api/v1/conversations` returns one item with `"unread_count": 4` and one item without the field
- **THEN** the parsed items carry `unreadCount = 4` and `unreadCount = 0` respectively

#### Scenario: An unread row shows the count badge

- **GIVEN** a loaded list whose row has `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row shows a badge node with text "3" AND content description `chat_unread_count_a11y` formatted with 3 AND its time label is `primary` + bold

#### Scenario: A read row shows no badge

- **GIVEN** a loaded list whose row has `unreadCount = 0`
- **WHEN** the screen renders
- **THEN** the row shows no badge node AND its time label is `onSurfaceVariant`, not bold

#### Scenario: A count over 99 renders 99+

- **GIVEN** a row with `unreadCount = 100`
- **WHEN** the screen renders
- **THEN** the badge text is `chat_unread_overflow` ("99+") AND its content description is `chat_unread_count_overflow_a11y`

### Requirement: An open thread marks the conversation read

`ChatFlow` SHALL expose `markRead(conversationId)`. `ChatMessagesApiClient` SHALL issue `PATCH /api/v1/chat/{conversation_id}/read` with no body, and the repository SHALL treat `204` as success. Any other status or a transport failure SHALL be logged by status only, never body, token or UUID, and SHALL NOT surface in the UI.

`ChatThreadViewModel` SHALL call `markRead` when either of these happens:
- After every history load that yields `ChatThreadOutcome.Loaded`: the initial load, a resubscribe resync, or a pull-to-refresh.
- After every realtime inbound whose `senderId` is not the viewer, so a message that arrives while the thread is open is not left unread.

It SHALL NOT call `markRead` after a failed history load, after an older-page load, or for the viewer's own message echo once the viewer id is known. Until the viewer id resolves, an inbound counts as the partner's: a spare idempotent mark-read, never a missed one.

Calls SHALL be conflated: while one is in flight, further triggers collapse into at most one trailing call. The network leg SHALL run under `withContext(NonCancellable)` (docs/11 §2.2 must-complete writes), so leaving the thread right after the load still lands the write.

#### Scenario: Mark-read request shape

- **GIVEN** a Ktor MockEngine capturing outbound requests
- **WHEN** `ChatMessagesApiClient.markRead("<conv-id>")` runs
- **THEN** the captured request is `PATCH /api/v1/chat/<conv-id>/read` with no body, AND a `204` maps to success while a `404` / `500` / transport failure maps to a logged, non-throwing failure

#### Scenario: A successful initial load marks the thread read

- **GIVEN** a fake `ChatFlow` whose history load returns `Loaded`
- **WHEN** a `ChatThreadViewModel` is constructed for conversation X
- **THEN** `markRead(X)` is called once after the load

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

### Requirement: The conversation list clears the opened row and re-reads on return

`ConversationListViewModel` SHALL expose:
- `onThreadOpened(conversationId)`: rewrites the retained `Loaded` outcome so that row's `unreadCount` is 0. `ConversationListScreen` calls it on a row tap, before the hoisted `onOpenThread`. If a page-1 read is in flight at the tap, that read predates the thread's mark-read, so when it lands the row stays at 0.
- `onResumed()`: the screen forwards every `ON_RESUME` via `LifecycleEventEffect`. The first call is skipped, because the construction load covers it. Each later call runs a silent page-1 reload: `isRefreshing` stays false, the list stays mounted, and the result replaces the outcome. A `NetworkError` or retryable `Error` result keeps a retained `Loaded` list: a background re-read never swaps content for the error state. At most one page-1 read runs at a time (construction, pull-to-refresh or a silent re-read): a resume or a pull while one is in flight is absorbed, so results never land out of order.

The single `uiState` (`combine(_outcome, initialLoad).stateIn(...)` over the unchanged pure `conversationListUiState`) SHALL stay the only screen state. The local clear SHALL edit `_outcome` rather than add a flow.

#### Scenario: Tapping a row clears its badge immediately

- **GIVEN** a loaded list where row X has `unreadCount = 2`
- **WHEN** the user taps row X
- **THEN** `onOpenThread` fires with X AND the ViewModel's `uiState` row X has `unreadCount = 0` AND other rows keep their counts

#### Scenario: Returning to the list re-reads silently

- **GIVEN** a `ConversationListViewModel` that has loaded once and received its first `onResumed()`
- **WHEN** `onResumed()` is called again
- **THEN** the flow's `loadFirstPage` is invoked a second time AND `isRefreshing` never becomes true AND `uiState` never returns to `Loading`

#### Scenario: A failed silent re-read keeps the list

- **GIVEN** a `ConversationListViewModel` showing a loaded list that has received its first `onResumed()`
- **WHEN** `onResumed()` is called again and `loadFirstPage` returns `NetworkError`
- **THEN** `uiState` still shows the retained rows

#### Scenario: A read in flight at the tap does not restore the badge

- **GIVEN** a silent re-read is in flight, answered with the pre-tap counts
- **WHEN** the user taps row X (count 2) and then that read lands
- **THEN** row X still shows `unreadCount = 0` AND a read issued after the tap replaces it with the server's count

#### Scenario: A pull during a silent re-read is absorbed

- **GIVEN** a silent re-read in flight
- **WHEN** `reload()` is called
- **THEN** `loadFirstPage` is not invoked again AND `isRefreshing` stays false

#### Scenario: A resume during an in-flight silent re-read is absorbed

- **GIVEN** a silent re-read still in flight
- **WHEN** `onResumed()` is called again
- **THEN** `loadFirstPage` is not invoked again

#### Scenario: The first resume does not double-fetch

- **WHEN** a `ConversationListViewModel` is constructed and `onResumed()` is called once
- **THEN** `loadFirstPage` has been invoked exactly once

## MODIFIED Requirements

### Requirement: Conversation rows render partner display identity with the deleted-partner placeholder

Each conversation row SHALL render the OTHER participant's display identity (`username`, `displayName`, `isPremium` badge) sourced from the shipped list-conversations response, plus the relative `last_message_at`. It SHALL also carry the row's `unread_count` (§ "Conversation rows render an unread badge"). When the backend returns the `COALESCE` placeholder for a shadow-banned/deleted partner (`username = "akun_dihapus"`, `displayName = "Akun Dihapus"`), the row SHALL render that placeholder (via `chat_account_deleted`) rather than a blank or a crash. The projected row SHALL NOT carry the partner's user UUID (display fields only).

#### Scenario: Deleted/shadow-banned partner renders the placeholder
- **GIVEN** a conversation row whose partner fields are the backend placeholders (`displayName = "Akun Dihapus"`)
- **WHEN** the row renders
- **THEN** the rendered tree shows the `chat_account_deleted` ("*Akun Dihapus*") label AND contains no partner user-UUID node

#### Scenario: Conversation row projection carries no UUID PII
- **WHEN** inspecting the projected `ConversationListUiState.Content` rows
- **THEN** each row exposes only display fields (username / displayName / isPremium / relative-time source / unread count) AND no partner user-id UUID property exists on the projected row type
