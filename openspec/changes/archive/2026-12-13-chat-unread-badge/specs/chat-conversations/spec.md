## ADDED Requirements

### Requirement: Conversation unread count

Every conversation row that `GET /api/v1/conversations` and `GET /api/v1/conversations/{conversation_id}` return SHALL carry an item-level integer `unread_count`, computed in the same SQL statement as the row (no per-row query). It is the number of messages in the conversation that satisfy ALL of:
- `sender_id` ≠ the caller (in a 1:1 conversation, the partner; the caller's own messages never count);
- `redacted_at IS NULL` (a moderator-redacted message never counts);
- `created_at > ` the caller's `conversation_participants.last_read_at`, or any `created_at` while that value is NULL (never marked read).

The bound SHALL be written `created_at > COALESCE(last_read_at, '-infinity')` so `chat_messages_conv_idx (conversation_id, created_at DESC)` serves it as a range; an `IS NULL OR` form would scan the whole history of a caught-up conversation. The partner SHALL be matched as `sender_id <> caller` (one other sender in a 1:1 conversation), so the plan never uses `chat_messages_sender_idx` and the walk never spans the partner's messages in other conversations.

`unread_count` SHALL be `0` when either of these holds:
- A `user_blocks` row exists in EITHER direction between the caller and the partner. The query SHALL use the canonical bidirectional pair (`blocker_id = caller AND blocked_id = partner` OR `blocker_id = partner AND blocked_id = caller`). The conversation row itself still surfaces, per § "List-conversations endpoint".
- The partner has `is_shadow_banned = TRUE`. This is the same raw-`users` predicate the list-messages read uses to hide that sender, so the count never exceeds what the thread shows the caller.

The count SHALL be capped at 100: a value of 100 means "100 or more". The partner's own `last_read_at` SHALL NOT appear in any response.

#### Scenario: Partner messages after last_read_at are counted

- **GIVEN** A and B in conversation X, A's `last_read_at = T`, and B sent 2 messages before T and 3 after T
- **WHEN** A lists conversations
- **THEN** X's `unread_count` is 3

#### Scenario: A never-read conversation counts every partner message

- **GIVEN** A's `last_read_at` in X is NULL and B sent 4 messages
- **WHEN** A lists conversations
- **THEN** X's `unread_count` is 4

#### Scenario: The caller's own messages never count

- **GIVEN** A's `last_read_at` in X is NULL, A sent 5 messages and B sent none
- **WHEN** A lists conversations
- **THEN** X's `unread_count` is 0, AND for B the same conversation's `unread_count` is 5

#### Scenario: A redacted partner message is not counted

- **GIVEN** B sent 3 messages after A's `last_read_at`, one of which has `redacted_at` set
- **WHEN** A lists conversations
- **THEN** X's `unread_count` is 2

#### Scenario: A block in either direction zeroes the count but keeps the row

- **GIVEN** B sent 3 messages after A's `last_read_at`, and a `user_blocks` row A→B (or B→A) exists
- **WHEN** A lists conversations
- **THEN** X is in the list AND its `unread_count` is 0

#### Scenario: A shadow-banned partner contributes no unread count

- **GIVEN** B sent 3 messages after A's `last_read_at` and B has `is_shadow_banned = TRUE`
- **WHEN** A lists conversations
- **THEN** X is in the list (partner masked to `akun_dihapus`) AND its `unread_count` is 0

#### Scenario: A shadow-banned caller still sees an unbanned partner's unread messages

- **GIVEN** A has `is_shadow_banned = TRUE`, B does not, and B sent 2 messages after A's `last_read_at`
- **WHEN** A lists conversations
- **THEN** X's `unread_count` is 2

#### Scenario: The count is capped at 100

- **GIVEN** B sent 120 messages after A's `last_read_at`
- **WHEN** A lists conversations
- **THEN** X's `unread_count` is 100

#### Scenario: The count reads only the caller's last_read_at

- **GIVEN** B marked X read (B's `last_read_at` set to now) and B sent 2 messages after A's `last_read_at`
- **WHEN** A lists conversations
- **THEN** X's `unread_count` is 2 (B's read state has no effect on A's count) AND no response field carries B's `last_read_at`

#### Scenario: The unread bound is served by the index

- **WHEN** the list SELECT is planned (EXPLAIN, sequential scans disabled)
- **THEN** the unread subquery's `created_at > COALESCE(last_read_at, '-infinity')` bound appears in an index condition on `chat_messages_conv_idx` AND no filter references `last_read_at` AND `chat_messages_sender_idx` is not used

### Requirement: Mark-conversation-read endpoint

`PATCH /api/v1/chat/{conversation_id}/read` SHALL be authenticated. It SHALL set the caller's own row with one statement: `UPDATE conversation_participants SET last_read_at = GREATEST(last_read_at, NOW()) WHERE conversation_id = :id AND user_id = :caller AND left_at IS NULL`. The value never moves backwards and a NULL value becomes `NOW()`. The request takes no body.

Response mapping:
- One row updated → `204 No Content`.
- Zero rows updated (unknown conversation, a conversation the caller never joined, or one the caller has left) → the same bodiless `404 Not Found`, so the call does not reveal whether the conversation exists.
- A non-UUID `conversation_id` → `400 Bad Request` with `error.code = "invalid_uuid"`.
- An unauthenticated call → `401 Unauthorized`.

The endpoint SHALL NOT check `user_blocks`: marking one's own history read is permitted after a block. It SHALL NOT write any other participant's row, publish a realtime broadcast, or emit a notification. It is idempotent: repeating it leaves the conversation read.

#### Scenario: Marking read zeroes the caller's unread count

- **GIVEN** B sent 3 messages to A in X and A's `unread_count` for X is 3
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** the response is `204` with an empty body AND A's next `GET /api/v1/conversations` shows X with `unread_count = 0`

#### Scenario: A partner message after the mark counts again

- **GIVEN** A marked X read
- **WHEN** B sends 1 more message, then A lists conversations
- **THEN** X's `unread_count` is 1

#### Scenario: Marking read is idempotent and monotonic

- **GIVEN** A marked X read at time T1
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read` again
- **THEN** the response is `204` AND A's `last_read_at` is ≥ T1

#### Scenario: Only the caller's row is written

- **GIVEN** A and B in X with B's `last_read_at` NULL
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** A's `last_read_at` is set AND B's `last_read_at` is still NULL

#### Scenario: Marking read is allowed after a block

- **GIVEN** a `user_blocks` row B→A exists for conversation X's participants
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** the response is `204`

#### Scenario: Non-participant, left participant and unknown id all get 404

- **GIVEN** conversation X between B and C, and conversation Y where A's row has `left_at` set
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`, `PATCH /api/v1/chat/{Y}/read`, and `PATCH /api/v1/chat/<random uuid>/read`
- **THEN** each response is `404 Not Found` with an empty body AND no `conversation_participants` row changed

#### Scenario: Malformed id and unauthenticated calls are rejected

- **WHEN** the route is called with `conversation_id = not-a-uuid`, OR without an Authorization header
- **THEN** the responses are `400 Bad Request` (`invalid_uuid`) and `401 Unauthorized` respectively

### Requirement: PATCH /api/v1/chat/{conversation_id}/read is NOT rate-limited at the per-endpoint layer

The mark-conversation-read endpoint MUST NOT call `RateLimiter.tryAcquire`. It is an UPDATE of the caller's own participant row, idempotent in effect, with no fan-out (no notification, no broadcast, no other user's row), like `PATCH /api/v1/notifications/{id}/read`. Each call writes that one row (a primary-key update), even when nothing is unread; the blast radius stays the caller's own row.

#### Scenario: Mark-read unaffected by the daily chat send cap

- **WHEN** Free caller A is at slot 51 of the daily send cap AND calls `PATCH /api/v1/chat/{X}/read` on an active conversation
- **THEN** the response is `204` AND no rate-limiter check occurred

## MODIFIED Requirements

### Requirement: List-conversations endpoint

`GET /api/v1/conversations` SHALL be authenticated. It SHALL return a cursor-paginated list of conversations the caller is an active participant in (`conversation_participants.user_id = caller AND left_at IS NULL`), ordered by `last_message_at DESC NULLS LAST, created_at DESC`. Each row SHALL include the conversation id, `created_at`, `last_message_at`, the caller's item-level `unread_count` (per § "Conversation unread count"), and the OTHER participant's profile fields `id`, `username`, `display_name`, `is_premium` sourced via **LEFT JOIN `visible_users`** with `COALESCE` to placeholder values (`username = 'akun_dihapus'`, `display_name = 'Akun Dihapus'`, `is_premium = FALSE`) for partners that are shadow-banned or otherwise filtered out by `visible_users` — the conversation row SHALL surface even when the partner is shadow-banned. **The list-conversations query SHALL NOT exclude conversations based on `user_blocks` in either direction** — per the canonical block-aware-chat contract at [`docs/02-Product.md`](../../../../docs/02-Product.md), "Existing conversations remain visible in history" applies symmetrically to the list view AND the messages view; only `POST /api/v1/conversations` (create) and `POST /api/v1/chat/{id}/messages` (send) enforce the bidirectional block. The query site SHALL carry the annotation `// @allow-no-block-exclusion: chat-history-readable-after-block` to suppress `BlockExclusionJoinRule` on the partner-lookup join, matching the carve-out applied to list-messages and send-message participant-lookup queries. Default page size 50; query parameter `?cursor` accepts an opaque cursor token. Malformed cursor tokens SHALL be rejected with `400 Bad Request`. Unauthenticated calls SHALL be rejected with `401 Unauthorized`.

#### Scenario: Caller sees their active conversations
- **GIVEN** A is an active participant in conversations X, Y, Z with last_message_at descending Z > Y > X
- **WHEN** A calls `GET /api/v1/conversations`
- **THEN** the response is `200 OK` with a list ordered Z, Y, X

#### Scenario: Empty conversation (no messages yet) appears at the bottom
- **GIVEN** A has conversation X with `last_message_at = NULL` and conversation Y with `last_message_at = recent`
- **WHEN** A calls `GET /api/v1/conversations`
- **THEN** Y appears before X in the list (NULLS LAST ordering)

#### Scenario: Conversation where caller has left does not surface
- **GIVEN** A's row in conversation X has `left_at != NULL`
- **WHEN** A calls `GET /api/v1/conversations`
- **THEN** X is not in the list

#### Scenario: Other-participant profile masks shadow-banned partner
- **GIVEN** A is a participant in conversation X with B; B has `is_shadow_banned = TRUE`
- **WHEN** A calls `GET /api/v1/conversations`
- **THEN** X is in the list, AND the partner profile fields are `username = 'akun_dihapus'`, `display_name = 'Akun Dihapus'`, `is_premium = FALSE` (the COALESCE-to-placeholder masks B's profile while keeping the conversation row visible)

#### Scenario: Conversation where partner has blocked caller still surfaces
- **GIVEN** A is a participant in conversation X with B; a `user_blocks` row exists with `blocker_id = B, blocked_id = A`
- **WHEN** A calls `GET /api/v1/conversations`
- **THEN** X IS in the response list — list-view does not enforce block exclusion (consistent with `docs/02-Product.md` "Existing conversations remain visible in history" and the list-messages history-readable-after-block contract)

#### Scenario: Conversation where caller has blocked partner still surfaces
- **GIVEN** A is a participant in conversation X with B; a `user_blocks` row exists with `blocker_id = A, blocked_id = B`
- **WHEN** A calls `GET /api/v1/conversations`
- **THEN** X IS in the response list — same canonical block-aware-chat contract; the partner profile fields are still rendered via `visible_users` (no special masking for the block, only for shadow-ban)

#### Scenario: Each row carries the caller's unread count
- **GIVEN** A and B are active participants in conversation X, B sent 3 messages after A's `last_read_at`
- **WHEN** A calls `GET /api/v1/conversations`
- **THEN** X's row carries `"unread_count": 3` at the item level, beside `conversation` and `partner`, AND the list is produced by one query (no per-row request)

#### Scenario: Malformed cursor returns 400
- **WHEN** A calls `GET /api/v1/conversations?cursor=not-a-base64-token`
- **THEN** the response is `400 Bad Request`

#### Scenario: Unauthenticated call rejected
- **WHEN** the endpoint is called without an Authorization header
- **THEN** the response is `401 Unauthorized`

#### Scenario: Cursor pagination is forward-only and stable
- **GIVEN** A has 100 conversations
- **WHEN** A fetches page 1 (size 50), then uses the returned cursor to fetch page 2 (size 50)
- **THEN** the union of the two pages is the full 100 conversations with no overlap and no gaps, ordered as defined

#### Scenario: Hard cap on page size
- **WHEN** A passes `?limit=500`
- **THEN** the response contains at most 100 rows (hard cap)

### Requirement: Get-conversation-by-id endpoint

`GET /api/v1/conversations/{conversation_id}` SHALL be authenticated. It SHALL return ONE conversation the caller is an active participant in, as the SAME nested list-item shape the list endpoint returns:
- `{ "conversation": { "id", "created_at", "last_message_at" }, "partner": { "id", "username", "display_name", "is_premium" }, "unread_count" }`.

The read SHALL be the List-conversations query narrowed to `c.id = :conversation_id`:
- The same `conversation_participants me` join (`me.user_id = caller AND me.left_at IS NULL`).
- The same `other` join (`other.user_id <> caller AND other.left_at IS NULL`).
- The same `LEFT JOIN visible_users` partner projection with the `COALESCE` placeholders (`'akun_dihapus'` / `'Akun Dihapus'` / `FALSE`).
- The same `unread_count` projection (§ "Conversation unread count").

Like the list, it SHALL NOT filter on `user_blocks` in either direction ("Existing conversations remain visible in history", `docs/02-Product.md`). The query site SHALL carry `// @allow-no-block-exclusion: chat-history-readable-after-block`.

Response mapping:
- An unknown conversation id, and a conversation the caller is not an active participant in (never joined, or `left_at` set), SHALL both produce the same bodiless `404 Not Found`. The read does not reveal whether the conversation exists.
- A non-UUID `conversation_id` SHALL produce `400 Bad Request`.
- An unauthenticated call SHALL produce `401 Unauthorized`.

The endpoint is read-only and SHALL NOT be rate-limited at the per-endpoint layer (parity with `GET /api/v1/conversations`).

#### Scenario: An active participant reads the conversation with its partner

- **GIVEN** A and B are active participants in conversation X
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** the response is `200` with `conversation.id = X` AND `partner.username` / `partner.display_name` / `partner.is_premium` are B's values (nested shape, snake_case keys) AND `unread_count` equals the value the list returns for X

#### Scenario: A shadow-banned partner is masked

- **GIVEN** A and B in conversation X, where B has `is_shadow_banned = TRUE`
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** the response is `200` with `partner.username = 'akun_dihapus'`, `partner.display_name = 'Akun Dihapus'`, `partner.is_premium = false`

#### Scenario: A block in either direction does not hide the conversation

- **GIVEN** A and B in conversation X, and a `user_blocks` row B→A (or A→B)
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** the response is `200` (chat history stays readable after a block)

#### Scenario: A non-participant, a left participant, and an unknown id all get 404

- **GIVEN** conversation X between B and C, and conversation Y where A's row has `left_at` set
- **WHEN** A calls `GET /api/v1/conversations/{X}`, `GET /api/v1/conversations/{Y}`, and `GET /api/v1/conversations/<random uuid>`
- **THEN** each response is `404 Not Found` with an empty body

#### Scenario: Malformed id and unauthenticated calls are rejected

- **WHEN** the route is called with `conversation_id = not-a-uuid`, OR without an Authorization header
- **THEN** the responses are `400 Bad Request` and `401 Unauthorized` respectively
