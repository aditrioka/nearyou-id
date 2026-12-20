# account-deletion Specification

## Purpose
The account-deletion capability provides user-initiated account deletion (the UU PDP right-to-erasure): `POST` / `DELETE` / `GET /api/v1/account/deletion-request` — schedule a deletion with a 30-day cancellable grace, cancel/restore within the window, and read the pending status (for the mobile restore banner). The `deletion_requests` schema enumerates all four `source` values; a pending-deletion account stays fully functional during grace (NOT session-terminated — it is not a suspension). A 72-hour privacy window does not run out while a deletion is pending, and a restore starts a fresh 72 hours with the usual warning. This lays the `deletion_requests` foundation the downstream admin Hard Delete Queue + Apple S2S delete paths build on. The hard-delete execution lives in the companion `account-hard-delete-worker` capability.
## Requirements
### Requirement: deletion_requests schema

Migration `V27__deletion_requests.sql` SHALL create the `deletion_requests` table **exactly** per the canonical `docs/05-Implementation.md` § Deletion Requests Schema (the migration number MAY be renumbered above V23 at rebase if a concurrent change lands first):

```sql
CREATE TABLE deletion_requests (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    requested_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    scheduled_hard_delete_at TIMESTAMPTZ NOT NULL,
    cancelled_at TIMESTAMPTZ,
    executed_at TIMESTAMPTZ,
    source VARCHAR(32) NOT NULL CHECK (source IN (
        'user', 'apple_s2s_consent_revoked', 'apple_s2s_account_delete', 'admin'
    ))
);

CREATE INDEX deletion_requests_scheduled_idx
    ON deletion_requests(scheduled_hard_delete_at)
    WHERE executed_at IS NULL AND cancelled_at IS NULL;

CREATE INDEX deletion_requests_immediate_idx
    ON deletion_requests(requested_at)
    WHERE source = 'apple_s2s_account_delete'
      AND executed_at IS NULL
      AND cancelled_at IS NULL;
```

The `source` CHECK MUST enumerate all four canonical values even though this change only PRODUCES `'user'` rows (the other three are reserved for the downstream Apple-S2S and admin paths, which then need no further migration). Both partial-index `WHERE` clauses MUST be `NOW()`-free (the partial-index lint invariant).

