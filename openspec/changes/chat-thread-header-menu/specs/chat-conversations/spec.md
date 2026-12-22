## ADDED Requirements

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

## MODIFIED Requirements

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
