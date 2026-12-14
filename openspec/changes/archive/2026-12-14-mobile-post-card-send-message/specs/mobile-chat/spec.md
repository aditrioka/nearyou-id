# mobile-chat (delta)

## MODIFIED Requirements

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

### Requirement: Create-or-return opens or resumes a conversation

`ConversationsApiClient.createOrReturnConversation(recipientUserId)` SHALL `POST /api/v1/conversations { recipient_user_id }` and distinguish the shipped responses: `201` (new) and `200` (existing) both yield the conversation id to navigate to; `403` yields a blocked result; `400` (self) and `404` (unknown recipient) yield distinct error results. The path is exposed through the `ChatFlow` seam (`ChatFlow.createOrReturn` → `CreateConversationOutcome`). It has exactly two shipped callers, each of which maps the outcome and emits the returned conversation id for the host to push `ChatThreadRoute`:

- the other-user profile "Kirim pesan" action (`mobile-profile` § "\"Kirim pesan\" opens or resumes a 1:1 conversation from the other-user profile"), through `ProfileViewModel`;
- the post-card send action (`mobile-chat-embedded-posts` § "A post card's send action opens the author's chat with the post pending"), through the shared `TimelineChatController` each card host ViewModel instantiates.

`ChatThreadViewModel` SHALL NOT carry a create-or-return entry: it is keyed on an existing conversation id and is never a create-or-return caller.

#### Scenario: New and existing both return a conversation id
- **WHEN** create-or-return returns `201` (or `200`)
- **THEN** the result carries the conversation id AND the caller can navigate to `ChatThreadRoute(conversationId = …)`

#### Scenario: Block, self, and unknown are distinct results
- **WHEN** create-or-return returns `403` / `400` / `404`
- **THEN** the result maps to `Blocked` / `SelfConversation` / `RecipientNotFound` respectively (distinct, no generic fallthrough)

#### Scenario: The thread ViewModel carries no create-or-return entry
- **WHEN** inspecting `ChatThreadViewModel`
- **THEN** it declares no `startConversation` / `startedConversationId` / `startOutcome` member AND no `ChatFlow.createOrReturn` call (the profile ViewModel and the timeline chat controller are the only callers)

### Requirement: Chat navigation uses serializable root-stack routes with no PII

`ConversationListRoute` (parameterless `@Serializable data object`) and `ChatThreadRoute` SHALL be declared in `NavKeys.kt` and registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (the iOS-saveable back stack). `ChatThreadRoute` is a `@Serializable data class` carrying:

- `conversationId: String`;
- the partner display fields `partnerUsername` / `partnerDisplayName` (defaulted `""`);
- the display-only Premium badge flag `partnerIsPremium: Boolean` (defaulted `false`, so a back stack saved before it existed still decodes);
- an optional `pendingEmbed: PendingPostEmbed?` (defaulted `null`), set only by the post-card send path. `PendingPostEmbed` is a nested `@Serializable data class` holding the post id and the coordinate-free `EmbeddedPostSnapshot` built from the card's public display fields (author handle and display name, content, `cityName`, `createdAt`, `editedAt`) — the same class of data `PostDetailRoute` already carries. It is not a `NavKey`, so it needs no `SerializersModule` entry.

Both routes SHALL be pushed onto the ROOT back stack (overlaying the section shell), mirroring `PostDetailRoute`. `ChatThreadRoute` (including its `pendingEmbed`) SHALL NOT declare a partner or author user-UUID property or any coordinate property (PII must not enter the serialized back stack).

#### Scenario: ChatThreadRoute carries no PII
- **WHEN** inspecting `ChatThreadRoute` and `PendingPostEmbed`
- **THEN** they hold a `conversationId` (a conversation UUID, not user PII), partner display fields, and an optional post id plus coordinate-free display snapshot only; there is NO partner or author user-id, latitude, or longitude property

#### Scenario: Routes are registered for the saveable back stack
- **WHEN** inspecting the `navSavedStateConfiguration` `SerializersModule`
- **THEN** both `ConversationListRoute` and `ChatThreadRoute` are registered (so the back stack restores after process death on iOS)

#### Scenario: A route with a pending embed survives the saved-state round trip
- **GIVEN** a `ChatThreadRoute` carrying a `pendingEmbed`
- **WHEN** it is encoded and decoded through `navSavedStateConfiguration`
- **THEN** the decoded route equals the original, pending embed included
