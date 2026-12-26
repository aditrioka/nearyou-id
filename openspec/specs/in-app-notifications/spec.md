# in-app-notifications Specification

## Purpose

The in-app-notifications capability provides the DB-backed per-user notification feed: the `notifications` table (`type` enum: 13 values reserved at V10 for forward-compatibility, widened to 14 by V40's `appeal_decided`; the per-type emit sites and `body_data` shapes are pinned by the requirements below and `docs/05-Implementation.md` § Notifications Schema) plus the read endpoints under `/api/v1/notifications`. Emit happens inside the same transaction as the source write (like, reply, follow, auto-hide) and is suppressed at write-time when the recipient and actor are blocked in either direction or when the action is on the user's own content. A chat notification is listed, counted, marked read and exported only while its message is in the recipient's thread. The `NotificationDispatcher` seam is the hook point for FCM push delivery, which lands in the `fcm-push-dispatch` capability.
## Requirements
### Requirement: notifications table created via Flyway V10

A migration `V10__notifications.sql` SHALL create the `notifications` table verbatim-aligned with `docs/05-Implementation.md` §820–844 with columns:
- `id UUID PRIMARY KEY DEFAULT gen_random_uuid()`
- `user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE`
- `type VARCHAR(48) NOT NULL CHECK (type IN ('post_liked', 'post_replied', 'followed', 'chat_message', 'subscription_billing_issue', 'subscription_expired', 'post_auto_hidden', 'account_action_applied', 'data_export_ready', 'chat_message_redacted', 'privacy_flip_warning', 'username_release_scheduled', 'apple_relay_email_changed'))` — all 13 values of the V10 catalog. V40 later widens this CHECK to 14 values with `appeal_decided` (see § "notifications.type enum extended with `appeal_decided` (V40)"); the per-type emit sites and `body_data` shapes are defined in their own requirements below and in `docs/05-Implementation.md` § Notifications Schema.
- `actor_user_id UUID REFERENCES users(id) ON DELETE SET NULL` (nullable)
- `target_type VARCHAR(16)` (nullable)
- `target_id UUID` (nullable)
- `body_data JSONB` (nullable)
- `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
- `read_at TIMESTAMPTZ` (nullable)

Plus two indexes:
- `notifications_user_unread_idx ON notifications (user_id, created_at DESC) WHERE read_at IS NULL` — partial; `read_at IS NULL` predicate is immutable (unlike `> NOW()` predicates which PostgreSQL rejects; see the partial-index `NOW()` CI lint rule in `docs/08-Roadmap-Risk.md` § Development Tools)
- `notifications_user_all_idx ON notifications (user_id, created_at DESC)` — full; backs the default "all notifications" list endpoint

The `user_id` FK MUST use `ON DELETE CASCADE` (recipient's per-user feed is PII about them; wiped on hard-delete with the tombstone worker's treatment of other per-user rows). The `actor_user_id` FK MUST use `ON DELETE SET NULL` (actor churn preserves the recipient's historical feed; render layer shows "a deleted user" for null actors).

#### Scenario: Migration runs cleanly from V9
- **WHEN** Flyway runs `V10__notifications.sql` against a DB at V9
- **THEN** the migration succeeds AND `flyway_schema_history` records V10

#### Scenario: All canonical columns present
- **WHEN** querying `information_schema.columns WHERE table_name = 'notifications'`
- **THEN** every column above is present with its documented type, nullability, and default

#### Scenario: type CHECK enum accepts all 13 values
- **WHEN** an INSERT supplies any of the 13 documented `type` values (`post_liked`, `post_replied`, `followed`, `chat_message`, `subscription_billing_issue`, `subscription_expired`, `post_auto_hidden`, `account_action_applied`, `data_export_ready`, `chat_message_redacted`, `privacy_flip_warning`, `username_release_scheduled`, `apple_relay_email_changed`)
- **THEN** the INSERT succeeds for each value

#### Scenario: type CHECK enum rejects out-of-enum value
- **WHEN** an INSERT supplies `type = 'post_shared'`
- **THEN** the INSERT fails with SQLSTATE `23514` (check-constraint violation)

#### Scenario: Both indexes exist
- **WHEN** querying `pg_indexes WHERE tablename = 'notifications'`
- **THEN** the result contains `notifications_user_unread_idx` AND `notifications_user_all_idx`

#### Scenario: Partial index has the immutable WHERE predicate
- **WHEN** querying `pg_indexes` for `notifications_user_unread_idx`
- **THEN** the index definition contains `WHERE read_at IS NULL` (or equivalent `WHERE (read_at IS NULL)`)

#### Scenario: user_id CASCADE removes notifications on recipient hard-delete
- **WHEN** a `users` row is hard-deleted AND it is referenced as `notifications.user_id` by N rows
- **THEN** all N `notifications` rows are cascade-deleted in the same transaction

#### Scenario: actor_user_id SET NULL on actor hard-delete preserves recipient feed
- **WHEN** a `users` row is hard-deleted AND it is referenced as `notifications.actor_user_id` by N rows on OTHER users' feeds
- **THEN** all N rows persist with `actor_user_id = NULL` (they are NOT deleted; the recipient's feed remains intact)

### Requirement: NotificationEmitter write-path with block-suppression and self-action suppression

A `NotificationEmitter` component SHALL encapsulate the write path for all notification types. Each emit call MUST:
1. Short-circuit with `suppressed_reason = "self_action"` when `actor_user_id = recipient_user_id` (self-actions never produce a notification).
2. Query `user_blocks` for bidirectional block: `SELECT 1 FROM user_blocks WHERE (blocker_id = :recipient AND blocked_id = :actor) OR (blocker_id = :actor AND blocked_id = :recipient) LIMIT 1`. If a row matches, short-circuit with `suppressed_reason = "blocked"`. System-originated notifications (actor_user_id IS NULL) skip this check.
3. Otherwise, `INSERT INTO notifications (user_id, type, actor_user_id, target_type, target_id, body_data)` in the caller's existing DB transaction.

The emitter MUST be constructor-injectable into the **five wired writer services** (`LikeService`, `ReplyService`, `FollowService`, `ReportService`, `ChatService` — the chat send-handler service introduced by `chat-message-notification`) via Koin. The block-check and INSERT MUST execute in the same DB transaction as the caller's primary write.

For chat sends (`ChatService`), the caller is responsible for the sender-shadow-ban skip BEFORE invoking `NotificationEmitter.emit(...)` — this is a chat-handler-level decision documented in [`chat-conversations/spec.md`](../../../../specs/chat-conversations/spec.md) § "Send-message endpoint" and is NOT enforced inside the emitter (the emitter is generic across notification types). For all other emit sites (Like / Reply / Follow / Report), shadow-ban skip is not relevant — those flows do not have a publishable real-time surface to suppress.

**Cross-capability shadow-ban handling rule.** Capabilities that compose `NotificationEmitter.emit(...)` SHALL choose between two patterns based on the surface's privacy properties:

1. **Real-time + private-1:1 surface (e.g., chat) → SUPPRESS the emit at the call site.** The shadow-banned actor's notification is not written, no FCM push fires, no in-app row appears. Justification: the recipient cannot reach the actor by any other means (no mutual public surface), so a "Seseorang sent you a message" push from an unreachable counterparty is creepy and useless. Both real-time channels (broadcast + FCM push) get suppressed together. This is the chat pattern, established by `chat-realtime-broadcast` (publish-skip) and extended by `chat-message-notification` (emit-skip).

2. **Public-engagement surface (e.g., post likes / replies / follows) → ALLOW the emit; MASK the username at the FCM body.** The notification row writes normally; the FCM dispatcher reads `actor_user_id` via `ActorUsernameLookup.lookup(...)` from `visible_users` (per [`fcm-push-dispatch/spec.md`](../../../../specs/fcm-push-dispatch/spec.md) § "ActorUsernameLookup reads from visible_users"); the username masking falls back to `"Seseorang menyukai post-mu"` etc. Justification: the recipient is already exposed to the actor's content via the public surface (post visible via reporter / direct-link / search paths), so a generic-actor notification preserves the recipient's awareness without amplifying the actor.

Future capability authors with a similar real-time + private-1:1 surface (e.g., a future direct-mention feature, a future DM-style group chat, a future voice-message capability) SHOULD follow the chat pattern. Authors with a public-engagement surface (a future bookmark / repost / quote-engagement notification) SHOULD follow the like/reply/follow pattern. Reviewers SHALL flag any new emit call site that doesn't explicitly reference this rule when choosing between the two patterns.

#### Scenario: Self-action suppression (like own post)
- **WHEN** user Alice likes her own post
- **THEN** zero rows are inserted into `notifications` AND the emitter logs `suppressed_reason = "self_action"` at DEBUG

#### Scenario: Block-suppression (Alice blocked Bob, Bob likes Alice's post)
- **WHEN** Alice has a `user_blocks` row `(blocker_id = Alice, blocked_id = Bob)` AND Bob likes Alice's post
- **THEN** zero `notifications` rows are inserted for Alice AND the emitter logs `suppressed_reason = "blocked"` at DEBUG

#### Scenario: Block-suppression (Bob blocked Alice, Bob likes Alice's post)
- **WHEN** Bob has a `user_blocks` row `(blocker_id = Bob, blocked_id = Alice)` AND Bob likes Alice's post (Alice's post is still visible via the reporter / direct-link path)
- **THEN** zero `notifications` rows are inserted for Alice (bidirectional suppression)

#### Scenario: Normal emit (no block, not self)
- **WHEN** Bob likes Alice's post AND no `user_blocks` row exists between Alice and Bob
- **THEN** exactly one `notifications` row is inserted for Alice with `type = 'post_liked'`, `actor_user_id = Bob`

#### Scenario: System-originated emit skips block-check
- **WHEN** an emit occurs with `actor_user_id = NULL` (e.g. `post_auto_hidden`, `privacy_flip_warning`)
- **THEN** the `user_blocks` query is NOT issued AND the INSERT proceeds unconditionally (no user to block)

#### Scenario: Emit failure rolls back primary write
- **WHEN** a primary write (like INSERT) succeeds AND the notification INSERT fails (e.g. recipient user hard-deleted between validation and emit)
- **THEN** the encompassing transaction rolls back AND no `post_likes` row persists

#### Scenario: ChatService is the fifth wired writer service
- **WHEN** inspecting Koin DI bindings in `:backend:ktor`
- **THEN** `NotificationEmitter` is constructor-injected into `ChatService` (the chat send-handler service) AND the four pre-existing wired services (`LikeService`, `ReplyService`, `FollowService`, `ReportService`) — five services total

#### Scenario: Chat-side block-suppression (Alice blocked Bob, Bob sends Alice a chat message)
- **GIVEN** Alice has a `user_blocks` row `(blocker_id = Alice, blocked_id = Bob)`
- **WHEN** Bob attempts `POST /api/v1/chat/X/messages { content: "halo" }` to a conversation containing Alice
- **THEN** the chat-foundation handler returns `403 Forbidden` BEFORE reaching the emit step (chat-foundation's bidirectional block check fires first); zero `notifications` rows are inserted (the emitter is never invoked, so its block-check short-circuit also never fires — the outcome at the data layer is identical to "blocked" suppression but it's enforced earlier in the request flow)

### Requirement: GET /api/v1/notifications paginated list

A Ktor route SHALL be registered at `GET /api/v1/notifications` requiring Bearer JWT. Query parameters:
- `cursor` (optional, opaque base64url token) — if absent, return newest rows; if present, decode to the composite `(created_at, id)` keyset position and return rows strictly older than it. The token is an implementation detail (base64url-encoded JSON `{"c":"<ISO8601>","i":"<uuid>"}`, no padding); clients MUST treat it as opaque and echo the `next_cursor` value back verbatim. A token that fails to decode is rejected with 400 `invalid_cursor`.
- `limit` (optional int, default 20) — silently clamped to the inclusive range `[1, 50]` (a value below 1 clamps to 1, above 50 clamps to 50; a non-integer falls back to the default 20). Out-of-range values are NOT rejected.
- `unread` (optional bool, default false) — when `unread=true` (case-insensitive), additionally filter `read_at IS NULL`.

The handler MUST execute a single SELECT against `notifications` (LEFT JOINed to `visible_users` for the actor identity — see § "List items carry a block- and shadow-ban-safe actor identity"; the join MUST NOT filter or reorder outer rows) scoped `WHERE user_id = :caller AND type IN (<the known NotificationType wire values>) AND <the chat visibility rule, § "Chat notifications follow the visibility of the chat message"> [AND read_at IS NULL] [AND (created_at, id) < (:cursorCreatedAt, :cursorId)] ORDER BY created_at DESC, id DESC LIMIT :limit + 1` (composite `(created_at, id)` keyset so rows sharing a `created_at` are neither skipped nor duplicated across pages; the `type` filter keeps LIMIT exact when a version-skewed row exists, and the chat visibility rule sits in the same `WHERE` for the same reason; the one extra row is a has-more probe and is never returned). The response body SHALL be `{items: NotificationDto[], next_cursor: string | null}` holding at most `limit` items, where `next_cursor` is the opaque token encoding the oldest returned item's `(created_at, id)` position when the probe found a further row, else `null` (so a page of exactly `limit` items with nothing older has `next_cursor = null`).

`NotificationDto` fields: `id`, `type`, `actor_user_id` (nullable), `actor_username` (nullable), `actor_display_name` (nullable), `target_type` (nullable), `target_id` (nullable), `body_data` (JSON object, nullable), `created_at`, `read_at` (nullable). A null field is omitted from the JSON (the app-wide `explicitNulls = false`). The response MUST NOT include rows belonging to other users (per-caller ownership filter is mandatory).

#### Scenario: Unauthenticated rejected
- **WHEN** `GET /api/v1/notifications` is called with no `Authorization` header
- **THEN** the response is HTTP 401 with `error.code = "unauthenticated"`

#### Scenario: First page (no cursor) returns newest rows
- **WHEN** Alice has 30 notifications AND `GET /api/v1/notifications?limit=20` is called
- **THEN** the response contains 20 items ordered `created_at DESC, id DESC` AND `next_cursor` is the opaque token encoding the 20th (oldest returned) item's `(created_at, id)` position

#### Scenario: Cursor pagination returns older rows
- **WHEN** Alice passes the `next_cursor` token from the first page back as `?cursor=<token>`
- **THEN** the response contains the next older 10 items AND `next_cursor = null` (page not full)

#### Scenario: unread filter uses partial index
- **WHEN** Alice has 50 notifications of which 3 are unread AND `GET /api/v1/notifications?unread=true` is called
- **THEN** the response contains exactly 3 items AND the query plan (EXPLAIN) shows `notifications_user_unread_idx` in use

#### Scenario: Per-caller ownership filter
- **WHEN** Alice has 10 notifications AND Bob has 5 notifications AND Alice calls `GET /api/v1/notifications?limit=50`
- **THEN** the response contains exactly Alice's 10 items AND none of Bob's

#### Scenario: limit out of range is clamped (not rejected)
- **WHEN** `?limit=51` is supplied
- **THEN** the response is HTTP 200 AND at most 50 items are returned (the limit is silently clamped to 50; `?limit=0` clamps to 1, a non-integer falls back to the default 20)

#### Scenario: malformed cursor
- **WHEN** `?cursor=not-a-valid-token` is supplied (un-decodable base64url or bad payload)
- **THEN** the response is HTTP 400 with `error.code = "invalid_cursor"`

### Requirement: GET /api/v1/notifications/unread-count

A Ktor route SHALL be registered at `GET /api/v1/notifications/unread-count` requiring Bearer JWT. The handler SHALL execute `SELECT COUNT(*) FROM notifications WHERE user_id = :caller AND read_at IS NULL AND <the chat visibility rule>` (§ "Chat notifications follow the visibility of the chat message") and return `{count: <int>}`, so for the types the server knows the count equals the number of rows `GET /api/v1/notifications?unread=true` pages through. The unread rows MUST be found through the `notifications_user_unread_idx` partial index.

#### Scenario: Unauthenticated rejected
- **WHEN** called without Authorization
- **THEN** HTTP 401 `unauthenticated`

#### Scenario: Accurate unread count
- **WHEN** Alice has 10 notifications of which exactly 3 have `read_at IS NULL`
- **THEN** the response is `{count: 3}`

#### Scenario: Zero unread returns 0 (not 404)
- **WHEN** Alice has 10 notifications all with `read_at` set
- **THEN** the response is `{count: 0}` with HTTP 200

#### Scenario: Query uses partial index
- **WHEN** inspecting the query plan for the unread-count handler
- **THEN** the plan shows `notifications_user_unread_idx` as the scan method (not a sequential scan or the full `_all_idx`)

### Requirement: PATCH /api/v1/notifications/:id/read marks a single notification read

A Ktor route SHALL be registered at `PATCH /api/v1/notifications/:id/read` requiring Bearer JWT. A non-UUID `:id` is rejected with HTTP 400 `invalid_uuid` before any DB access. The handler SHALL execute `UPDATE notifications SET read_at = NOW() WHERE id = :id AND user_id = :caller AND read_at IS NULL AND <the chat visibility rule>` (§ "Chat notifications follow the visibility of the chat message"). It SHALL return HTTP 204 No Content when the row was marked, and also when it was already read (idempotent, `read_at` unchanged). It SHALL return HTTP 404 `not_found` when the caller has no such notification: unknown id, another user's row, or a row the chat visibility rule leaves out — one answer for all three, so ownership is not leaked.

#### Scenario: Unauthenticated rejected
- **WHEN** called without Authorization
- **THEN** HTTP 401 `unauthenticated`

#### Scenario: Mark unread notification read
- **WHEN** Alice owns notification `N` with `read_at IS NULL` AND calls `PATCH /notifications/N/read`
- **THEN** HTTP 204 No Content AND the row has `read_at` set to approximately NOW()

#### Scenario: Already-read notification returns 204
- **WHEN** Alice owns notification `N` with `read_at` already set AND calls `PATCH /notifications/N/read`
- **THEN** HTTP 204 No Content (idempotent; no state change)

#### Scenario: Other user's notification returns 404 (not 403)
- **WHEN** Bob owns notification `N` AND Alice calls `PATCH /notifications/N/read`
- **THEN** HTTP 404 `not_found` (ownership not leaked via distinct status)

#### Scenario: Non-existent id returns 404
- **WHEN** no row has `id = :id` AND Alice calls the endpoint
- **THEN** HTTP 404 `not_found`

#### Scenario: Non-UUID id returns 400
- **WHEN** `:id` is not a valid UUID (e.g. `PATCH /notifications/not-a-uuid/read`)
- **THEN** HTTP 400 `invalid_uuid` (rejected before any DB access; distinct from the 404 ownership-collapse)

### Requirement: PATCH /api/v1/notifications/read-all marks all caller notifications read

A Ktor route SHALL be registered at `PATCH /api/v1/notifications/read-all` requiring Bearer JWT. The handler SHALL execute `UPDATE notifications SET read_at = NOW() WHERE user_id = :caller AND read_at IS NULL AND <the chat visibility rule>` (§ "Chat notifications follow the visibility of the chat message") and return `{marked_read: <int>}` with HTTP 200 (including `marked_read: 0` when already all-read).

#### Scenario: Unauthenticated rejected
- **WHEN** called without Authorization
- **THEN** HTTP 401 `unauthenticated`

#### Scenario: Marks all unread for caller
- **WHEN** Alice has 5 unread AND 10 already-read notifications AND calls `PATCH /notifications/read-all`
- **THEN** HTTP 200 with `{marked_read: 5}` AND all 15 rows now have `read_at` set

#### Scenario: Idempotent when already all-read
- **WHEN** Alice has 0 unread notifications AND calls the endpoint
- **THEN** HTTP 200 with `{marked_read: 0}`

#### Scenario: Does NOT touch other users' rows
- **WHEN** Alice has 3 unread AND Bob has 2 unread AND Alice calls the endpoint
- **THEN** Alice's 3 flip to read AND Bob's 2 remain unread

### Requirement: NotificationDispatcher seam for future FCM

An interface `NotificationDispatcher` SHALL be defined in `:core:data` with a single method `fun dispatch(notification: NotificationDto)`. The capability SHALL ship two production implementations:

- `InAppOnlyDispatcher` — a no-op (logs at INFO `event="notification_in_app_only"`, does not push anywhere). Originally introduced in V10 as the only implementation; preserved as the audit-log baseline AND the test-profile default.
- `FcmDispatcher` — implemented in `:infra:fcm` per the [`fcm-push-dispatch` capability](../../specs/fcm-push-dispatch/spec.md). Reads active rows from `user_fcm_tokens` for the recipient AND sends platform-specific FCM pushes (Android data-only / iOS alert + mutable-content). Owns the on-send 404/410 → row-delete contract per [`fcm-token-registration`](../../specs/fcm-token-registration/spec.md).

The Koin DI module for `:backend:ktor` production startup SHALL bind `NotificationDispatcher` to a composite implementation (`FcmAndInAppDispatcher`) that invokes `FcmDispatcher.dispatch(notification)` first AND `InAppOnlyDispatcher.dispatch(notification)` second. "First" and "second" describe **call-order**, NOT completion-order: `FcmDispatcher.dispatch(...)` enqueues coroutines on a background scope and returns synchronously; `InAppOnlyDispatcher.dispatch(...)` is a synchronous log line. The in-app log fires before any FCM round-trip completes — preserving the in-app log line as the audit trail AND adding the FCM push alongside it. The composite SHALL wrap each delegate call in its own try/catch, logging any unexpected exception at ERROR severity (with a counter metric `fcm_composite_unexpected_error_total` for rate-based alerting) without propagating to the caller. The integration-test Koin module SHALL bind `InAppOnlyDispatcher` only by default; tests that exercise FCM dispatch MUST install a test-only override binding.

`NotificationService.emit()` SHALL call `dispatch()` after the DB commit succeeds (post-commit invocation contract). The contract is preserved verbatim from V10: `NotificationService` source is unchanged by the addition of `FcmDispatcher`. Future dispatcher implementations (e.g., per-conversation push batching when chat lands) MAY add new `NotificationDispatcher` implementations or new composites without modifying `NotificationService` or any emitter.

#### Scenario: Interface lives in :core:data

- **WHEN** inspecting the `:core:data` module sources
- **THEN** `NotificationDispatcher` interface is present AND has no vendor imports

#### Scenario: In-app-only implementation is a no-op

- **WHEN** `InAppOnlyDispatcher.dispatch(...)` is called
- **THEN** a log line at INFO is emitted AND no push / network call is made

#### Scenario: FcmDispatcher implementation lives in :infra:fcm

- **WHEN** inspecting the `:infra:fcm` module sources
- **THEN** a class implementing `NotificationDispatcher` is present AND it is the only `NotificationDispatcher` implementation in `:infra:fcm`

#### Scenario: Production DI binds the composite

- **WHEN** the backend starts in the production profile AND `Koin.get<NotificationDispatcher>()` is resolved
- **THEN** the resolved instance is the composite `FcmAndInAppDispatcher` AND `dispatch(...)` invokes both `FcmDispatcher.dispatch(...)` AND `InAppOnlyDispatcher.dispatch(...)` exactly once each (call-order: FCM enqueue first, in-app log second; completion-order is not constrained because FCM is fire-and-forget on a background scope)

#### Scenario: Test profile DI binds InAppOnlyDispatcher only

- **WHEN** the integration-test Koin module is loaded AND `Koin.get<NotificationDispatcher>()` is resolved
- **THEN** the resolved instance is `InAppOnlyDispatcher` AND no FCM dispatch occurs during the default test run

#### Scenario: Dispatcher called after commit

- **WHEN** `NotificationService.emit(...)` completes its DB transaction successfully
- **THEN** `NotificationDispatcher.dispatch(...)` is invoked exactly once with the emitted notification DTO

#### Scenario: Dispatcher NOT called on emit suppression

- **WHEN** `NotificationEmitter` short-circuits with `suppressed_reason = "self_action" | "blocked"`
- **THEN** `NotificationDispatcher.dispatch(...)` is NOT invoked (no row to dispatch)

#### Scenario: Dispatcher NOT called on primary-write rollback

- **WHEN** the primary write transaction rolls back (e.g. notification INSERT fails)
- **THEN** `NotificationDispatcher.dispatch(...)` is NOT invoked

#### Scenario: NotificationService source unchanged by FcmDispatcher addition

- **WHEN** comparing the source of `NotificationService` before and after the FCM-push-dispatch change lands
- **THEN** the diff for `NotificationService` is empty (the integration is purely additive in `:infra:fcm` and DI wiring)

### Requirement: body_data shape per emitted type

For the **five types written by `chat-message-notification`** (the sixth written type, `chat_message_redacted`, has its shape defined in its own requirement below), `body_data` SHALL be a JSONB object with the following shapes:
- `post_liked`: `{"post_excerpt": <string, ≤ 80 code points>}`
- `post_replied`: `{"reply_id": <UUID string>, "reply_excerpt": <string, ≤ 80 code points>}`
- `followed`: `{}`
- `post_auto_hidden`: `{"reason": "auto_hide_3_reports"}`
- `chat_message`: `{"conversation_id": <UUID string>, "preview": <string, ≤ 80 code points OR JSON null>}`

Excerpts and previews SHALL be the first 80 code points of the source content (post content for `post_liked`, reply content for `post_replied`, chat message content for `chat_message`), taken at emit time. The excerpt / preview MUST NOT be regenerated on read; subsequent edits to the source content do NOT update the already-written `body_data`.

Two exceptions apply on read, both for text that was removed or hidden after the emit. In both, the row stays in the list with its other fields and its other `body_data` keys, the stored `body_data` is not rewritten, and a push that was already sent is not recalled.

- Once an admin has redacted a chat message (`chat_messages.redacted_at` is set), `GET /api/v1/notifications` SHALL return that message's `chat_message` row with `preview` JSON `null`.
- Once a reply is deleted (`post_replies.deleted_at` is set, or the row is no longer stored), and while moderation hides it (`post_replies.is_auto_hidden = TRUE`), `GET /api/v1/notifications` SHALL return its `post_replied` row with `reply_excerpt` JSON `null`. The same applies while the reply's author has no visible identity for the recipient (§ "List items carry a block- and shadow-ban-safe actor identity"): the author's account is deleted or shadow-banned, or either of the two has blocked the other. When moderation restores the reply, or the author is visible to the recipient again, the excerpt is returned again.

For `chat_message` specifically, `preview` SHALL be JSON `null` when the source `chat_messages.content` is `NULL` (an embedded-only message — schema-permitted per [`docs/05-Implementation.md:1285`](../../../../../docs/05-Implementation.md)). `null` is the canonical signal for "no text to preview"; mobile UI is responsible for rendering a localized fallback (e.g., "Sent a post") via Compose Multiplatform Resources. Since `null` can also mean that the message was redacted, the fallback MUST NOT claim that a post was sent unless the client knows that it was.

The `chat_message` `body_data` SHALL NOT carry `embedded_post_id`, `embedded_post_snapshot`, or `embedded_post_edit_id` keys (those are owned by the future `chat-embedded-posts` change and are out of scope for `chat-message-notification`). Forward-compat: future changes MAY add keys to `chat_message` body_data, but this change ships exactly the two-key shape `{conversation_id, preview}`.

#### Scenario: post_liked body_data shape
- **WHEN** Bob likes Alice's 180-char post
- **THEN** the `notifications.body_data` JSONB has exactly one key `post_excerpt` whose value is the first 80 code points of the post content

#### Scenario: post_replied body_data shape
- **WHEN** Bob replies "ayo ketemu" to Alice's post
- **THEN** the `body_data` JSONB has exactly two keys `reply_id` (UUID) AND `reply_excerpt` (string, the reply content since it's ≤ 80)

#### Scenario: followed body_data shape
- **WHEN** Bob follows Alice
- **THEN** the `body_data` JSONB is the empty object `{}`

#### Scenario: post_auto_hidden body_data shape
- **WHEN** the V9 auto-hide path flips a post via the 3-reporter threshold
- **THEN** the `body_data` JSONB has exactly one key `reason` with value `"auto_hide_3_reports"`

#### Scenario: chat_message body_data shape (text content)
- **WHEN** Bob successfully sends "halo Alice" to Alice in conversation X (Bob not shadow-banned, no block) AND the emit fires
- **THEN** the `notifications.body_data` JSONB has exactly two keys `conversation_id` (UUID string matching X) AND `preview` (string `"halo Alice"`)

#### Scenario: chat_message body_data shape (text > 80 code points)
- **WHEN** Bob successfully sends a 200-character message to Alice
- **THEN** the `body_data.preview` is the first 80 code points of the message content (the next 120 are NOT present)

#### Scenario: chat_message body_data shape (embedded-only, content NULL)
- **WHEN** an embedded-only `chat_messages` row is inserted (content NULL, embedded_post_snapshot non-null) AND the emit fires
- **THEN** the `body_data.preview` is JSON `null` (NOT `""`, NOT a placeholder string); the `body_data.conversation_id` is the conversation UUID

#### Scenario: Excerpt frozen at emit (source edit does not mutate notification)
- **WHEN** Bob likes Alice's post (excerpt captured) AND Alice later edits the post via the Premium edit feature
- **THEN** the `notifications.body_data.post_excerpt` on the already-written row is unchanged

#### Scenario: chat_message preview frozen at emit (later content change does not mutate notification)
- **GIVEN** Bob successfully sent "halo Alice" to Alice in conversation X; the resulting notification row has `body_data.preview = "halo Alice"`; `chat_messages.content` is later changed without a redaction
- **WHEN** Alice subsequently queries `GET /api/v1/notifications`
- **THEN** the returned `body_data.preview` is still `"halo Alice"` (frozen at emit time, not regenerated on read)

#### Scenario: chat_message preview is null once the message is redacted
- **GIVEN** the same notification row; an admin later redacts the message via the `admin-chat-message-redaction` capability's `POST /admin/chat-messages/{id}/redact` (simulated in test by a direct UPDATE of `redacted_at` and `redacted_by`)
- **WHEN** Alice subsequently queries `GET /api/v1/notifications`
- **THEN** the row is still in the list with the same `conversation_id` AND its `body_data.preview` is JSON `null`

#### Scenario: post_replied excerpt is null once the reply is deleted
- **GIVEN** Bob replied "ayo ketemu" to Alice's post; the notification row has `body_data.reply_excerpt = "ayo ketemu"`; Bob later deletes the reply
- **WHEN** Alice subsequently queries `GET /api/v1/notifications`
- **THEN** the row is still in the list with the same `reply_id` AND its `body_data.reply_excerpt` is JSON `null` AND the stored `body_data` is unchanged

#### Scenario: post_replied excerpt is null while moderation hides the reply
- **GIVEN** Bob replied "ayo ketemu" to Alice's post; the notification row has `body_data.reply_excerpt = "ayo ketemu"`; the reply is later hidden (`is_auto_hidden = TRUE`)
- **WHEN** Alice queries `GET /api/v1/notifications` while the reply is hidden, and again after moderation restores it
- **THEN** the row is in the list both times; its `body_data.reply_excerpt` is JSON `null` the first time AND "ayo ketemu" the second time

#### Scenario: post_replied excerpt is null while the reply's author is masked
- **GIVEN** Bob replied "ayo ketemu" to Alice's post; the notification row has `body_data.reply_excerpt = "ayo ketemu"`; afterwards Bob deletes their account, OR Bob is shadow-banned, OR Alice blocks Bob, OR Bob blocks Alice
- **WHEN** Alice queries `GET /api/v1/notifications`
- **THEN** the row is still in the list with the same `reply_id` AND its `body_data.reply_excerpt` is JSON `null` AND the stored `body_data` is unchanged

### Requirement: chat_message_redacted emit site and body_data shape

The `chat_message_redacted` notification type (already present in the V10 `type` CHECK catalog as a reserved emit site) SHALL be written by the `admin-chat-message-redaction` capability when an admin applies a chat-message redaction. Per the canonical V10 event-type catalog ([`docs/05-Implementation.md`](../../../../docs/05-Implementation.md) § Notifications Schema), each row SHALL have:

- `type = 'chat_message_redacted'`
- `actor_user_id = NULL` (system-originated; no user actor)
- `target_type = 'message'`, `target_id = <redacted message id>` (the canonical `(target_type, target_id)` addressing pair — matching the shipped `chat_message` notification's `target_type = 'message'` convention)
- `body_data = {"conversation_id": <UUID string>}` — **exactly one key**

`body_data` SHALL NOT carry the message `content`, the `redaction_reason`, any actor/admin identity, or `message_id` (the redacted message is the row's `target_id`; per the catalog rule "Do NOT duplicate `target_id` inside `body_data`", `conversation_id` is the only thing the outer pair cannot supply — it lets the client route without a second fetch). One row SHALL be written per **active** conversation participant (`conversation_participants WHERE conversation_id = … AND left_at IS NULL`).

The write SHALL use the **shipped admin notification pattern** — a raw in-transaction `INSERT INTO notifications (…)` mirroring `ReportResolutionRepository` / `UserModerationRepository` (which write `account_action_applied` the same way) — NOT the `NotificationEmitter` service path. Because it is a direct system INSERT (not a `NotificationEmitter` call site), no block-suppression or shadow-ban actor-masking applies, and the cross-capability shadow-ban rule (§ "NotificationEmitter write-path …") does not bind — both active participants are notified regardless of any block between them. This concerns the write; whether a row is listed, counted or exported follows § "Chat notifications follow the visibility of the chat message". Delivery is **in-app feed only** (no FCM push), consistent with the shipped admin `account_action_applied` notification (FCM push for admin-originated notifications is out of scope here).

This adds the `chat_message_redacted` shape to the catalog (which until now defined shapes only for the five written types). With this change the catalog's descriptive counts became 6 written / 7 reserved (the § "notifications table" + § "body_data shape per emitted type" wording was reworded to match at archive time).

#### Scenario: chat_message_redacted body_data shape
- **WHEN** a `chat_message_redacted` notification is written for a redaction of message `<M>` in conversation `<C>`
- **THEN** the row has `type = 'chat_message_redacted'`, `actor_user_id = NULL`, `target_type = 'message'`, `target_id = <M>` AND `body_data` is exactly `{"conversation_id": "<C>"}` (one key) — carrying no `content`, no `redaction_reason`, no `message_id`, no actor identity

#### Scenario: System row reaches both participants despite a block
- **GIVEN** two active participants with a `user_blocks` row between them
- **WHEN** a redaction of a message in their conversation is applied
- **THEN** a `chat_message_redacted` row is written for EACH active participant (the direct system INSERT applies no block-suppression)

#### Scenario: One row per active participant (left participant excluded)
- **GIVEN** a conversation with two active participants AND one whose `conversation_participants.left_at IS NOT NULL`
- **WHEN** a redaction of a message in that conversation is applied
- **THEN** `chat_message_redacted` rows are written only for the two active participants (none for the left participant)

#### Scenario: Admin-originated redaction notification is not FCM-pushed
- **WHEN** a `chat_message_redacted` notification is written
- **THEN** it appears in the recipients' in-app `GET /api/v1/notifications` feed (as long as the message is in their thread) AND no FCM push is dispatched for it (matching the shipped admin `account_action_applied` behavior)

### Requirement: 90-day retention documented (enforcement shipped in scheduled-retention-cleanup)

The V10 migration SHALL include a `COMMENT ON TABLE notifications IS 'Per-user notification feed; 90-day retention policy; purge worker lands in the Phase 3.5 admin-panel change.'` (the historical V10 comment is immutable and retained as-is). Enforcement is now implemented by the [`scheduled-retention-cleanup`](../../specs/scheduled-retention-cleanup/spec.md) worker (`POST /internal/cleanup`), which executes `DELETE FROM notifications WHERE created_at < NOW() - INTERVAL '90 days'` on its scheduled run. V10 itself does NOT include a purge worker.

#### Scenario: Retention comment present after V10
- **WHEN** querying `obj_description('public.notifications'::regclass, 'pg_class')`
- **THEN** the returned comment contains both the phrases `90-day` AND `purge`

### Requirement: notifications.type enum extended with `appeal_decided` (V40)

Migration `V40__notifications_type_appeal_decided.sql` SHALL extend the `notifications.type` CHECK enum with the value `appeal_decided`, raising the allowed set to 14 values: `post_liked`, `post_replied`, `followed`, `chat_message`, `subscription_billing_issue`, `subscription_expired`, `post_auto_hidden`, `account_action_applied`, `data_export_ready`, `chat_message_redacted`, `privacy_flip_warning`, `username_release_scheduled`, `apple_relay_email_changed`, `appeal_decided`. Because the V10 enum is an inline column CHECK (auto-named `notifications_type_check`), the migration SHALL perform one `ALTER TABLE notifications DROP CONSTRAINT IF EXISTS notifications_type_check, ADD CONSTRAINT notifications_type_check CHECK (type IN ( … 14 values … ))` — atomic, so the constraint is never absent to a concurrent session, and re-runnable. The extension is additive: existing rows are untouched and all 13 previously-valid values continue to pass, so the V10 scenarios remain valid. The `NotificationType` enum (`core/data`) SHALL carry the matching `APPEAL_DECIDED("appeal_decided")` value so the list read path (which filters `type IN (NotificationType.entries)`) returns the new rows.

#### Scenario: appeal_decided insert succeeds after V40
- **WHEN** an INSERT supplies `type = 'appeal_decided'` against a DB migrated to V40
- **THEN** the INSERT succeeds

#### Scenario: All fourteen type values are accepted after V40
- **WHEN** an INSERT supplies `type` from any of the fourteen values
- **THEN** the INSERT succeeds

#### Scenario: Out-of-enum type still rejected after V40
- **WHEN** an INSERT supplies `type = 'post_shared'` against a DB migrated to V40
- **THEN** the INSERT fails with SQLSTATE `23514` (the extension added only `appeal_decided`)

#### Scenario: Pre-V40 rows remain valid
- **WHEN** the V40 constraint swap runs against a DB that already holds `notifications` rows with any of the thirteen original type values
- **THEN** the swap succeeds AND all existing rows remain present and valid (no data rewrite)

### Requirement: appeal_decided emit site and body_data shape

The `appeal_decided` notification type SHALL be written by the `admin-appeal-review` capability when an admin applies an appeal decision (approve or reject). Each row SHALL have:

- `type = 'appeal_decided'`
- `actor_user_id = NULL` (system-originated; the deciding admin is not a `public.users` row)
- `target_type = 'appeal'`, `target_id = <decided appeal id>` (the canonical `(target_type, target_id)` deep-link addressing pair)
- `body_data = {"decision": "approved" | "rejected"}` — **exactly one key**

`body_data` SHALL NOT carry the free-text `decision_reason` (the appellant reads it through the own-appeal-status read), the appealed `action_type`, any admin identity, or the appeal id (it is the row's `target_id` — the catalog's "do not duplicate `target_id` inside `body_data`" rule). The write SHALL use the shipped admin notification pattern (a raw in-transaction `INSERT`, as for `account_action_applied` and `chat_message_redacted`) — NOT `NotificationEmitter` — so no block-suppression or shadow-ban actor-masking applies. Delivery is **in-app feed only**: no FCM push is dispatched for `appeal_decided`, and `PushCopy` carries no `appeal_decided` case. The row SHALL be returned by `GET /api/v1/notifications` and counted by `GET /api/v1/notifications/unread-count` like any other type.

#### Scenario: appeal_decided body_data shape
- **WHEN** an `appeal_decided` notification is written for the approval of appeal `<P>`
- **THEN** the row has `type = 'appeal_decided'`, `actor_user_id = NULL`, `target_type = 'appeal'`, `target_id = <P>` AND `body_data` is exactly `{"decision": "approved"}` (one key — no `decision_reason`, no `action_type`, no appeal id, no admin identity)

#### Scenario: appeal_decided row is returned by the list endpoint
- **GIVEN** user A has an unread `appeal_decided` notification
- **WHEN** A calls `GET /api/v1/notifications`
- **THEN** the response includes the row with `type = "appeal_decided"`, `target_type = "appeal"`, and `body_data.decision` AND `GET /api/v1/notifications/unread-count` counts it

#### Scenario: appeal_decided is not FCM-pushed
- **WHEN** an `appeal_decided` notification is written
- **THEN** it appears in the recipient's in-app `GET /api/v1/notifications` feed AND no FCM push is dispatched for it (matching the shipped admin `account_action_applied` / `chat_message_redacted` behavior)

### Requirement: List items carry a block- and shadow-ban-safe actor identity

Each `GET /api/v1/notifications` item SHALL carry the actor's CURRENT identity as `actor_username` and `actor_display_name`, resolved at READ time inside the same list SELECT (no per-row lookup — the page is one statement): `LEFT JOIN visible_users vu ON vu.id = n.actor_user_id AND NOT EXISTS (SELECT 1 FROM user_blocks WHERE (blocker_id = n.user_id AND blocked_id = vu.id) OR (blocker_id = vu.id AND blocked_id = n.user_id))`, projecting `vu.username` / `vu.display_name`. The identity SHALL NOT be snapshotted into `body_data` at emit time.

Both fields SHALL be null (omitted) together when one of the cases below holds. The identity join itself never drops a row, so pagination, `unread-count`, and mark-read do not depend on it. (Whether a chat row is listed at all is a separate rule: § "Chat notifications follow the visibility of the chat message".)
- the row is system/admin-originated (`actor_user_id IS NULL`);
- the actor is hard-deleted (`actor_user_id` already SET NULL by the FK);
- the actor is soft-deleted (`deleted_at IS NOT NULL`) or shadow-banned (`is_shadow_banned = TRUE`) — filtered by `visible_users`;
- a `user_blocks` row exists between the caller and the actor in EITHER direction (evaluated at read time, so a block created after the emit masks an existing row).

A suspended / banned actor (`is_banned = TRUE`, not shadow-banned, not deleted) SHALL still resolve — the same visibility the `user-profile-read` other-user read applies. `actor_user_id` is returned unchanged in every case.

#### Scenario: Visible actor's current identity is returned

- **GIVEN** Bob (username `bob_x`, display name `Bob Builder`) liked Alice's post AND no block exists between them
- **WHEN** Alice calls `GET /api/v1/notifications`
- **THEN** the `post_liked` item has `actor_user_id = Bob`, `actor_username = "bob_x"`, `actor_display_name = "Bob Builder"`

#### Scenario: Identity reflects a rename after the emit

- **GIVEN** Bob's notification row exists for Alice AND Bob's `display_name` is then changed to `Robert`
- **WHEN** Alice lists her notifications
- **THEN** the item's `actor_display_name` is `"Robert"` (read-time, not an emit-time snapshot)

#### Scenario: Shadow-banned actor is masked

- **GIVEN** a `followed` row for Alice whose actor Bob is then shadow-banned
- **WHEN** Alice lists her notifications
- **THEN** the row is returned AND it carries no `actor_username` and no `actor_display_name` AND `actor_user_id` is still Bob

#### Scenario: Soft-deleted actor is masked

- **GIVEN** a notification row for Alice whose actor Bob has `deleted_at` set
- **WHEN** Alice lists her notifications
- **THEN** the row is returned with no `actor_username` / `actor_display_name`

#### Scenario: Hard-deleted actor is masked

- **GIVEN** a notification row for Alice whose actor Bob is hard-deleted (FK sets `actor_user_id` NULL)
- **WHEN** Alice lists her notifications
- **THEN** the row is returned with no `actor_user_id`, no `actor_username`, no `actor_display_name`

#### Scenario: Recipient blocked the actor after the emit

- **GIVEN** a `post_liked` row for Alice from Bob AND Alice then blocks Bob
- **WHEN** Alice lists her notifications
- **THEN** the row is returned with no `actor_username` / `actor_display_name`

#### Scenario: Actor blocked the recipient after the emit

- **GIVEN** a `post_replied` row for Alice from Bob AND Bob then blocks Alice
- **WHEN** Alice lists her notifications
- **THEN** the row is returned with no `actor_username` / `actor_display_name`

#### Scenario: System-originated row has no identity

- **WHEN** Alice has an `appeal_decided` (or any `actor_user_id = NULL`) row
- **THEN** the item has no `actor_username` / `actor_display_name` AND is otherwise unchanged

#### Scenario: Suspended actor still resolves

- **GIVEN** a notification row for Alice whose actor Bob has `is_banned = TRUE` (not shadow-banned, not deleted) AND no block
- **WHEN** Alice lists her notifications
- **THEN** the item carries Bob's `actor_username` and `actor_display_name`

#### Scenario: A mixed page resolves in one statement with exact paging

- **GIVEN** Alice has 3 rows from 3 distinct visible actors, 1 `post_liked` row from a shadow-banned actor, and 1 system row
- **WHEN** Alice calls `GET /api/v1/notifications?limit=5`
- **THEN** all 5 rows are returned in `created_at DESC, id DESC` order with each visible actor's own identity on its row AND the masked/system rows carry none AND `next_cursor` is null

### Requirement: Chat notifications follow the visibility of the chat message

A `chat_message` or `chat_message_redacted` notification SHALL be part of the recipient's notifications only while the recipient can see the message it is about in the conversation thread (for `chat_message`: operator decision 2026-12-23; for `chat_message_redacted` and the mark-read endpoints: design decision of `read-surface-visibility-alignment`). The test is the sender rule of the thread itself (`chat-conversations` § "List-messages endpoint"): the message is the recipient's own, or its sender is not currently shadow-banned. Only the sender is tested, not whether the recipient still takes part in the conversation. The sender is `actor_user_id` for `chat_message`, and the `sender_id` of the message in `target_id` for `chat_message_redacted` (which has no actor).

- **One rule, every read.** The rule SHALL be one shared SQL predicate over raw `users` (not `visible_users`), used by `GET /notifications` (with and without `unread=true`), `GET /notifications/unread-count`, `PATCH /notifications/:id/read`, `PATCH /notifications/read-all`, and the notifications category of the data export (`account-data-export`). For each of them a left-out row does not exist.
- **In the query.** The rule SHALL be applied in the SQL statement, before `LIMIT`, so a page holds `limit` rows whenever that many remain, and `next_cursor` stays exact.
- **Current state only.** Nothing is written: the row keeps its `created_at` and `read_at`, and is back with both as soon as the message is visible again.
- **Deleted senders.** A deleted account's messages stay in the thread, so its notifications stay too (without a name, see "List items carry a block- and shadow-ban-safe actor identity").
- **Only these two types.** Every other type SHALL be returned as before, whatever the actor's state. The recipient's own state SHALL NOT matter.

#### Scenario: A chat notification leaves and returns with the message
- **GIVEN** Alice has an unread `chat_message` row from Bob
- **WHEN** Bob becomes shadow-banned, and later is not shadow-banned any more
- **THEN** in between, the row is absent from `GET /notifications` and `GET /notifications?unread=true`, as Bob's message is absent from the thread AND afterwards it is back with its original `created_at`, still unread

#### Scenario: The unread count equals the unread list
- **GIVEN** Alice has unread `chat_message` rows from a visible, a shadow-banned and a deleted sender, plus an unread `post_liked` row from a shadow-banned liker
- **WHEN** Alice reads `GET /notifications/unread-count` and `GET /notifications?unread=true`
- **THEN** the count is 3 AND it equals the number of listed rows

#### Scenario: Pages stay full across a left-out row
- **GIVEN** Alice has 5 rows, newest first, of which the 2nd and the 4th are `chat_message` rows from a shadow-banned sender
- **WHEN** Alice pages with `limit=2`
- **THEN** page 1 holds the 1st and 3rd row with a `next_cursor`, page 2 holds the 5th row, and `next_cursor` is null

#### Scenario: A deleted sender's chat notifications stay
- **GIVEN** Alice has a `chat_message` row from Bob AND Bob has `deleted_at` set and is not shadow-banned
- **WHEN** Alice lists her notifications
- **THEN** the row is returned without an actor name AND `unread-count` counts it

#### Scenario: A redaction notice follows the redacted message
- **GIVEN** an admin redacted a message Bob sent to Alice, so both have a `chat_message_redacted` row, AND Bob is then shadow-banned
- **WHEN** Alice and Bob each list their notifications
- **THEN** Alice's row is absent (the redacted message is absent from her thread) AND Bob's row is present (it is in his) AND Alice's row is back once Bob is not shadow-banned any more

#### Scenario: Marking read covers what the recipient sees
- **GIVEN** Alice has one unread `post_liked` row and one unread `chat_message` row from Bob, who is shadow-banned
- **WHEN** Alice calls `PATCH /notifications/<the chat row>/read` and then `PATCH /notifications/read-all`
- **THEN** the first response is HTTP 404 `not_found` AND the second is `{marked_read: 1}` AND once Bob is not shadow-banned any more, the chat row is back and still unread

#### Scenario: The recipient's own state does not matter
- **GIVEN** Alice is shadow-banned AND has `chat_message` rows from a visible sender
- **WHEN** Alice lists her notifications
- **THEN** all rows are returned AND `unread-count` counts them

