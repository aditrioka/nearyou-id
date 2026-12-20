## ADDED Requirements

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

## MODIFIED Requirements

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

### Requirement: Get-conversation-by-id endpoint

`GET /api/v1/conversations/{conversation_id}` SHALL be authenticated. It SHALL return ONE conversation the caller is an active participant in, as the SAME nested list-item shape the list endpoint returns:
- `{ "conversation": { "id", "created_at", "last_message_at" }, "partner": { "id", "username", "display_name", "is_premium" }, "unread_count", "last_message"? }`.

The read SHALL be the List-conversations query narrowed to `c.id = :conversation_id`:
- The same `conversation_participants me` join (`me.user_id = caller AND me.left_at IS NULL`).
- The same `other` join (`other.user_id <> caller AND other.left_at IS NULL`).
- The same `LEFT JOIN visible_users` partner projection with the `COALESCE` placeholders (`'akun_dihapus'` / `'Akun Dihapus'` / `FALSE`).
- The same `unread_count` projection (§ "Conversation unread count").
- The same `last_message` projection (§ "Conversation last-message preview").

The two list-only filters SHALL NOT apply here: the `q` filter, and the rule that hides an empty conversation from the participant who did not create it. Any active participant can read the conversation by id.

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

#### Scenario: The by-id read carries the same last message as the list

- **GIVEN** A and B in conversation X, where B's newest message is "Halo"
- **WHEN** A calls `GET /api/v1/conversations/{X}` and `GET /api/v1/conversations`
- **THEN** both carry an identical `last_message` object for X

#### Scenario: The other participant can read an empty conversation by id

- **GIVEN** an empty conversation X created by A with B
- **WHEN** B calls `GET /api/v1/conversations/{X}`
- **THEN** the response is `200` AND the body has no `last_message` key
