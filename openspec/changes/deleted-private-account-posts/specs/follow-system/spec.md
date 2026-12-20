## MODIFIED Requirements

### Requirement: Follow target user must exist

The route handler SHALL resolve the path `user_id` under the `user-profile-read` visibility contract BEFORE inserting: the target MUST exist in `visible_users` (never raw `users`) AND have no `user_blocks` row in either direction relative to the caller. If the target is unresolvable — unknown UUID, soft-deleted, shadow-banned, or blocked-in-either-direction — the response MUST be HTTP 404 with the CONSTANT byte-identical body `{"error":{"code":"user_not_found"}}` (no `message` field, no cause or direction hint), identical to the `user-profile-read` 404 body, emitted as a constant text body (not via map serialization) so the bytes cannot drift between causes.

The pre-insert in-transaction guard MUST remain: `followInTx` takes the canonical user-pair advisory lock and re-checks bidirectional `user_blocks` inside the transaction, so a block that lands between the resolution gate and the INSERT still prevents the edge; that path MUST map to the SAME constant 404 (no 409 path remains). The FK-violation backstop (SQLSTATE `23503` on INSERT) MUST also map to the same constant 404.

The same transaction MUST lock the `users` rows of both accounts (`FOR KEY SHARE`) and re-check `deleted_at IS NULL` before the INSERT; when either account was hard-deleted after the resolution gate, the response is the same constant 404. The hard delete removes every follow of the account, and the private gate relies on that (`account-hard-delete-worker`).

#### Scenario: Unknown target rejected
- **WHEN** caller A calls `POST /api/v1/follows/<uuid that does not exist>`
- **THEN** the response is HTTP 404 with body exactly `{"error":{"code":"user_not_found"}}`

#### Scenario: Shadow-banned target unresolvable
- **WHEN** caller A calls `POST /api/v1/follows/T` where T has `is_shadow_banned = TRUE`
- **THEN** the response is HTTP 404 with the constant body AND no `follows` row is inserted

#### Scenario: Soft-deleted target unresolvable
- **WHEN** caller A calls `POST /api/v1/follows/T` where T has `deleted_at IS NOT NULL`
- **THEN** the response is HTTP 404 with the constant body AND no `follows` row is inserted

#### Scenario: Caller has blocked target
- **WHEN** caller A has a `user_blocks` row `(A, B)` AND calls `POST /api/v1/follows/B`
- **THEN** the response is HTTP 404 with the constant body AND no `follows` row is inserted

#### Scenario: Target has blocked caller
- **WHEN** user B has a `user_blocks` row `(B, A)` AND caller A calls `POST /api/v1/follows/B`
- **THEN** the response is HTTP 404 with the constant body AND no `follows` row is inserted

#### Scenario: 404 is byte-identical across all causes and matches the profile read
- **WHEN** comparing the 404 responses for an unknown UUID, a shadow-banned target, a soft-deleted target, and both block directions, and the `GET /api/v1/users/{id}` 404
- **THEN** every status is 404 AND every body is byte-identical (`{"error":{"code":"user_not_found"}}`)

#### Scenario: Block landing mid-flight still prevents the edge
- **WHEN** a `user_blocks` row is committed by a concurrent request after caller A's resolution gate passed but before A's `follows` INSERT commits
- **THEN** the in-transaction guard rejects the edge AND the response is the constant 404 AND no `follows` row persists

#### Scenario: Visible unblocked target still followable
- **WHEN** caller A calls `POST /api/v1/follows/B` where B is visible (not shadow-banned, not deleted) and no block exists in either direction
- **THEN** the response is HTTP 204 AND a `follows` row `(A, B)` exists

#### Scenario: A hard delete landing mid-flight leaves no edge
- **GIVEN** caller A whose resolution gate for B has passed
- **WHEN** the hard delete of A or of B commits before, or overlaps with, A's `follows` INSERT
- **THEN** no `follows` row `(A, B)` exists afterwards AND, when the delete came first, the response is the constant 404
