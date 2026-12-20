## MODIFIED Requirements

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

## ADDED Requirements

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
