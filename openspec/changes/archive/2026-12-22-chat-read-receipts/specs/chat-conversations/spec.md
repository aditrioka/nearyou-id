## MODIFIED Requirements

### Requirement: Conversation schema

The system SHALL persist 1:1 conversations in three tables: `conversations`, `conversation_participants`, `chat_messages`. The schema SHALL match the canonical specification in [`docs/05-Implementation.md` § Direct Messaging Implementation](../../../../docs/05-Implementation.md) verbatim. The `redacted_by` admin-FK is shipped — V16 (`admin-schema-bootstrap`) ships the `admin_users` table AND backfills the FK via `ADD CONSTRAINT ... NOT VALID + VALIDATE CONSTRAINT`. The `embedded_post_edit_id` FK to `post_edits(id)` is also shipped — V37 (`chat-embedded-posts`) backfills it via the same `ADD CONSTRAINT ... NOT VALID + VALIDATE CONSTRAINT` pattern now that `post_edits` exists (V22), bringing the live DB in line with the canonical `chat_messages` schema. The `embedded_post_author_id` erasure-linkage column (FK to `users(id) ON DELETE SET NULL`) and its partial index are shipped by V38 (`embedded-snapshot-author-erasure`).

`conversations` columns: `id UUID PRIMARY KEY DEFAULT gen_random_uuid()`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`, `created_by UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT`, `last_message_at TIMESTAMPTZ NULL`.

`conversation_participants` columns: `conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE`, `user_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT`, `slot SMALLINT NOT NULL CHECK (slot IN (1, 2))`, `joined_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`, `left_at TIMESTAMPTZ NULL`, `last_read_at TIMESTAMPTZ NULL`, `receipt_read_at TIMESTAMPTZ NULL` (V51, `chat-read-receipts`: the reader's read cursor as shared with the other participant, moved only by mark-read while the reader's switch is on and no block exists). PRIMARY KEY `(conversation_id, user_id)`. UNIQUE INDEX `conv_slot_unique ON (conversation_id, slot) WHERE left_at IS NULL`. INDEX `(user_id) WHERE left_at IS NULL`. INDEX `(conversation_id)`.

`chat_messages` columns: `id UUID PRIMARY KEY DEFAULT gen_random_uuid()`, `conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE`, `sender_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT`, `content VARCHAR(2000) NULL`, `embedded_post_id UUID NULL REFERENCES posts(id) ON DELETE SET NULL`, `embedded_post_snapshot JSONB NULL`, `embedded_post_edit_id UUID NULL REFERENCES post_edits(id) ON DELETE SET NULL` (FK shipped via V37 `chat-embedded-posts`; the V14-era `COMMENT ON COLUMN` deferral text is removed and replaced with text describing the now-shipped FK relationship), `embedded_post_author_id UUID NULL REFERENCES users(id) ON DELETE SET NULL` (shipped via V38 `embedded-snapshot-author-erasure` — the share-time post author, used only to erase the snapshot's author identity on account-tombstone; never serialized to any client), `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`, `redacted_at TIMESTAMPTZ NULL`, `redacted_by UUID NULL REFERENCES admin_users(id) ON DELETE SET NULL` (FK shipped via V16 `admin-schema-bootstrap`; comment replaced from the V15-era deferral text), `redaction_reason TEXT NULL`. CHECKs: empty-message guard `(content IS NOT NULL OR embedded_post_id IS NOT NULL OR embedded_post_snapshot IS NOT NULL)`; redaction atomicity `((redacted_at IS NULL AND redacted_by IS NULL AND redaction_reason IS NULL) OR (redacted_at IS NOT NULL AND redacted_by IS NOT NULL))`; embedded-snapshot size guard `(embedded_post_snapshot IS NULL OR octet_length(embedded_post_snapshot::text) < 4096)` (shipped via V37 `chat-embedded-posts` to bound the Realtime broadcast payload). INDEXes: `(conversation_id, created_at DESC)`, `(sender_id, created_at DESC)`, `(redacted_by, redacted_at DESC) WHERE redacted_at IS NOT NULL`, `chat_messages_embedded_post_author_idx (embedded_post_author_id) WHERE embedded_post_author_id IS NOT NULL` (V38).

#### Scenario: Schema applies cleanly via Flyway
- **WHEN** the V15 migration runs against a database that has V1–V14 applied
- **THEN** the three tables, six indexes, and four CHECK constraints are created without error, and `flyway_schema_history` shows V15 as `success = true`

#### Scenario: V15 installs realtime RLS policy with corrected definition
- **WHEN** V15 has applied
- **THEN** the policy `participants_can_subscribe ON realtime.messages` is installed (V15 CREATEs it directly because V2's gated DO block was a no-op when V2 ran with no `conversation_participants` table); the policy body matches V2's intent EXCEPT the subscriber-side `AND NOT EXISTS (SELECT 1 FROM public.users WHERE id = cp.user_id AND is_shadow_banned = TRUE)` clause from V2 lines 81-84 is REMOVED — shadow-banned subscribers are allowed to subscribe to their own conversation realtime channels per the invisible-actor model

#### Scenario: Empty-message CHECK rejects fully empty INSERT
- **WHEN** an INSERT is attempted with `content IS NULL`, `embedded_post_id IS NULL`, AND `embedded_post_snapshot IS NULL`
- **THEN** the INSERT is rejected with a CHECK constraint violation; the row is not persisted

#### Scenario: Empty-message CHECK accepts snapshot-only row
- **WHEN** an INSERT has `content IS NULL`, `embedded_post_id IS NULL`, but `embedded_post_snapshot` populated (the canonical scenario where an embedded post was hard-deleted but the snapshot survives)
- **THEN** the INSERT succeeds

#### Scenario: Redaction atomicity CHECK rejects half-set state
- **WHEN** an UPDATE is attempted that sets `redacted_at` non-null but leaves `redacted_by NULL` (or vice versa)
- **THEN** the UPDATE is rejected with a CHECK constraint violation

#### Scenario: Redaction atomicity CHECK accepts redaction with NULL reason
- **WHEN** an UPDATE sets `redacted_at = NOW()`, `redacted_by = <admin_id>`, and leaves `redaction_reason NULL`
- **THEN** the UPDATE succeeds (the reason is optional free-text)

#### Scenario: Slot CHECK rejects out-of-range values
- **WHEN** an INSERT into `conversation_participants` has `slot = 3` (or 0, or NULL)
- **THEN** the INSERT is rejected with a CHECK constraint violation

#### Scenario: Slot partial unique blocks a third active participant
- **GIVEN** a conversation with two active participants (`slot = 1` and `slot = 2`, both `left_at IS NULL`)
- **WHEN** a third INSERT is attempted with `slot = 1` and `left_at IS NULL`
- **THEN** the INSERT is rejected with a unique constraint violation on `conv_slot_unique`

#### Scenario: redacted_by FK exists post-V16 and is validated
- **WHEN** the integration-test Kotest spec queries `pg_constraint` for `chat_messages` with `contype = 'f'` AND `conname = 'chat_messages_redacted_by_fkey'`
- **THEN** exactly one row is returned with `confrelid` referencing `admin_users` AND `confdeltype = 'n'` (`ON DELETE SET NULL`) AND `convalidated = true`

#### Scenario: redacted_by deferred-comment text removed post-V16
- **WHEN** querying `pg_description` for the `redacted_by` column of `chat_messages`
- **THEN** the comment does NOT contain the substring `'deferred to the Phase 3.5 admin-users migration'` AND describes the now-shipped FK relationship (mentions `admin_users(id)` AND `SET NULL`)

#### Scenario: embedded_post_edit_id FK is live and validated post-V37
- **WHEN** the integration-test Kotest spec queries `pg_constraint` for `chat_messages` with `contype = 'f'` looking for a FK on `embedded_post_edit_id`
- **THEN** exactly one row is returned with `confrelid` referencing `post_edits` AND `confdeltype = 'n'` (`ON DELETE SET NULL`) AND `convalidated = true`

#### Scenario: embedded_post_edit_id deferred-comment text removed post-V37
- **WHEN** querying `pg_description` for the `embedded_post_edit_id` column of `chat_messages`
- **THEN** the comment does NOT describe the FK as deferred AND describes the now-shipped FK relationship (mentions `post_edits(id)` AND `SET NULL`)

#### Scenario: embedded-snapshot size CHECK rejects an oversized snapshot
- **WHEN** an INSERT into `chat_messages` carries an `embedded_post_snapshot` whose `octet_length(::text)` is ≥ 4096
- **THEN** the INSERT is rejected with a CHECK constraint violation on the embedded-snapshot size guard

#### Scenario: redacted_by FK rejects INSERT with bogus admin_id
- **WHEN** an INSERT into `chat_messages` is attempted with `redacted_at` and `redaction_reason` set AND `redacted_by` set to a random UUID that does NOT exist in `admin_users(id)`
- **THEN** Postgres rejects the insert with a `foreign_key_violation` (SQLState `23503`) error referencing the `chat_messages_redacted_by_fkey` constraint

#### Scenario: embedded_post_author_id FK is live post-V38
- **WHEN** the integration-test Kotest spec queries `pg_constraint` for `chat_messages` with `contype = 'f'` looking for a FK on `embedded_post_author_id`
- **THEN** exactly one row is returned with `confrelid` referencing `users` AND `confdeltype = 'n'` (`ON DELETE SET NULL`) AND `convalidated = true`


#### Scenario: receipt_read_at exists post-V51
- **WHEN** the V51 migration has run
- **THEN** `conversation_participants` has a nullable `receipt_read_at TIMESTAMPTZ` column with no default AND every pre-existing row reads `NULL`

### Requirement: List-messages endpoint

`GET /api/v1/chat/{conversation_id}/messages` SHALL be authenticated. Unauthenticated calls SHALL be rejected with `401 Unauthorized`. A malformed `conversation_id` path parameter (not a parseable UUID) SHALL be rejected with `400 Bad Request`. An unknown but well-formed `conversation_id` (no row in `conversations`) SHALL be rejected with `404 Not Found`. The caller MUST be an active participant of the conversation (`conversation_participants.user_id = caller AND conversation_id = :conv_id AND left_at IS NULL`); a non-participant or `left_at != NULL` participant SHALL receive `403 Forbidden`. The response SHALL be a cursor-paginated list of `chat_messages` rows ordered by `(created_at DESC, id DESC)`, default 50/page, hard cap 100/page (a `?limit` value above 100 is silently clamped to 100, NOT 400). Malformed cursor tokens SHALL be rejected with `400 Bad Request`.

The response body SHALL be an object with `messages`, `next_cursor` and an optional `partner_read_through`. `partner_read_through` is defined in `chat-read-receipts` § "The message list carries how far your own messages were read, and nothing more": it is the `created_at` of the newest message the caller sent that the other participant has read, it is the same on every page of one conversation, and it is absent whenever no receipt applies. The other participant's `last_read_at` and `receipt_read_at` SHALL NOT be serialized.

The cursor SHALL be a base64-encoded JSON object with fields named `created_at` (ISO-8601 string) and `id` (UUID string).

**Shadow-ban filter on read path**: the query SHALL filter rows where the sender is shadow-banned UNLESS the sender is the viewer themselves. Concretely, the row is included iff `sender_id = :viewer OR NOT EXISTS (SELECT 1 FROM users u WHERE u.id = chat_messages.sender_id AND u.is_shadow_banned = TRUE)`. This implements the canonical invisible-actor shadow-ban model per `design.md` § D9 — a shadow-banned user always sees their own sent messages; non-banned viewers never see a shadow-banned sender's messages.

When `redacted_at IS NOT NULL` for a row, the response row SHALL set `content: null`, surface `redacted_at`, and the response field `redaction_reason` SHALL be absent from the JSON body (never serialized for the chat data plane). The original `content` value SHALL NOT be returned in any response shape.

The query SHALL read directly from raw `chat_messages` (this is a Repository own-content path explicitly allowed in the `CLAUDE.md` raw-`FROM` carve-out). The `BlockExclusionJoinRule` SHALL NOT auto-apply here — the canonical product spec at `docs/02-Product.md` requires that "Existing conversations remain visible in history" even after a block, so a NOT-IN `user_blocks` join would over-filter. The query site SHALL carry the annotation `// @allow-no-block-exclusion: chat-history-readable-after-block` to suppress the lint rule per `design.md` § D10.

