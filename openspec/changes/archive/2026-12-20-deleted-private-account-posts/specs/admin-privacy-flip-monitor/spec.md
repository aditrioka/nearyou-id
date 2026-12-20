## MODIFIED Requirements

### Requirement: Per-row IN_WINDOW / OVERDUE classification

The system SHALL classify every rendered row against a **single request-scoped evaluation instant** (one consistent point in time computed once per request): a row whose `privacy_flip_scheduled_at` is strictly after the evaluation instant SHALL be classified **IN_WINDOW** (mid-grace; the canonical 72h-downgrade-window population per `docs/07-Operations.md`, and accounts with a pending deletion, whose deadline is 30 days after the planned deletion per `account-deletion`), and a row whose `privacy_flip_scheduled_at` is at-or-before the evaluation instant SHALL be classified **OVERDUE** (past its deadline but not yet cleared by the worker — a stuck-row / webhook-handler-bug signal). The boundary is **closed on the OVERDUE side**: a row whose `privacy_flip_scheduled_at` equals the evaluation instant exactly SHALL be OVERDUE (the IN_WINDOW test is strict `>`). The OVERDUE bucket is INTENTIONALLY outside the canonical in-window predicate; the monitor surfaces it as the documented stuck-row extension. The classification AND the `status` filter SHALL be evaluated against the SAME single evaluation instant within one request, so the row's rendered class and the `status`-filtered result set cannot disagree (no read-vs-filter skew, even at the boundary instant). An IN_WINDOW row SHALL render the time remaining until the flip; an OVERDUE row SHALL render how long it has been overdue.

#### Scenario: A future-dated flip is classified IN_WINDOW

- **GIVEN** an authenticated session AND a row whose `privacy_flip_scheduled_at` is in the future
- **WHEN** `GET /admin/privacy-flips` is served
- **THEN** that row SHALL be rendered with the IN_WINDOW status (and a time-remaining indication)

#### Scenario: A past-dated, uncleared flip is classified OVERDUE

- **GIVEN** an authenticated session AND a row whose `privacy_flip_scheduled_at` is in the past (the worker has not cleared it)
- **WHEN** `GET /admin/privacy-flips` is served
- **THEN** that row SHALL be rendered with the OVERDUE status (and an overdue-by indication) — the stuck-row signal is visible, not hidden by the canonical in-window predicate

#### Scenario: Both buckets appear together when unfiltered

- **GIVEN** an authenticated session AND at least one IN_WINDOW row AND at least one OVERDUE row
- **WHEN** `GET /admin/privacy-flips` is served with no `status` filter
- **THEN** the rendered table SHALL contain BOTH the IN_WINDOW row(s) AND the OVERDUE row(s), each carrying its respective classification

#### Scenario: A flip scheduled exactly at the evaluation instant is classified OVERDUE (boundary fencepost)

- **GIVEN** an authenticated session AND a deterministic evaluation instant (e.g. a fixed injected clock) AND a row whose `privacy_flip_scheduled_at` equals that evaluation instant exactly
- **WHEN** `GET /admin/privacy-flips` is served
- **THEN** that row SHALL be classified OVERDUE (the IN_WINDOW test is strict `>`; equality falls to the at-or-before OVERDUE branch)

#### Scenario: The boundary row classifies and filters identically (no read-vs-filter skew)

- **GIVEN** an authenticated session AND a deterministic evaluation instant AND a row whose `privacy_flip_scheduled_at` equals that instant exactly (classified OVERDUE per the boundary rule)
- **WHEN** `GET /admin/privacy-flips?status=overdue` is served AND, separately, `GET /admin/privacy-flips?status=in_window` is served
- **THEN** the boundary row SHALL appear under `status=overdue` AND SHALL NOT appear under `status=in_window` — the same evaluation instant drives both the rendered class and the `status` predicate, so a row can never be OVERDUE in the table yet excluded by `status=overdue` (or vice versa)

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
