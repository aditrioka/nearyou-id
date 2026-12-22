## MODIFIED Requirements

### Requirement: ChatRealtimeClient domain interface

The system SHALL define a `ChatRealtimeClient` interface in `:core:domain` exposing a `publish` operation. The interface SHALL NOT depend on any vendor SDK; per `CLAUDE.md` § Critical invariants, vendor SDK imports are forbidden outside `:infra:*`.

The interface SHALL declare:

```kotlin
interface ChatRealtimeClient {
    suspend fun publish(
        conversationId: UUID,
        message: ChatMessageBroadcast,
    ): PublishResult

    suspend fun publishReadReceipt(
        conversationId: UUID,
        receipt: ReadReceiptBroadcast,
    ): PublishResult
}

data class ChatMessageBroadcast(
    val id: UUID,
    val conversationId: UUID,
    val senderId: UUID,
    val content: String?,
    val embeddedPostId: UUID?,
    val embeddedPostSnapshot: JsonElement?,
    val embeddedPostEditId: UUID?,
    val createdAt: Instant,
    val redactedAt: Instant?,
)

data class ReadReceiptBroadcast(
    val conversationId: UUID,
    val readerId: UUID,
    val readThrough: Instant,
)

sealed class PublishResult {
    object Success : PublishResult()
    data class Failure(val reason: String) : PublishResult()
}
```

`publish` carries a new message (`chat_message` event) and `publishReadReceipt` carries how far the reader has read the other participant's messages (`read_receipt` event, § "Read-receipt event on the conversation channel"). The future `KtorWebSocketChatClient` (post-swap, Month 15+) SHALL implement the same interface so the swap is mechanical.

#### Scenario: Interface lives in :core:domain
- **WHEN** the project is built
- **THEN** `ChatRealtimeClient`, `ChatMessageBroadcast`, `ReadReceiptBroadcast`, and `PublishResult` are declared in the `:core:domain` Gradle module AND no Supabase SDK class is imported by that module

#### Scenario: Vendor SDK isolation enforced
- **WHEN** a static scan runs over `:core:domain` source for any `io.supabase.*` or `io.github.jan-tennert.supabase.*` import
- **THEN** zero matches are found



### Requirement: Privileged publish path — caller-allowlist non-goal

The `ChatRealtimeClient` DI binding equipped with the Supabase service role key is RLS-bypassing by design (per `design.md` § D7). It SHALL have exactly two permitted callers:
- the chat send route handler at `POST /api/v1/chat/{conversation_id}/messages` may invoke `chatRealtimeClient.publish(...)`;
- the mark-read route handler at `PATCH /api/v1/chat/{conversation_id}/read` may invoke `chatRealtimeClient.publishReadReceipt(...)`.

Each runs the chat-foundation auth and active-participant check before it publishes. The send route also runs its bidirectional-block check. The mark-read route runs its own bidirectional-block check before it publishes (`chat-conversations` § "Mark-conversation-read endpoint"). Any future code path that injects `ChatRealtimeClient` MUST replicate the chat-foundation auth, active-participant and bidirectional-block checks before it publishes, OR a separate chat-only client SHALL be bound for that caller.

This is a paper-trail non-goal, not enforced by code. Reviewers of future PRs that inject `ChatRealtimeClient` outside these two routes are expected to flag the missing checks. It is written down here so the expectation is explicit.

#### Scenario: Only the send and mark-read routes invoke publish

- **WHEN** searching the `:backend:ktor` source for callers of `ChatRealtimeClient.publish` and `ChatRealtimeClient.publishReadReceipt` (or their DI-bound `SupabaseBroadcastChatClient` methods)
- **THEN** the only caller of `publish` is the chat send route handler AND the only caller of `publishReadReceipt` is the mark-read route handler

#### Scenario: Future caller without participant check fails review

- **GIVEN** a hypothetical future PR that adds a new route invoking `chatRealtimeClient.publish(...)` or `publishReadReceipt(...)` directly (e.g., an admin "broadcast announcement" feature) without first running the chat-foundation auth + active-participant + bidirectional-block check
- **WHEN** that PR is reviewed
- **THEN** the reviewer rejects (or asks for changes on) the PR citing this requirement; the future author either (a) adds the chat-foundation checks before invoking publish, or (b) introduces a separately-bound chat-only client distinct from the general-purpose `ChatRealtimeClient` binding

## ADDED Requirements

### Requirement: Read-receipt event on the conversation channel

`SupabaseBroadcastChatClient.publishReadReceipt(conversationId, receipt)` SHALL publish on the same channel as `publish` (§ "Channel name format": `realtime:conversation:<conversation_id>`, the V45 `participants_can_subscribe` topic). The event name SHALL be `read_receipt`. The call SHALL use the same private broadcast transport as `publish`.

