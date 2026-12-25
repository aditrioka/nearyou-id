# chat-conversations Specification

## Purpose

The chat-conversations capability provides the 1:1 direct-messaging data plane: the `conversations`, `conversation_participants`, and `chat_messages` schema plus the REST endpoints to create-or-return a conversation, list conversations, list/send messages, and mark a conversation read. Each conversation row carries the caller's `unread_count` (partner messages after the caller's `last_read_at`, capped at 100; 0 under a block or a shadow-banned partner), and `PATCH /api/v1/chat/{id}/read` advances `last_read_at` monotonically. Mark-read also moves the shared receipt cursor `receipt_read_at` while the reader shares receipts and no block exists, and publishes a `read_receipt` event when the value the other person sees moves; the message list carries that value as `partner_read_through` (`chat-read-receipts`), never the other person's `last_read_at`. It also carries `last_message`, the newest message the caller can see in the thread (first 100 characters, own and removed flags; the text of a moderator-removed message never leaves the database). The list narrows by the partner's name or username with `?q=` (message text is not searched), and shows a conversation without messages only to the person who opened it. The by-id read (`GET /api/v1/conversations/{id}`) also carries the partner's city, computed by the same shared SQL fragment as the profile header (the newest visible post's city, with the block exclusion inside the fragment); the list never carries it. A slot-based partial unique index plus advisory locks enforce the 2-active-participant cap; bidirectional block checks gate conversation creation and message send while preserving existing chat history after a block; and shadow-banned senders persist their messages but are filtered from non-banned readers. Length guards (2000 chars on chat content) and a 3-column redaction-atomicity CHECK lock the moderation contract at the schema level.
## Requirements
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

### Requirement: Slot-race serialization via two advisory locks

The system SHALL serialize concurrent conversation creation for the same canonical-ordered user pair via a per-user-pair advisory lock at create-or-return time, AND serialize concurrent slot assignment within an existing conversation via a per-conversation advisory lock at participant-insert time.

The user-pair lock key SHALL be derived as `hashtext(LEAST(:caller_id, :recipient_id)::text || ':' || GREATEST(:caller_id, :recipient_id)::text)`. The per-conversation lock key SHALL be derived as `hashtext(:conversation_id::text)` per [`docs/05-Implementation.md:1252`](../../../../docs/05-Implementation.md). Both locks SHALL be taken via `pg_advisory_xact_lock(...)` so they release at transaction commit/rollback.

#### Scenario: Concurrent create-or-return for the same pair produces one conversation
- **GIVEN** ten concurrent `POST /api/v1/conversations { recipient_user_id: B }` calls from caller A AND ten concurrent `POST /api/v1/conversations { recipient_user_id: A }` calls from caller B (twenty total, all targeting the canonical pair (A, B))
- **WHEN** the calls execute against the running backend
- **THEN** exactly one row in `conversations` exists for the (A, B) pair, exactly two rows in `conversation_participants` exist (one for A with `slot = 1`, one for B with `slot = 2`, or symmetric), and all twenty responses return either `200 OK` or `201 Created` with the same `conversation_id`

#### Scenario: Per-conversation lock held during participant insert
- **WHEN** the create-or-return path INSERTs the two participant rows
- **THEN** the surrounding transaction has called `pg_advisory_xact_lock(hashtext(:conversation_id::text))` before the first participant INSERT

#### Scenario: User-pair lock keyed on canonical-ordered pair
- **WHEN** the user-pair lock is taken
- **THEN** the input to `hashtext` is exactly `LEAST(caller, recipient)::text || ':' || GREATEST(caller, recipient)::text` (canonical-ordered, colon-separated)

### Requirement: Create-or-return endpoint

`POST /api/v1/conversations` SHALL be authenticated. The body SHALL be `{ recipient_user_id: <uuid> }`. The response SHALL be:
- `201 Created` with the conversation row + both participant rows when a new conversation is created.
- `200 OK` with the existing conversation row + both participant rows when an existing conversation between the canonical pair is returned (idempotent). The status-code differential between 201 (new) and 200 (existing) is the ONLY observable difference between the two cases and is part of the contract.
- `403 Forbidden` with the user-facing string `"Tidak dapat mengirim pesan ke user ini"` when EITHER direction in `user_blocks` between caller and recipient exists.
- `400 Bad Request` when `recipient_user_id == caller_user_id` (self-DM rejected) — the self-DM check SHALL run BEFORE the user-pair advisory lock is acquired.
- `404 Not Found` when the recipient user does not exist in `users` (raw lookup, NOT `visible_users` — the recipient-existence check SHALL NOT leak shadow-ban state via a 201/404 differential).

The endpoint SHALL take the user-pair advisory lock for the duration of the create-or-return transaction (after the self-DM check).

#### Scenario: First call between two users creates a conversation
- **GIVEN** users A and B with no prior conversation between them and no `user_blocks` row in either direction
- **WHEN** A calls `POST /api/v1/conversations { recipient_user_id: B }`
- **THEN** the response status is `201 Created` (specifically 201, not 200) with a conversation row + two participant rows (A `slot = 1`, B `slot = 2`)

#### Scenario: Second call between the same pair returns the existing conversation
- **GIVEN** an existing conversation X between A and B with no participant having `left_at != NULL`
- **WHEN** A or B calls `POST /api/v1/conversations` for the canonical pair
- **THEN** the response status is `200 OK` (specifically 200, not 201) with the conversation row of X (same `id` as the first creation)

#### Scenario: Block in either direction rejects create
- **GIVEN** a `user_blocks` row with `blocker_id = A, blocked_id = B`
- **WHEN** A calls `POST /api/v1/conversations { recipient_user_id: B }`
- **THEN** the response is `403 Forbidden` with body `{ "error": "Tidak dapat mengirim pesan ke user ini" }`

#### Scenario: Block in the reverse direction rejects create
- **GIVEN** a `user_blocks` row with `blocker_id = B, blocked_id = A`
- **WHEN** A calls `POST /api/v1/conversations { recipient_user_id: B }`
- **THEN** the response is `403 Forbidden` with body `{ "error": "Tidak dapat mengirim pesan ke user ini" }`

#### Scenario: Self-DM rejected
- **WHEN** A calls `POST /api/v1/conversations { recipient_user_id: A }`
- **THEN** the response is `400 Bad Request`

#### Scenario: Recipient does not exist
- **WHEN** A calls `POST /api/v1/conversations { recipient_user_id: <uuid that is not in users> }`
- **THEN** the response is `404 Not Found`

#### Scenario: Recipient is shadow-banned does NOT 404 (no shadow-ban oracle)
- **GIVEN** B exists in `users` with `is_shadow_banned = TRUE`
- **WHEN** A (not shadow-banned) calls `POST /api/v1/conversations { recipient_user_id: B }`
- **THEN** the response is `201 Created` (or `200 OK` if a conversation already existed) — NOT 404. The recipient-existence check reads RAW `users`, not `visible_users`, so shadow-ban state is not leaked via a 201/404 differential.

#### Scenario: Self-DM check happens before lock acquisition
- **WHEN** A calls `POST /api/v1/conversations { recipient_user_id: A }`
- **THEN** the response is `400 Bad Request` AND no `pg_advisory_xact_lock` for the user-pair lock-key has been acquired in the request transaction (verifiable via `pg_locks` introspection on a separate connection in tests)

#### Scenario: Unauthenticated call rejected
- **WHEN** the endpoint is called without an Authorization header
- **THEN** the response is `401 Unauthorized`

### Requirement: List-conversations endpoint

`GET /api/v1/conversations` SHALL be authenticated. It SHALL return a cursor-paginated list of conversations the caller is an active participant in (`conversation_participants.user_id = caller AND left_at IS NULL`), ordered by `last_message_at DESC NULLS LAST, created_at DESC`. Each row SHALL include the conversation id, `created_at`, `last_message_at`, the caller's item-level `unread_count` (per § "Conversation unread count"), the optional item-level `last_message` (per § "Conversation last-message preview"), and the OTHER participant's profile fields `id`, `username`, `display_name`, `is_premium` sourced via **LEFT JOIN `visible_users`** with `COALESCE` to placeholder values (`username = 'akun_dihapus'`, `display_name = 'Akun Dihapus'`, `is_premium = FALSE`) for partners that are shadow-banned or otherwise filtered out by `visible_users` — the conversation row SHALL surface even when the partner is shadow-banned. **The list-conversations query SHALL NOT exclude conversations based on `user_blocks` in either direction** — per the canonical block-aware-chat contract at [`docs/02-Product.md`](../../../../docs/02-Product.md), "Existing conversations remain visible in history" applies symmetrically to the list view AND the messages view; only `POST /api/v1/conversations` (create) and `POST /api/v1/chat/{id}/messages` (send) enforce the bidirectional block. The query site SHALL carry the annotation `// @allow-no-block-exclusion: chat-history-readable-after-block` to suppress `BlockExclusionJoinRule` on the partner-lookup join, matching the carve-out applied to list-messages and send-message participant-lookup queries. Default page size 50; query parameter `?cursor` accepts an opaque cursor token, and `?q` filters by partner name (per § "Conversation search by partner name"). A conversation with no messages (`last_message_at IS NULL`) SHALL be listed only for the participant who created it (`conversations.created_by = caller`): opening a chat without writing leaves no row in the other participant's list. Malformed cursor tokens SHALL be rejected with `400 Bad Request`. Unauthenticated calls SHALL be rejected with `401 Unauthorized`.

#### Scenario: Caller sees their active conversations
- **GIVEN** A is an active participant in conversations X, Y, Z with last_message_at descending Z > Y > X
- **WHEN** A calls `GET /api/v1/conversations`
- **THEN** the response is `200 OK` with a list ordered Z, Y, X

#### Scenario: Empty conversation (no messages yet) appears at the bottom
- **GIVEN** A created conversation X, which has `last_message_at = NULL`, and conversation Y with `last_message_at = recent`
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

#### Scenario: An empty conversation is listed only for its creator
- **GIVEN** A opened a conversation X with B (`created_by = A`) and nobody has sent a message
- **WHEN** A and B each call `GET /api/v1/conversations`
- **THEN** X is in A's list AND X is NOT in B's list

#### Scenario: The first message lists the conversation for the other participant
- **GIVEN** an empty conversation X created by A, absent from B's list
- **WHEN** A sends a message in X through `POST /api/v1/chat/{X}/messages`, then B calls `GET /api/v1/conversations`
- **THEN** X is in B's list

#### Scenario: Hidden empty conversations do not break paging
- **GIVEN** A has 3 conversations with messages and 5 empty ones, of which A created 3
- **WHEN** A pages through the list with `?limit=2` until no cursor is returned
- **THEN** the union is exactly the 3 conversations with messages and the 3 empty conversations A created, with no overlap and no gap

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

### Requirement: Send-message endpoint

`POST /api/v1/chat/{conversation_id}/messages` SHALL be authenticated. Unauthenticated calls SHALL be rejected with `401 Unauthorized`. A malformed `conversation_id` path parameter SHALL be rejected with `400 Bad Request`. An unknown `conversation_id` (no row in `conversations`) SHALL be rejected with `404 Not Found`. The caller MUST be an active participant; non-participant or `left_at != NULL` SHALL receive `403 Forbidden`. The request body SHALL include a `content` field (string, 1–2000 chars). The body MAY ALSO include `embedded_post_id`, `embedded_post_snapshot`, AND/OR `embedded_post_edit_id` fields, which SHALL be silently ignored by this change (deferred to `chat-embedded-posts`); presence of those fields is non-fatal — they do not change the response — and is logged per the silent-ignore clause below. Bidirectional block check SHALL match the canonical query in [`docs/05-Implementation.md:1304-1308`](../../../../../docs/05-Implementation.md): if `user_blocks` contains a row in either direction between caller and the OTHER active participant of the conversation, the response SHALL be `403 Forbidden` with body `{ "error": "Tidak dapat mengirim pesan ke user ini" }`. Content length guard SHALL reject content longer than 2000 characters with `400 Bad Request`. Empty content (`""`, whitespace-only, or only invisible characters per the `ContentLengthGuard` rule in `backend-bootstrap`) SHALL be rejected with `400 Bad Request`. **Shadow-banned senders SHALL be allowed to send** (per `chat-foundation/design.md` § D9 invisible-actor model — the row persists; non-banned recipients silently never see the row via the `GET /messages` shadow-ban filter). On success, the handler SHALL `INSERT INTO chat_messages` AND `UPDATE conversations SET last_message_at = NOW()` in the same transaction (one transaction; if either operation fails, both roll back), and return `201 Created` with the inserted row.

