## ADDED Requirements

### Requirement: Get-conversation-by-id endpoint

`GET /api/v1/conversations/{conversation_id}` SHALL be authenticated. It SHALL return ONE conversation the caller is an active participant in, as the SAME nested list-item shape the list endpoint returns:
- `{ "conversation": { "id", "created_at", "last_message_at" }, "partner": { "id", "username", "display_name", "is_premium" } }`.

The read SHALL be the List-conversations query narrowed to `c.id = :conversation_id`:
- The same `conversation_participants me` join (`me.user_id = caller AND me.left_at IS NULL`).
- The same `other` join (`other.user_id <> caller AND other.left_at IS NULL`).
- The same `LEFT JOIN visible_users` partner projection with the `COALESCE` placeholders (`'akun_dihapus'` / `'Akun Dihapus'` / `FALSE`).

Like the list, it SHALL NOT filter on `user_blocks` in either direction ("Existing conversations remain visible in history", `docs/02-Product.md`). The query site SHALL carry `// @allow-no-block-exclusion: chat-history-readable-after-block`.

Response mapping:
- An unknown conversation id, and a conversation the caller is not an active participant in (never joined, or `left_at` set), SHALL both produce the same bodiless `404 Not Found`. The read does not reveal whether the conversation exists.
- A non-UUID `conversation_id` SHALL produce `400 Bad Request`.
- An unauthenticated call SHALL produce `401 Unauthorized`.

The endpoint is read-only and SHALL NOT be rate-limited at the per-endpoint layer (parity with `GET /api/v1/conversations`).

#### Scenario: An active participant reads the conversation with its partner

- **GIVEN** A and B are active participants in conversation X
- **WHEN** A calls `GET /api/v1/conversations/{X}`
- **THEN** the response is `200` with `conversation.id = X` AND `partner.username` / `partner.display_name` / `partner.is_premium` are B's values (nested shape, snake_case keys)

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
