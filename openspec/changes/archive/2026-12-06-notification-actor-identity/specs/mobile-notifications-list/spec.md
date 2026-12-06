## RENAMED Requirements

- FROM: `### Requirement: Notification row renders type-keyed generic-actor copy, with no PII, tolerating every enum value`
- TO: `### Requirement: Notification row renders type-keyed actor-named copy with a generic fallback, with no UUID, tolerating every enum value`

## MODIFIED Requirements

### Requirement: Response DTOs mirror the SHIPPED notifications wire

`NotificationsApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/notifications/NotificationRoutes.kt` (`NotificationListResponse` / `NotificationDto`) — which is **mixed-case, NOT uniformly snake_case** — and which the stale `in-app-notifications` spec prose does NOT accurately describe. The mobile DTOs MUST be generated from that shipped source. Specifically:
- `NotificationDto`: bare (camelCase, no `@SerialName`) `id` (String), `type` (String); `@SerialName` snake_case `actor_user_id` (String?, nullable), `actor_username` (String?, nullable, default null), `actor_display_name` (String?, nullable, default null), `target_type` (String?, nullable), `target_id` (String?, nullable), `body_data` (a non-null JSON object — the backend defaults absent/invalid to `{}`; the DTO field is non-nullable), `created_at` (String), `read_at` (String?, nullable).
- `NotificationListResponse`: `items: List<NotificationDto>`, `@SerialName("next_cursor") nextCursor: String? = null` where `next_cursor` is an **opaque base64url token** (NOT an ISO timestamp).
- The unread-count response DTO SHALL parse `{ "count": <Long> }` (NOT `unread_count`); the read-all response DTO SHALL parse `{ "marked_read": <Int> }` (NOT `marked`).

The shared `Json` (`ignoreUnknownKeys = true`, `explicitNulls = false`) SHALL be reused; `next_cursor` and the nullable fields MUST tolerate absence.

#### Scenario: Full notification shape parses against the shipped mixed-case wire

- **GIVEN** a MockEngine returning a 200 body whose item uses the SHIPPED wire keys (`id`, `type` bare; `actor_user_id`, `target_type`, `target_id`, `body_data`, `created_at`, `read_at` snake) plus top-level `next_cursor`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed item exposes `type`, `actorUserId`, `bodyData`, `createdAt`, and `readAt` AND `nextCursor` is present

#### Scenario: Stale-spec field names would NOT populate — regression guard

- **GIVEN** a MockEngine returning an unread-count body `{ "unread_count": 3 }` and a read-all body `{ "marked": 5 }` (the stale-spec shapes, NOT the shipped wire)
- **THEN** the parsed unread-count DTO's `count` is absent/default (the `unread_count` key does not populate it) AND the parsed read-all DTO's `marked_read` is absent/default — a fixture MUST use the shipped keys (`count`, `marked_read`) so this regression cannot slip in

#### Scenario: body_data is non-null and absent next_cursor tolerated

- **GIVEN** a MockEngine returning an item with `body_data` present as `{}` and a top-level body with no `next_cursor`
- **THEN** parsing succeeds AND `bodyData` is a non-null empty JSON object AND `nextCursor` is null

#### Scenario: Actor identity fields parse when present and default to null when absent

- **GIVEN** a MockEngine returning one item with `actor_username = "bob_x"` and `actor_display_name = "Bob Builder"` and a second item with neither key (the masked / system case)
- **WHEN** the response is parsed
- **THEN** the first item exposes `actorUsername = "bob_x"` and `actorDisplayName = "Bob Builder"` AND the second item's `actorUsername` and `actorDisplayName` are null AND parsing does not fail

### Requirement: Notification row renders type-keyed actor-named copy with a generic fallback, with no UUID, tolerating every enum value

