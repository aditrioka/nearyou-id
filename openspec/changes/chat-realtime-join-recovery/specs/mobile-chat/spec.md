## MODIFIED Requirements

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

## ADDED Requirements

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
