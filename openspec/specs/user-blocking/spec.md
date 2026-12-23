# user-blocking Specification

## Purpose

Defines the user-blocking contract: the V5 `user_blocks` table (schema, constraints, dual cascade FKs to `users`), the `POST/DELETE/GET /api/v1/blocks/*` HTTP endpoints (auth, idempotency, self-block prevention, pagination), and the documented future-cascade hook for follow-style relationships. Block exclusion at read time is enforced by `block-exclusion-lint` and exercised by `nearby-timeline`. As of `social-list-profile-summaries`, `GET /blocks` rows embed the blocked user's profile summary, and since `read-surface-visibility-alignment` they always name the account, with the `akun_dihapus` placeholder for a deleted one; every row stays, so unblock is always possible, while the block ACTIONS deliberately keep existence-based semantics (a hidden harasser must stay blockable; they are spec'd exemptions from the constant-404 visibility contract).

See `docs/05-Implementation.md § User Blocking` and `§ Posts Schema` for the full design.
## Requirements
### Requirement: user_blocks table created via Flyway V5

A migration `V5__user_blocks.sql` SHALL create the `user_blocks` table with columns:
- `blocker_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE`
- `blocked_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE`
- `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
- `CHECK (blocker_id <> blocked_id)`
- `UNIQUE (blocker_id, blocked_id)` (composite primary key OR unique constraint — implementation may pick; both must be enforced)

The migration MUST also create both directional indexes per `docs/05-Implementation.md` §1282–1283:
- `user_blocks_blocker_idx ON user_blocks (blocker_id, blocked_id)` (covered by the UNIQUE constraint if it doubles as PK; explicit if not)
- `user_blocks_blocked_idx ON user_blocks (blocked_id, blocker_id)`

#### Scenario: Migration runs cleanly from V4
- **WHEN** Flyway runs `V5__user_blocks.sql` against a database at V4
- **THEN** the migration succeeds AND `flyway_schema_history` records V5

#### Scenario: All canonical columns present
- **WHEN** querying `information_schema.columns WHERE table_name = 'user_blocks'`
- **THEN** the columns `blocker_id`, `blocked_id`, `created_at` are present with the documented types and nullability

#### Scenario: CHECK constraint rejects self-block
- **WHEN** a direct DB INSERT is attempted with `blocker_id = blocked_id`
- **THEN** the INSERT fails with a check-constraint violation (SQLSTATE `23514`)

#### Scenario: UNIQUE constraint rejects duplicate
- **WHEN** two INSERTs share the same `(blocker_id, blocked_id)`
- **THEN** the second INSERT fails with a unique-constraint violation (SQLSTATE `23505`)

#### Scenario: Both directional indexes exist
- **WHEN** querying `pg_indexes WHERE tablename = 'user_blocks'`
- **THEN** the result contains an index on `(blocker_id, blocked_id)` AND an index on `(blocked_id, blocker_id)`

#### Scenario: Cascade on user hard-delete (blocker side)
- **WHEN** a `users` row referenced as `blocker_id` is hard-deleted
- **THEN** all `user_blocks` rows where `blocker_id = <that user>` are cascade-deleted

#### Scenario: Cascade on user hard-delete (blocked side)
- **WHEN** a `users` row referenced as `blocked_id` is hard-deleted
- **THEN** all `user_blocks` rows where `blocked_id = <that user>` are cascade-deleted

### Requirement: POST /api/v1/blocks/{user_id} creates a block (idempotent)

A Ktor route SHALL be registered at `POST /api/v1/blocks/{user_id}` requiring Bearer JWT auth. On success, the endpoint MUST execute the following statements inside a SINGLE JDBC transaction:
1. `INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (:caller, :path_user_id) ON CONFLICT (blocker_id, blocked_id) DO NOTHING`
2. `DELETE FROM follows WHERE (follower_id = :caller AND followee_id = :path_user_id) OR (follower_id = :path_user_id AND followee_id = :caller)`

Both statements MUST be committed together or rolled back together; a crash between them MUST leave the database in a consistent state (either the block is absent and follows remain, or the block is present and both directions of the follow relationship are gone). The endpoint MUST return HTTP 204 with no body on success, whether or not the INSERT actually inserted (already-blocked case) and whether or not the DELETE removed any rows (no-follow case). Re-blocking an already-blocked user MUST also return 204.

Block and unblock share a rate limit of 30 actions/hour/user via the shared `RateLimiter`, keyed `{scope:rate_block}:{user:<user_id>}` (sliding window, checked before any DB work; shipped as audit fix 03-#3, 2026-06-10). The 31st action within the window MUST return HTTP 429 with error code `rate_limited` and a `Retry-After` header.

#### Scenario: Block churn is rate-limited
- **WHEN** a user has performed 30 block/unblock actions within the rolling hour AND issues another block
- **THEN** the response is HTTP 429 with `error.code = "rate_limited"` AND a positive-integer `Retry-After` header AND no `user_blocks` row is written

The canonical SQL flow is `docs/05-Implementation.md` §1286–1300 and MUST be matched verbatim (module the `followed_id`→`followee_id` rename enacted by V6).

#### Scenario: First block returns 204
- **WHEN** caller A blocks user B for the first time
- **THEN** the response is HTTP 204 AND a `user_blocks` row `(A, B, ...)` exists

#### Scenario: Re-block idempotent
- **WHEN** caller A blocks user B AND then immediately blocks user B again
- **THEN** both responses are HTTP 204 AND there is exactly one `user_blocks` row `(A, B, ...)`

#### Scenario: Unauthenticated rejected
- **WHEN** the request lacks a valid JWT
- **THEN** the response is HTTP 401 with `error.code = "unauthenticated"`

#### Scenario: Block cascades outbound follow
- **WHEN** caller A follows B AND then calls `POST /api/v1/blocks/B`
- **THEN** the response is HTTP 204 AND the `follows` row `(A, B, ...)` no longer exists

#### Scenario: Block cascades inbound follow
- **WHEN** user B follows caller A AND A calls `POST /api/v1/blocks/B`
- **THEN** the response is HTTP 204 AND the `follows` row `(B, A, ...)` no longer exists

#### Scenario: Block cascades both directions in one transaction
- **WHEN** caller A follows B AND B follows A AND A calls `POST /api/v1/blocks/B`
- **THEN** the response is HTTP 204 AND neither `(A, B)` nor `(B, A)` exists in `follows` AND `(A, B)` exists in `user_blocks`

#### Scenario: No follows rows to delete — still 204
- **WHEN** caller A calls `POST /api/v1/blocks/B` AND no `follows` row exists between A and B in either direction
- **THEN** the response is HTTP 204 AND `user_blocks` contains `(A, B)` AND `follows` is unchanged

### Requirement: Self-block rejected at app layer

The route handler SHALL reject requests where the path `user_id` equals the caller's UUID with HTTP 400 and error code `cannot_block_self`. This check MUST run before the DB insert. The DB CHECK constraint serves as defense-in-depth only.

#### Scenario: Self-block returns 400
- **WHEN** caller A calls `POST /api/v1/blocks/A`
- **THEN** the response is HTTP 400 with `error.code = "cannot_block_self"` AND no `user_blocks` row is inserted

#### Scenario: Self-block does not reach DB
- **WHEN** the self-block request is made
- **THEN** no DB INSERT statement is executed for that request (verifiable via test-side spy or query log)

### Requirement: Block target user must exist

The route handler SHALL verify the path `user_id` references an existing `users.id` row before inserting. If the target user does not exist, the response MUST be HTTP 404 with error code `user_not_found`.

#### Scenario: Unknown target rejected
- **WHEN** caller A calls `POST /api/v1/blocks/<uuid that does not exist>`
- **THEN** the response is HTTP 404 with `error.code = "user_not_found"`

### Requirement: DELETE /api/v1/blocks/{user_id} removes a block (idempotent)

A Ktor route SHALL be registered at `DELETE /api/v1/blocks/{user_id}` requiring Bearer JWT auth. The endpoint MUST execute `DELETE FROM user_blocks WHERE blocker_id = :caller AND blocked_id = :path_user_id` and return HTTP 204 regardless of whether a row was deleted.

#### Scenario: Existing block removed
- **WHEN** caller A has previously blocked B AND now calls `DELETE /api/v1/blocks/B`
- **THEN** the response is HTTP 204 AND no `user_blocks` row `(A, B, ...)` exists

#### Scenario: No-op delete still 204
- **WHEN** caller A has not blocked B AND calls `DELETE /api/v1/blocks/B`
- **THEN** the response is HTTP 204 (no error)

### Requirement: GET /api/v1/blocks lists outbound blocks (paginated)

A Ktor route SHALL be registered at `GET /api/v1/blocks?cursor=` requiring Bearer JWT auth. The endpoint MUST return outbound blocks (where `blocker_id = caller`) paginated by keyset on `(created_at DESC, blocked_id DESC)` with a per-page cap of 30.

**Row enrichment.** Each row MUST embed the blocked account's current profile summary, sourced via `LEFT JOIN users u ON u.id = blocked_id AND u.deleted_at IS NULL`: `username`, `displayName`, and `isPremium` computed as `subscription_status = 'premium_active'` only (the `user-profile-read` `isPremium` formula). The summary SHALL NOT depend on the blocked account's moderation state: every account that is not deleted is shown the same way (operator decision 2026-12-23). A row whose account has `deleted_at` set SHALL carry the `COALESCE` placeholders `username = 'akun_dihapus'`, `displayName = 'Akun Dihapus'`, `isPremium = false`. (Deleting an account removes its block rows, but a deleted account can still be blocked afterwards.) A block row MUST surface in every case: the list is the owner's only handle to find and unblock a target whose profile is no longer reachable (bidirectional exclusion 404s the blocked user's profile for the blocker). There is NO block-direction masking (rows are the caller's own outbound blocks; masking on a counter-block would itself leak that the blocked user blocked back). The read uses raw `users`, not `visible_users`, and carries the lint allowlist annotation with that reason.

**Response shape.** The response shape MUST be:

```json
{
  "blocks": [
    {
      "userId": "<uuid>",
      "username": "<string>",
      "displayName": "<string>",
      "isPremium": <boolean>,
      "createdAt": "<ISO-8601 UTC>"
    }
  ],
  "nextCursor": "<string or null>"
}
```

(The example reflects the SHIPPED bare-camelCase wire of `BlockRoutes.kt` — `userId`/`createdAt`/`nextCursor`; the pre-change spec text showed a snake_case example that never matched the shipped DTOs, corrected here following the `mobile-timeline-card-redesign` precedent.) The new fields are declared EXPLICITLY as bare camelCase `username` / `displayName` / `isPremium` (no `@SerialName`), the same profile-summary vocabulary as the `follow-system` lists and `UserProfileResponse`. `createdAt` is the block-edge timestamp.

The cursor MUST use the same base64url-encoded JSON format as the `nearby-timeline` cursor (`{"c":"...","i":"..."}`), but the `i` field encodes the `blocked_id` UUID rather than a post UUID.

#### Scenario: Authenticated list returns own blocks only
- **WHEN** caller A has blocks `(A, B)` and `(A, C)` AND user X has block `(X, Y)` AND caller A calls `GET /api/v1/blocks`
- **THEN** the response contains exactly `[B, C]` (in `created_at DESC` order) AND does NOT contain Y

#### Scenario: Rows embed the blocked user's profile summary with exact camelCase keys
- **WHEN** caller A has blocked a visible user with `username = "raka.jkt"`, `display_name = "Raka Pratama"`, `subscription_status = 'premium_active'`
- **THEN** that row contains `userId`, `username = "raka.jkt"`, `displayName = "Raka Pratama"`, `isPremium = true`, `createdAt` AND contains NO snake_case key variants

#### Scenario: The summary does not depend on the account's moderation state
- **GIVEN** caller A has blocked B, a Premium account (`subscription_status = 'premium_active'`), and has read `GET /api/v1/blocks`
- **WHEN** B becomes `is_shadow_banned = TRUE` AND A reads the list again, and again after `is_shadow_banned` is set back to `FALSE`
- **THEN** all three responses are identical: B's row carries B's current `username`, `displayName` and `isPremium = true`

#### Scenario: A hidden blocked account can be unblocked
- **GIVEN** caller A has blocked B AND B is `is_shadow_banned = TRUE`
- **WHEN** A calls `DELETE /api/v1/blocks/{B}`
- **THEN** the response is HTTP 204 AND the next `GET /api/v1/blocks` no longer contains B

#### Scenario: A deleted blocked account keeps its row with the placeholder
- **WHEN** caller A has a block row for user B AND B has `deleted_at` set (whatever B's `is_shadow_banned`)
- **THEN** `GET /api/v1/blocks` returns B's row with `username = "akun_dihapus"`, `displayName = "Akun Dihapus"`, `isPremium = false` AND `userId` still carries B's UUID (so `DELETE /api/v1/blocks/{B}` remains possible)

#### Scenario: Counter-block does not mask identity
- **WHEN** caller A has blocked visible user B AND B has also blocked A
- **THEN** A's `GET /api/v1/blocks` row for B carries B's real `username`/`displayName` (a block in the other direction never changes the summary)

#### Scenario: Page cap of 30 enforced
- **WHEN** caller A has 50 outbound blocks
- **THEN** the response `blocks` array contains exactly 30 entries AND `nextCursor` is non-null

#### Scenario: nextCursor null on last page
- **WHEN** the response contains <30 entries
- **THEN** `nextCursor` is `null`

### Requirement: Integration test coverage

`BlockEndpointsTest` (tagged `database`) SHALL cover:
1. Block creates row, returns 204.
2. Re-block idempotent (still 204, still one row).
3. Self-block rejected (400 `cannot_block_self`, no row inserted).
4. Block target not found (404 `user_not_found`).
5. Block of a shadow-banned target succeeds (204, row created).
6. Block of a soft-deleted target succeeds (204, row created).
7. Unblock removes row, returns 204.
8. Unblock no-op returns 204.
9. List returns own blocks only, ordered by `created_at DESC`.
10. List rows embed the blocked user's profile summary (exact camelCase keys asserted on the raw JSON, no snake_case variants).
11. List shows a shadow-banned blocked user's own summary, identical before, during and after the hidden state, and a deleted one via the COALESCE placeholders; the row survives with the real `userId` in both cases, and a hidden blocked user can be unblocked.
12. Counter-block does not mask identity.
13. List paginates correctly with cursor.
14. All three endpoints (`POST /blocks/{user_id}`, `DELETE /blocks/{user_id}`, `GET /blocks`) return 401 without JWT (corrects the previous enumeration's "four" — only three routes exist).

`MigrationV5SmokeTest` SHALL cover: migration runs cleanly, both indexes exist with the documented column orders, UNIQUE constraint present, CHECK constraint present, both FK cascades behave as specified.

#### Scenario: Both test classes discoverable
- **WHEN** running `./gradlew :backend:ktor:test --tests '*BlockEndpointsTest*' --tests '*MigrationV5SmokeTest*'`
- **THEN** both classes are discovered AND every numbered scenario above corresponds to at least one `@Test` method

### Requirement: Follow-cascade enforced at block time

The block flow SHALL enforce the invariant "a `user_blocks` row implies no `follows` row in either direction between the same two user UUIDs." The invariant is enforced IN THE APPLICATION (not via a DB trigger) by the transactional `INSERT` + bidirectional `DELETE` described in the modified `POST /api/v1/blocks/{user_id}` requirement above. No DB-level trigger, CHECK constraint, or foreign-key coupling between `user_blocks` and `follows` is required or permitted.

#### Scenario: Invariant holds after block
- **WHEN** the caller completes `POST /api/v1/blocks/B`
- **THEN** for the pair `(caller, B)`, at most one of the following is true in the committed DB state: (a) `user_blocks` row exists OR (b) `follows` row exists in either direction — never both

#### Scenario: Enforcement is in application code, not DB
- **WHEN** inspecting V5 and V6 migration files plus any later migrations
- **THEN** no trigger, rule, or cascade-between-tables coupling exists that would enforce this invariant at the DB level

### Requirement: Blocks suppress notifications at write time, not read time

V10 introduces the first cross-feature consumer of `user_blocks` for notification suppression. The `NotificationEmitter` SHALL check `user_blocks` bidirectionally BEFORE inserting a `notifications` row, and SHALL skip the insert if any block row exists in either direction between the actor and the recipient. Suppression is write-time: once a notification is not written, it cannot be retroactively materialised if the block is later lifted.

Bidirectional suppression means: if EITHER `(blocker_id = recipient, blocked_id = actor)` OR `(blocker_id = actor, blocked_id = recipient)` exists in `user_blocks`, no notification row is written. This matches the V5 `user_blocks` bidirectional-visibility contract documented in `docs/02-Product.md` § Blocking.

System-originated emits (actor_user_id = NULL, e.g. `post_auto_hidden`) SKIP the block-check entirely — there is no actor to block. The auto-hide signal is admin/system-sourced and always reaches the target author.

Unblock (`DELETE /api/v1/blocks/{user_id}`) MUST NOT resurrect notifications that were suppressed while the block was active. Notifications suppressed during a block window are lost forever; this is by design, matching the V5 block semantics where historical activity during the block is not replayed.

V10 does NOT change any existing `user_blocks` schema, endpoint contract, or read-path filter. The write-time block-check on notifications is a NEW consumer of the existing table; all prior consumers (timeline read-path filters, follow read-path, reply read-path) remain unchanged.

#### Scenario: Notification suppressed when recipient has blocked actor
- **WHEN** Alice has a `user_blocks` row `(blocker_id = Alice, blocked_id = Bob)` AND Bob performs an action (like/reply/follow) against Alice
- **THEN** the `NotificationEmitter` queries `user_blocks` AND finds the row AND inserts zero `notifications` rows for Alice

#### Scenario: Notification suppressed when actor has blocked recipient (bidirectional)
- **WHEN** Bob has a `user_blocks` row `(blocker_id = Bob, blocked_id = Alice)` AND Bob performs an action against Alice's content (possible if Bob hits a direct-link / cached view of content produced before the block)
- **THEN** the `NotificationEmitter` finds the row in the reverse direction AND inserts zero `notifications` rows for Alice

#### Scenario: Unblock does NOT resurrect suppressed notifications
- **WHEN** Alice blocked Bob AND Bob liked Alice's post during the block window (producing zero notifications) AND Alice later DELETEs the block
- **THEN** zero `notifications` rows for that historical like are materialised (suppression is write-time, not replay-able)

#### Scenario: System-originated emits skip block-check
- **WHEN** the V10 auto-hide flow emits a `post_auto_hidden` notification with `actor_user_id = NULL`
- **THEN** the emitter does NOT issue a `user_blocks` query (no actor to block) AND the notification row is written regardless of any blocks Alice has in her table

#### Scenario: user_blocks schema and endpoints unchanged
- **WHEN** comparing `user_blocks` DDL, `POST /api/v1/blocks`, `DELETE /api/v1/blocks/{user_id}`, and `GET /api/v1/blocks` pre-V10 and post-V10
- **THEN** all schemas, response shapes, and behavior match the V5 contract byte-for-byte (V10 adds a new consumer but does not alter blocking itself)

#### Scenario: Block-check happens inside the emit transaction
- **WHEN** `NotificationEmitter.emit(...)` runs inside a transaction that also inserts the triggering event (like/reply/follow row)
- **THEN** the `user_blocks` SELECT sees the same transactional snapshot — a block inserted in the same transaction (hypothetical edge case) would be visible to the emitter, and the notification would be suppressed accordingly

### Requirement: Block actions deliberately retain existence-based semantics

`POST /api/v1/blocks/{user_id}` and `DELETE /api/v1/blocks/{user_id}` SHALL NOT adopt the constant-404 visibility contract that `user-profile-read`, the `follow-system` lists, and `POST /follows` use. Block-create MUST keep resolving the target against existence (raw `users` FK semantics): a shadow-banned or soft-deleted target MUST still be blockable (HTTP 204, `user_blocks` row created) — a user must always be able to block a harasser whose account has since been hidden, and chat or other surfaces may still expose hidden users' past activity. Only a hard-nonexistent target yields 404 `user_not_found`. `DELETE /blocks/{user_id}` remains 204 regardless of prior state.

The residual side-channel this preserves — `POST /blocks` answering 204 for a hidden-but-existing target versus 404 for a hard-nonexistent UUID — is ACCEPTED: exploiting it costs a real block mutation (which immediately hides the target from the prober bidirectionally) inside the 30/h block rate-limit bucket. This trade-off is deliberate (safety over oracle-closure) and any future change tightening block-action semantics MUST modify this requirement explicitly.

#### Scenario: Shadow-banned target still blockable
- **WHEN** caller A calls `POST /api/v1/blocks/T` where T has `is_shadow_banned = TRUE` and no prior block exists
- **THEN** the response is HTTP 204 AND a `user_blocks` row `(A, T)` exists

#### Scenario: Soft-deleted target still blockable
- **WHEN** caller A calls `POST /api/v1/blocks/T` where T has `deleted_at IS NOT NULL`
- **THEN** the response is HTTP 204 AND a `user_blocks` row `(A, T)` exists

#### Scenario: Hard-nonexistent target still 404s
- **WHEN** caller A calls `POST /api/v1/blocks/<uuid that has never existed>`
- **THEN** the response is HTTP 404 with `error.code = "user_not_found"`

#### Scenario: Negative guard — block actions are exempt from the constant-404 alignment
- **WHEN** auditing which endpoints implement the constant-404 visibility contract
- **THEN** `POST /api/v1/blocks/{user_id}` and `DELETE /api/v1/blocks/{user_id}` are documented exemptions per this requirement (the lists and follow endpoints are NOT exempt)