Each notification row SHALL render type-keyed Bahasa Indonesia copy via `stringResource`, derived from `NotificationDto.type` plus `body_data` excerpts (e.g. `post_excerpt`, `reply_excerpt`, `preview`). For the four actor-bearing types the row SHALL name the actor: `post_liked` → "{name} menyukai postingan kamu", `post_replied` → "{name} membalas postingan kamu", `followed` → "{name} mulai mengikuti kamu", `chat_message` → "Pesan baru dari {name}" (formatted `:shared:resources` strings `notif_post_liked_actor` / `notif_post_replied_actor` / `notif_followed_actor` / `notif_chat_message_actor`), with `{name}` rendered bold (mockup frame 4) at the placeholder position and wrapped in invisible Unicode isolate marks (U+2068 … U+2069), so a right-to-left name cannot change the line's paragraph direction. `{name}` SHALL be the item's `actor_display_name` when non-blank, else its `actor_username` when non-blank; when both are null/blank (system row, or an actor the backend masked — deleted / shadow-banned / blocked either way) the row SHALL render the existing generic-actor copy ("Seseorang …" / "Pesan baru"). The `NotificationRow` projection carries the resolved name as a display string (`actorName`), never the UUID. Rows SHALL NEVER render the raw `actor_user_id` or `target_id` UUID in any UI node, nor log it. The row SHALL map at minimum `post_liked`, `post_replied`, `followed`, `post_auto_hidden`, and `chat_message` to distinct copy, and SHALL render a safe generic fallback (e.g. "Notifikasi baru") for the remaining reserved `type` values AND for any unknown/future `type` value (no crash). A row's read/unread state (derived from `read_at`) SHALL be visually distinct. A row whose `body_data` is missing its expected excerpt key SHALL render the base type copy without crashing.

#### Scenario: actor_user_id and target_id UUIDs are not in the rendered tree

- **GIVEN** a loaded `post_liked` row with `actor_user_id = "11111111-1111-1111-1111-111111111111"`, `target_id = "22222222-2222-2222-2222-222222222222"`, and `body_data = {"post_excerpt":"halo dunia"}`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains NO node whose text contains either UUID AND contains the generic `post_liked` copy AND the excerpt "halo dunia"

#### Scenario: Unknown type renders the generic fallback without crashing

- **WHEN** a row has `type = "some_future_type"` not in the known set
- **THEN** the row renders the generic fallback copy (`stringResource`) AND no exception is thrown

#### Scenario: Missing body_data excerpt renders base copy without crashing

- **WHEN** a `post_liked` row has `body_data = {}` (no `post_excerpt` key)
- **THEN** the row renders the base `post_liked` copy AND no exception is thrown

#### Scenario: Read vs unread rows are visually distinct

- **GIVEN** one row with `read_at = null` and one with `read_at` set
- **THEN** the two rows render with a distinguishable read/unread treatment (e.g. an unread indicator present on the first and absent on the second)

#### Scenario: A visible actor's display name is rendered in the copy

- **GIVEN** a loaded `post_liked` row with `actor_display_name = "Bob Builder"` and `actor_username = "bob_x"`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains the text "Bob Builder menyukai postingan kamu" with "Bob Builder" in a bold span AND does not contain "Seseorang"

#### Scenario: Username is the fallback when the display name is blank

- **GIVEN** a loaded `followed` row with `actor_display_name = ""` and `actor_username = "bob_x"`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains "bob_x mulai mengikuti kamu"

#### Scenario: chat_message names the sender, bolding the name slot

- **GIVEN** a loaded `chat_message` row with `actor_display_name = "Pesan"` (a name that also occurs in the surrounding copy)
- **WHEN** the row is rendered
- **THEN** the rendered tree contains "Pesan baru dari Pesan" (the isolate marks aside) AND the bold span covers exactly the trailing name slot, not the leading word "Pesan"

#### Scenario: A masked or absent identity falls back to the generic copy

- **GIVEN** a loaded `post_replied` row with an `actor_user_id` but no `actor_username` and no `actor_display_name`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains the generic `post_replied` copy ("Seseorang membalas postingan kamu") AND no UUID

#### Scenario: The projection resolves the actor name display-name-first

- **WHEN** `notificationsUiState` projects items with (display "Bob Builder", username "bob_x"), (display blank, username "bob_x"), and (neither)
- **THEN** the rows' `actorName` values are `"Bob Builder"`, `"bob_x"`, and `null` respectively

