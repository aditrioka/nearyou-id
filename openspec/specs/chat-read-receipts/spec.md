# chat-read-receipts Specification

## Purpose
The chat-read-receipts capability shows the sender a double tick (`done_all`) on their own messages once the other person has read them, behind one switch per user (`users.read_receipts_enabled`, on by default, read and written through `GET` / `PATCH /api/v1/user/read-receipts` on every tier) that works both ways: whoever turns it off neither sends receipts nor sees them. Receipts come from a second, shared cursor, `conversation_participants.receipt_read_at` (V51), which mark-read moves only while the reader shares receipts and neither person has blocked the other, so reads made while the switch was off or across a block never show. The message list carries only `partner_read_through`, the `created_at` of the newest own message the other person has read, never their `last_read_at`, and leaves it out when either switch is off, a block exists, or the other person is shadow-banned, deleted or has left. A moved value is published as a `read_receipt` event on the conversation's existing realtime channel after the commit; receipts never send a push or create a notification row. V51 also re-creates `visible_users` with an explicit column list.
## Requirements
### Requirement: V51 stores the switch on users and a shared read cursor on conversation_participants

Flyway migration `V51__chat_read_receipts.sql` SHALL make three changes and nothing else:
- add `users.read_receipts_enabled BOOLEAN NOT NULL DEFAULT TRUE`;
- add `conversation_participants.receipt_read_at TIMESTAMPTZ`, nullable with no default;
- re-create `visible_users`.

It SHALL NOT backfill or rewrite any existing row: every existing user reads `TRUE` and every existing participant row reads `NULL`.

`visible_users` SHALL be re-created with `CREATE OR REPLACE VIEW`. The rebuild SHALL list the view's existing columns one by one, in their existing order, and append `read_receipts_enabled` at the end. The `WHERE u.deleted_at IS NULL AND u.is_shadow_banned = FALSE` filter SHALL be unchanged. The migration SHALL NOT use `SELECT u.*`: that form would also append `users.banned_at` and `users.ban_origin`, which V42 keeps out of the view. If a database's view differs in the name, order or type of any listed column, the `CREATE OR REPLACE` fails and the migration rolls back. A view whose columns are a strict prefix of the list would be extended without an error, which is why its column list is compared on staging before V51 goes there (task 9.6).

The migration SHALL be re-appliable: it uses `ADD COLUMN IF NOT EXISTS`, and re-creating the same view is a no-op.

#### Scenario: Existing rows read the defaults

- **GIVEN** a user row and a `conversation_participants` row that existed before V51
- **WHEN** V51 has run
- **THEN** the user's `read_receipts_enabled` is `TRUE` AND the participant's `receipt_read_at` is `NULL`

#### Scenario: The view gains exactly the switch

- **WHEN** the `visible_users` columns are read from `information_schema.columns` after V51
- **THEN** they are the V50 columns in the same order followed by `read_receipts_enabled` AND neither `banned_at` nor `ban_origin` is among them

#### Scenario: The view still hides shadow-banned and deleted users

- **GIVEN** one active user, one with `is_shadow_banned = TRUE` and one with `deleted_at` set
- **WHEN** `visible_users` is queried after V51
- **THEN** only the active user is returned

#### Scenario: Re-applying V51 changes nothing

- **WHEN** the V51 statements run a second time on a database already at V51
- **THEN** they succeed AND the columns, defaults and view are unchanged

### Requirement: GET and PATCH /api/v1/user/read-receipts read and write the caller's switch

The backend SHALL expose two routes, both authenticated with a Bearer JWT via `AUTH_PROVIDER_USER`:
- `GET /api/v1/user/read-receipts`, returning `200` with `{"readReceipts": <boolean>}`;
- `PATCH /api/v1/user/read-receipts`, accepting `{"readReceipts": <boolean>}`. It SHALL store the value in the caller's `users.read_receipts_enabled` with a single-statement `UPDATE` and return `200` echoing the stored value.

The routes SHALL behave like the `hide-distance` pair:
- the user id comes only from the JWT principal;
- the request body is capped at 4096 bytes, and a larger body returns `413` and writes nothing;
- a missing, non-boolean or unparseable `readReceipts` returns `400` and writes nothing;
- the write is allowed for every `subscription_status`;
- neither route is rate-limited at the per-endpoint layer.

#### Scenario: Turning receipts off and on persists

- **WHEN** an authenticated user sends `PATCH /api/v1/user/read-receipts` with `{"readReceipts": false}`, then with `{"readReceipts": true}`
- **THEN** each response is `200` echoing the sent value AND after each call `users.read_receipts_enabled` equals it

