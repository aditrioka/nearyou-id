## ADDED Requirements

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