### Requirement: Notification tap resolves a deep-link destination from (type, target_type, target_id, actor)

The mobile app SHALL resolve a tapped notification to a deep-link destination as a pure function of its `(type, target_type, target_id, actor_user_id, body_data)` fields. It SHALL follow the canonical addressing model in `docs/05-Implementation.md` § Notifications: the outer `(target_type, target_id)` pair is the deep-link address, and `body_data` supplies only what that pair cannot. The resolution SHALL map:

- **`target_type = "post"`** (the `post_liked`, `post_replied`, and `post_auto_hidden`-on-a-post cases) → fetch the post by `target_id`, and on a visible result go to the post-detail destination (`onOpenPost`). When `body_data.reply_id` is a non-blank string (the `post_replied` catalog field), the resolved `PostDetailTarget` SHALL carry it as `focusReplyId`; otherwise `focusReplyId` is `null`.
- **`target_type = "reply"`** (the dynamic reply case of `post_auto_hidden`) → fetch the parent post via `GET /api/v1/replies/{target_id}/post`, and on a visible result go to the post-detail destination with `focusReplyId = target_id`. See § "Reply-target and actor-less chat notifications deep-link via by-id reads".
- **`followed`** (`target_type` absent, `actor_user_id` present) → the actor's profile destination (`onOpenProfile(actor_user_id)`), with NO fetch (the profile screen fetches its own data).
- **`chat_message`** (`target_type = "message"`, `actor_user_id` present) → the chat-thread destination, addressed by `body_data.conversation_id`.
  - The notifications wire's actor identity (`actor_username` / `actor_display_name`) carries no Premium flag and is masked under a block, so the resolution SHALL fetch the partner's display identity via the SHIPPED `user-profile-read` read (`GET /api/v1/users/{actor_user_id}`; the sender of a 1:1 chat message IS the partner).
  - It SHALL then invoke `onOpenChatThread(conversation_id, partnerUsername, partnerDisplayName, partnerIsPremium)`, where `partnerIsPremium` is the read's `isPremium` (the thread header's Premium badge).
  - If that profile fetch fails (`404`/IO), the resolution SHALL still invoke `onOpenChatThread(conversation_id, "", "", false)`. The conversation (messages) is independently valid, so the thread top bar degrades to its existing blank-name placeholder rather than blocking a reachable conversation.
