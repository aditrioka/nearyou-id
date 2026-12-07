## MODIFIED Requirements

### Requirement: GET /api/v1/notifications paginated list

A Ktor route SHALL be registered at `GET /api/v1/notifications` requiring Bearer JWT. Query parameters:
- `cursor` (optional, opaque base64url token) — if absent, return newest rows; if present, decode to the composite `(created_at, id)` keyset position and return rows strictly older than it. The token is an implementation detail (base64url-encoded JSON `{"c":"<ISO8601>","i":"<uuid>"}`, no padding); clients MUST treat it as opaque and echo the `next_cursor` value back verbatim. A token that fails to decode is rejected with 400 `invalid_cursor`.
- `limit` (optional int, default 20) — silently clamped to the inclusive range `[1, 50]` (a value below 1 clamps to 1, above 50 clamps to 50; a non-integer falls back to the default 20). Out-of-range values are NOT rejected.
- `unread` (optional bool, default false) — when `unread=true` (case-insensitive), additionally filter `read_at IS NULL`.

The handler MUST execute a single SELECT against `notifications` (LEFT JOINed to `visible_users` for the actor identity — see § "List items carry a block- and shadow-ban-safe actor identity"; the join MUST NOT filter or reorder outer rows) scoped `WHERE user_id = :caller AND type IN (<the known NotificationType wire values>) [AND read_at IS NULL] [AND (created_at, id) < (:cursorCreatedAt, :cursorId)] ORDER BY created_at DESC, id DESC LIMIT :limit + 1` (composite `(created_at, id)` keyset so rows sharing a `created_at` are neither skipped nor duplicated across pages; the `type` filter keeps LIMIT exact when a version-skewed row exists; the one extra row is a has-more probe and is never returned). The response body SHALL be `{items: NotificationDto[], next_cursor: string | null}` holding at most `limit` items, where `next_cursor` is the opaque token encoding the oldest returned item's `(created_at, id)` position when the probe found a further row, else `null` (so a page of exactly `limit` items with nothing older has `next_cursor = null`).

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

## ADDED Requirements

### Requirement: List items carry a block- and shadow-ban-safe actor identity

Each `GET /api/v1/notifications` item SHALL carry the actor's CURRENT identity as `actor_username` and `actor_display_name`, resolved at READ time inside the same list SELECT (no per-row lookup — the page is one statement): `LEFT JOIN visible_users vu ON vu.id = n.actor_user_id AND NOT EXISTS (SELECT 1 FROM user_blocks WHERE (blocker_id = n.user_id AND blocked_id = vu.id) OR (blocker_id = vu.id AND blocked_id = n.user_id))`, projecting `vu.username` / `vu.display_name`. The identity SHALL NOT be snapshotted into `body_data` at emit time.

Both fields SHALL be null (omitted) together — while the row itself is STILL returned, so pagination, `unread-count`, and mark-read are unaffected — when:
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

- **GIVEN** Alice has 3 rows from 3 distinct visible actors, 1 row from a shadow-banned actor, and 1 system row
- **WHEN** Alice calls `GET /api/v1/notifications?limit=5`
- **THEN** all 5 rows are returned in `created_at DESC, id DESC` order with each visible actor's own identity on its row AND the masked/system rows carry none AND `next_cursor` is null
