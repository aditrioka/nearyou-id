## MODIFIED Requirements

### Requirement: The resolve endpoint settles one OVERDUE row by subscription state and writes one audit row

The system SHALL serve `POST /admin/privacy-flips/{user_id}/resolve` as an authenticated route wired INSIDE the `authenticate(ADMIN_AUTH_NAME)` block. The success path requires a valid session, a valid CSRF token, an owner/admin role, and a non-blank reason. On that path it SHALL, in ONE database transaction:

1. **Lock and re-check.** Lock the target `users` row and re-read its `private_profile_opt_in`, `privacy_flip_scheduled_at`, `subscription_status`, and `deleted_at` inside that transaction.
2. **Branch on the re-read row:**
   - When `subscription_status = 'free'` exactly AND `deleted_at IS NULL`, it SHALL **apply** the worker's flip: set `private_profile_opt_in = FALSE` AND `privacy_flip_scheduled_at = NULL`. The resolution is `applied`.
   - For ANY other status (`premium_active`, `premium_billing_retry`, or any status added later), it SHALL **clear the schedule only**: set `privacy_flip_scheduled_at = NULL` and leave `private_profile_opt_in` unchanged. While the stored subscription reads premium, the action fails closed on privacy: the opt-in is never reset. The resolution is `cleared`.
   - For a deleted account (`deleted_at IS NOT NULL`), whatever its status, it SHALL also **clear the schedule only**. The stored opt-in records that the account was private, and resetting it would list its posts again (`private-profile`). The resolution is `cleared`.
3. **Audit.** Write exactly one `admin_actions_log` row:
   - `action_type = 'privacy_flip_resolved'`, `target_type = 'user'`, `target_id = {user_id}`;
   - the acting admin's id and the admin-supplied `reason`;
   - `before_state` = `{private_profile_opt_in, privacy_flip_scheduled_at, subscription_status}` as read under the lock;
   - `after_state` = `{private_profile_opt_in, privacy_flip_scheduled_at: null, subscription_status, resolution}`.

The `subscription_status` itself SHALL NOT change. The `private_profile_opt_in = FALSE` write SHALL carry the `// @allow-privacy-write: admin_resolve` allowlist annotation declared in `openspec/project.md` § Coding Conventions.

#### Scenario: Resolving a non-premium OVERDUE row applies the flip

- **GIVEN** an authenticated owner/admin session with a valid CSRF token AND a live user (`deleted_at IS NULL`) with `subscription_status = 'free'`, `private_profile_opt_in = TRUE`, and an elapsed `privacy_flip_scheduled_at`
- **WHEN** the client sends `POST /admin/privacy-flips/{user_id}/resolve` with a non-blank `reason`
- **THEN** that user's `private_profile_opt_in` SHALL be `FALSE` AND `privacy_flip_scheduled_at` SHALL be `NULL`
- **AND** exactly one `admin_actions_log` row SHALL be written with `action_type = 'privacy_flip_resolved'`, `target_type = 'user'`, `target_id = {user_id}`, the acting admin's id, the supplied reason, and `after_state.resolution = "applied"`

#### Scenario: Resolving a premium_active OVERDUE row clears the schedule only

- **GIVEN** an authenticated owner/admin session with a valid CSRF token AND a user with `subscription_status = 'premium_active'`, `private_profile_opt_in = TRUE`, and an elapsed `privacy_flip_scheduled_at`
- **WHEN** the client sends the resolve `POST` with a non-blank `reason`
- **THEN** that user's `privacy_flip_scheduled_at` SHALL be `NULL` AND `private_profile_opt_in` SHALL remain `TRUE` (a premium-reading user's opt-in is not reset)
- **AND** exactly one `privacy_flip_resolved` audit row SHALL be written with `after_state.resolution = "cleared"`
- **AND** the in-band outcome message SHALL name the `cleared` branch

#### Scenario: A billing-retry user is treated as premium

- **GIVEN** an authenticated owner/admin session with a valid CSRF token AND a user with `subscription_status = 'premium_billing_retry'`, `private_profile_opt_in = TRUE`, and an elapsed `privacy_flip_scheduled_at` (the reachable stale case: a `BILLING_ISSUE` delivered after the `EXPIRATION` that scheduled the flip)
- **WHEN** the client sends the resolve `POST` with a non-blank `reason`
- **THEN** `privacy_flip_scheduled_at` SHALL be `NULL` AND `private_profile_opt_in` SHALL remain `TRUE`

#### Scenario: The audit row snapshots the locked before-state

- **GIVEN** an authenticated owner/admin session AND a live `free` user with `private_profile_opt_in = TRUE` and an elapsed `privacy_flip_scheduled_at = D`
- **WHEN** the resolve succeeds
- **THEN** the audit row's `before_state` SHALL record `private_profile_opt_in = true`, `privacy_flip_scheduled_at = D`, and `subscription_status = "free"`
- **AND** its `after_state` SHALL record `private_profile_opt_in = false`, `privacy_flip_scheduled_at = null`, `subscription_status = "free"`, and `resolution = "applied"`

#### Scenario: A soft-deleted OVERDUE row can be resolved

- **GIVEN** an authenticated owner/admin session AND a `free` user with `deleted_at IS NOT NULL`, `private_profile_opt_in = TRUE` and an elapsed `privacy_flip_scheduled_at` (an account deleted before the deletion worker cleared the schedule itself)
- **WHEN** the client sends the resolve `POST` with a non-blank `reason`
- **THEN** `privacy_flip_scheduled_at` SHALL be `NULL` AND `private_profile_opt_in` SHALL remain `TRUE`
- **AND** one `privacy_flip_resolved` audit row SHALL be written with `after_state.resolution = "cleared"`
- **AND** the in-band outcome message SHALL name a deleted account as a possible reason