#### Scenario: Active participant sees ordered messages
- **GIVEN** A is an active participant in conversation X with three messages M1 < M2 < M3 by `created_at`
- **WHEN** A calls `GET /api/v1/chat/X/messages`
- **THEN** the response is `200 OK` with `[M3, M2, M1]`

#### Scenario: Non-participant rejected
- **GIVEN** A is NOT a participant in conversation Y
- **WHEN** A calls `GET /api/v1/chat/Y/messages`
- **THEN** the response is `403 Forbidden`

#### Scenario: Left-participant rejected
- **GIVEN** A's row in conversation X has `left_at != NULL`
- **WHEN** A calls `GET /api/v1/chat/X/messages`
- **THEN** the response is `403 Forbidden`

#### Scenario: Unknown conversation id rejected
- **WHEN** A calls `GET /api/v1/chat/<uuid that is not in conversations>/messages`
- **THEN** the response is `404 Not Found`

#### Scenario: Redacted message returns NULL content + redacted_at
- **GIVEN** message M in conversation X has `redacted_at = T, redacted_by = admin1, redaction_reason = "spam"`
- **WHEN** an active participant calls `GET /api/v1/chat/X/messages`
- **THEN** M's response row has `content == null`, `redacted_at == T`, and the response shape does NOT include `redaction_reason`