Migration `V39__deletion_requests_one_pending_grace.sql` (issue #347) SHALL add a partial-**unique** index allowing at most one pending grace-period row per user, so request idempotency holds across concurrent transactions (not only within one statement):

```sql
CREATE UNIQUE INDEX deletion_requests_one_pending_grace_idx
    ON deletion_requests(user_id)
    WHERE cancelled_at IS NULL
      AND executed_at IS NULL
      AND source <> 'apple_s2s_account_delete';
```

`apple_s2s_account_delete` rows MUST stay outside this index: that path is an unconditional immediate insert that escalates an already-pending grace row (`apple-s2s-deletion-flows`), and the moot grace row is no-op'd by the worker's per-user guard. The predicate is `NOW()`-free like the others.

#### Scenario: Table and indexes exist after migration
- **WHEN** the migration set is applied and `deletion_requests` is inspected via `information_schema`
- **THEN** the table exists with columns `id, user_id, requested_at, scheduled_hard_delete_at, cancelled_at, executed_at, source` AND the partial indexes `deletion_requests_scheduled_idx`, `deletion_requests_immediate_idx`, and the UNIQUE `deletion_requests_one_pending_grace_idx` exist

#### Scenario: One pending grace row per user, Apple immediate-delete exempt
- **WHEN** a user already has a pending `'user'` (or `'apple_s2s_consent_revoked'`) row
- **THEN** a second pending grace-source row for that user violates `deletion_requests_one_pending_grace_idx` AND a pending `'apple_s2s_account_delete'` row for the same user is still accepted

#### Scenario: source CHECK rejects an unknown value
- **WHEN** an `INSERT INTO deletion_requests (...) VALUES (..., 'gdpr_export')` is attempted
- **THEN** the database rejects it with a CHECK-constraint violation

#### Scenario: source CHECK accepts all four canonical values
- **WHEN** rows are inserted with `source` of each of `'user'`, `'apple_s2s_consent_revoked'`, `'apple_s2s_account_delete'`, `'admin'`
- **THEN** all four inserts succeed

#### Scenario: Partial-index predicates are NOW()-free
- **WHEN** the `CREATE INDEX` statements for both partial indexes are read
- **THEN** neither `WHERE` clause contains `NOW()` (only `executed_at IS NULL` / `cancelled_at IS NULL` / `source = ...` predicates), so Postgres accepts them as immutable partial indexes

### Requirement: User can request account deletion with a 30-day grace

An authenticated endpoint `POST /api/v1/account/deletion-request` (Bearer JWT via `AUTH_PROVIDER_USER`) SHALL insert a `deletion_requests` row for the calling user with `source = 'user'` and `scheduled_hard_delete_at = NOW() + INTERVAL '30 days'`, and respond `200`/`201` with the scheduled hard-delete timestamp. The operation MUST be **idempotent**: when the user already has a row with `cancelled_at IS NULL AND executed_at IS NULL`, the endpoint MUST NOT insert a second row and MUST return the existing schedule. A user whose only prior request was **cancelled** (or executed — impossible to reach this endpoint post-tombstone) MAY create a new pending request (the partial index excludes cancelled/executed rows from the "already pending" check). An unauthenticated request MUST return `401`. The endpoint is intentionally **not rate-limited** — it is idempotent (a re-request returns the existing row, no amplification), so no per-user throttle is required.

#### Scenario: First request schedules deletion 30 days out
- **WHEN** an authenticated user with no pending request calls `POST /api/v1/account/deletion-request`
- **THEN** the response is success with a `scheduled_hard_delete_at` ≈ `NOW() + 30 days` AND exactly one `deletion_requests` row exists for that user with `source = 'user'`, `cancelled_at IS NULL`, `executed_at IS NULL`

#### Scenario: Re-request is idempotent
- **WHEN** a user who already has one pending (un-cancelled, un-executed) request calls the endpoint again
- **THEN** no second row is inserted AND the response returns the same `scheduled_hard_delete_at` as the existing row

#### Scenario: Concurrent double-request yields one pending row
- **WHEN** two `POST /api/v1/account/deletion-request` calls for the same user overlap (the second arrives while the first's insert is uncommitted)
- **THEN** the second insert is a no-op via `ON CONFLICT DO NOTHING` on `deletion_requests_one_pending_grace_idx`, it returns the first request's `scheduled_hard_delete_at` (re-read after the winner commits), and exactly one pending row exists — never a unique-violation error to the client

#### Scenario: Re-request after a cancellation creates a new pending row
- **WHEN** a user whose only deletion request was cancelled (`cancelled_at IS NOT NULL`) calls `POST /api/v1/account/deletion-request` again
- **THEN** a NEW pending row is inserted with a fresh `scheduled_hard_delete_at` ≈ `NOW() + 30 days` (the cancelled row is not reused) AND the response returns the new schedule

#### Scenario: Unauthenticated request rejected
- **WHEN** a caller without a valid Bearer JWT calls `POST /api/v1/account/deletion-request`
- **THEN** the response is `401` and no row is written

### Requirement: A pending deletion is cancellable within the grace window

An authenticated endpoint (e.g. `DELETE /api/v1/account/deletion-request`) SHALL cancel the caller's pending deletion by setting `cancelled_at = NOW()` on the row where `executed_at IS NULL AND cancelled_at IS NULL`, restoring the account. Cancellation MUST be rejected (no-op `409`/`404`) once `executed_at IS NOT NULL` (the hard-delete already ran). A row with `source = 'apple_s2s_account_delete'` MUST NOT be cancellable (Apple-required immediate deletion) — this guard MUST be enforced even though that source is not produced by this change.

When the cancelled request had extended the 72-hour privacy window (§ "A pending deletion keeps a private profile private"), and no other request of the account is pending, the same transaction SHALL set `privacy_flip_scheduled_at = NOW() + INTERVAL '72 hours'` and write one `privacy_flip_warning` notification with that date. A window that ends sooner than that SHALL NOT be changed.

#### Scenario: Cancel within grace restores the account
- **WHEN** a user with a pending `source = 'user'` request (still within grace, `executed_at IS NULL`) calls the cancel endpoint
- **THEN** the row's `cancelled_at` is set to ≈ `NOW()` AND a subsequent worker scan skips the row (it is no longer due)

#### Scenario: Cancel after execution is rejected
- **WHEN** a user whose request already has `executed_at IS NOT NULL` calls the cancel endpoint
- **THEN** the response is a non-success (`409`/`404`) AND `cancelled_at` remains NULL (no resurrection of a tombstoned account)

#### Scenario: apple_s2s_account_delete rows are non-cancellable
- **WHEN** a cancel is attempted against a `source = 'apple_s2s_account_delete'` row
- **THEN** the cancel is rejected and `cancelled_at` stays NULL

#### Scenario: Restoring a private account whose Premium ended starts a fresh 72 hours
- **GIVEN** a private account whose Premium ended while its deletion was pending
- **WHEN** the person cancels the deletion
- **THEN** `privacy_flip_scheduled_at` is 72 hours from now AND exactly one `privacy_flip_warning` notification with that date is written in the same transaction and pushed after it commits

#### Scenario: Restoring while an Apple account deletion is still pending
- **GIVEN** an account with an extended window, a pending `user` request and a pending `apple_s2s_account_delete` request
- **WHEN** the person cancels the deletion
- **THEN** the `user` request is cancelled AND `privacy_flip_scheduled_at` is unchanged AND no `privacy_flip_warning` is written

#### Scenario: Restoring an account without a held window changes no privacy state
- **WHEN** a person with active Premium, or with a public profile, cancels the deletion
- **THEN** `private_profile_opt_in` and `privacy_flip_scheduled_at` are unchanged AND no `privacy_flip_warning` is written

### Requirement: Deletion status is readable so the client can show the restore deadline

An authenticated read (e.g. `GET /api/v1/account/deletion-request`) SHALL report whether the caller has a pending deletion and, if so, the `scheduled_hard_delete_at` (the restore-by deadline). When no pending request exists it MUST report the no-pending state. It MUST NOT leak any other user's deletion state.

#### Scenario: Status reflects a pending request
- **WHEN** a user with a pending request reads the deletion status
- **THEN** the response indicates a scheduled deletion with the matching `scheduled_hard_delete_at`

#### Scenario: Status when nothing is scheduled
- **WHEN** a user with no pending (un-cancelled, un-executed) request reads the deletion status
- **THEN** the response indicates no scheduled deletion

### Requirement: A pending-deletion account stays fully functional during grace

Requesting deletion SHALL NOT terminate the user's session and SHALL NOT increment `users.token_version`; the account remains fully readable and writable throughout the 30-day grace so the user can seamlessly restore (contrast: suspension is session-terminating). Authenticated routes MUST NOT return `403` solely because a deletion request is pending. (The only user-facing signal is a non-blocking "deletion scheduled, restore by {date}" banner — see `mobile-settings`.)

#### Scenario: Pending-deletion user can still authenticate and write
- **WHEN** a user with a pending `source = 'user'` deletion request (within grace) calls an authenticated write endpoint (e.g. create a post)
- **THEN** the request succeeds (no `403` attributable to the pending deletion)

#### Scenario: Requesting deletion does not bump token_version
- **WHEN** a user calls `POST /api/v1/account/deletion-request`
- **THEN** the user's `token_version` is unchanged AND their existing session/access token remains valid

### Requirement: A pending deletion keeps a private profile private

While an account has a pending deletion request (`executed_at IS NULL AND cancelled_at IS NULL`, any `source`), its 72-hour privacy window SHALL NOT run out before the deletion. Whenever the account has a window that is still running and a pending request, `privacy_flip_scheduled_at` SHALL be moved to the latest `scheduled_hard_delete_at` of its pending requests plus 30 days; a later date already stored SHALL be kept. This SHALL happen in the transaction that creates the second of the two:

- when a deletion is requested (by the user or by an Apple event) while a window is running;
- when an `EXPIRATION` event starts a window while a deletion is pending (`subscription-billing-webhook`).

The margin of 30 days covers a hard-delete run that fails and is retried. An `EXPIRATION` event and a deletion request or a cancellation that overlap SHALL end in the same state as when they run one after the other.

This SHALL NOT make a public account private, and SHALL NOT revive a window that is over. (Restoring a database backup is the one exception, `database-backup`.) Turning the private profile off and renewing Premium clear the window as before.

#### Scenario: The Premium ends during the waiting period
- **GIVEN** a private Premium account with a pending deletion and a visible post
- **WHEN** an `EXPIRATION` event arrives and more than 72 hours pass
- **THEN** the post is absent from a non-follower's Nearby and Global AND, after the hard delete, it is absent from everyone's

#### Scenario: Deletion requested inside the 72-hour window
- **GIVEN** a `free` account with the opt-in on and a window that ends tomorrow
- **WHEN** the person requests deletion
- **THEN** `privacy_flip_scheduled_at` is 30 days after `scheduled_hard_delete_at`

#### Scenario: The Apple events hold the window too
- **GIVEN** an account inside its 72-hour window
- **WHEN** a `consent-revoked` event creates a pending request, or an `account-delete` event does and the immediate deletion fails
- **THEN** `privacy_flip_scheduled_at` is 30 days after that request's `scheduled_hard_delete_at`, so the account is still private when the deletion runs

#### Scenario: A public account stays public
- **WHEN** an account without the opt-in, or a `free` one whose window is over, requests deletion
- **THEN** `private_profile_opt_in` and `privacy_flip_scheduled_at` are unchanged

#### Scenario: Turning the private profile off during the waiting period
- **GIVEN** an account with an extended window
- **WHEN** the person sends `PATCH /api/v1/user/private-profile` with `{"privateProfile": false}`
- **THEN** the profile is public at once AND the hard delete records it as public

#### Scenario: Request and expiration at the same time
- **GIVEN** a private Premium account without a window
- **WHEN** a deletion request and an `EXPIRATION` event for it overlap, in either commit order
- **THEN** the window is extended to 30 days after the planned deletion

#### Scenario: Restore and expiration at the same time
- **WHEN** a cancellation and an `EXPIRATION` event for the same private account overlap, in either commit order
- **THEN** the window ends 72 hours from then, not 30 days after the cancelled deletion

