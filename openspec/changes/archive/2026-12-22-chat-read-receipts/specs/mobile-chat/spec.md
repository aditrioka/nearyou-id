## MODIFIED Requirements

### Requirement: ChatRealtimeSubscriber is a vendor-SDK-free seam

The KMP module `:infra:supabase-realtime` commonMain SHALL declare a vendor-SDK-free `ChatRealtimeSubscriber` interface exposing `fun subscribe(conversationId: Uuid): Flow<ChatRealtimeEvent>`, a sealed `ChatRealtimeEvent` interface with exactly three implementations, a `ChatMessageInbound` data class (`id`, `conversationId`, `senderId`, `content: String?`, `embeddedPostId: Uuid?`, `embeddedPostSnapshot: EmbeddedPostSnapshot?`, `embeddedPostEditId: Uuid?`, `createdAt: Instant`, `redactedAt: Instant?`) for the `chat_message` broadcast event and a `ReadReceiptInbound` data class (`conversationId`, `readerId`, `readThrough: Instant`) for the `read_receipt` broadcast event (`chat-realtime-broadcast` § "Read-receipt event on the conversation channel"), a `ChatRealtimeRejoined` object that the implementation emits each time the channel is subscribed again after the first join, and a `RealtimeTokenProvider` fun-interface (`suspend fun fetchToken(): String`). The `EmbeddedPostSnapshot` model and the three `embedded_*` fields SHALL be plain, vendor-SDK-free data (a typed Kotlin data class decoded from the snapshot JSON, or a `kotlinx.serialization.json.JsonElement` — never a Supabase/vendor type) so the chat thread can render the embedded-post context card. The interface source file SHALL NOT import any Supabase / vendor SDK symbol — the supabase-kt import is confined to the `SupabaseChatRealtimeSubscriber` implementation in the same module (CLAUDE.md critical invariant — vendor SDK imports only in `:infra:*`). The `redaction_reason` payload key SHALL still NOT appear on `ChatMessageInbound` (parsed-and-dropped at the infra boundary). The implementation SHALL listen for both events on the ONE channel it joins (no second subscription) and emit them in arrival order on the one flow. The per-event decode and the merge SHALL be a pure function over the two raw payload flows, with no vendor type, so it is unit-testable without a channel. So SHALL the rejoin detection, a pure function over a flow of joined/not-joined states. A `read_receipt` payload that does not parse SHALL be dropped and logged without its values, and SHALL NOT end the flow or stop `chat_message` events.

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
- **THEN** it emits `ChatRealtimeRejoined` exactly twice, and a flow that only ever reaches its first join emits nothing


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

### Requirement: Reconnect resyncs via REST and realtime failure degrades to REST-only

On every (re)subscribe the ViewModel SHALL trigger a REST first-page resync and merge by id (the no-outbox recovery path per `chat-realtime-broadcast`). A reconnect after a transport drop SHALL re-fetch a fresh HS256 token before rejoining. The SDK reconnects and rejoins on its own after a drop, so the subscription does not fail; events broadcast while the socket was down are lost (Android cuts a background app's network, for one). Every rejoin after the first join SHALL therefore also trigger a REST first-page resync, merged by id, without resubscribing; it is a first-page load like any other, so its `Loaded` outcome is a mark-read trigger (§ "An open thread marks the conversation read"). While reconnecting keeps failing, the pause before the next resync and subscribe SHALL start at 3 seconds, double after every turn and stop growing at 60 seconds, so that an open thread does not use up the server's per-IP limit on token refreshes. Any realtime event that arrives and can be read (a message, a read receipt per `chat-read-receipts`, or a rejoin) proves that the connection works and SHALL set the next pause back to 3 seconds. A realtime/token failure SHALL NOT break the screen: the thread SHALL remain usable in REST-only mode (send via REST + pull-to-refresh), the failure SHALL be logged without content or token, and no realtime-specific error chrome SHALL be shown. The subscription SHALL be torn down (channel unsubscribed) when the route is popped / the ViewModel is cleared.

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

## ADDED Requirements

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

A row with `isRead` SHALL draw `painterResource(Res.drawable.ic_done_all)` right after its time label, at the time label's size and color. Its content description SHALL be `stringResource(Res.string.chat_message_read)` ("Dibaca"). No other row SHALL draw a receipt icon, and there SHALL be no single "sent" tick: an unread message and a message nobody may see receipts for look the same. The conversation list SHALL show no receipt.

#### Scenario: Own messages up to the read-through show the tick

- **GIVEN** a thread whose first page returns own messages M1 (T1) and M2 (T3) and a partner message P (T2), with `partner_read_through = T1`
- **WHEN** the thread renders
- **THEN** M1 shows the `done_all` icon with content description "Dibaca" AND M2 and P show no receipt icon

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
