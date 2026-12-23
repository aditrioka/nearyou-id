## MODIFIED Requirements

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