**Notification emit on success.** When the chat-foundation transaction has executed `INSERT INTO chat_messages` AND the sender does NOT have `viewer.isShadowBanned = TRUE` on the request principal, the handler SHALL invoke `NotificationEmitter.emit(...)` for the OTHER active participant (the recipient) **inside the same transaction** (after the INSERT, before COMMIT). The emit call SHALL pass `recipient_user_id = <the other participant>`, `type = 'chat_message'`, `actor_user_id = <sender>`, `target_type = 'message'`, `target_id = <chat_messages.id of the just-inserted row>`, `body_data = {"conversation_id": <UUID>, "preview": <string|null>}`. The recipient SHALL be resolved from the participant set the handler already loaded for the auth + active-participant gate (no extra `SELECT conversation_participants` is issued for the emit). When the sender has `viewer.isShadowBanned = TRUE`, the handler SHALL SKIP the emit entirely (the `chat_messages` row still persists per the invisible-actor model; this mirrors `chat-realtime-broadcast`'s publish-skip semantics). The `viewer.isShadowBanned` value SHALL come from the request principal populated by the auth-jwt plugin — no additional `SELECT is_shadow_banned FROM users` is issued for the emit decision (matches the no-extra-SELECT contract in [`chat-realtime-broadcast/spec.md`](../../../../specs/chat-realtime-broadcast/spec.md) § "Publish-side shadow-ban skip"). Block-suppression and self-action-suppression are delegated entirely to `NotificationEmitter` per [`in-app-notifications/spec.md`](../../../../specs/in-app-notifications/spec.md) § "NotificationEmitter write-path with block-suppression and self-action suppression"; the chat handler SHALL NOT add a separate block-check or self-check before the emit.

**`body_data.preview` shape.** `preview` SHALL be the first 80 code points (NOT bytes; matches the existing `post_liked` / `post_replied` excerpt truncation policy in [`in-app-notifications/spec.md`](../../../../specs/in-app-notifications/spec.md) § "body_data shape per emitted type") of `chat_messages.content`. When `chat_messages.content IS NULL` (an embedded-only message permitted by the schema CHECK at [`docs/05-Implementation.md:1285`](../../../../../docs/05-Implementation.md)), `preview` SHALL be JSON `null` (NOT empty string, NOT a placeholder). The preview SHALL be captured at emit time from the inserted row's content; subsequent edits or redactions to `chat_messages.content` SHALL NOT update the already-written `notifications.body_data.preview` (mirrors the frozen-at-emit policy of `post_excerpt`). The list read returns `preview` as `null` once the message is redacted ([`in-app-notifications/spec.md`](../../../../specs/in-app-notifications/spec.md) § "body_data shape per emitted type").

**Tx ordering.** The transaction body SHALL run in this strict order:
1. `INSERT INTO chat_messages (...) RETURNING id` (chat-foundation)
2. `NotificationEmitter.emit(...)` for the recipient — IF sender is NOT `viewer.isShadowBanned` (this change). The emitter's internal block-check + INSERT both participate in the same tx.
3. `UPDATE conversations SET last_message_at = NOW() WHERE id = ?` (chat-foundation)
4. **COMMIT**
5. `ChatRealtimeClient.publish(...)` if not shadow-banned — POST-commit (chat-realtime-broadcast)

**Rollback semantics.** If `NotificationEmitter.emit(...)` throws (e.g., the recipient was hard-deleted between auth and emit, causing FK violation on `notifications.user_id`), the entire transaction SHALL roll back: no `chat_messages` row persists, `conversations.last_message_at` is unchanged, `ChatRealtimeClient.publish` SHALL NOT be invoked (publish runs only post-commit). The HTTP response in this case SHALL be `5xx` (the existing chat-foundation error-handling path is reused — no new error contract). This matches the `Emit failure rolls back primary write` scenario in [`in-app-notifications/spec.md`](../../../../specs/in-app-notifications/spec.md).

**Realtime broadcast on success.** When the chat-foundation transaction successfully commits AND the sender does NOT have `users.is_shadow_banned = TRUE`, the handler SHALL invoke `ChatRealtimeClient.publish(conversationId, ChatMessageBroadcast(...))` with the inserted row's projection AFTER the transaction commits. Publish SHALL NOT occur inside the transaction. When the sender has `users.is_shadow_banned = TRUE`, the handler SHALL SKIP the publish call entirely (the row still persists per the invisible-actor model). The publish result SHALL NOT alter the HTTP response: a `PublishResult.Failure` or thrown exception from `publish` SHALL be logged as a structured WARN with `event = "chat_realtime_publish_failed"`, `conversation_id`, `message_id`, `error_class`; the response SHALL remain HTTP 201; the persisted row SHALL NOT be rolled back. Recovery from missed broadcasts is via REST resync (mobile uses the existing `GET /api/v1/chat/{id}/messages` cursor pagination), per [`docs/05-Implementation.md:1213-1216`](../../../../../docs/05-Implementation.md). The detailed publish-side behavior — channel name format, payload schema, retry policy, OTel span — is owned by the `chat-realtime-broadcast` capability spec.

Any of `embedded_post_id`, `embedded_post_snapshot`, OR `embedded_post_edit_id` fields present in the request body SHALL be silently ignored by this change (deferred to `chat-embedded-posts`); a structured WARN log line per ignored field SHALL note the field name and the resulting message-id with `event = "chat_send_embedded_field_ignored"`.

The send query SHALL carry the annotation `// @allow-no-block-exclusion: chat-history-readable-after-block` per `chat-foundation/design.md` § D10 (the canonical bidirectional block check is performed via an EXPLICIT query inside the handler, satisfying the 403 contract; the auto-applied NOT-IN-`user_blocks` join is suppressed because it would over-filter the participant lookup).

**`BlockExclusionJoinRule` composition with the new emit step.** The existing `// @allow-no-block-exclusion: chat-history-readable-after-block` annotation continues to apply ONLY to the chat-foundation participant-lookup query inside `ChatService.send(...)`. The new `NotificationEmitter.emit(...)` invocation introduced by this change runs `SELECT 1 FROM user_blocks WHERE ...` internally (per [`in-app-notifications/spec.md`](../../../../specs/in-app-notifications/spec.md) § "NotificationEmitter write-path with block-suppression and self-action suppression") — this is itself the bidirectional block check the `BlockExclusionJoinRule` Detekt rule looks for, so the emitter's SQL satisfies the rule on its own merits and does NOT require a new annotation. The chat handler SHALL NOT add a new `@allow-no-block-exclusion` annotation for the emit; the emitter's existing block-check is the canonical exclusion mechanism for the notification INSERT. Reviewers checking the chat send-handler diff for `BlockExclusionJoinRule` compliance should verify (a) the existing annotation's scope is unchanged and (b) the new emit call site delegates to `NotificationEmitter` (not a hand-rolled `INSERT INTO notifications` that would bypass the emitter's block check).

**Shadow-ban-skip coupling annotation.** The chat send-handler's emit call site SHALL carry a paper-trail comment marker:

```kotlin
// @chat-shadow-ban-skip-couples: realtime-broadcast+notification-emit
// Both ChatRealtimeClient.publish and NotificationEmitter.emit MUST skip together
// when viewer.isShadowBanned is true. Removing one without the other breaks the
// symmetric privacy guarantee — see chat-conversations spec § "Send-message endpoint"
// and chat-realtime-broadcast spec § "Publish-side shadow-ban skip".
if (!viewer.isShadowBanned) {
    notificationEmitter.emit(...)  // emit skip (this change)
}
// later, post-commit:
if (!viewer.isShadowBanned) {
    chatRealtimeClient.publish(...)  // publish skip (chat-realtime-broadcast)
}
```

This marker is documentation-only (not a Detekt-enforced rule in this change) — it tells future maintainers that the two skip branches travel together. A future change MAY introduce a Detekt rule to lint the coupling if drift is observed in practice; until then the marker is the canonical paper trail.

#### Scenario: Active participant sends a valid message
- **GIVEN** A and B are active participants in X with no `user_blocks` row in either direction; A is NOT shadow-banned
- **WHEN** A calls `POST /api/v1/chat/X/messages { content: "halo B" }`
- **THEN** the response is `201 Created` with the inserted row; a query of `chat_messages` shows the new row with `sender_id = A, conversation_id = X, content = "halo B"`; `conversations.last_message_at` for X is updated to the time of the INSERT; `ChatRealtimeClient.publish` is invoked exactly once after the transaction commits with `conversationId = X` and a `ChatMessageBroadcast` whose fields match the persisted row; **a `notifications` row is inserted for B** with `type = 'chat_message'`, `actor_user_id = A`, `target_type = 'message'`, `target_id = <the inserted chat_messages id>`, `body_data = {"conversation_id": "<X>", "preview": "halo B"}`

#### Scenario: Notification emit invoked exactly once per successful send
- **GIVEN** A and B are active participants; A is not shadow-banned; no block; a test-double `FakeNotificationEmitter` records every emit invocation
- **WHEN** A calls `POST /api/v1/chat/X/messages { content: "halo" }` AND the request returns 201
- **THEN** `FakeNotificationEmitter.emitInvocations.size == 1` AND the recorded invocation's `(recipient_user_id, type, actor_user_id, target_type, target_id, body_data)` exactly matches the persisted row's projection

#### Scenario: Notification emit recipient is the OTHER participant (not the sender)
- **GIVEN** A and B are active participants; A sends
- **WHEN** the emit invocation is captured
- **THEN** the captured `recipient_user_id == B` (NOT A); the captured `actor_user_id == A`

#### Scenario: Notification emit reuses already-loaded participants (no extra SELECT)
- **GIVEN** A successfully sends a message; a JDBC statement spy captures every SQL statement issued during the request
- **WHEN** the request completes successfully
- **THEN** the captured statements contain exactly ONE `SELECT ... FROM conversation_participants` (the chat-foundation auth + active-participant gate) — there is NO second `SELECT conversation_participants` issued by or for the emit step

#### Scenario: Shadow-banned sender — emit AND publish both skipped, row persists
- **GIVEN** A is shadow-banned (`viewer.isShadowBanned = TRUE`) and is an active participant in conversation X with B; no `user_blocks` row in either direction
- **WHEN** A calls `POST /api/v1/chat/X/messages { content: "halo" }`
- **THEN** the response is `201 Created` with the inserted row; the row exists in `chat_messages` with `sender_id = A`; B's subsequent `GET /api/v1/chat/X/messages` does NOT return this row (per the shadow-ban read-path filter); `ChatRealtimeClient.publish` is NOT invoked for this send (publish-side shadow-ban skip per `chat-realtime-broadcast`); `NotificationEmitter.emit` is NOT invoked for this send (emit-side shadow-ban skip per this change); zero `notifications` rows exist for B for this message

#### Scenario: Shadow-ban skip reads from principal, not a fresh DB SELECT
- **GIVEN** A's request principal has `viewer.isShadowBanned = TRUE`; a JDBC statement spy captures every SQL statement
- **WHEN** A successfully sends a message (HTTP 201, row persists)
- **THEN** the captured statements contain ZERO `SELECT is_shadow_banned FROM users` issued by the chat send handler for the emit decision

#### Scenario: Block in either direction rejects send before emit
- **GIVEN** A and B are active participants in X; a `user_blocks` row exists with `blocker_id = A, blocked_id = B`
- **WHEN** A calls `POST /api/v1/chat/X/messages { content: "x" }`
- **THEN** the response is `403 Forbidden` with body `{ "error": "Tidak dapat mengirim pesan ke user ini" }`, no row is inserted, AND `ChatRealtimeClient.publish` is NOT invoked, AND `NotificationEmitter.emit` is NOT invoked (the chat-foundation 403 short-circuits before the emit step)

#### Scenario: Block in the reverse direction also rejects send before emit
- **GIVEN** A and B are active participants in X; a `user_blocks` row exists with `blocker_id = B, blocked_id = A`
- **WHEN** A calls `POST /api/v1/chat/X/messages { content: "x" }`
- **THEN** the response is `403 Forbidden`, no row is inserted, AND `ChatRealtimeClient.publish` is NOT invoked, AND `NotificationEmitter.emit` is NOT invoked