#### Scenario: Cursor pagination by (created_at, id)
- **GIVEN** conversation X has 75 messages
- **WHEN** A fetches with `?limit=50`, then with the returned cursor and `?limit=50`
- **THEN** the union is the full 75 messages with no overlap and no gaps, ordered DESC by `(created_at, id)`

#### Scenario: Hard cap on page size
- **WHEN** A passes `?limit=500`
- **THEN** the response contains at most 100 rows (silent clamp; NOT a 400)

#### Scenario: Shadow-banned sender's messages hidden from non-banned viewer
- **GIVEN** conversation X has messages M1 (sender A, not banned) and M2 (sender B, where B has `is_shadow_banned = TRUE`)
- **WHEN** A calls `GET /api/v1/chat/X/messages`
- **THEN** M1 is in the response and M2 is NOT (the shadow-ban filter excludes B's messages from non-banned viewers)

#### Scenario: Shadow-banned sender sees their own messages
- **GIVEN** conversation X has messages M1 (sender A) and M2 (sender B); B has `is_shadow_banned = TRUE`
- **WHEN** B calls `GET /api/v1/chat/X/messages`
- **THEN** both M1 and M2 are in the response (B always sees their own messages — own-content carve-out applied per-row via the inline `sender_id = :viewer OR NOT EXISTS shadow-ban` filter)

#### Scenario: Block added after conversation creation does not hide history
- **GIVEN** A and B are active participants in conversation X with message history M1, M2, M3; THEN a `user_blocks` row is inserted (either direction)
- **WHEN** A calls `GET /api/v1/chat/X/messages`
- **THEN** the response is `200 OK` with M1, M2, M3 still readable — the block-aware-chat contract at `docs/02-Product.md` requires history visibility for both parties post-block

#### Scenario: Cursor boundary at tied created_at
- **GIVEN** conversation X has two messages M1 and M2 with identical `created_at` (DB-clock-tie scenario per `design.md` § D4); the page size is exactly 1
- **WHEN** A fetches page 1 with `?limit=1`, then page 2 using the returned cursor
- **THEN** M1 and M2 are split across the two pages with NO duplication and NO loss — the `(created_at DESC, id DESC)` composite cursor's `id` tiebreaker disambiguates the tied timestamps

#### Scenario: Malformed cursor returns 400
- **WHEN** A calls `GET /api/v1/chat/X/messages?cursor=not-a-base64-token`
- **THEN** the response is `400 Bad Request`

#### Scenario: Malformed UUID path parameter returns 400
- **WHEN** A calls `GET /api/v1/chat/not-a-uuid/messages`
- **THEN** the response is `400 Bad Request`

#### Scenario: Unauthenticated call rejected
- **WHEN** the endpoint is called without an Authorization header
- **THEN** the response is `401 Unauthorized`


#### Scenario: The list carries the partner read-through when receipts apply
- **GIVEN** A and B are active participants in X with both `read_receipts_enabled = TRUE`; A sent M1 and M2; B's `receipt_read_at` lies between M1's and M2's `created_at`
- **WHEN** A calls `GET /api/v1/chat/X/messages`
- **THEN** the body has `partner_read_through` equal to M1's `created_at` AND no key named `last_read_at` or `receipt_read_at`

#### Scenario: The list omits the field when no receipt applies
- **GIVEN** the same conversation with B's `read_receipts_enabled = FALSE`
- **WHEN** A calls `GET /api/v1/chat/X/messages`
- **THEN** the body has `messages` and no `partner_read_through` key

### Requirement: Mark-conversation-read endpoint

`PATCH /api/v1/chat/{conversation_id}/read` SHALL be authenticated. The request takes no body. In one transaction it SHALL lock the caller's own participant row and update it with one `UPDATE` statement whose `WHERE` stays `conversation_id = :id AND user_id = :caller AND left_at IS NULL`. The statement SHALL:
- set `last_read_at = GREATEST(last_read_at, NOW())`;
- set `receipt_read_at = GREATEST(receipt_read_at, NOW())` only when the caller's `read_receipts_enabled` is `TRUE` and no `user_blocks` row exists in either direction between the caller and the other participant, and otherwise leave `receipt_read_at` unchanged (`chat-read-receipts` § "The shared read cursor moves only while the reader shares receipts").

Neither value moves backwards. A NULL value becomes `NOW()` when it moves.

Response mapping:
- One row updated → `204 No Content`.
- Zero rows updated (unknown conversation, a conversation the caller never joined, or one the caller has left) → the same bodiless `404 Not Found`, so the call does not reveal whether the conversation exists.
- A non-UUID `conversation_id` → `400 Bad Request` with `error.code = "invalid_uuid"`.
- An unauthenticated call → `401 Unauthorized`.

The `204` SHALL NOT depend on `user_blocks`: marking one's own history read is permitted after a block, and only the shared cursor stays where it was. The endpoint SHALL NOT write any other participant's row and SHALL NOT emit a notification. It is idempotent: repeating it leaves the conversation read.

**Read-receipt publish.** In the same transaction the handler SHALL compute, from the caller's old and new `receipt_read_at`, the value the other participant would see: the largest `created_at` among the other participant's own messages with `created_at <=` that cursor. After the commit it SHALL call `ChatRealtimeClient.publishReadReceipt(conversationId, ReadReceiptBroadcast(conversationId, readerId = caller, readThrough = <new value>))` exactly once when all of these hold:
- the value changed and is non-null;
- no `user_blocks` row exists in either direction between the two participants. The query checks this itself rather than relying on the cursor having stayed put;
- the other participant's row has `left_at IS NULL`, the other participant is in `visible_users` (neither shadow-banned nor deleted), and their `read_receipts_enabled`, read through `visible_users`, is `TRUE`;
- the caller's principal has `isShadowBanned = FALSE` (the same principal field the send route's publish skip reads, with no extra `users` read for it).