§ "Payload schema" governs the `chat_message` event only. The `read_receipt` payload SHALL be a JSON object with exactly three keys:

```
{
  "conversation_id": "<conversation uuid>",
  "reader_id": "<uuid of the participant who read>",
  "read_through": "<ISO-8601 UTC, the created_at of the newest message of the other participant that the reader has read>"
}
```

`read_through` is formatted like a message row's `created_at`. The payload SHALL NOT carry `last_read_at`, `receipt_read_at` or any message content.

`publishReadReceipt` SHALL follow the retry policy of § "4 total attempts (1 initial + 3 retries) with exponential backoff inside SupabaseBroadcastChatClient" and return `PublishResult` like `publish`.

The mark-read handler SHALL call it after the commit, at most once per request, and SHALL treat the result as final. A `CancellationException` (the request coroutine was cancelled, typically because the client disconnected after the commit) SHALL be rethrown without the WARN line, as the send route does (§ "Broadcast failure does NOT roll back persisted INSERT", scenario "Coroutine cancellation behavior — client disconnect mid-publish"); the moved cursors stay committed. On a `Failure` return, or any other exception caught after the commit, it SHALL log one WARN line with exactly these fields:
- `event = "chat_read_receipt_publish_failed"`;
- `conversation_id`;
- `error_class` (the fully-qualified class name of a thrown exception, or the `Failure` reason).

The response stays `204`. The call SHALL be wrapped in `withSpan("chat.realtime.publish", …)`, the same span name as the message publish, so the `observability-otel-foundation` rules for Realtime publish spans cover it. The span SHALL carry `supabase.realtime.channel` (the same value the message publish sets), `conversation_id` and `realtime.event = "read_receipt"`. On failure it SHALL end with status ERROR and record a span event whose `event` attribute is `chat_read_receipt_publish_failed`, with `error.type`, as the message publish does. It SHALL carry no user id, message content or cursor value.

No outbox is added. A lost event is repaired by the next message-list load, which carries `partner_read_through`.

#### Scenario: Read-receipt event goes to the conversation channel

- **GIVEN** `conversationId = 11111111-2222-3333-4444-555555555555`
- **WHEN** `publishReadReceipt` is invoked
- **THEN** the broadcast request names topic `conversation:11111111-2222-3333-4444-555555555555`, event `read_receipt`, and `private = true`

#### Scenario: Read-receipt payload has exactly three keys

- **GIVEN** a `ReadReceiptBroadcast(conversationId = X, readerId = A, readThrough = T)`
- **WHEN** `publishReadReceipt` serializes the payload
- **THEN** the JSON object has exactly the keys `conversation_id`, `reader_id`, `read_through` with values X, A and T formatted as ISO-8601 UTC AND has no `last_read_at`, `receipt_read_at` or `content` key

#### Scenario: Read-receipt publish retries like a message publish

- **GIVEN** the transport fails with HTTP 503 three times and then succeeds
- **WHEN** `publishReadReceipt` is invoked
- **THEN** it makes 4 attempts and returns `PublishResult.Success`

#### Scenario: A failed read-receipt publish logs WARN and keeps the 204

- **GIVEN** the test double's `publishReadReceipt` returns `PublishResult.Failure("simulated outage")`
- **WHEN** a mark-read moves the value the other participant sees
- **THEN** the response is `204` AND one WARN line carries `event = "chat_read_receipt_publish_failed"`, the `conversation_id` and `error_class` AND the line carries no message content and no cursor value

#### Scenario: The read-receipt publish span follows the Realtime publish rules

- **GIVEN** a span recorder and a test double whose `publishReadReceipt` returns `PublishResult.Failure("simulated outage")`
- **WHEN** a mark-read moves the value the other participant sees
- **THEN** one span named `chat.realtime.publish` carries `supabase.realtime.channel`, `conversation_id` and `realtime.event = "read_receipt"`, ends with status ERROR and has a span event whose `event` attribute is `chat_read_receipt_publish_failed` AND carries no `reader_id`, user id or cursor value

#### Scenario: Cancellation during the read-receipt publish is rethrown without a WARN

- **GIVEN** B's mark-read transaction has committed and moved B's `receipt_read_at`, `publishReadReceipt` is in flight, and the request coroutine is cancelled (the client disconnected)
- **WHEN** the cancellation reaches the in-flight publish
- **THEN** the publish is cancelled and no in-flight Supabase call outlives the request AND B's moved cursors stay committed AND no `chat_read_receipt_publish_failed` WARN line is logged