#### Scenario: GET returns the stored switch

- **GIVEN** a user whose `read_receipts_enabled` is `FALSE`
- **WHEN** they call `GET /api/v1/user/read-receipts`
- **THEN** the response is `200` with body `{"readReceipts": false}`

#### Scenario: A Free user may change the switch

- **WHEN** a `free` user sends `{"readReceipts": false}`
- **THEN** the response is `200` AND the stored value is `FALSE`

#### Scenario: Unauthenticated calls are rejected

- **WHEN** either route is called without a valid JWT
- **THEN** the response is `401` AND no `users` row changes

#### Scenario: A malformed body is rejected

- **WHEN** an authenticated user sends `{}`, `{"readReceipts": "no"}` or a non-JSON body
- **THEN** the response is `400` AND the stored value is unchanged

#### Scenario: An oversized body is rejected

- **WHEN** an authenticated user sends a valid `{"readReceipts": false}` padded past 4096 bytes
- **THEN** the response is `413` AND the stored value is unchanged

#### Scenario: The switch routes are not rate-limited

- **WHEN** an authenticated user sends 30 `PATCH` requests and 30 `GET` requests in a row
- **THEN** every response is `200` AND none is `429`

#### Scenario: The write targets only the caller

- **WHEN** an authenticated user calls `PATCH /api/v1/user/read-receipts`
- **THEN** only the principal's own `users` row is updated AND the route accepts no user id in its path, query or body

### Requirement: The shared read cursor moves only while the reader shares receipts

`conversation_participants.receipt_read_at` is the reader's read cursor as it is shared with the other person. Only `PATCH /api/v1/chat/{conversation_id}/read` (`chat-conversations` § "Mark-conversation-read endpoint") SHALL write it. That call SHALL set it to `GREATEST(receipt_read_at, NOW())` only when both of these hold:
- the reader's `read_receipts_enabled` is `TRUE`;
- no `user_blocks` row exists in either direction between the reader and the other participant.

Otherwise it SHALL leave the column unchanged. The cursor never moves backwards. A shadow-banned reader's cursor moves like anyone else's. Their reads show to the other person only once the ban is lifted, as their messages do (§ "The message list carries how far your own messages were read, and nothing more").

Receipts SHALL be computed from `receipt_read_at` only, never from `last_read_at`. As a result:
- reads made while the reader's switch was off never show later;
- nothing about reading crosses a block, in either direction;
- messages read before V51 show nothing until the reader opens the thread again after V51.

#### Scenario: Reads made while the switch is off never show later

- **GIVEN** A sent message M to B; B has `read_receipts_enabled = FALSE`
- **WHEN** B marks the conversation read, then turns the switch on, and A lists the messages
- **THEN** B's `receipt_read_at` is still `NULL` AND A's response has no `partner_read_through`

#### Scenario: A reader with the switch on moves the shared cursor

- **GIVEN** A and B both have the switch on and no block exists
- **WHEN** B marks the conversation read
- **THEN** B's `receipt_read_at` and `last_read_at` are both set to the same `NOW()`

#### Scenario: A block stops the cursor in either direction

- **GIVEN** B's `receipt_read_at` is T1 and a `user_blocks` row exists (A→B, and separately B→A)
- **WHEN** B marks the conversation read at T2 > T1
- **THEN** the response is `204` AND B's `last_read_at` is T2 AND B's `receipt_read_at` is still T1

#### Scenario: After an unblock the next read moves the cursor again

- **GIVEN** the block of the previous scenario is removed
- **WHEN** B marks the conversation read at T3
- **THEN** B's `receipt_read_at` is T3

#### Scenario: Reads before V51 show no tick