Otherwise it SHALL NOT publish. A shadow-banned or deleted participant gets no live event. The value is computed over that participant's messages, which the reader never received, and the reader's own client also listens on the channel, so the event would tell the reader when the hidden participant wrote. A shadow-banned participant still sees receipts on their next message-list load (`chat-read-receipts`). A publish `Failure` or a thrown exception SHALL be handled per `chat-realtime-broadcast` § "Read-receipt event on the conversation channel" and SHALL NOT change the `204`.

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

- **GIVEN** A and B in X with B's `last_read_at` and `receipt_read_at` NULL
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** A's `last_read_at` is set AND B's `last_read_at` and `receipt_read_at` are still NULL

#### Scenario: Marking read is allowed after a block

- **GIVEN** a `user_blocks` row B→A exists for conversation X's participants, and A's `receipt_read_at` is T1
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** the response is `204` AND A's `last_read_at` moved AND A's `receipt_read_at` is still T1 AND `publishReadReceipt` was not invoked

#### Scenario: Non-participant, left participant and unknown id all get 404

- **GIVEN** conversation X between B and C, and conversation Y where A's row has `left_at` set
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`, `PATCH /api/v1/chat/{Y}/read`, and `PATCH /api/v1/chat/<random uuid>/read`
- **THEN** each response is `404 Not Found` with an empty body AND no `conversation_participants` row changed AND `publishReadReceipt` was not invoked

#### Scenario: Malformed id and unauthenticated calls are rejected

- **WHEN** the route is called with `conversation_id = not-a-uuid`, OR without an Authorization header
- **THEN** the responses are `400 Bad Request` (`invalid_uuid`) and `401 Unauthorized` respectively

#### Scenario: Reading a new partner message publishes once

- **GIVEN** A and B in X, both switches on, no block, B sent M1 and A's `receipt_read_at` is before M1
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** the response is `204` AND, after the commit, `publishReadReceipt` was invoked exactly once with `conversationId = X`, `readerId = A`, `readThrough = M1.created_at`

#### Scenario: A mark that moves nothing publishes nothing

- **GIVEN** the state right after the previous scenario
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read` again with no new message from B
- **THEN** the response is `204` AND `publishReadReceipt` was not invoked by this call