- **`chat_message_redacted`** (`target_type = "message"`, `actor_user_id` = NULL, `body_data.conversation_id` present) → fetch the conversation via `GET /api/v1/conversations/{conversation_id}`, and on success go to the chat-thread destination with the read partner fields. On failure there is NO destination and the "Percakapan tidak tersedia" affordance shows. See § "Reply-target and actor-less chat notifications deep-link via by-id reads". A `chat_message` row whose sender account was since hard-deleted (`actor_user_id` set NULL by the column's `ON DELETE SET NULL`) is indistinguishable from it on the wire and takes this same path.
- **`appeal_decided`** (`target_type = "appeal"`, `actor_user_id` = NULL) → the appeal-screen destination (`onOpenAppeal()`), with NO fetch and NO payload. The appeal screen reads the caller's own latest appeal status itself (the `target_id` appeal UUID is NOT used as a route key).
- **Every no-target informational type** (`subscription_billing_issue`, `subscription_expired`, `account_action_applied`, `data_export_ready`, `privacy_flip_warning`, `username_release_scheduled`, `apple_relay_email_changed`) → NO destination (non-navigating).

An unknown/future `type`, or a row missing the field its mapping requires (e.g. a `message` row without `body_data.conversation_id`, or a `reply` row without `target_id`), SHALL resolve to NO destination with no crash. The resolution SHALL use `actor_user_id` / `target_id` / `conversation_id` / `reply_id` ONLY as destination payload or fetch path params, never rendering or logging them. The resolved `partnerUsername` / `partnerDisplayName` are display strings, NOT UUIDs.

Because those ids become URL path segments and a push tap can deliver an arbitrary payload, the resolution SHALL treat an id that is not path-safe (anything outside `[A-Za-z0-9_-]`, e.g. `..`, `/` or `%`) as missing. A row whose required id is not path-safe resolves to NO destination, so no request is built from it.

#### Scenario: followed resolves to the actor's profile with no fetch

- **GIVEN** a `followed` row with `actor_user_id = "<A>"` and no `target_id`
- **WHEN** the row is tapped
- **THEN** the profile destination is invoked with `<A>` AND no `GET /api/v1/posts/...` fetch is issued AND `<A>` is not rendered in any UI node

#### Scenario: A path-unsafe id resolves to no destination

- **GIVEN** a `reply` row whose `target_id` is `"../users/me"`, OR a `chat_message_redacted` row whose `body_data.conversation_id` is `"%2e%2e"`
- **WHEN** the row (or the matching push) is tapped
- **THEN** it resolves to NO destination AND no by-id read is issued

#### Scenario: post_replied focuses the reply named by body_data.reply_id

- **GIVEN** a `post_replied` row with `target_type = "post"`, `target_id = "<P>"`, `body_data = {"reply_id":"<R>","reply_excerpt":"…"}` AND `GET /api/v1/posts/<P>` resolving to a visible post
- **WHEN** the row is tapped
- **THEN** the post-detail destination is invoked with a `PostDetailTarget` for `<P>` whose `focusReplyId = "<R>"`; a `post_liked` row (no `reply_id`) resolves with `focusReplyId = null`

#### Scenario: chat_message resolves the partner profile then navigates to the thread

- **GIVEN** a `chat_message` row with `target_type = "message"`, `actor_user_id = "<A>"`, `body_data = {"conversation_id":"<C>"}` AND a `GET /api/v1/users/<A>` returning `username`/`displayName`
- **WHEN** the row is tapped
- **THEN** the chat-thread destination is invoked with conversation `<C>` and the fetched `partnerUsername`/`partnerDisplayName` AND neither `<A>` nor `<C>` is rendered in any UI node

#### Scenario: a chat_message whose partner fetch fails still opens the thread

- **GIVEN** a `chat_message` row whose `GET /api/v1/users/{actor_user_id}` returns `404` (or IO failure) and `body_data = {"conversation_id":"<C>"}`
- **WHEN** the row is tapped
- **THEN** the chat-thread destination is invoked with conversation `<C>` and empty partner display fields (the conversation is reachable; the thread top bar renders its existing blank-name placeholder) AND no blocking error is surfaced

#### Scenario: chat_message_redacted (no actor) resolves via the conversation read

- **GIVEN** a `chat_message_redacted` row with `target_type = "message"`, `actor_user_id = NULL`, and `body_data = {"conversation_id":"<C>"}`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND `GET /api/v1/conversations/<C>` is issued (NOT `GET /api/v1/users/...`) AND on success the chat-thread destination is invoked with `<C>` and the read partner fields

#### Scenario: appeal_decided resolves to the appeal screen with no fetch

- **GIVEN** an `appeal_decided` row with `target_type = "appeal"`, `target_id = "<P>"`, `actor_user_id = NULL`, and `body_data = {"decision":"approved"}`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the appeal destination (`onOpenAppeal`) is invoked exactly once AND no `GET /api/v1/posts/...` or `GET /api/v1/users/...` fetch is issued AND `<P>` is not rendered in any UI node

#### Scenario: an informational no-target row navigates nowhere

- **GIVEN** a `subscription_expired` row with no `target_type` and no actionable target
- **WHEN** the row is tapped
- **THEN** the row is marked read AND no navigation destination is invoked

#### Scenario: an unknown type or a message row missing conversation_id navigates nowhere

- **GIVEN** a row whose `type` is an unrecognized/future value, OR a `target_type = "message"` row whose `body_data` has no `conversation_id`
- **WHEN** the row is tapped
- **THEN** no navigation destination is invoked AND no crash occurs (the tap still marks read)

#### Scenario: a second tap supersedes an in-flight resolution

- **GIVEN** a tapped post-target row A whose by-id fetch is still in flight
- **WHEN** a second post-target row B is tapped before A resolves
- **THEN** A's resolution is superseded/cancelled (its `CancellationException` is swallowed, never surfaced) AND only B's resolved destination is invoked (no double-navigation)