- **GIVEN** before V51, B read every message A sent (B's `last_read_at` is set)
- **WHEN** V51 has run and A lists the messages before B opens the thread again
- **THEN** A's response has no `partner_read_through`

### Requirement: The message list carries how far your own messages were read, and nothing more

`GET /api/v1/chat/{conversation_id}/messages` SHALL carry `partner_read_through` (`chat-conversations` § "List-messages endpoint"). Its value is the largest `created_at` among the caller's own `chat_messages` in the conversation with `created_at <= partner.receipt_read_at`. It SHALL be formatted exactly like a message row's `created_at`.

The field SHALL be absent unless all of these hold:
1. the caller's `read_receipts_enabled` is `TRUE`;
2. the other participant's row has `left_at IS NULL`;
3. that participant is in `visible_users` (neither shadow-banned nor deleted);
4. that participant's `read_receipts_enabled` is `TRUE`;
5. no `user_blocks` row exists in either direction between the two participants;
6. at least one of the caller's messages has `created_at <= partner.receipt_read_at`.

While a block exists in either direction, the field is absent for both participants, so nothing about reading crosses a block. The shared cursor does not move during the block either (§ "The shared read cursor moves only while the reader shares receipts"). After an unblock, the ticks earned before the block come back, and reads made during the block never show.

The other person's `last_read_at` and `receipt_read_at` SHALL NOT appear in any response, realtime payload or export. `partner_read_through` SHALL appear only on the message list. The conversation list, the by-id read, the send response and notifications SHALL NOT carry it.

#### Scenario: Both switches on returns the newest read own message

- **GIVEN** A sent M1 (T1) and M2 (T3); B's `receipt_read_at` is T2 with T1 < T2 < T3; both switches are on
- **WHEN** A lists the messages
- **THEN** `partner_read_through` equals M1's `created_at` exactly (not T2)

#### Scenario: Either switch off removes the value in both directions

- **GIVEN** the state of the previous scenario
- **WHEN** B turns the switch off and A lists the messages, and separately A turns it off (B's on) and A lists the messages
- **THEN** both responses have no `partner_read_through`

#### Scenario: Turning the switch back on shows the cursor again

- **GIVEN** B turned the switch off after the first scenario, then on again without reading
- **WHEN** A lists the messages
- **THEN** `partner_read_through` equals M1's `created_at`

#### Scenario: A shadow-banned partner gives no receipt

- **GIVEN** both switches on, B's `receipt_read_at` covers A's messages, and B has `is_shadow_banned = TRUE`
- **WHEN** A lists the messages
- **THEN** the response has no `partner_read_through`

#### Scenario: A deleted partner gives no receipt

- **GIVEN** the same, but B has `deleted_at` set instead of the shadow ban
- **WHEN** A lists the messages
- **THEN** the response has no `partner_read_through`

#### Scenario: A partner who left gives no receipt

- **GIVEN** the same, but B's participant row has `left_at` set
- **WHEN** A lists the messages
- **THEN** the response has no `partner_read_through`

#### Scenario: A block hides the receipt in both directions

- **GIVEN** both switches on, B's `receipt_read_at` covers A's M1, A's `receipt_read_at` covers B's P1, then A blocks B (and, as a separate case, B blocks A)
- **WHEN** A lists the messages and B lists the messages
- **THEN** neither response has `partner_read_through`

#### Scenario: After an unblock the ticks earned before the block come back

- **GIVEN** A sent M1 and M2 before the block, B's `receipt_read_at` covered M1 only, B marked the conversation read during the block, and the block is then removed
- **WHEN** A lists the messages before B reads again
- **THEN** `partner_read_through` equals M1's `created_at` (the read made during the block does not show)

#### Scenario: A shadow-banned reader's reads show after the ban is lifted

- **GIVEN** both switches on, B has `is_shadow_banned = TRUE`, and B marks the conversation read, covering A's M1
- **WHEN** A lists the messages, then the ban is lifted and A lists them again
- **THEN** the first response has no `partner_read_through` AND the second has it equal to M1's `created_at`

#### Scenario: A shadow-banned caller still sees the partner's receipts

- **GIVEN** A has `is_shadow_banned = TRUE`, both switches are on, and B's `receipt_read_at` covers A's M1
- **WHEN** A lists the messages
- **THEN** `partner_read_through` equals M1's `created_at`

#### Scenario: No read own message means no value

- **GIVEN** both switches on and B's `receipt_read_at` earlier than every message A sent (or `NULL`, or A sent nothing)
- **WHEN** A lists the messages
- **THEN** the response has no `partner_read_through`

#### Scenario: Every page carries the same value

- **GIVEN** the first scenario's state and enough messages for two pages
- **WHEN** A fetches the first page and then the older page
- **THEN** both responses carry the same `partner_read_through`

#### Scenario: The partner's cursors never leave the server

- **WHEN** the message list, the conversation list, the by-id read, the send response and the `read_receipt` realtime payload are inspected
- **THEN** none of them contains `last_read_at` or `receipt_read_at`, AND only the message list contains `partner_read_through`

### Requirement: Read receipts send no push and create no notification

Moving a read cursor or publishing a `read_receipt` event SHALL NOT insert a `notifications` row and SHALL NOT send an FCM message. The data export carries the requester's own `receipt_read_at` next to their `last_read_at`, and never the other participant's (`account-data-export` § "Chat read state export carries only the requester's own read state").

#### Scenario: A receipt creates no notification

- **GIVEN** both switches on and A sent M to B
- **WHEN** B marks the conversation read and the cursor moves
- **THEN** the `notifications` table has no new row AND no FCM dispatch was requested