#### Scenario: No publish when the partner has receipts off

- **GIVEN** the first publish scenario's state, but B's `read_receipts_enabled` is `FALSE`
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** A's `receipt_read_at` moved AND `publishReadReceipt` was not invoked

#### Scenario: No publish and no shared move when the reader has receipts off

- **GIVEN** the first publish scenario's state, but A's `read_receipts_enabled` is `FALSE`
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** A's `last_read_at` moved AND A's `receipt_read_at` did not AND `publishReadReceipt` was not invoked

#### Scenario: No publish for a shadow-banned reader

- **GIVEN** the first publish scenario's state, but A's principal has `isShadowBanned = TRUE`
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** the response is `204` AND `publishReadReceipt` was not invoked

#### Scenario: The publish check refuses a blocked pair on its own

- **GIVEN** the repository's publish-target query, called directly with an old shared cursor before B's message M1 and a new one after it, and a `user_blocks` row between A and B (each direction as a separate case)
- **WHEN** it runs
- **THEN** it returns no publish target

#### Scenario: No publish when the partner has sent nothing

- **GIVEN** both switches on and B has sent no message in X
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read` and A's `receipt_read_at` moves
- **THEN** the response is `204` AND `publishReadReceipt` was not invoked

#### Scenario: A switch flip with no new message publishes nothing

- **GIVEN** both switches on, B sent M1, A marked X read (one publish), then A turned the switch off and on again
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read` with no new message from B
- **THEN** the response is `204` AND no further `publishReadReceipt` call was made