#### Scenario: 2001-char content rejected before emit
- **WHEN** A calls `POST /api/v1/chat/X/messages` with `content` of length 2001
- **THEN** the response is `400 Bad Request`, no row is inserted, AND `ChatRealtimeClient.publish` is NOT invoked, AND `NotificationEmitter.emit` is NOT invoked

#### Scenario: Whitespace-only content rejected before emit
- **WHEN** A calls `POST /api/v1/chat/X/messages { content: "   " }` or `{ content: "\u200B\u2060 \u3164\u200D" }` (no visible character)
- **THEN** the response is `400 Bad Request`, no row is inserted, AND `ChatRealtimeClient.publish` is NOT invoked, AND `NotificationEmitter.emit` is NOT invoked

#### Scenario: Send updates last_message_at atomically with notification emit
- **GIVEN** A is an active participant in X; X.last_message_at = T1
- **WHEN** A successfully sends a message at clock time T2 > T1
- **THEN** within the same DB transaction as the chat_messages INSERT, the notification emit's INSERT INTO notifications also runs, AND X.last_message_at is updated to T2; if the chat_messages INSERT rolls back, BOTH last_message_at AND the notifications row also roll back; `ChatRealtimeClient.publish` is invoked AFTER the transaction commits (not within it)

#### Scenario: Emit failure rolls back the entire chat send
- **GIVEN** A is an active participant in X with B; A is not shadow-banned; B is hard-deleted between auth and emit (the FK on `notifications.user_id` no longer resolves)
- **WHEN** A calls `POST /api/v1/chat/X/messages { content: "halo" }`
- **THEN** the response is `5xx` (chat-foundation's existing error-handling path); zero `chat_messages` rows persist for this request; `conversations.last_message_at` is unchanged; zero `notifications` rows exist; `ChatRealtimeClient.publish` is NOT invoked (publish runs only post-commit, and the tx never committed)

#### Scenario: 80-code-point preview truncation
- **GIVEN** A is an active participant; not shadow-banned; no block; `content` is a 100-character ASCII string
- **WHEN** A successfully sends the message AND the emit invocation is captured
- **THEN** the captured `body_data.preview` is exactly the first 80 characters of `content` (the next 20 characters are NOT present); the captured `body_data.conversation_id` matches X

#### Scenario: Multi-byte (emoji) content truncates at code-point boundary
- **GIVEN** A is an active participant; not shadow-banned; no block; `content` is a 90-character string where positions 78–80 (1-indexed) are a 4-byte emoji `🎉`
- **WHEN** A successfully sends the message AND the emit invocation is captured
- **THEN** the captured `body_data.preview` is exactly 80 code points long; the truncation does NOT split the emoji mid-bytes — either the emoji is fully included (if it ends at code point ≤80) or fully excluded (if it would have crossed code point 80)

#### Scenario: Preview boundary at exactly 80 code points
- **GIVEN** A is an active participant; not shadow-banned; no block; `content` is a 80-character ASCII string (exactly at the boundary)
- **WHEN** A successfully sends the message AND the emit invocation is captured
- **THEN** the captured `body_data.preview` is exactly the 80-character `content` string (NO truncation; the truncation point coincides with end-of-string)

#### Scenario: Preview boundary at 81 code points
- **GIVEN** A is an active participant; not shadow-banned; no block; `content` is an 81-character ASCII string (one past the boundary)
- **WHEN** A successfully sends the message AND the emit invocation is captured
- **THEN** the captured `body_data.preview` is exactly the first 80 characters of `content`; the 81st character is NOT present in the preview

#### Scenario: Non-BMP code-point semantics — codePoints, not chars
- **GIVEN** A is an active participant; not shadow-banned; no block; `content` is a string of exactly 80 non-BMP emoji (e.g., 80 `🎉` U+1F389 code points; in UTF-16 this is 160 chars because each emoji is a surrogate pair, but in code points it's 80)
- **WHEN** A successfully sends the message AND the emit invocation is captured
- **THEN** the captured `body_data.preview` contains all 80 emoji (truncation is on code-point count, not Java `String.length` which would count UTF-16 chars). This locks in `String.codePointCount` / `String.codePoints().limit(80)` semantics — NOT `String.substring(0, 80)` which would split an emoji.

#### Scenario: `body_data.conversation_id` uses canonical lowercase RFC 4122 form
- **GIVEN** A successfully sends a message to a conversation X with `id = UUID.fromString("11111111-2222-3333-4444-555555555555")`
- **WHEN** the emit invocation is captured AND the persisted `notifications.body_data.conversation_id` is read back via JSONB extraction
- **THEN** the captured / persisted value is exactly the lowercase hyphenated string `"11111111-2222-3333-4444-555555555555"` (matches the canonical form in [`chat-realtime-broadcast/spec.md`](../../../../specs/chat-realtime-broadcast/spec.md) § "Channel name format" — no uppercase, no hyphen-stripped form)

#### Scenario: Embedded-only message produces null preview
- **GIVEN** A is an active participant; the schema CHECK permits an INSERT with `content = NULL` AND a non-null `embedded_post_snapshot`; a synthetic test path exercises this insert (e.g., via a `@VisibleForTesting`-annotated repository hook on `ChatRepository` that is package-private and accepts a `chat_messages` row directly, bypassing the public endpoint's content-required guard; the hook MUST NOT be reachable from any production code path — verified by reviewer attestation + grep for `@VisibleForTesting` on the call site, with the option to add a dedicated Detekt rule in a future change if production-call-site regressions occur)
- **WHEN** the emit step fires for this row
- **THEN** the captured `body_data.preview` is JSON `null` (NOT the empty string, NOT a placeholder); the captured `body_data.conversation_id` matches the conversation

#### Scenario: Mid-flight `is_shadow_banned` flip race (sender flips after auth, before emit)
- **GIVEN** Caller A's request principal has `viewer.isShadowBanned = FALSE` (state at auth time) AND a moderator flips `users.is_shadow_banned = TRUE` for A in a separate connection AFTER auth completed but BEFORE the handler reaches the emit step (sequencing pinned via test-injectable hook between auth completion and emit dispatch — NOT via Thread.sleep, which would be flaky); A is an active participant of conversation X with B; no `user_blocks` row in either direction
- **WHEN** A's send completes (the handler reads `viewer.isShadowBanned = FALSE` from the principal — stale)
- **THEN** the response is HTTP `201` AND `NotificationEmitter.emit(...)` IS invoked (the in-flight notification slips through; this race acceptance mirrors `chat-realtime-broadcast`'s D2 broadcast-side race acceptance — both notification and broadcast skip on stale principal state) AND `ChatRealtimeClient.publish(...)` IS invoked. All subsequent sends from A in new requests will see `viewer.isShadowBanned = TRUE` (loaded fresh per-request) and correctly skip both emit and publish.

#### Scenario: Preview frozen at emit, and not served after a redaction
- **GIVEN** A successfully sends a message at T1 with content "halo"; the resulting notification row has `body_data.preview = "halo"`; an admin later redacts the message at T2 (via the shipped `admin-chat-message-redaction` capability's `POST /admin/chat-messages/{id}/redact`, simulated in test by a direct UPDATE)
- **WHEN** the recipient queries `GET /api/v1/notifications` after the redaction
- **THEN** the stored `body_data.preview` is still `"halo"` (frozen at emit time) AND the returned `body_data.preview` is JSON `null`

#### Scenario: Composite dispatcher fan-out — one push per emit
- **GIVEN** A and B are active participants; A not shadow-banned; no block; the production composite `NotificationDispatcher` is bound (with `FakeFcmDispatcher` swapped in for the FCM leg in test wiring)
- **WHEN** A successfully sends a message
- **THEN** `FakeFcmDispatcher.dispatchInvocations` records exactly one entry for `recipient = B` with the new notification's id

#### Scenario: Recipient sees the notification via GET /api/v1/notifications
- **GIVEN** A successfully sent a message to B; the resulting notification has been written
- **WHEN** B (authenticated) calls `GET /api/v1/notifications`
- **THEN** the response includes a `NotificationDto` for the chat message with `type = "chat_message"`, `actor_user_id = A`, `target_type = "message"`, `target_id = <the chat_messages id>`, `body_data.conversation_id = X`, `body_data.preview = "halo B"`, `read_at = null`

#### Scenario: Non-participant rejected
- **GIVEN** A is NOT a participant in conversation Y
- **WHEN** A calls `POST /api/v1/chat/Y/messages { content: "x" }`
- **THEN** the response is `403 Forbidden`, no row is inserted, AND `ChatRealtimeClient.publish` is NOT invoked, AND `NotificationEmitter.emit` is NOT invoked

#### Scenario: embedded_post_id silently ignored
- **WHEN** A sends `POST /api/v1/chat/X/messages { content: "halo", embedded_post_id: <uuid> }`
- **THEN** the response is `201 Created`; the inserted row has `embedded_post_id IS NULL`; a structured WARN log line records the ignored field with the message-id, `event = "chat_send_embedded_field_ignored"`, and field name `embedded_post_id`; the broadcast payload's `embedded_post_id` field is `null`; the notification's `body_data.preview` is the first 80 code points of `content` (NOT influenced by the silently-ignored embedded field)

#### Scenario: embedded_post_snapshot silently ignored
- **WHEN** A sends `POST /api/v1/chat/X/messages { content: "halo", embedded_post_snapshot: { ... } }`
- **THEN** the response is `201 Created`; the inserted row has `embedded_post_snapshot IS NULL`; a structured WARN log line records the ignored field with field name `embedded_post_snapshot`; the broadcast payload's `embedded_post_snapshot` field is `null`

#### Scenario: embedded_post_edit_id silently ignored
- **WHEN** A sends `POST /api/v1/chat/X/messages { content: "halo", embedded_post_edit_id: <uuid> }`
- **THEN** the response is `201 Created`; the inserted row has `embedded_post_edit_id IS NULL`; a structured WARN log line records the ignored field with field name `embedded_post_edit_id`; the broadcast payload's `embedded_post_edit_id` field is `null`

#### Scenario: last_message_at rollback on INSERT failure (also rolls back notification)
- **GIVEN** an active participant A in conversation X with X.last_message_at = T1; a fault is induced post-INSERT (e.g., the trigger or constraint surfacing causes the transaction to roll back) — for this scenario, induce the fault BEFORE the emit step runs
- **WHEN** A calls the endpoint and the transaction rolls back
- **THEN** `conversations.last_message_at` for X remains T1; zero `notifications` rows exist for the failed send; `ChatRealtimeClient.publish` is NOT invoked

#### Scenario: Publish failure does not roll back persisted INSERT or notification
- **GIVEN** A is an active participant in X, not shadow-banned, no block; the test-double `FakeChatRealtimeClient.publish` is configured to return `PublishResult.Failure("simulated outage")`
- **WHEN** A calls `POST /api/v1/chat/X/messages { content: "halo" }` AND the chat-foundation transaction commits AND publish then returns Failure
- **THEN** the response is `201 Created` (NOT 5xx); the `chat_messages` row remains persisted; the `notifications` row for B remains persisted (notification INSERT was inside the committed tx; broadcast failure happens post-commit and CANNOT roll back the notification); `conversations.last_message_at` reflects the new send; a structured WARN log line is emitted with `event = "chat_realtime_publish_failed"`, the matching `message_id` and `conversation_id`, and `error_class = "Failure"`

#### Scenario: Publish exception does not roll back persisted INSERT or notification
- **GIVEN** the test-double `FakeChatRealtimeClient.publish` is configured to throw `IOException("Connection refused")`
- **WHEN** A successfully sends a message AND publish throws after commit
- **THEN** the HTTP response is `201 Created`; the chat_messages row persists; the notification row persists; a WARN log line is emitted with `error_class = "IOException"`

#### Scenario: Unknown conversation id returns 404 before emit
- **WHEN** A calls `POST /api/v1/chat/<uuid that is not in conversations>/messages { content: "x" }`
- **THEN** the response is `404 Not Found` AND `ChatRealtimeClient.publish` is NOT invoked AND `NotificationEmitter.emit` is NOT invoked

#### Scenario: Malformed UUID path parameter returns 400 before emit
- **WHEN** A calls `POST /api/v1/chat/not-a-uuid/messages { content: "x" }`
- **THEN** the response is `400 Bad Request` AND `ChatRealtimeClient.publish` is NOT invoked AND `NotificationEmitter.emit` is NOT invoked

#### Scenario: Unauthenticated call rejected before emit
- **WHEN** the endpoint is called without an Authorization header
- **THEN** the response is `401 Unauthorized` AND `ChatRealtimeClient.publish` is NOT invoked AND `NotificationEmitter.emit` is NOT invoked

### Requirement: Realtime RLS test set runs against real schema

The mandatory RLS test set per [`CLAUDE.md` § Critical invariants](../../../../CLAUDE.md) ("RLS changes: mandatory test case JWT `sub` not in `public.users` → deny on every policy change") SHALL run in CI against a real Postgres schema: the test builds Supabase's Realtime surface (`realtime.messages` with RLS, `realtime.topic()`, `auth.jwt()`, the `anon` and `authenticated` roles with Supabase's grants) and then applies V45, which installs its grants and recreates the policy V15 installed. The `migrate-supabase-parity` lane SHALL ALSO evaluate the migrated policy as `authenticated` on a Supabase-parity database: the evaluation fails before V45, allows a seeded participant after it, and denies an unknown user. A staging-only verification is INSUFFICIENT — the policy is installed by V15 and recreated by V45 (with the corrected subscriber-side definition; see Requirement: Schema applies cleanly via Flyway scenario "V15 installs realtime RLS policy with corrected definition") and the test set MUST run against a real schema in CI before the change can ship. The set SHALL cover the deny cases enumerated in [`docs/05-Implementation.md` § RLS Policy with Regex Guard](../../../../docs/05-Implementation.md): JWT-sub-not-in-users, non-participant, `left_at`-participant, malformed topic (`conversation:` no UUID, `conversation` no delimiter), invalid-UUID topic (`conversation:not-a-uuid`), SQL-injection topic, empty/null topic. The set SHALL ALSO include allow cases for the active participant, the shadow-banned active participant (the policy does NOT carry V2's subscriber-side `is_shadow_banned` clause), and an active participant in a blocked pair (history stays readable after a block). The set SHALL evaluate the policy as `authenticated` holding exactly the privileges Supabase gives it, with no grant on any app table (V44), against the grants and policy the migration itself installs (V45, #661); a policy-evaluation error SHALL fail the set, never count as a deny.

#### Scenario: JWT sub not in users denies
- **GIVEN** a JWT with a `sub` UUID that does not exist in `public.users`
- **WHEN** a SELECT against `realtime.messages` with topic `conversation:<valid_conv_uuid>` runs in that JWT context
- **THEN** the policy denies (zero rows)

#### Scenario: Non-participant denies
- **GIVEN** a valid user in JWT context who is NOT in `conversation_participants` for the topic conversation
- **WHEN** a SELECT against `realtime.messages` runs
- **THEN** the policy denies

#### Scenario: left_at participant denies
- **GIVEN** a user in JWT context who has a row in `conversation_participants` for the topic conversation but `left_at != NULL`
- **WHEN** a SELECT against `realtime.messages` runs
- **THEN** the policy denies (the V2 policy joins on `cp.left_at IS NULL`)

#### Scenario: Malformed topic without delimiter denies
- **WHEN** a SELECT runs with topic `conversation` (no colon, no UUID)
- **THEN** the policy denies via the regex guard

#### Scenario: Topic with non-UUID denies
- **WHEN** a SELECT runs with topic `conversation:not-a-uuid`
- **THEN** the policy denies via the regex guard

#### Scenario: SQL-injection topic denies
- **WHEN** a SELECT runs with topic `conversation:'; DROP TABLE conversations; --`
- **THEN** the policy denies via the regex guard, and the database remains intact

#### Scenario: Empty or null topic denies
- **WHEN** a SELECT runs with an empty topic (so `realtime.topic()` is NULL)
- **THEN** the policy denies via the regex guard

#### Scenario: Active participant succeeds
- **GIVEN** a user in JWT context who is an active participant (`left_at IS NULL`) of the topic conversation
- **WHEN** a SELECT against `realtime.messages` runs
- **THEN** the policy allows

#### Scenario: Shadow-banned active participant succeeds
- **GIVEN** a user in JWT context who is an active participant of the topic conversation AND has `is_shadow_banned = TRUE`
- **WHEN** a SELECT against `realtime.messages` runs
- **THEN** the policy ALLOWS (the V15-installed policy intentionally does NOT carry V2's subscriber-side `is_shadow_banned` clause; per the invisible-actor model in `design.md` § D9, shadow-banned subscribers retain their own realtime view)

#### Scenario: Active participant in a blocked pair succeeds
- **GIVEN** a user in JWT context who is an active participant of the topic conversation AND a `user_blocks` row exists between the two participants
- **WHEN** a SELECT against `realtime.messages` runs
- **THEN** the policy ALLOWS (the send path rejects new messages in a blocked pair, so nothing is published)

#### Scenario: The set runs without app-table grants
- **GIVEN** the role evaluating the policy is `authenticated` with no grant on any app table
- **WHEN** V15's EXISTS-on-`conversation_participants` body is evaluated in that context
- **THEN** it fails with `42501` (the #661 defect the set must be able to see) AND the V45 body evaluates without error

### Requirement: Daily send-rate cap — 50/day Free, unlimited Premium, with WIB stagger

`POST /api/v1/chat/{conversation_id}/messages` SHALL enforce a per-user **daily** rate limit of 50 successful chat-message INSERTs for Free-tier callers and unlimited for Premium-tier callers. The check runs via `RateLimiter.tryAcquire(userId, key, capacity, ttl)` against a Redis-backed counter keyed `{scope:rate_chat_send_day}:{user:<user_id>}`.

The TTL MUST be supplied via `computeTTLToNextReset(userId)` so the per-user offset distributes resets across `00:00–01:00 WIB` (per [`docs/05-Implementation.md`](../../../docs/05-Implementation.md) §1751-1755). Hardcoding `Duration.ofDays(1)` or any other fixed duration at this call site is a `RateLimitTtlRule` Detekt violation.

Tier gating reads `users.subscription_status` (V3 schema column, three-state enum). Both `premium_active` and `premium_billing_retry` (the 7-day grace state) MUST skip the daily limiter entirely. Only `free` (and any future state mapping to free) is subject to the cap.

**Read-site constraint.** Tier MUST be read from the request-scope `viewer` principal populated by the auth-jwt plugin (which loads `subscription_status` alongside the user identity for every authenticated request — added by `like-rate-limit` task 6.1.1; tracked as `auth-jwt` spec debt (a `follow-up` GitHub issue) since the field is not yet documented in any spec). The chat send handler MUST NOT issue a fresh `SELECT subscription_status FROM users WHERE id = :caller` before the limiter; doing so would violate the "limiter runs before any DB read" guarantee. If the auth principal does not carry `subscription_status`, that's a defect in the auth path and MUST be fixed there, not worked around by adding a DB read in this handler.

**Defect-mode behavior.** If `viewer.subscriptionStatus` is unexpectedly null, the handler MUST treat the caller as Free (fail-closed against accidental Premium-tier escalation) and apply the cap. This is a defensive guardrail; the underlying defect MUST still be fixed in the auth-jwt path.

The daily limiter MUST run BEFORE any DB read (specifically, before the chat-foundation conversation-existence + active-participant lookup, before the bidirectional block check, before the `chat_messages` INSERT, and before the `conversations.last_message_at` UPDATE) AND BEFORE the chat-foundation 2000-char content-length guard (so a Free attacker spamming oversized payloads still consumes slots and hits 429 at the cap, rather than burning unlimited "invalid_request" responses). On `RateLimited`, the response is HTTP 429 with body `{ "error": { "code": "rate_limited" } }` and a `Retry-After` header set to the seconds returned by the limiter (≥ 1).

The daily limiter MUST count successful slot acquisitions (i.e., requests that pass auth + UUID validation), not net chat messages. A message that an admin later redacts via the future `PATCH /admin/chat-messages/:id/redact` endpoint (Phase 3.5) MUST NOT release the original sender's slot — admin redaction is independent of rate-limit state and never decrements the daily counter.

#### Scenario: 50 chat sends within a day succeed
- **WHEN** Free-tier caller A successfully POSTs 50 distinct chat-message INSERTs within a single WIB day (each on an active conversation with a non-blocked recipient, with valid 1–2000 char content)
- **THEN** all 50 responses are HTTP 201

#### Scenario: 51st chat send in same day rate-limited
- **WHEN** Free-tier caller A has 50 successful chat sends in the current WIB day AND attempts a 51st
- **THEN** the response is HTTP 429 with `error.code = "rate_limited"` AND a `Retry-After` header carrying a positive integer AND no `chat_messages` row is inserted AND `conversations.last_message_at` is unchanged

#### Scenario: Retry-After approximates seconds to next reset
- **WHEN** the 51st request is rejected at WIB time `T`
- **THEN** the `Retry-After` value is approximately the number of seconds from `T` to (next 00:00 WIB) + (`hash(A.id) % 3600` seconds), within ±5 seconds (CI runner clock + Redis `TIME` skew tolerance, matches the like-rate-limit and reply-rate-limit precedents)

#### Scenario: Premium user not gated by daily cap
- **WHEN** caller A has `users.subscription_status = 'premium_active'` AND attempts a 100th chat send in a single WIB day
- **THEN** the response is HTTP 201 AND no daily-limiter check increments a counter for A (the daily limiter MUST be skipped, not consulted-and-overridden)

#### Scenario: Premium billing retry still treated as Premium
- **WHEN** caller A has `users.subscription_status = 'premium_billing_retry'` AND attempts a 75th chat send in a single WIB day
- **THEN** the response is HTTP 201 AND the daily limiter is skipped (75 chosen distinct from the 60 used in override scenarios and the 100 used in `premium_active`, so test fixtures don't accidentally exercise multiple code paths together)

#### Scenario: Daily key uses hash-tag format
- **WHEN** the daily limiter check runs against Redis for caller `A` (uuid `U`)
- **THEN** the key used is exactly `"{scope:rate_chat_send_day}:{user:U}"`

#### Scenario: Admin redaction does not release a daily slot
- **WHEN** within the same WIB day Free-tier caller A executes this sequence: (1) POSTs 5 successful chat sends (bucket grows 0 → 5), (2) an admin redacts one of those messages via the future redaction endpoint (the message row's `redacted_at`/`redacted_by` are set; bucket stays at 5 — admin redaction does NOT release), (3) POSTs 45 more successful chat sends (bucket grows 5 → 50), (4) POSTs a 51st chat send attempt
- **THEN** the 51st POST is rejected with HTTP 429 `error.code = "rate_limited"` AND the daily bucket size remains at 50 (the 51st acquisition was rejected, so no slot was added) AND the redacted message's slot was never released — proving admin moderation does not refund the cap

#### Scenario: Null subscriptionStatus on viewer principal treated as Free (defensive)
- **WHEN** the auth-jwt plugin populates `viewer` with `subscriptionStatus = null` (auth-path defect) AND Free-equivalent caller A attempts a 51st chat send in a day
- **THEN** the response is HTTP 429 (the handler MUST fall through to the Free-tier path, NOT skip the limiter). The implementation MUST also slf4j-WARN-log the defect (so the auth-path bug surfaces in monitoring), but the integration-test assertion is response status only — logging behavior is implementation-tested via service-level unit tests (mirrors the malformed-flag scenario hedge from `reply-rate-limit`).

#### Scenario: Daily limiter runs before participant lookup
- **WHEN** Free-tier caller A is at slot 51 AND attempts `POST /chat/{conversation_id}/messages` on a conversation A is NOT a participant in
- **THEN** the response is HTTP 429 with `error.code = "rate_limited"` (NOT 403 `not_a_participant`) AND no `conversation_participants` SELECT was executed

#### Scenario: Daily limiter runs before block check
- **WHEN** Free-tier caller A is at slot 51 AND attempts `POST /chat/{conversation_id}/messages` on a conversation where the recipient B has blocked A
- **THEN** the response is HTTP 429 with `error.code = "rate_limited"` (NOT 403 `blocked`) AND no `user_blocks` SELECT was executed

#### Scenario: Daily limiter runs before content-length guard
- **WHEN** Free-tier caller A is at slot 51 AND POSTs a chat message with 2001-character content
- **THEN** the response is HTTP 429 with `error.code = "rate_limited"` (NOT 400 `invalid_request`) AND no JSON body parsing or content-length validation occurred

#### Scenario: Daily limiter runs before unknown-conversation 404
- **WHEN** Free-tier caller A is at slot 51 AND POSTs `/chat/{nonexistent_uuid}/messages`
- **THEN** the response is HTTP 429 with `error.code = "rate_limited"` (NOT 404 `conversation_not_found`)

#### Scenario: WIB day rollover restores the cap
- **WHEN** Free-tier caller A is at slot 50 at WIB `23:59:00` AND a chat send is attempted at WIB `00:00:01 + (hash(A.id) % 3600)` seconds the next day
- **THEN** the response is HTTP 201 (the user-specific reset window has passed AND old entries are pruned)

### Requirement: `premium_chat_send_cap_override` Firebase Remote Config flag

The chat send service SHALL read the Firebase Remote Config flag `premium_chat_send_cap_override` on every `POST /api/v1/chat/{conversation_id}/messages` request from a Free-tier caller (Premium calls skip the daily limiter entirely, so the flag is irrelevant for them). The value MAY come from the shared 30-second Redis cache of flag reads (docs/11 § 3.3), so a changed flag binds within 30 seconds.

When the flag is unset, malformed, ≤ 0, or unavailable due to Remote Config error: the daily cap is `50` (the canonical default). When the flag is set to a positive integer N: the daily cap is `N`. When the flag is set to a value above 10,000 (clearly absurd / typo): the cap falls back to the default `50` (anti-typo guard, mirrors the like and reply override fallbacks — 10,000 is the threshold that triggers the fallback, not a clamp value applied to the override). The flag MUST mirror the `premium_like_cap_override` and `premium_reply_cap_override` Decision 28 contract from `like-rate-limit` and `reply-rate-limit` byte-for-byte (default-fallback shape, request-time read, mid-day flip-binds-within-30-seconds behavior).

#### Scenario: Flag unset uses 50 default
- **WHEN** `premium_chat_send_cap_override` is unset in Remote Config AND Free caller A attempts a 51st chat send in a day
- **THEN** the response is HTTP 429 (daily cap = 50)

#### Scenario: Flag = 60 raises the cap
- **WHEN** `premium_chat_send_cap_override = 60` AND Free caller A has 60 successful chat sends today AND attempts a 61st chat send
- **THEN** the 60th chat send (within the override) returned HTTP 201 AND the 61st returns HTTP 429 with `error.code = "rate_limited"`

#### Scenario: Flag = 10 lowers the cap mid-day
- **WHEN** Free caller A has 15 successful chat sends today (under the original 50 cap) AND `premium_chat_send_cap_override = 10` is set AND A attempts a 16th chat send
- **THEN** the response is HTTP 429 (the override applies at request time; users above the new cap are rate-limited as soon as the new value is read)

#### Scenario: Flag = 0 falls back to default
- **WHEN** `premium_chat_send_cap_override = 0` (invalid) AND Free caller A attempts a 51st chat send in a day
- **THEN** the response is HTTP 429 (the cap remains 50, not 0)

#### Scenario: Flag malformed (non-integer string) falls back to default
- **WHEN** `premium_chat_send_cap_override = "fifty"` (or any non-integer-parseable value returned by the Remote Config client) AND Free caller A attempts a 51st chat send in a day
- **THEN** the response is HTTP 429 (the cap remains 50). The implementation MUST also slf4j-WARN-log the malformed value so ops can detect the misconfiguration, but the integration-test assertion is the response status only (logging behavior is implementation-tested via service-level unit tests, not via a `ListAppender` in the HTTP-level test class)

#### Scenario: Flag oversized integer (above any sane cap) falls back to default
- **WHEN** `premium_chat_send_cap_override = Long.MAX_VALUE` or any positive value above 10,000 (clearly absurd) AND Free caller A attempts a 51st chat send
- **THEN** the response is HTTP 429 (the cap falls back to default 50). The upper-bound fallback prevents accidental cap removal via a typo (e.g., `5000000000` instead of `50`). Implementations MAY pick any specific threshold ≥ 10,000 (no abuse signal supports a Free user sending >10,000 chat messages/day). The implementation MUST also slf4j-WARN-log the oversized value, but the integration-test assertion is response status only (mirrors the malformed-flag scenario hedge).

#### Scenario: Remote Config network failure falls back to default
- **WHEN** the Remote Config SDK throws an `IOException` (or any error) when the chat send handler attempts to read `premium_chat_send_cap_override` AND Free caller A attempts a 51st chat send in a day
- **THEN** the response is HTTP 429 (the cap defaults to 50) AND the request does NOT 5xx — Remote Config errors MUST NOT propagate into a user-facing 5xx since the safe default is conservative (the canonical 50/day cap)

#### Scenario: Flag does NOT affect Premium
- **WHEN** `premium_chat_send_cap_override = 10` AND Premium caller A attempts a 16th chat send
- **THEN** the response is HTTP 201 (Premium skips the daily limiter entirely)

### Requirement: Limiter ordering and pre-DB execution on chat send

The chat send service SHALL run, in this exact order, on every `POST /api/v1/chat/{conversation_id}/messages`:

1. Auth (existing `auth-jwt` plugin).
2. Path UUID validation on `conversation_id` (existing — 400 `invalid_uuid` on malformed path).
3. **Daily rate limiter** (`{scope:rate_chat_send_day}:{user:<uuid>}`) — Free only; Premium skips. On `RateLimited`: 429 + `Retry-After` + STOP.
4. Conversation existence + active-participant check (existing chat-foundation — 404 `conversation_not_found` on missing row in `conversations`; 403 `not_a_participant` on non-participant or `left_at != NULL`).
5. Bidirectional block check (existing chat-foundation — 403 `blocked` with `"Tidak dapat mengirim pesan ke user ini"` on `user_blocks` row in either direction).
6. JSON body parsing + chat-foundation 2000-char content-length guard + empty-content guard (existing — 400 `invalid_request` on empty / whitespace-only / invisible-only / >2000 / missing / null `content`).
7. Chat-foundation `INSERT INTO chat_messages` and `UPDATE conversations SET last_message_at = NOW()` in the same DB transaction.
8. Return HTTP 201 with the chat-foundation response shape.

Steps 1–3 MUST run before any DB query. Steps 1–3 MUST NOT execute a DB statement. The chat send handler MUST NOT call `RateLimiter.releaseMostRecent` on any path — every successful slot acquisition is permanent (there is no idempotent re-action path on `chat_messages` analogous to the `INSERT ... ON CONFLICT DO NOTHING` no-op on `post_likes`).

The send-message endpoint takes NO advisory lock (only `POST /api/v1/conversations` takes the user-pair advisory lock from chat-foundation § "Slot-race serialization via two advisory locks"). The daily limiter therefore has no lock-ordering interaction; it is a pure pre-DB Redis call.

_Note: the "limiter runs before participant lookup", "limiter runs before block check", and "limiter runs before content-length guard" assertions live in the Daily send-rate cap requirement above — its dedicated short-circuit scenarios cover all three orderings. This requirement focuses on auth/UUID short-circuits BEFORE the limiter and slot-consumption rules AFTER the limiter._

#### Scenario: Auth failure short-circuits before limiter
- **WHEN** the request lacks a valid JWT
- **THEN** the response is HTTP 401 AND no limiter check runs (no Redis round-trip for auth-rejected requests)

#### Scenario: Invalid UUID short-circuits before limiter
- **WHEN** the request path is `POST /api/v1/chat/not-a-uuid/messages`
- **THEN** the response is HTTP 400 with `error.code = "invalid_uuid"` AND no limiter check runs

#### Scenario: 404 conversation_not_found consumes a slot
- **WHEN** Free caller A has 5 successful chat sends today AND POSTs `/chat/{nonexistent_uuid}/messages` with valid content
- **THEN** the response is HTTP 404 with `error.code = "conversation_not_found"` AND the daily bucket size is 6 (the slot was consumed before the 404 was decided) AND the limiter MUST NOT call `releaseMostRecent`

#### Scenario: 403 not_a_participant post-limiter consumes a slot
- **WHEN** Free caller A has 5 successful chat sends today AND POSTs `/chat/{conversation_id}/messages` on a conversation A is NOT an active participant in
- **THEN** the response is HTTP 403 AND the daily bucket size is 6 (the slot was consumed because the limiter ran before the participant check) AND the limiter MUST NOT call `releaseMostRecent`

#### Scenario: 403 blocked post-limiter consumes a slot
- **WHEN** Free caller A has 5 successful chat sends today AND POSTs `/chat/{conversation_id}/messages` on a conversation where the recipient B has blocked A
- **THEN** the response is HTTP 403 with body `{ "error": "Tidak dapat mengirim pesan ke user ini" }` AND the daily bucket size is 6 (the slot was consumed because the limiter ran before the block check) AND the limiter MUST NOT call `releaseMostRecent`

#### Scenario: 400 invalid_request post-limiter consumes a slot
- **WHEN** Free caller A has 5 successful chat sends today AND POSTs `/chat/{conversation_id}/messages` with empty content `{ "content": "" }` AND the conversation_id is a valid UUID belonging to a conversation A is an active participant in
- **THEN** the response is HTTP 400 with `error.code = "invalid_request"` AND the daily bucket size is 6 (the slot was consumed because the limiter ran before the content guard) AND the limiter MUST NOT call `releaseMostRecent`

#### Scenario: Successful chat send consumes a slot
- **WHEN** Free caller A has 5 successful chat sends today AND POSTs a fresh chat send on an active conversation with valid content
- **THEN** the response is HTTP 201 AND the daily bucket size is 6 AND `conversations.last_message_at` is updated

#### Scenario: Transaction rollback (chat_messages INSERT failure) does NOT release the slot
- **WHEN** Free caller A is at slot 5 AND POSTs a valid chat message AND the encompassing DB transaction rolls back (e.g., a constraint surfacing causes both the `chat_messages` INSERT and the `conversations.last_message_at` UPDATE to roll back together)
- **THEN** zero `chat_messages` rows persist AND `conversations.last_message_at` reverts to its pre-request value (chat-foundation atomicity contract preserved) AND the daily bucket size is 6 (the slot remains consumed; `releaseMostRecent` MUST NOT be called on the rollback path) AND the limiter response was `Allowed`, so a regression that adds a release on rollback would be caught by this scenario

#### Scenario: Shadow-banned sender's send consumes a slot identically to non-banned sender
- **WHEN** Free caller A has `is_shadow_banned = TRUE` AND has 5 successful chat sends today AND POSTs a fresh chat send on an active conversation with valid content
- **THEN** the response is HTTP 201 (chat-foundation invisible-actor model preserved — shadow-banned senders are allowed to send) AND the daily bucket size is 6 (shadow-ban state does NOT affect rate-limit accounting; the cap applies symmetrically to banned and non-banned senders)

### Requirement: GET /api/v1/chat/{conversation_id}/messages is NOT rate-limited at the per-endpoint layer

The chat-foundation list-messages endpoint (see `chat-conversations` § "List-messages endpoint") MUST NOT call `RateLimiter.tryAcquire`. Per-endpoint read-side rate limiting on GET `/messages` is explicitly deferred (matches the `like-rate-limit` and `reply-rate-limit` precedents which also did not rate-limit the corresponding GET endpoints); read-side throttling lives at the timeline session/hourly layer per [`docs/05-Implementation.md`](../../../docs/05-Implementation.md) (50/session soft + 150/hour hard).

#### Scenario: GET messages unaffected by daily chat send cap
- **WHEN** Free caller A is at slot 51 AND GETs `/api/v1/chat/{conversation_id}/messages` on an active conversation
- **THEN** the response is HTTP 200 with the chat-foundation cursor-paginated response shape AND no rate-limiter check occurred

### Requirement: GET /api/v1/conversations is NOT rate-limited at the per-endpoint layer

The chat-foundation list-conversations endpoint (see `chat-conversations` § "List-conversations endpoint") MUST NOT call `RateLimiter.tryAcquire`. Per-endpoint read-side rate limiting is explicitly deferred (matches the `like-rate-limit` and `reply-rate-limit` precedents); read-side throttling lives at the timeline session/hourly layer.

#### Scenario: GET conversations unaffected by daily chat send cap
- **WHEN** Free caller A is at slot 51 AND GETs `/api/v1/conversations`
- **THEN** the response is HTTP 200 with the chat-foundation cursor-paginated response shape AND no rate-limiter check occurred

### Requirement: POST /api/v1/conversations is NOT rate-limited at the per-endpoint layer

The chat-foundation create-or-return endpoint (see `chat-conversations` § "Create-or-return endpoint") MUST NOT call `RateLimiter.tryAcquire`. Conversation creation is rare (one row pair per user-pair lifetime), already serialized by the user-pair advisory lock, and is not a per-user-velocity abuse vector. A hypothetical future per-user "create N conversations/day" cap, if needed, would be a separate change.

#### Scenario: POST conversations unaffected by daily chat send cap
- **WHEN** Free caller A is at slot 51 AND POSTs `/api/v1/conversations { recipient_user_id: B }` where no prior conversation exists
- **THEN** the response is HTTP 201 with the chat-foundation create-or-return response shape AND no rate-limiter check occurred

### Requirement: Integration test coverage — chat send rate limit

`ChatSendRateLimitTest` (tagged `database`, backed by the `InMemoryRateLimiter` extracted in `like-rate-limit` task 7.1 — Lua-level correctness is exercised separately by `:infra:redis`'s `RedisRateLimiterIntegrationTest`) SHALL exist alongside the existing chat-foundation route test class and cover, at minimum:

1. 50 chat sends in a day succeed for Free user.
2. 51st chat send in the same day rate-limited; 429 + `Retry-After` + no `chat_messages` row inserted AND `conversations.last_message_at` unchanged (verified via row-count snapshot + column-value snapshot before/after the request).
3. `Retry-After` value within ±5s of expected (`now` frozen via `AtomicReference<Instant>` clock injected into `InMemoryRateLimiter`).
4. Premium user (status `premium_active`) skips the daily limiter — 100 chat sends in a day all succeed (chosen distinct from the 60 used in scenario 6 to avoid test-data ambiguity).
5. Premium billing retry status (`premium_billing_retry`) also skips the daily limiter (75 chat sends all succeed).
6. `premium_chat_send_cap_override` raises the cap to 60 for a Free user (61st rejected after a successful 60th).
7. `premium_chat_send_cap_override` lowers the cap mid-day; user previously at 15 is rejected at 16.
8. `premium_chat_send_cap_override = 0` falls back to default 50.
9. `premium_chat_send_cap_override = "fifty"` (malformed non-integer) falls back to default 50. The slf4j WARN log is implementation-detail; the integration test asserts response status only.
10. Remote Config network failure (SDK throws) falls back to default 50; no 5xx propagated.
11. 404 `conversation_not_found` consumes a slot (does NOT release): a request to a non-existent conversation UUID at slot 5 leaves the daily bucket at size 6.
12. 403 `not_a_participant` consumes a slot when caller passed auth + UUID validation: leaves the daily bucket at size 6.
13. 403 `blocked` consumes a slot when caller passed auth + UUID validation: leaves the daily bucket at size 6.
14. 400 `invalid_request` on **empty content** (`{ "content": "" }`) consumes a slot when caller passed auth + UUID validation: leaves the daily bucket at size 6. (Split from a single empty/whitespace/oversized scenario to ensure each rejection branch is independently exercised — an implementation that only handles one branch correctly should not pass.)
15. 400 `invalid_request` on **whitespace-only content** (`{ "content": "   " }`) consumes a slot when caller passed auth + UUID validation: leaves the daily bucket at size 6.
16. 400 `invalid_request` on **2001-character content** consumes a slot when caller passed auth + UUID validation: leaves the daily bucket at size 6.
17. Daily limit hit short-circuits before the chat-foundation participant check: at slot 51, POSTing to a conversation the caller is NOT a participant in returns HTTP 429 (NOT HTTP 403) — behavioral proof that the limiter ran before participant lookup.
18. Daily limit hit short-circuits before the chat-foundation block check: at slot 51, POSTing to a conversation where the recipient blocks the caller returns HTTP 429 (NOT HTTP 403) — behavioral proof that the limiter ran before block lookup.
19. Daily limit hit short-circuits before the chat-foundation content-length guard: at slot 51, POSTing 2001-char content returns HTTP 429 (NOT HTTP 400) — behavioral proof that the limiter ran before content validation.
20. Daily limit hit short-circuits before unknown-conversation 404: at slot 51, POSTing to a non-existent conversation UUID returns HTTP 429 (NOT HTTP 404).
21. Hash-tag key shape verified: daily key = `{scope:rate_chat_send_day}:{user:<uuid>}` (via a `SpyRateLimiter` test double that captures `tryAcquire` keys).
22. WIB rollover (single user): at the per-user reset moment the cap restores (frozen `AtomicReference<Instant>` clock advanced past `computeTTLToNextReset(userId)` + 1s).
23. WIB rollover (per-user offset is genuinely per-user): two distinct synthetic users `U1` and `U2` whose UUIDs hash to different `% 3600` offsets exhaust their caps at the same wall-clock moment; the `Retry-After` values returned to each (captured via `SpyRateLimiter`) differ by ≥ 1 second — proving the offset is applied per-user, not a global constant. (Test fixture MUST pick UUID values whose `hashCode() % 3600` is known to differ; assert the difference is at least 1 second to absorb any same-millisecond hash collisions if they ever occur — collision probability is `1/3600 ≈ 0.0003`, so the fixture deterministically picks non-colliding UUIDs.)
24. Admin redaction does NOT release a daily slot: POST 5 successful chat sends → simulate admin redaction on 1 (bucket stays at 5) → POST 45 more (bucket reaches 50) → 51st POST attempt rejected with HTTP 429 → bucket stays at 50.
25. GET `/messages` unaffected by the daily cap (caller at 51/50 still gets HTTP 200 from the chat-foundation list-messages endpoint).
26. GET `/conversations` unaffected by the daily cap (caller at 51/50 still gets HTTP 200 from the chat-foundation list-conversations endpoint).
27. POST `/conversations` unaffected by the daily cap (caller at 51/50 still gets HTTP 201 from the chat-foundation create-or-return endpoint).
28. Tier (`subscription_status`) is read from the auth-time `viewer` principal: a `SpyRateLimiter` confirms `tryAcquire` was invoked AND the response is HTTP 201 — combined with scenario 17 (limiter-before-participant-lookup), this proves no DB read sits between auth and limiter.
29. The chat send handler MUST NOT call `RateLimiter.releaseMostRecent` on any code path — assert via `SpyRateLimiter` that no `releaseMostRecent` invocation occurs across the full scenario set above.
30. Null `subscriptionStatus` on the viewer principal is treated as Free (defensive guardrail) — limiter applied, 51st request rejected with HTTP 429.
31. Transaction rollback does NOT release the slot: simulate a constraint surfacing failure that rolls back both the `chat_messages` INSERT and the `conversations.last_message_at` UPDATE; verify zero `chat_messages` rows persisted, `last_message_at` reverted to pre-request value, AND the daily bucket size still grew by 1 (no `releaseMostRecent` was called).
32. `premium_chat_send_cap_override = Long.MAX_VALUE` (or any value > 10,000) falls back to default 50.
33. Shadow-banned sender's send consumes a slot identically: a Free shadow-banned sender at slot 5 successfully sends one message, the daily bucket size becomes 6, and the response is HTTP 201 (the chat-foundation invisible-actor contract is preserved while the cap applies symmetrically).
34. Embedded-field silent-ignore + slot consumption: at slot 5 a Free caller A sends `POST /api/v1/chat/{conversation_id}/messages { content: "halo", embedded_post_id: <uuid> }`; the response is 201, the daily bucket size becomes 6 (exactly one slot consumed — not zero, not two), the inserted row has `embedded_post_id IS NULL`, AND a structured WARN log line records the ignored field with `event = "chat_send_embedded_field_ignored"` (matching the chat-foundation contract per `openspec/specs/chat-conversations/spec.md` § Send-message endpoint). The success-path assertion (slot 5 → slot 6 + WARN) proves the body IS parsed after the limiter passes. **The rejection-path assertion proves limiter-runs-before-body-parse**: at slot 51 the same request MUST return HTTP **429 specifically (NOT 422, NOT 400, NOT 201)** — a 422 / 400 differential would indicate the implementation parsed the body, validated/inspected the embedded fields, and rejected before reaching the limiter; the test MUST also assert via `SpyRateLimiter` that `tryAcquireInvocations == 1` AND zero `chat_send_embedded_field_ignored` WARN log lines were emitted on the 429 path (proving the body was never inspected for embedded fields on the rejected path).

#### Scenario: Test class discoverable
- **WHEN** running `./gradlew :backend:ktor:test --tests '*ChatSendRateLimitTest*'`
- **THEN** the class is discovered AND every numbered scenario above corresponds to at least one `@Test` method

### Requirement: Privileged chat-message emit path — caller-allowlist non-goal

The chat-handler emit step (`NotificationEmitter.emit(...)` for `type = 'chat_message'`) inherits the shipped chat-foundation auth + active-participant + bidirectional-block + shadow-ban-skip composition. The ONLY caller permitted to invoke this composition in this change is the chat send route handler at `POST /api/v1/chat/{conversation_id}/messages` (concretely: `ChatService.send(...)` or whichever class owns the chat send-handler tx). Any future code path that invokes `NotificationEmitter.emit(recipient, type = 'chat_message', ...)` MUST replicate the full composition pre-emit:

1. Bidirectional block check (`SELECT 1 FROM user_blocks WHERE ...`) returning 403 to the caller, OR delegating to the emitter's internal block-suppression
2. Active-participant verification (caller is a participant of the conversation referenced by `body_data.conversation_id`)
3. Sender-shadow-ban skip (read `viewer.isShadowBanned` from request principal — DO NOT issue an additional `SELECT is_shadow_banned`)
4. Tx-internal emit ordering (INSERT chat_messages → emit → UPDATE last_message_at → COMMIT)
5. Post-commit publish skip-coupling with `ChatRealtimeClient.publish(...)` on the SAME shadow-ban condition

OR a separate, distinctly-named notification type SHALL be introduced for the new caller (e.g., a future "broadcast announcement" admin feature would use `type = 'admin_announcement'`, NOT reuse `chat_message`).

This is a paper-trail non-goal — NOT enforced by code in this change. Reviewers of future PRs that emit `chat_message` outside the chat send route are expected to flag the missing composition. Codified here so the expectation is explicit and the chat-message notification surface stays minimal.

#### Scenario: Only the chat send route emits chat_message in this change

- **WHEN** searching the `:backend:ktor` source for callers of `notificationEmitter.emit(...)` with `type = "chat_message"` (or its DI-bound `ChatService` invocation site)
- **THEN** the only caller is the chat send route handler (the file landing the implementation of `POST /api/v1/chat/{conversation_id}/messages`)

#### Scenario: Future caller without composition fails review

- **GIVEN** a hypothetical future PR that adds a new route invoking `notificationEmitter.emit(recipient, type = "chat_message", ...)` directly (e.g., an admin "send system message" feature) without first running the chat-foundation auth + active-participant + bidirectional-block check + sender-shadow-ban skip + post-commit publish skip-coupling
- **WHEN** that PR is reviewed
- **THEN** the reviewer rejects (or asks for changes on) the PR citing this requirement; the future author either (a) adds the full composition before invoking emit, OR (b) introduces a separately-named notification type distinct from `chat_message` (e.g., `admin_announcement`, which would also need its own enum entry, body_data shape, PushCopy template, and security review)

### Requirement: POST /api/v1/chat/{conversation_id}/messages runs `TextModerator.moderate(...)` before INSERT

`POST /api/v1/chat/{conversation_id}/messages` SHALL invoke `TextModerator.moderate(request.content)` AFTER the existing daily rate limit, the conversation-existence + active-participant lookup, the bidirectional block check, and the 1–2000-character content-length guard, AND BEFORE the canonical `chat_messages` INSERT, AND BEFORE the `ChatRealtimeClient.publish(...)` broadcast.

The verdict mapping is:
- **`Verdict.Reject(matchedKeywords)`** → respond HTTP 400 with `error.code = "content_moderated_profanity"` + canonical Bahasa Indonesia message. NO `chat_messages` row inserted, NO `moderation_queue` row written, NO broadcast publish, NO `chat_message` notification, NO `conversations.last_message_at` update. The matched keywords are NOT in the response body.
- **`Verdict.Flag(matchedKeywords)`** → INSERT proceeds; in the same SQL transaction, INSERT one row into `moderation_queue` with `target_type = 'chat_message'`, `target_id = <new_message_id>`, `trigger = 'uu_ite_keyword_match'`, `priority = 5`, `status = 'pending'`, using `ON CONFLICT (target_type, target_id, trigger) DO NOTHING`. The broadcast publish proceeds normally; the `chat_message` notification is emitted normally; `conversations.last_message_at` is updated normally. The recipient sees the message — Layer 2 is soft-flag for admin review, NOT a hide-from-recipient action.
- **`Verdict.Allow`** → INSERT proceeds; no queue row; broadcast + notification + `last_message_at` update unchanged.

The existing send-message endpoint contract at [`openspec/specs/chat-conversations/spec.md`](../../../../specs/chat-conversations/spec.md) `### Requirement: Send-message endpoint` REQUIRES `content` to be a 1–2000 char string (the `embedded_post_*` request fields are silently ignored, deferred to a future `chat-embedded-posts` capability). Therefore every send-message invocation in the current API contract carries a non-empty content string and the moderator runs unconditionally on it. A future `chat-embedded-posts` change that introduces null-content embedded-only sends MUST add its own moderator-bypass scenario then; until that change ships, no skip path exists.

#### Scenario: Profanity hit rejects the chat send, no INSERT or broadcast
- **GIVEN** caller A has an active conversation `C` with a non-blocked recipient B AND the active profanity list contains `"badword"`
- **WHEN** caller A POSTs `{"content": "this badword message"}` to `/api/v1/chat/{C}/messages`
- **THEN** the response is HTTP 400 with `error.code = "content_moderated_profanity"` AND no `chat_messages` row exists for this send AND `conversations.last_message_at` is unchanged AND no `ChatRealtimeClient.publish(...)` call was made AND no `chat_message` notification was emitted AND no `moderation_queue` row exists

#### Scenario: UU ITE flag at threshold inserts message + queue row, broadcasts and notifies normally
- **GIVEN** the active UU ITE list is `["sara1", "sara2", "sara3"]` AND threshold is 3 AND caller A has an active conversation C with B
- **WHEN** caller A POSTs `{"content": "soal sara1 dan sara2 dan sara3"}` to `/api/v1/chat/{C}/messages`
- **THEN** the response is HTTP 201 AND exactly one `chat_messages` row is inserted AND exactly one `moderation_queue` row exists with `target_type = 'chat_message'`, `target_id = <new_message_id>`, `trigger = 'uu_ite_keyword_match'` AND `ChatRealtimeClient.publish(...)` was called once AND `conversations.last_message_at` is updated AND a `chat_message` `notifications` row is emitted for B

#### Scenario: Allowed chat message writes no moderation_queue row
- **GIVEN** caller A has an active conversation C AND the active lists do not match the content
- **WHEN** caller A POSTs `{"content": "halo, apa kabar?"}`
- **THEN** the response is HTTP 201 AND no `moderation_queue` row exists for the new message

#### Scenario: Flag transaction is atomic — INSERT failure rolls back queue row AND broadcast does not fire
- **GIVEN** a Flag verdict produces a target message id AND the `chat_messages` INSERT subsequently fails (simulated rollback)
- **WHEN** the transaction is committed
- **THEN** no `chat_messages` row exists AND no `moderation_queue` row exists for the target id AND `ChatRealtimeClient.publish(...)` was NOT called (broadcast is post-COMMIT) AND no notification was emitted

### Requirement: Moderator runs AFTER rate limit + block check + length guard, BEFORE INSERT and broadcast (call order)

The integration of `TextModerator.moderate(...)` into `POST /api/v1/chat/{conversation_id}/messages` SHALL be at a call site where:
- The 50/day rate limit (existing `### Requirement: Daily send-rate cap — 50/day Free, unlimited Premium, with WIB stagger`) has already passed.
- The conversation existence + active-participant check has passed (existing `### Requirement: Send-message endpoint`).
- The bidirectional block check has passed (existing block-cascade enforcement).
- The 2000-character content length guard has passed (existing chat-foundation length guard).
- No `INSERT INTO chat_messages ...` has yet been issued in the request transaction.
- `ChatRealtimeClient.publish(...)` has NOT been called yet.

#### Scenario: Chat send rate-limited at 51st send does not invoke moderator
- **GIVEN** Free-tier caller A has 50 successful chat sends in the WIB day AND attempts a 51st
- **WHEN** the request reaches the rate-limit gate
- **THEN** the response is HTTP 429 with the canonical rate-limit code (NOT `content_moderated_profanity`) AND no `TextModerator.moderate(...)` call is recorded for this request

#### Scenario: Block check rejects before moderator runs
- **GIVEN** caller A has been blocked by recipient B (or vice versa)
- **WHEN** caller A POSTs `{"content": "any content here"}` to a conversation with B
- **THEN** the response is HTTP 403 with the canonical block-rejection code (NOT `content_moderated_profanity`) AND no `TextModerator.moderate(...)` call is recorded

#### Scenario: Oversized payload short-circuits before moderator runs
- **WHEN** caller A POSTs `{"content": "<2001-char string>"}` to a valid conversation
- **THEN** the response is HTTP 400 with the existing length-guard error code AND no `TextModerator.moderate(...)` call is recorded

#### Scenario: Reject response body does not leak matched keywords
- **GIVEN** content matched 1 profanity keyword AND `Verdict.Reject(matchedKeywords = listOf("k1"))` was produced
- **WHEN** the response body is captured AND scanned for `"k1"`
- **THEN** the literal does NOT appear in the response body

### Requirement: Get-conversation-by-id endpoint

`GET /api/v1/conversations/{conversation_id}` SHALL be authenticated. It SHALL return ONE conversation the caller is an active participant in, as the SAME nested list-item shape the list endpoint returns:
- `{ "conversation": { "id", "created_at", "last_message_at" }, "partner": { "id", "username", "display_name", "is_premium", "location_city"? }, "unread_count", "last_message"? }`.

`partner.location_city` is the one field the list does not carry (§ "Partner city on the by-id read").

The read SHALL be the List-conversations query narrowed to `c.id = :conversation_id`:
- The same `conversation_participants me` join (`me.user_id = caller AND me.left_at IS NULL`).
- The same `other` join (`other.user_id <> caller AND other.left_at IS NULL`).
- The same `LEFT JOIN visible_users` partner projection with the `COALESCE` placeholders (`'akun_dihapus'` / `'Akun Dihapus'` / `FALSE`).
- The same `unread_count` projection (§ "Conversation unread count").
- The same `last_message` projection (§ "Conversation last-message preview").
- The partner city of § "Partner city on the by-id read", read for the one returned row.

The two list-only filters SHALL NOT apply here: the `q` filter, and the rule that hides an empty conversation from the participant who did not create it. Any active participant can read the conversation by id.

Like the list, it SHALL NOT filter the returned row on `user_blocks` in either direction ("Existing conversations remain visible in history", `docs/02-Product.md`). The partner city does filter on `user_blocks` (§ "Partner city on the by-id read"). The query site SHALL carry `// @allow-no-block-exclusion: chat-history-readable-after-block`.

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

#### Scenario: The by-id read carries the same last message as the list

- **GIVEN** A and B in conversation X, where B's newest message is "Halo"
- **WHEN** A calls `GET /api/v1/conversations/{X}` and `GET /api/v1/conversations`
- **THEN** both carry an identical `last_message` object for X

#### Scenario: The other participant can read an empty conversation by id

- **GIVEN** an empty conversation X created by A with B
- **WHEN** B calls `GET /api/v1/conversations/{X}`
- **THEN** the response is `200` AND the body has no `last_message` key

#### Scenario: The by-id read carries the partner city
- **GIVEN** A and B in conversation X, and B's newest visible post has `city_name` "Bandung"
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** `partner.location_city = "Bandung"` AND every other field equals the list row for X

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

### Requirement: Conversation last-message preview

Every conversation row that `GET /api/v1/conversations` and `GET /api/v1/conversations/{conversation_id}` return SHALL carry an item-level `last_message` object when the caller may see at least one message in that conversation, and SHALL omit the key otherwise. The object describes the message the caller would see at the bottom of the opened thread: the first row of § "List-messages endpoint" for the same caller, under the same sender filter (`sender_id = caller OR the sender is not shadow-banned`) and the same order (`created_at DESC, id DESC`).

| Field | Value |
|---|---|
| `content` | The message text, cut to its first 100 characters. Absent when the message is redacted, and when it is a shared post without text. |
| `created_at` | That message's `created_at`. |
| `is_own` | `true` iff the caller sent it. |
| `is_redacted` | `true` iff `redacted_at` is set. |

- The text of a redacted message SHALL be dropped in the SQL projection, so it never reaches the application. `redaction_reason` SHALL NOT be selected or serialized.
- The object SHALL NOT carry a message id, a sender id, or any field of a shared post's snapshot.
- A `user_blocks` row in either direction SHALL NOT remove the preview: history stays readable after a block, and the preview is a line of that history. The query site SHALL carry `// @allow-no-block-exclusion: chat-history-readable-after-block`.
- The preview SHALL be read in the same SQL statement as the rows (no per-row query), and only for the rows of the returned page. `chat_messages_conv_idx (conversation_id, created_at DESC)` SHALL serve it.

`conversation.last_message_at` keeps its meaning and stays the list's sort key. A client SHALL show `last_message.created_at`, not `last_message_at`, as the time of the row, so the time and the text always belong to the same message.

#### Scenario: The partner's newest message is the preview

- **GIVEN** A and B in conversation X, where A sent "Halo" and then B sent "Nanti aku kabari"
- **WHEN** A lists conversations
- **THEN** X's `last_message` is `{content: "Nanti aku kabari", is_own: false, is_redacted: false}` with that message's `created_at`

#### Scenario: The caller's own newest message is marked as own

- **GIVEN** the same conversation, where A then sent "Oke"
- **WHEN** A and B each list conversations
- **THEN** both see `content = "Oke"` AND `is_own` is `true` for A and `false` for B

#### Scenario: Two messages with the same timestamp follow the thread order

- **GIVEN** two messages in X with an identical `created_at`
- **WHEN** A lists conversations and reads the first page of X's messages
- **THEN** the preview is the message that the thread returns first

#### Scenario: A long message is cut to 100 characters

- **GIVEN** B's newest message has 150 characters, with an emoji as the 100th
- **WHEN** A lists conversations
- **THEN** `content` is exactly the first 100 characters, with the emoji intact

#### Scenario: A redacted newest message hides its text

- **GIVEN** B's newest message was redacted by a moderator with a reason
- **WHEN** A lists conversations
- **THEN** `last_message.is_redacted` is `true` AND the object has no `content` key AND the response body contains neither the original text nor `redaction_reason`

#### Scenario: A shared post without text has no content

- **GIVEN** B's newest message is a shared post with no text
- **WHEN** A lists conversations
- **THEN** `last_message.is_redacted` is `false` AND the object has no `content` key AND the response body contains no part of the post's snapshot

#### Scenario: A shadow-banned partner's messages never become the preview

- **GIVEN** A sent "Halo", then B (`is_shadow_banned = TRUE`) sent "Balas dong"
- **WHEN** A lists conversations
- **THEN** X's `last_message.content` is "Halo" with the time of A's message AND the response body does not contain "Balas dong"

#### Scenario: A conversation with only hidden messages has no preview

- **GIVEN** B (`is_shadow_banned = TRUE`) is the only one who sent messages in X
- **WHEN** A lists conversations
- **THEN** X is in the list with the masked partner AND the item has no `last_message` key

#### Scenario: A shadow-banned caller sees their own messages in the preview

- **GIVEN** A has `is_shadow_banned = TRUE` and sent the newest message in X
- **WHEN** A lists conversations
- **THEN** X's `last_message` is A's message with `is_own = true`

#### Scenario: A block in either direction keeps the preview

- **GIVEN** B's newest message in X is "Halo", and a `user_blocks` row A→B (or B→A) exists
- **WHEN** A lists conversations
- **THEN** X's `last_message.content` is "Halo" AND its `unread_count` is 0

#### Scenario: An empty conversation has no preview

- **GIVEN** A created conversation X and nobody has sent a message
- **WHEN** A lists conversations
- **THEN** X's item has no `last_message` key

#### Scenario: A page of rows takes one statement

- **GIVEN** A has 5 conversations with messages
- **WHEN** the repository lists them
- **THEN** exactly one SQL statement is executed

#### Scenario: The preview read is served by the index

- **WHEN** the list query is planned (EXPLAIN, sequential scans disabled)
- **THEN** the preview read uses `chat_messages_conv_idx` with the conversation id in its index condition AND it sits above the page's LIMIT, so it runs only for returned rows

### Requirement: Conversation search by partner name

`GET /api/v1/conversations` SHALL accept an optional `q` parameter that narrows the caller's own list to conversations whose partner's `username` or `display_name` contains the query, case-insensitively. The `\`, `%` and `_` characters in the query SHALL be matched literally.

**Normalisation and limits.** The server SHALL drop U+0000, trim surrounding whitespace, reject more than 60 Unicode code points with `400 Bad Request` (`error.code = "invalid_request"`), then NFKC-normalise, drop ONE leading `@` and trim again. A missing `q`, or one that is blank after this, SHALL mean no filter.

**What is searched.** The match SHALL run on the joined `visible_users` columns, before the placeholder `COALESCE`. A partner whom `visible_users` hides (shadow-banned or deleted) therefore never matches, neither by their real name nor by the placeholder text. Message text SHALL NOT be searched.

Order, page size, cursor, the empty-conversation rule and the row shape are those of § "List-conversations endpoint". `q` combines with `cursor`; the client sends the same `q` with every page. The filter adds no rate limit and no Premium gate: the caller only narrows their own list.

#### Scenario: A partner is found by part of the display name

- **GIVEN** A has conversations with "Rina Kusuma" (`rina_jkt`) and "Budi Santoso" (`budi.s`)
- **WHEN** A calls `GET /api/v1/conversations?q=kusu`
- **THEN** the response holds only the conversation with Rina

#### Scenario: A partner is found by username, with or without the at sign

- **WHEN** A calls the endpoint with `q=BUDI.` and then with `q=@budi`
- **THEN** both responses hold only the conversation with Budi

#### Scenario: Wildcard characters are literal

- **GIVEN** A has conversations with `rina_jkt` and `rinaxjkt`
- **WHEN** A calls the endpoint with `q=rina_j`, `q=%` and `q=\`
- **THEN** the first response holds only `rina_jkt` AND the other two hold no conversation

#### Scenario: Full-width characters are folded before matching

- **GIVEN** A has conversations with `rina_jkt` and `rinaxjkt`
- **WHEN** A calls the endpoint with the full-width `q=ｒｉｎａ＿ｊ` and then with `q=％`
- **THEN** the first response holds only `rina_jkt` AND the second holds no conversation

#### Scenario: A hidden partner cannot be found

- **GIVEN** A has a conversation with "Rina Kusuma", who has `is_shadow_banned = TRUE`
- **WHEN** A calls the endpoint with `q=rina`, `q=akun` and `q=Dihapus`
- **THEN** none of the responses holds that conversation

#### Scenario: Another person's conversations are never returned

- **GIVEN** B and C have a conversation that A is not part of
- **WHEN** A searches for B's username
- **THEN** that conversation is not in the response

#### Scenario: Message text is not searched

- **GIVEN** a message "ketemu di stasiun" in A's conversation with Budi
- **WHEN** A calls the endpoint with `q=stasiun`
- **THEN** the response holds no conversation

#### Scenario: A blocked partner can still be found

- **GIVEN** a `user_blocks` row in either direction between A and Budi
- **WHEN** A calls the endpoint with `q=budi`
- **THEN** the conversation with Budi is in the response

#### Scenario: A blank query returns the full list

- **WHEN** A calls the endpoint with `q=`, `q=%20%20` and `q=@`
- **THEN** each response equals the response without `q`

#### Scenario: A query that is too long is rejected

- **WHEN** A calls the endpoint with a `q` of 61 characters
- **THEN** the response is `400 Bad Request` with `error.code = "invalid_request"`

#### Scenario: A NUL character does not break the read

- **WHEN** A calls the endpoint with `q=bu%00di`
- **THEN** the response is `200 OK` and holds the conversation with Budi

#### Scenario: A search pages with the cursor

- **GIVEN** A has 5 conversations whose partner's display name contains "Sari", between others that do not match
- **WHEN** A pages with `?q=sari&limit=2` until no cursor is returned
- **THEN** the union is exactly those 5 conversations, in list order, with no overlap and no gap

### Requirement: Partner city on the by-id read

`GET /api/v1/conversations/{conversation_id}` SHALL carry `partner.location_city`: the partner's city as the profile header shows it (`user-profile-read` § "The header location is the newest visible post's city"). It SHALL be the non-empty `city_name` of the partner's newest post in `visible_posts`, newest by `(created_at DESC, id DESC)`.

The profile read and this read SHALL compute it with ONE shared SQL fragment, so the two rules cannot drift. The fragment SHALL look the person up in `visible_users` and SHALL apply the bidirectional `user_blocks` exclusion itself, so no caller can leave either out.

The key SHALL be absent when any of these holds:
- the partner has no visible post, or the newest one has no city;
- the partner is effectively private (the canonical formula, grace included) AND the caller does not follow them;
- a `user_blocks` row exists in either direction between the caller and the partner;
- the partner is shadow-banned or deleted (no `visible_users` row), even though a deleted author's posts stay in `visible_posts`.

`GET /api/v1/conversations` SHALL NOT carry `partner.location_city` on any row.

The value is a place name, never a coordinate or a distance. No `actual_location` or `display_location` is read for it. This is an explicit exception to the rule that non-admin reads use `display_location` only (`openspec/project.md` § Key Architectural Decisions, "Coordinate fuzzing"), accepted by the operator on 2026-12-18 and recorded under that rule. The spatial lint rule (§ Coding Conventions) is untouched: no `ST_DWithin` / `ST_Distance` is involved. `city_name` is the public label the `posts_set_city_tg` trigger writes, the same text every post card and the profile header already show, under the same visibility rules.

#### Scenario: The city is the partner's newest visible post's city
- **GIVEN** A and B in conversation X, and B's visible posts, newest first, have `city_name` "Jakarta Selatan" and "Bandung"
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** `partner.location_city = "Jakarta Selatan"`

#### Scenario: No city key without a city
- **GIVEN** A and B in conversation X, where B has never posted, and separately where B's newest visible post has a NULL or empty `city_name`
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** the `partner` object has no `location_city` key in either case

#### Scenario: A private partner's city shows only to a follower
- **GIVEN** B is effectively private with visible posts that have a city, and B is in conversation X with A and in conversation Y with C, where C follows B and A does not
- **WHEN** A calls `GET /api/v1/conversations/{X}` and C calls `GET /api/v1/conversations/{Y}`
- **THEN** A's `partner` has no `location_city` key AND C's `partner.location_city` is B's newest visible post's city

#### Scenario: A block in either direction hides the city but not the conversation
- **GIVEN** A and B in conversation X, B has a visible post with a city, and a `user_blocks` row A→B (and separately B→A)
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** the response is `200` AND the `partner` object has no `location_city` key in both cases

#### Scenario: A shadow-banned partner has no city
- **GIVEN** A and B in conversation X, B has a post with a city, and B has `is_shadow_banned = TRUE`
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** the `partner` object is the `akun_dihapus` placeholder AND has no `location_city` key

#### Scenario: A deleted partner has no city
- **GIVEN** A and B in conversation X, B has a post with a city, and B's account has `deleted_at` set
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** the `partner` object is the `akun_dihapus` placeholder AND has no `location_city` key

#### Scenario: The list never carries the city
- **GIVEN** A and B in conversation X, and B has a visible post with a city
- **WHEN** A calls `GET /api/v1/conversations`
- **THEN** the row for X has no `partner.location_city` key

#### Scenario: The chat read and the profile read agree
- **GIVEN** A and B in conversation X, B has visible posts with a city, in each of these states: B public; B private and not followed by A; B private and followed by A; B inside the 72-hour privacy-flip grace window and not followed by A; B's opt-in left over from a lapsed Premium (not effectively private); A shadow-banned
- **WHEN** A calls `GET /api/v1/conversations/{X}` and `GET /api/v1/users/{B}`
- **THEN** in every state `partner.location_city` equals the profile's `locationCity` (both absent, or both the same text)

#### Scenario: A block hides the city where the profile is gone
- **GIVEN** A and B in conversation X, B has a visible post with a city, and a `user_blocks` row A→B (and separately B→A)
- **WHEN** A calls `GET /api/v1/users/{B}` and `GET /api/v1/conversations/{X}`
- **THEN** the profile read returns `404` AND the conversation read returns `200` with no `partner.location_city` key

### Requirement: GET /api/v1/conversations/unread-count counts the conversations with unread messages

A Ktor route SHALL be registered at `GET /api/v1/conversations/unread-count` under `authenticate(AUTH_PROVIDER_USER)`, the provider of the other chat routes (so a banned or suspended caller gets the same 403 as on every authed route). It SHALL return HTTP 200 with `{ "count": <int> }`: the number of the caller's conversations that the conversation list would return with `unread_count > 0`, capped at 100. A value of 100 means "100 or more" (the `UNREAD_COUNT_CAP` convention); the client shows "99+" above 99.

The count SHALL be computed over the list's own select (`CONVERSATION_LIST_SELECT`), so the rule for "unread" is the list's rule and the two cannot disagree:
- only conversations in which both the caller and the other participant are still active (`left_at IS NULL`);
- only rows the list returns: a conversation with no message is listed only for its creator, and the count repeats that filter;
- the partner's unredacted messages after the caller's `last_read_at`;
- a conversation with a block in either direction, or with a shadow-banned partner, counts as 0.

Zero conversations with unread messages SHALL return `{ "count": 0 }` with HTTP 200, never 404. The literal path SHALL win over `GET /api/v1/conversations/{conversation_id}`. The route SHALL NOT be rate-limited, like the conversation list and `GET /api/v1/notifications/unread-count`: it is a single bounded read that the client calls only at fixed moments (`mobile-home-tab-host` § "The Pesan section hosts the conversation list with an unread number on its nav item").

#### Scenario: Unauthenticated rejected
- **WHEN** the route is called without a Bearer token
- **THEN** the response is HTTP 401 with `error.code = "token_revoked"` (the shared `auth-jwt` challenge body)

#### Scenario: Counts conversations, not messages
- **GIVEN** Alice has three conversations: one with 2 unread partner messages, one with 1, and one fully read
- **WHEN** Alice calls the route
- **THEN** the response is `{ "count": 2 }`

#### Scenario: Nothing unread returns zero
- **GIVEN** Alice has read every conversation, or has none
- **WHEN** Alice calls `GET /api/v1/conversations/unread-count`
- **THEN** the response is HTTP 200 `{ "count": 0 }`

#### Scenario: Blocked and shadow-banned partners do not count
- **GIVEN** Alice has unread messages from Bob, whom she blocked, from Carol, who blocked her, and from Dan, who is shadow-banned, and no other unread conversation
- **WHEN** Alice calls `GET /api/v1/conversations/unread-count`
- **THEN** the response is `{ "count": 0 }`

#### Scenario: Redacted messages and own messages do not count
- **GIVEN** the only messages after Alice's `last_read_at` in a conversation are a redacted partner message and Alice's own message, and she has no other unread conversation
- **WHEN** Alice calls `GET /api/v1/conversations/unread-count`
- **THEN** the response is `{ "count": 0 }`

#### Scenario: Left conversations do not count
- **GIVEN** a conversation with unread partner messages that Alice has left, and another whose partner has left, and no other unread conversation
- **WHEN** Alice calls `GET /api/v1/conversations/unread-count`
- **THEN** the response is `{ "count": 0 }`

#### Scenario: The count agrees with the list
- **GIVEN** a caller with a mix of unread, read, blocked, shadow-banned and soft-deleted-partner conversations
- **WHEN** the caller requests the count and every page of `GET /api/v1/conversations`
- **THEN** the count equals the number of rows that `GET /api/v1/conversations` (all pages) returns with `unread_count > 0`

#### Scenario: A conversation the list does not show does not count
- **GIVEN** a conversation created by the partner that holds a partner message but has no `last_message_at` (a state no send path leaves)
- **WHEN** the caller requests the count and the list
- **THEN** the list omits the conversation (listed only for its creator) AND the count is 0

#### Scenario: The count is capped at 100
- **GIVEN** Alice has 101 conversations with unread messages
- **WHEN** Alice calls `GET /api/v1/conversations/unread-count`
- **THEN** the response is `{ "count": 100 }`

#### Scenario: The literal path is not read as a conversation id
- **WHEN** an authenticated caller requests `GET /api/v1/conversations/unread-count`
- **THEN** the count handler answers (HTTP 200 with `count`), not the by-id handler

#### Scenario: The route is not rate-limited
- **WHEN** one caller requests the route 301 times in a row (above every per-user read cap the app has)
- **THEN** every response is HTTP 200 with `count` AND none is HTTP 429

