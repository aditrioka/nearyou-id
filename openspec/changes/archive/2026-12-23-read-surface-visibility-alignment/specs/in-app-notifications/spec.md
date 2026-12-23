## ADDED Requirements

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

## MODIFIED Requirements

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