#### Scenario: The published value matches the next message list

- **GIVEN** a mark-read that published `read_through = R` to B
- **WHEN** B then lists the messages of X
- **THEN** the response's `partner_read_through` equals R

#### Scenario: No publish when the partner is shadow-banned or deleted

- **GIVEN** the first publish scenario's state, but B has `is_shadow_banned = TRUE` (and, as a separate case, `deleted_at` set)
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** the response is `204` AND `publishReadReceipt` was not invoked

#### Scenario: No publish when the partner has left

- **GIVEN** the first publish scenario's state, but B's participant row has `left_at` set
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** the response is `204` AND `publishReadReceipt` was not invoked

#### Scenario: A failed publish keeps the 204 and the write

- **GIVEN** the first publish scenario's state and a test double whose `publishReadReceipt` returns `PublishResult.Failure("simulated outage")`, and separately one that throws `IOException`
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read`
- **THEN** each response is `204` AND A's `last_read_at` and `receipt_read_at` are persisted AND the WARN line `chat_read_receipt_publish_failed` is logged

### Requirement: PATCH /api/v1/chat/{conversation_id}/read is NOT rate-limited at the per-endpoint layer

The mark-conversation-read endpoint MUST NOT call `RateLimiter.tryAcquire`. It updates the caller's own participant row (a primary-key update), is idempotent in effect, emits no notification and writes no other user's row, like `PATCH /api/v1/notifications/{id}/read`. Each call writes that one row, even when nothing is unread.

Its only fan-out is the `read_receipt` broadcast, and that fires only when the value the other participant sees moves. That value moves only past a message the other participant sent after the caller's previous shared cursor. So the read-receipt publishes in a conversation never outnumber the other participant's sends. Read receipts can at most double a conversation's broadcast traffic, and a Free sender's daily send cap bounds it further. Repeated calls that move nothing publish nothing.

#### Scenario: Mark-read unaffected by the daily chat send cap

- **WHEN** Free caller A is at slot 51 of the daily send cap AND calls `PATCH /api/v1/chat/{X}/read` on an active conversation
- **THEN** the response is `204` AND no rate-limiter check occurred

#### Scenario: Many marks publish at most once per new partner message

- **GIVEN** A and B in X with both switches on, and B sends 2 messages with A marking read after each
- **WHEN** A calls `PATCH /api/v1/chat/{X}/read` 10 more times
- **THEN** `publishReadReceipt` was invoked exactly 2 times in total
