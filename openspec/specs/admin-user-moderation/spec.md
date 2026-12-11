# admin-user-moderation Specification

## Purpose

The `admin-user-moderation` capability is the durable home for admin-initiated account-state moderation — changes to a target user's ban / suspension state, served under `/admin/` behind the `admin-login` session + CSRF + role gate. It is the admin panel's FIRST state-changing surface (contrast the read-only `admin-actions-log-viewer`). It currently provides two actions — a server-fixed 7-day **suspend** and a **manual unban** (lifting either a time-bound suspension OR a pre-existing permanent ban) — each applied inside a single transaction that writes one immutable `admin_actions_log` row (attributed to the acting human admin, NEVER the `system` sentinel) and, for suspend, one sanitized `account_action_applied` notification (a fixed `"suspension"` reason code — the admin's free-text reason is audit-only, never echoed to the offender). Actions are role-gated in two tiers: `owner` / `admin` / `moderator` may suspend and lift a time-bound suspension, while lifting a *permanent* ban is restricted to `owner` / `admin`. A third action — a **warning** (a recorded + notified action that issues one `user_warned` audit row and one sanitized `account_action_applied` notification WITHOUT changing any moderation column) — now ships on this SAME capability; the destructive actions (suspend, warn) enforce the shared `admin-destructive-action-rate-limit` cap, while the restorative unban is ungated. Standalone permanent-ban creation and shadow ban remain deferred follow-ups that will extend this capability with further ADDED requirements. The user profile / history browse page now ships as the DISTINCT `admin-user-management` capability, which deep-links from this capability's `/admin/users` lookup result.

See [`docs/07-Operations.md`](../../../docs/07-Operations.md) § Core Features (User Management) + § Security (the destructive-action-rate-limit target, deferred per `docs/08-Roadmap-Risk.md` § Pre-Launch), the `suspension-unban-worker` capability (the automated elapse-driven sibling of manual unban), `system-actor` (the sentinel UUID this MUST NOT use), and `admin-login` (the auth / CSRF / `AdminPrincipal` gate this consumes).
## Requirements
### Requirement: Authenticated GET /admin/users renders the user-moderation lookup surface

The system SHALL serve `GET /admin/users` as an authenticated route, wired INSIDE the `authenticate(ADMIN_AUTH_NAME)` block established by the `admin-login` capability, so the session middleware gates it. On a valid session it SHALL return HTTP 200 with an HTML page that extends the shared admin base layout (per `admin-panel-scaffold`) and renders a lookup form. When the request carries a `q` query parameter that resolves to a user (per the lookup requirement below), the page SHALL ALSO render that user's current moderation state (`is_banned`, `suspended_until`) AND the suspend + unban action controls. The route SHALL be read-only — serving it SHALL NOT write any `admin_actions_log` row and SHALL NOT mutate any table.

#### Scenario: Authenticated request with no query renders the lookup form

- **GIVEN** an authenticated admin session
- **WHEN** the client sends `GET /admin/users` with no `q` parameter, carrying the valid `__Host-admin_session` cookie
- **THEN** the response status SHALL be 200
- **AND** the response body SHALL contain the base-layout structural sections (header, nav, footer) AND a lookup form (an input named `q` and a submit control)

#### Scenario: Authenticated request with a resolving query shows the user's state and action controls

- **GIVEN** an authenticated admin session AND a user exists with `is_banned = FALSE`
- **WHEN** the client sends `GET /admin/users?q=<that-user-uuid>`
- **THEN** the response status SHALL be 200
- **AND** the rendered body SHALL display the user's current `is_banned` / `suspended_until` state
- **AND** the rendered body SHALL contain a suspend control posting to `/admin/users/<that-user-uuid>/suspend` AND an unban control posting to `/admin/users/<that-user-uuid>/unban`

#### Scenario: Unauthenticated request redirects to the login page

- **WHEN** a client sends `GET /admin/users` with no `__Host-admin_session` cookie (or an invalid / expired / revoked / idle-timed-out session)
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/login`
- **AND** no user-moderation content SHALL be served

#### Scenario: HTMX request returns only the result fragment

- **GIVEN** an authenticated admin session
- **WHEN** the client sends `GET /admin/users?q=<uuid>` with header `HX-Request: true`
- **THEN** the response status SHALL be 200
- **AND** the response body SHALL contain the swappable result fragment element
- **AND** the response body SHALL NOT contain the full-page `<html>` document wrapper or the base-layout header/footer (it is a fragment, not a full page)

### Requirement: User lookup resolves by UUID then exact username, lenient on miss

The system SHALL resolve the `q` lookup parameter by first attempting to parse it as a user UUID and selecting that user by primary key; if `q` is not a valid UUID, the system SHALL attempt an EXACT, case-sensitive `users.username` match (the `username` column is `VARCHAR(60) NOT NULL UNIQUE`, so an exact match is deterministic). A value that parses as a UUID SHALL always be resolved via the UUID branch (a hypothetical UUID-shaped username is unreachable by lookup — an acceptable edge given usernames cannot contain the `-` grouping of a UUID under the username regex). All lookups SHALL use parameterized JDBC queries — never string-interpolated SQL. A `q` that resolves to no user SHALL render an inline empty-state ("no matching user") with HTTP 200 — never a 404 or 500. Reads of `users` in the admin module are permitted (the admin module is exempt from the `visible_*`-view + block-exclusion lint).

#### Scenario: Lookup by UUID returns the matching user

- **GIVEN** an authenticated session AND a user with a known UUID
- **WHEN** the client sends `GET /admin/users?q=<that-uuid>`
- **THEN** the response status SHALL be 200 AND the rendered body SHALL display that user's moderation state

#### Scenario: Lookup by exact username returns the matching user

- **GIVEN** an authenticated session AND a user with `username = 'budi_jakarta'`
- **WHEN** the client sends `GET /admin/users?q=budi_jakarta`
- **THEN** the response status SHALL be 200 AND the rendered body SHALL display that user's moderation state

#### Scenario: Username lookup is case-sensitive

- **GIVEN** an authenticated session AND a user with `username = 'budi_jakarta'`
- **WHEN** the client sends `GET /admin/users?q=BUDI_JAKARTA`
- **THEN** the response status SHALL be 200 AND the rendered body SHALL show the empty-state ("no matching user"), because the exact match is case-sensitive

#### Scenario: Non-resolving query renders an empty state, not a 404

- **GIVEN** an authenticated session AND no user matching the query
- **WHEN** the client sends `GET /admin/users?q=does-not-exist`
- **THEN** the response status SHALL be 200
- **AND** the rendered body SHALL contain an empty-state indicator ("no matching user") rather than an error page or a 404

#### Scenario: SQL-metacharacter query is treated as a literal

- **WHEN** an authenticated client sends `GET /admin/users?q=%27%3B+DROP+TABLE+users%3B--` (URL-encoded `'; DROP TABLE users;--`)
- **THEN** the response status SHALL be 200
- **AND** the `users` table SHALL still exist and be queryable afterward (the value matched zero users as a literal; no SQL was executed from it)

### Requirement: A malformed path identifier on the action routes is handled safely

The system SHALL tolerate a malformed `{id}` path segment on `POST /admin/users/{id}/suspend` and `POST /admin/users/{id}/unban` without a 500 and without any state change. A `{id}` that does not parse as a UUID SHALL be rejected with an inline error / 4xx response (the exact code is implementation-defined — 400 Bad Request or a re-rendered error page — but it SHALL NOT be a 500, SHALL NOT mutate any `users` row, and SHALL NOT write any `admin_actions_log` row). This is a distinct parse site from the `GET` lookup's `q` parameter (a path segment, not a query parameter).

#### Scenario: Non-UUID id on the suspend route is rejected without a 500 or state change

- **GIVEN** an authenticated authorized session with a valid CSRF token
- **WHEN** the client sends `POST /admin/users/not-a-uuid/suspend`
- **THEN** the response status SHALL NOT be 500 (it SHALL be a 4xx / inline error)
- **AND** no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

#### Scenario: Non-UUID id on the unban route is rejected without a 500 or state change

- **GIVEN** an authenticated authorized session with a valid CSRF token
- **WHEN** the client sends `POST /admin/users/not-a-uuid/unban`
- **THEN** the response status SHALL NOT be 500 (it SHALL be a 4xx / inline error)
- **AND** no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

### Requirement: Suspend applies a server-fixed 7-day suspension to an eligible user

The system SHALL serve `POST /admin/users/{id}/suspend` (authenticated, role-gated, CSRF-gated per the requirements below). For an ELIGIBLE target — a user that is NOT soft-deleted (`deleted_at IS NULL`) AND NOT already permanently banned (`is_banned = TRUE AND suspended_until IS NULL`) — the handler SHALL set `is_banned = TRUE` AND `suspended_until = NOW() + INTERVAL '7 days'`. The 7-day window SHALL be computed server-side; the handler SHALL NOT accept a client-supplied suspension duration (any such request field SHALL be ignored). The eligibility test for "already suspended" SHALL key on `suspended_until IS NULL` (permanent) vs non-null, NOT on `suspended_until > NOW()` — a user whose `suspended_until` is in the PAST but `is_banned` is still TRUE (the daily worker has not yet swept it) is still re-suspendable. Re-suspending any time-bound-suspended user (future- OR past-dated `suspended_until`) SHALL reset `suspended_until` to `NOW() + INTERVAL '7 days'` and SHALL capture the prior expiry in the audit `before_state`. On success the handler SHALL redirect (303, or `HX-Redirect` for HTMX) back to the user's lookup view.

#### Scenario: Active user is suspended for 7 days

- **GIVEN** an authenticated `moderator`/`admin`/`owner` session (valid CSRF) AND a target user with `is_banned = FALSE`, `deleted_at IS NULL`
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** after the request the target user's row SHALL have `is_banned = TRUE` AND `suspended_until` ≈ `NOW() + INTERVAL '7 days'` (±10s clock tolerance)

#### Scenario: Suspension duration is server-fixed and ignores client-supplied duration

- **GIVEN** an authenticated authorized session (valid CSRF) AND an eligible target user
- **WHEN** the client sends `POST /admin/users/{id}/suspend` with a form field attempting to set a custom duration (e.g. `duration_days=3650`)
- **THEN** `suspended_until` SHALL be ≈ `NOW() + INTERVAL '7 days'` (±10s) — the client-supplied value SHALL be ignored

#### Scenario: Re-suspending a future-dated suspension resets the 7-day clock

- **GIVEN** an authenticated authorized session (valid CSRF) AND a target user with `is_banned = TRUE`, `suspended_until = NOW() + INTERVAL '2 days'`
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** `suspended_until` SHALL be reset to ≈ `NOW() + INTERVAL '7 days'` (±10s)
- **AND** the resulting `admin_actions_log` row's `before_state` `suspended_until` (parsed as an `Instant`) SHALL value-equal the prior expiry (≈ NOW() + 2 days, ±10s) — asserted by parsed-instant equality, NOT string match

#### Scenario: Re-suspending an elapsed-but-unswept suspension is allowed

- **GIVEN** an authenticated authorized session (valid CSRF) AND a target user with `is_banned = TRUE`, `suspended_until = NOW() - INTERVAL '1 hour'` (window elapsed, the daily worker has not yet run), `deleted_at IS NULL`
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** the suspend SHALL be applied (the guard keys on `suspended_until IS NULL`, not on `> NOW()`): `suspended_until` SHALL be reset to ≈ `NOW() + INTERVAL '7 days'`

### Requirement: Suspend is rejected for soft-deleted or permanently-banned targets

The system SHALL reject a suspend request whose target is soft-deleted (`deleted_at IS NOT NULL`) OR already permanently banned (`is_banned = TRUE AND suspended_until IS NULL`). On rejection the handler SHALL make NO state change to the `users` row, SHALL write NO `admin_actions_log` row, SHALL insert NO notification, and SHALL surface an informational message (no 500). Rejecting the permanent-ban case prevents the suspend control from silently DOWNGRADING a permanent ban to a 7-day window.

#### Scenario: Suspending a soft-deleted user is rejected with no state change

- **GIVEN** an authenticated authorized session (valid CSRF) AND a target user with `deleted_at = NOW() - INTERVAL '1 day'`
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** the target user's `is_banned` / `suspended_until` SHALL be unchanged
- **AND** no new `admin_actions_log` row SHALL be written for the target
- **AND** no new `notifications` row SHALL be inserted for the target

#### Scenario: Suspending a permanently-banned user is rejected (no downgrade)

- **GIVEN** an authenticated authorized session (valid CSRF) AND a target user with `is_banned = TRUE` AND `suspended_until IS NULL` (permanent ban)
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** the target user's row SHALL remain `is_banned = TRUE` AND `suspended_until IS NULL` (the permanent ban is NOT downgraded to a time-bound suspension)
- **AND** no new `admin_actions_log` row SHALL be written for the target

### Requirement: Manual unban clears the ban and suspension for a banned target

The system SHALL serve `POST /admin/users/{id}/unban` (authenticated, role-gated, CSRF-gated). For a target that is currently banned (`is_banned = TRUE`), the handler SHALL set `is_banned = FALSE` AND `suspended_until = NULL` — lifting BOTH a time-bound suspension AND a permanent ban (the admin's deliberate override; the permanent-ban case is additionally role-restricted per the role-gate requirement). This is the same `(is_banned, suspended_until) → (FALSE, NULL)` transition the automated `suspension-unban-worker` performs on elapse, triggered early by a human. For a target that is NOT currently banned (`is_banned = FALSE`), the handler SHALL make no state change, SHALL write NO `admin_actions_log` row (the log records only actual transitions), and SHALL surface an informational "user is not banned" message. A soft-deleted-but-banned target MAY be unbanned (lifting a ban on a tombstoned row is harmless; `deleted_at` is unchanged).

#### Scenario: Time-bound-suspended user is unbanned

- **GIVEN** an authenticated authorized session (valid CSRF) AND a target user with `is_banned = TRUE`, `suspended_until = NOW() + INTERVAL '5 days'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** after the request the target user's row SHALL have `is_banned = FALSE` AND `suspended_until = NULL`

#### Scenario: Permanently-banned user is unbanned by an owner/admin override

- **GIVEN** an authenticated `owner` or `admin` session (valid CSRF) AND a target user with `is_banned = TRUE`, `suspended_until IS NULL` (permanent ban)
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** after the request the target user's row SHALL have `is_banned = FALSE` AND `suspended_until = NULL`

#### Scenario: Unbanning a not-currently-banned user is a no-op that writes no audit row

- **GIVEN** an authenticated authorized session (valid CSRF) AND a target user with `is_banned = FALSE`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the target user's row SHALL remain `is_banned = FALSE`
- **AND** no new `admin_actions_log` row SHALL be written for the target (the log records only actual state transitions)

#### Scenario: Soft-deleted-but-banned user may be unbanned

- **GIVEN** an authenticated authorized session (valid CSRF) AND a target user with `is_banned = TRUE`, `suspended_until = NOW() + INTERVAL '3 days'`, `deleted_at = NOW() - INTERVAL '2 days'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the target user's row SHALL have `is_banned = FALSE` AND `suspended_until = NULL` AND `deleted_at` SHALL be unchanged (the unban does not resurrect a tombstoned account)

### Requirement: State-changing actions are role-gated; lifting a permanent ban is restricted to owner/admin

The system SHALL restrict `POST /admin/users/{id}/suspend` and `POST /admin/users/{id}/unban` to admins whose `admin_users.role` is `owner`, `admin`, or `moderator`. A `read_only` admin SHALL be rejected with HTTP 403 (authenticated but unauthorized — NOT a redirect) on either route, with no state change and no audit row. This base role check SHALL run AFTER CSRF validation. ADDITIONALLY, because lifting a PERMANENT ban (`is_banned = TRUE AND suspended_until IS NULL`) is a higher-trust, harder-to-undo action than a 7-day suspension or lifting a time-bound suspension, the unban handler SHALL require `role` ∈ {`owner`, `admin`} when the target is permanently banned — a `moderator` attempting to unban a permanently-banned target SHALL be rejected with HTTP 403, with no state change and no audit row. The permanent-ban role check SHALL occur after reading the target's current state within the same transaction, so the moderator rejection writes nothing. A permanent ban whose `users.ban_origin = 'csam'` is further restricted to `owner` (see "Lifting a CSAM-origin ban by manual unban is restricted to the owner"); the `owner`/`admin` tier below applies to every other permanent ban. (Contrast: `admin-actions-log-viewer` reads are available to ALL roles including `read_only`; this is the first role-gated admin WRITE, and the permanent-ban tier mirrors the higher-trust gate that chat redaction places at `owner`/`admin`.)

#### Scenario: read_only admin is forbidden from suspending

- **GIVEN** an authenticated session for an admin whose `role = 'read_only'` (with a valid CSRF token)
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** the response status SHALL be 403
- **AND** the target user's `is_banned` / `suspended_until` SHALL be unchanged
- **AND** no `user_suspended` `admin_actions_log` row SHALL be written

#### Scenario: read_only admin is forbidden from unbanning

- **GIVEN** an authenticated session for an admin whose `role = 'read_only'` (with a valid CSRF token) AND a banned target user
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the response status SHALL be 403
- **AND** the target user SHALL remain banned AND no `user_unbanned` audit row SHALL be written

#### Scenario: moderator admin is permitted to suspend

- **GIVEN** an authenticated session for an admin whose `role = 'moderator'` (with a valid CSRF token) AND an eligible target user
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** the request SHALL be authorized (not 403) AND the target user SHALL be suspended per the suspend requirement

#### Scenario: moderator admin is permitted to unban a time-bound suspension

- **GIVEN** an authenticated session for an admin whose `role = 'moderator'` (with a valid CSRF token) AND a target user with `is_banned = TRUE`, `suspended_until = NOW() + INTERVAL '4 days'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the request SHALL be authorized AND the target user SHALL have `is_banned = FALSE`, `suspended_until = NULL`

#### Scenario: moderator admin is forbidden from unbanning a permanent ban

- **GIVEN** an authenticated session for an admin whose `role = 'moderator'` (with a valid CSRF token) AND a target user with `is_banned = TRUE`, `suspended_until IS NULL` (permanent ban)
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the response status SHALL be 403
- **AND** the target user SHALL remain `is_banned = TRUE`, `suspended_until IS NULL` AND no `user_unbanned` audit row SHALL be written

#### Scenario: admin role is permitted to unban a permanent ban

- **GIVEN** an authenticated session for an admin whose `role = 'admin'` (with a valid CSRF token) AND a permanently-banned target user whose `ban_origin` is not `'csam'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the request SHALL be authorized AND the target user SHALL have `is_banned = FALSE`, `suspended_until = NULL`

### Requirement: State-changing actions require a valid CSRF token

The system SHALL validate the per-session CSRF token on `POST /admin/users/{id}/suspend` and `POST /admin/users/{id}/unban` via the `admin-login` CSRF contract — each handler SHALL call the shared CSRF validation FIRST (before the role check and any state change), accepting the token from the `X-CSRF-Token` header or the `_csrf` form field. A missing or mismatched token SHALL return HTTP 403, write an `admin_csrf_violation` audit row (per `admin-login`), make no state change, and write no `user_suspended` / `user_unbanned` row.

#### Scenario: Suspend without a CSRF token is rejected

- **GIVEN** an authenticated authorized session
- **WHEN** the client sends `POST /admin/users/{id}/suspend` with no `X-CSRF-Token` header and no `_csrf` form field
- **THEN** the response status SHALL be 403
- **AND** the target user SHALL be unchanged AND no `user_suspended` audit row SHALL be written

#### Scenario: Suspend with a wrong CSRF token is rejected

- **GIVEN** an authenticated authorized session
- **WHEN** the client sends `POST /admin/users/{id}/suspend` with `X-CSRF-Token: <wrong-value>`
- **THEN** the response status SHALL be 403
- **AND** the target user SHALL be unchanged

#### Scenario: Suspend with a valid CSRF token proceeds

- **GIVEN** an authenticated authorized session with stored `csrf_token_hash = SHA-256(<plaintext-csrf>)` AND an eligible target user
- **WHEN** the client sends `POST /admin/users/{id}/suspend` with `X-CSRF-Token: <plaintext-csrf>`
- **THEN** the CSRF check SHALL pass and the target user SHALL be suspended per the suspend requirement

#### Scenario: Unban without a CSRF token is rejected

- **GIVEN** an authenticated authorized session AND a banned target user
- **WHEN** the client sends `POST /admin/users/{id}/unban` with no `X-CSRF-Token` header and no `_csrf` form field
- **THEN** the response status SHALL be 403
- **AND** the target user SHALL remain banned AND no `user_unbanned` audit row SHALL be written

#### Scenario: Unban with a valid CSRF token proceeds

- **GIVEN** an authenticated authorized session (token stored) AND a time-bound-suspended target user
- **WHEN** the client sends `POST /admin/users/{id}/unban` with `X-CSRF-Token: <plaintext-csrf>`
- **THEN** the CSRF check SHALL pass and the target user SHALL be unbanned per the unban requirement

### Requirement: The admin-entered reason is read from the form body after CSRF validation and recorded in the audit row only

The handlers SHALL accept an OPTIONAL admin-entered free-text `reason` as a form field on the suspend / unban POST body. Because the shared CSRF gate may already have consumed the request body via `receiveParameters()` (the `_csrf`-form-field path), and Ktor does NOT re-serve a consumed body without the DoubleReceive plugin, the CSRF gate SHALL stash the parsed form parameters in the call attributes; the handler SHALL read `reason` from those post-validation parameters (via `AdminCsrfGate.formParametersAfterValidation`) AFTER calling `validateCsrf` — returning the same values whether the CSRF token arrived via the header (body untouched, so the handler performs the first read) or the `_csrf` field (body already parsed and stashed by the gate). The free-text `reason` SHALL be recorded in the `admin_actions_log.reason` column (admin-only audit surface), NULL when absent/blank. The free-text `reason` SHALL NOT be echoed into the user-facing notification (see the notification requirement) — it is moderator-internal.

#### Scenario: Suspend with both _csrf and reason in one form body records the reason in the audit row

- **GIVEN** an authenticated authorized session AND an eligible target user
- **WHEN** the client sends `POST /admin/users/{id}/suspend` as an `application/x-www-form-urlencoded` body containing BOTH `_csrf=<plaintext-csrf>` AND `reason=spam+and+harassment`
- **THEN** the CSRF check SHALL pass (token read from the `_csrf` field) AND the suspend SHALL be applied
- **AND** the resulting `admin_actions_log` row's `reason` SHALL be `spam and harassment` (read from the form parameters the CSRF gate stashed, not dropped)

#### Scenario: Suspend with no reason field records a NULL reason

- **GIVEN** an authenticated authorized session AND an eligible target user
- **WHEN** the client sends `POST /admin/users/{id}/suspend` (valid CSRF via header) with no `reason` field
- **THEN** the suspend SHALL be applied AND the resulting `admin_actions_log` row's `reason` SHALL be NULL

### Requirement: Every applied action writes one immutable audit row attributed to the acting human admin

For every action that changes state (a successful suspend, or a successful unban of a banned user), the system SHALL INSERT exactly one `admin_actions_log` row with: `admin_id` = the acting admin's own UUID (the `AdminPrincipal` from the session — NEVER the `system` sentinel UUID `54b53072-540e-3eb8-b8e9-343e71f28176` owned by the `system-actor` capability); `action_type` = `'user_suspended'` for suspend or `'user_unbanned'` for unban; `target_type` = `'user'`; `target_id` = the target user's UUID rendered as text; `reason` = the admin-entered free-text (NULL-tolerant, per the reason requirement); `before_state` = `{"is_banned": <prior>, "suspended_until": <prior | null>}`; `after_state` = `{"is_banned": <new>, "suspended_until": <new | null>}`; `ip` from `call.clientIp` (the `client-ip-extraction` capability — never raw `X-Forwarded-For`); `user_agent` from the request header (NULL when absent). All values SHALL be written via parameterized placeholders.

#### Scenario: Suspend writes a user_suspended row with before/after state

- **WHEN** an active user (`is_banned = FALSE`) is suspended by an authorized admin
- **THEN** exactly one new `admin_actions_log` row SHALL exist with `action_type = 'user_suspended'`, `target_type = 'user'`, `target_id` = the user's UUID, `before_state->>'is_banned' = 'false'`, `after_state->>'is_banned' = 'true'`, AND `after_state->>'suspended_until'` non-null (≈ NOW() + 7 days)

#### Scenario: Unban writes a user_unbanned row with before/after state

- **WHEN** a banned user is unbanned by an authorized admin
- **THEN** exactly one new `admin_actions_log` row SHALL exist with `action_type = 'user_unbanned'`, `target_type = 'user'`, `target_id` = the user's UUID, `before_state->>'is_banned' = 'true'`, AND `after_state = {"is_banned": false, "suspended_until": null}`

#### Scenario: Audit row attributes to the human admin, never the system sentinel

- **WHEN** an authorized admin with UUID `<admin-uuid>` suspends or unbans a user
- **THEN** the resulting `admin_actions_log` row's `admin_id` SHALL equal `<admin-uuid>`
- **AND** `admin_id` SHALL NOT equal the `system` sentinel UUID `54b53072-540e-3eb8-b8e9-343e71f28176`

#### Scenario: Audit row records the forwarded client IP

- **GIVEN** the request carries `CF-Connecting-IP: 1.2.3.4` (per the `client-ip-extraction` capability)
- **WHEN** an authorized admin suspends a user
- **THEN** the resulting `admin_actions_log` row's `ip` SHALL be `1.2.3.4` (NOT the Cloudflare-edge / load-balancer hop)

#### Scenario: Audit row records NULL user_agent when the request omitted the header

- **WHEN** an authorized admin suspends a user via a request that carries NO `User-Agent` header
- **THEN** the resulting `admin_actions_log` row's `user_agent` SHALL be NULL (and the positive case — header present — records the verbatim `User-Agent` value)

### Requirement: Suspend inserts an account_action_applied notification with a sanitized reason; unban inserts none

On a successful suspend, the system SHALL insert exactly one `notifications` row with `user_id` = the suspended (target) user, `type = 'account_action_applied'`, and `body_data` = `{"action_type": "user_suspended", "reason": <sanitized code>, "suspended_until": <ISO-8601 instant>}` per the `docs/05-Implementation.md` notification catalog. The `body_data.reason` SHALL be a SANITIZED, non-free-text value (this change sets it to the fixed code `"suspension"`) — it SHALL NOT carry the admin-entered free-text `reason`, which is moderator-internal and lives only in `admin_actions_log.reason` (the notification is read by the suspended end-user; leaking moderator rationale or third-party PII to the offender is forbidden). The notification row SHALL NOT duplicate `target_id` inside `body_data` (per the catalog), and `actor_user_id` SHALL be NULL (the actor is an admin, not a `public.users` row). On a successful manual unban, the system SHALL insert NO notification row (mirroring `suspension-unban-worker` design D5 — no `account_action_lifted` type exists, and the `account_action_applied` copy does not fit a positive restoration). FCM push dispatch for this notification is out of scope (deferred); the in-app `notifications` row is the in-band signal.

#### Scenario: Suspend inserts one account_action_applied notification for the target

- **WHEN** an active user is suspended by an authorized admin
- **THEN** exactly one new `notifications` row SHALL exist with `user_id` = the target user AND `type = 'account_action_applied'`

#### Scenario: Notification body_data carries the action_type + suspended_until but NOT the free-text reason

- **WHEN** an authorized admin suspends a user with the free-text `reason = 'suspected minor, see report #42'`
- **THEN** the inserted notification's `body_data` SHALL contain `action_type = 'user_suspended'` AND a non-null `suspended_until`
- **AND** the notification's `body_data` SHALL NOT contain the substring `suspected minor` (the free-text reason is recorded ONLY in `admin_actions_log.reason`, never in the user-facing notification)

#### Scenario: Unban inserts no notification

- **WHEN** a banned user is unbanned by an authorized admin
- **THEN** zero new `notifications` rows SHALL be inserted referencing the target user

### Requirement: The state change, its audit row, and its notification commit atomically

The system SHALL execute the `users` UPDATE, the `admin_actions_log` INSERT, and (for suspend) the `notifications` INSERT in a SINGLE database transaction, so they commit or roll back together. If the audit INSERT OR the notification INSERT fails, the user UPDATE SHALL be rolled back — there SHALL never be a state change without its audit row, nor an audit row without the corresponding state change, nor a partial (update-without-notification) suspend.

#### Scenario: Audit-insert failure rolls back the user update (suspend atomicity)

- **GIVEN** an authorized admin suspends an active user BUT the `admin_actions_log` INSERT fails within the transaction (e.g. a constraint violation injected in test)
- **WHEN** the request completes
- **THEN** the transaction SHALL be rolled back: the target user's row SHALL still have `is_banned = FALSE` AND its original `suspended_until` AND no `admin_actions_log` row AND no `notifications` row SHALL have been written for the target

#### Scenario: Notification-insert failure rolls back the user update and audit row (suspend atomicity)

- **GIVEN** an authorized admin suspends an active user BUT the `notifications` INSERT (the last write in the suspend transaction) fails within the transaction (e.g. a constraint violation injected in test)
- **WHEN** the request completes
- **THEN** the transaction SHALL be rolled back: the target user's row SHALL still have `is_banned = FALSE` AND its original `suspended_until` AND NO `admin_actions_log` `user_suspended` row AND NO `notifications` row SHALL have been written for the target

#### Scenario: Successful suspend commits the update, the audit row, and the notification together

- **WHEN** an authorized admin successfully suspends an active user
- **THEN** after the request all three SHALL be present: the target user's row is `is_banned = TRUE` with `suspended_until` ≈ NOW() + 7 days, exactly one `user_suspended` `admin_actions_log` row exists, AND exactly one `account_action_applied` `notifications` row exists for the target

### Requirement: Warning action issues a recorded, notified warning without changing moderation state

The system SHALL serve `POST /admin/users/{id}/warn` as an authenticated route wired INSIDE the `authenticate(ADMIN_AUTH_NAME)` block, role-gated to `owner`/`admin`/`moderator` (a `read_only` admin SHALL be rejected) and CSRF-gated (CSRF validated BEFORE the role check, per the established gate order). For an eligible target — a user that is NOT soft-deleted (`deleted_at IS NULL`) — the handler SHALL, in ONE database transaction: write exactly one immutable `admin_actions_log` row with `action_type = 'user_warned'` (attributed to the acting human admin, NEVER the `system` sentinel UUID; `before_state`/`after_state` record the warning issuance) AND insert exactly one sanitized notification reusing the existing `notifications.type = 'account_action_applied'` with `body_data.action_type = 'warning'`. The warning SHALL NOT mutate any `users` moderation column — `is_banned`, `suspended_until`, `is_shadow_banned`, and `token_version` are all left unchanged. On success the handler SHALL redirect (303, or `HX-Redirect` for HTMX) back to the user's profile/lookup view. The audit row and the notification SHALL commit-or-rollback together (atomic).

#### Scenario: Warning a user writes one audit row and one notification, with no state change

- **GIVEN** an authenticated `moderator`/`admin`/`owner` session (valid CSRF) AND a target user with `is_banned = FALSE`, `deleted_at IS NULL`
- **WHEN** the client sends `POST /admin/users/{id}/warn`
- **THEN** exactly one `admin_actions_log` row with `action_type = 'user_warned'` SHALL be written AND exactly one `notifications` row with `type = 'account_action_applied'` and `body_data.action_type = 'warning'` SHALL be inserted for the target user
- **AND** the target user's `is_banned`, `suspended_until`, `is_shadow_banned`, and `token_version` SHALL be unchanged

#### Scenario: The warning audit row is attributed to the acting human admin

- **GIVEN** an authenticated admin session for a specific `admin_users` row (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/warn`
- **THEN** the resulting `admin_actions_log` row's `admin_id` SHALL be the acting admin's id, NOT the `system` sentinel UUID

#### Scenario: The warning transaction is atomic

- **GIVEN** an authenticated authorized session (valid CSRF) AND an eligible target AND an injected failure on the notification insert
- **WHEN** the client sends `POST /admin/users/{id}/warn`
- **THEN** the whole transaction SHALL roll back: no `admin_actions_log` `user_warned` row SHALL persist AND no `notifications` row SHALL persist

### Requirement: The warning reason is audit-only and never echoed to the warned user

A free-text reason supplied with the warning SHALL be stored in the `admin_actions_log` row only. It SHALL NEVER be placed in the notification `body_data` nor otherwise echoed to the warned user — the user-facing notification carries the fixed `body_data.action_type = 'warning'` and no admin free-text (the same discipline as the suspend action's fixed reason code).

#### Scenario: A free-text warning reason is not surfaced to the user

- **GIVEN** an authenticated authorized session (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/warn` with a `reason` form field containing distinctive text
- **THEN** that distinctive text SHALL appear in the `admin_actions_log` row's `reason` (audit-only) AND SHALL NOT appear anywhere in the inserted `notifications` row's `body_data`

### Requirement: The warning action gates on session, CSRF, and write role, and handles a malformed id safely

`POST /admin/users/{id}/warn` SHALL apply the gate order session → CSRF → write-role → parse `{id}`. An unauthenticated request SHALL redirect to `/admin/login` (302) with no write. A request with a missing or invalid CSRF token SHALL be rejected (403) with an `admin_csrf_violation` audit entry and no warning write — and the CSRF check SHALL precede the role check (a `read_only` admin with a bad CSRF token gets the CSRF rejection). A `read_only` admin with a valid CSRF token SHALL be role-rejected with no write. A `{id}` that does not parse as a UUID SHALL be rejected with a 4xx / inline error (never a 500), mutating nothing and writing no `admin_actions_log` row.

#### Scenario: Unauthenticated warn is redirected with no write

- **WHEN** a client sends `POST /admin/users/{id}/warn` with no valid admin session
- **THEN** the response status SHALL be 302 to `/admin/login` AND no `admin_actions_log` row SHALL be written

#### Scenario: Missing CSRF token is rejected before the role check

- **GIVEN** an authenticated `read_only` admin session
- **WHEN** the client sends `POST /admin/users/{id}/warn` with a missing/invalid CSRF token
- **THEN** the response status SHALL be 403 (CSRF rejection, not a role rejection) AND an `admin_csrf_violation` entry SHALL be recorded AND no `user_warned` row SHALL be written

#### Scenario: Read-only role with valid CSRF is role-rejected

- **GIVEN** an authenticated `read_only` admin session with a valid CSRF token
- **WHEN** the client sends `POST /admin/users/{id}/warn`
- **THEN** the request SHALL be role-rejected AND no `user_warned` row SHALL be written

#### Scenario: Malformed id on the warn route is rejected without a 500 or write

- **GIVEN** an authenticated authorized session with a valid CSRF token
- **WHEN** the client sends `POST /admin/users/not-a-uuid/warn`
- **THEN** the response status SHALL NOT be 500 (it SHALL be a 4xx / inline error) AND no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

### Requirement: The destructive account-state actions enforce the per-admin destructive-action cap

The destructive handlers on this capability — **suspend** (`POST /admin/users/{id}/suspend`) and **warn** (`POST /admin/users/{id}/warn`) — SHALL enforce `admin-destructive-action-rate-limit` before mutating: when the acting admin is at or over the cap, the action SHALL be rejected with an inline "quota exceeded" state, mutating nothing and writing no `admin_actions_log` row (per that capability). The restorative **unban** action (`POST /admin/users/{id}/unban`) is NOT destructive and SHALL NOT be gated by the cap.

#### Scenario: Suspend beyond the cap is rejected without effect

- **GIVEN** an authenticated write-role admin at the destructive-action cap (20 in the trailing hour) AND an eligible target user
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** the response SHALL surface a "quota exceeded" state (not a 5xx) AND the target user's `is_banned` / `suspended_until` SHALL be unchanged AND no new `admin_actions_log` row SHALL be written

#### Scenario: Unban is allowed even at the cap

- **GIVEN** an authenticated write-role admin at the destructive-action cap AND a target user with an active suspension
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the unban SHALL apply normally (the restorative action is not gated by the destructive cap)

### Requirement: Permanent ban applies an irreversible ban to an eligible user

The system SHALL serve `POST /admin/users/{id}/ban` (authenticated, role-gated, CSRF-gated per the requirements below). For an ELIGIBLE target — a user that is NOT soft-deleted (`deleted_at IS NULL`) AND NOT already permanently banned (`is_banned = TRUE AND suspended_until IS NULL`) — the handler SHALL set `is_banned = TRUE` AND `suspended_until = NULL` (a permanent ban with no automatic unban). The handler SHALL NOT modify `token_version` and SHALL NOT delete refresh tokens (mirroring the shipped suspend / unban / report-queue ban — enforcement is the per-request `is_banned` auth check, not session-token invalidation). A target with `is_banned = TRUE AND suspended_until` in the future OR past (a time-bound suspension) IS eligible: banning such a user SHALL escalate it to a permanent ban (`suspended_until = NULL`) and SHALL capture the prior `suspended_until` in the audit `before_state`. The permanent-ban column write SHALL reuse the same enforcement primitive as the report-queue `ban_author` resolution (one ban behavior across both entry points — no divergent second implementation). On success the handler SHALL redirect (303, or `HX-Redirect` for HTMX) back to the user's profile/lookup view.

#### Scenario: Active user is permanently banned

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND a target user with `is_banned = FALSE`, `deleted_at IS NULL`
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** after the request the target user's row SHALL have `is_banned = TRUE` AND `suspended_until IS NULL`

#### Scenario: Banning a time-bound-suspended user escalates to permanent and records the prior expiry

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND a target user with `is_banned = TRUE`, `suspended_until = NOW() + INTERVAL '2 days'`
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** `suspended_until` SHALL become `NULL` (permanent) AND the resulting `admin_actions_log` row's `before_state.suspended_until` (parsed as an `Instant`) SHALL value-equal the prior expiry (≈ NOW() + 2 days, ±10s)

#### Scenario: Permanent ban leaves token_version unchanged

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND an eligible target with a known `token_version`
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** the target's `token_version` SHALL be unchanged (enforcement is the per-request `is_banned` auth check)

#### Scenario: Banning a soft-deleted user is rejected with no state change

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND a target with `deleted_at IS NOT NULL`
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

#### Scenario: Banning an already-permanently-banned user is a no-op that writes no audit row

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND a target with `is_banned = TRUE AND suspended_until IS NULL`
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** the row SHALL remain permanently banned (no change) AND no new `admin_actions_log` row SHALL be written

### Requirement: Shadow ban hides an eligible user's content invisibly

The system SHALL serve `POST /admin/users/{id}/shadow-ban` (authenticated, role-gated, CSRF-gated). For an ELIGIBLE target — NOT soft-deleted (`deleted_at IS NULL`) AND NOT already shadow-banned (`is_shadow_banned = FALSE`) — the handler SHALL set `is_shadow_banned = TRUE` and SHALL change no other column. The shadow-ban column write SHALL reuse the same enforcement primitive as the report-queue `shadow_ban_author` resolution. A shadow ban SHALL be invisible to the offender — the handler SHALL write NO notification. On success the handler SHALL redirect (303, or `HX-Redirect` for HTMX) back to the user's profile/lookup view.

#### Scenario: Active user is shadow-banned

- **GIVEN** an authenticated write-role session (valid CSRF) AND a target with `is_shadow_banned = FALSE`, `deleted_at IS NULL`
- **WHEN** the client sends `POST /admin/users/{id}/shadow-ban`
- **THEN** after the request the target's row SHALL have `is_shadow_banned = TRUE` AND no other moderation column SHALL change

#### Scenario: Shadow-banning a soft-deleted user is rejected with no state change

- **GIVEN** an authenticated write-role session (valid CSRF) AND a target with `deleted_at IS NOT NULL`
- **WHEN** the client sends `POST /admin/users/{id}/shadow-ban`
- **THEN** no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

#### Scenario: Shadow-banning an already-shadow-banned user is a no-op that writes no audit row

- **GIVEN** an authenticated write-role session (valid CSRF) AND a target with `is_shadow_banned = TRUE`
- **WHEN** the client sends `POST /admin/users/{id}/shadow-ban`
- **THEN** the row SHALL remain shadow-banned (no change) AND no new `admin_actions_log` row SHALL be written

### Requirement: Un-shadow-ban lifts a shadow ban for a shadow-banned target

The system SHALL serve `POST /admin/users/{id}/shadow-unban` (authenticated, role-gated, CSRF-gated) as the restorative reversal of a shadow ban — the ONLY admin path that clears `is_shadow_banned` (the existing `unban` action clears `is_banned`/`suspended_until` only and never touches `is_shadow_banned`). For a target with `is_shadow_banned = TRUE` the handler SHALL set `is_shadow_banned = FALSE` and write NO notification. When the target is NOT currently shadow-banned the handler SHALL be a no-op that writes NO `admin_actions_log` row (the log records only actual transitions). A soft-deleted-but-shadow-banned target MAY be un-shadow-banned (`deleted_at` unchanged). On success the handler SHALL redirect (303, or `HX-Redirect` for HTMX) back to the user's profile/lookup view.

#### Scenario: Shadow-banned user is un-shadow-banned

- **GIVEN** an authenticated write-role session (valid CSRF) AND a target with `is_shadow_banned = TRUE`
- **WHEN** the client sends `POST /admin/users/{id}/shadow-unban`
- **THEN** after the request the target's row SHALL have `is_shadow_banned = FALSE`

#### Scenario: Un-shadow-banning a not-shadow-banned user is a no-op that writes no audit row

- **GIVEN** an authenticated write-role session (valid CSRF) AND a target with `is_shadow_banned = FALSE`
- **WHEN** the client sends `POST /admin/users/{id}/shadow-unban`
- **THEN** no `users` row SHALL be mutated AND no new `admin_actions_log` row SHALL be written

### Requirement: The ban / shadow-ban / shadow-unban actions are role-gated

The system SHALL role-gate the three new actions, checked INSIDE the action transaction so a rejected role writes nothing. Permanent ban (`POST /admin/users/{id}/ban`) SHALL be restricted to `owner` / `admin` (the higher-trust tier, symmetric with lifting a permanent ban). Shadow ban (`POST /admin/users/{id}/shadow-ban`) AND un-shadow-ban (`POST /admin/users/{id}/shadow-unban`) SHALL be permitted for all write roles (`owner` / `admin` / `moderator`). A `read_only` admin SHALL be forbidden from all three. A forbidden attempt SHALL mutate no `users` row and write no `admin_actions_log` row.

#### Scenario: moderator is forbidden from permanent ban

- **GIVEN** an authenticated `moderator` session (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** the response SHALL be a forbidden/redirect-to-error result AND no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

#### Scenario: admin is permitted to permanently ban

- **GIVEN** an authenticated `admin` session (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** the target SHALL be permanently banned (`is_banned = TRUE`, `suspended_until IS NULL`)

#### Scenario: moderator is permitted to shadow-ban and un-shadow-ban

- **GIVEN** an authenticated `moderator` session (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/shadow-ban` and then `POST /admin/users/{id}/shadow-unban`
- **THEN** the target SHALL be shadow-banned and then un-shadow-banned (`is_shadow_banned` TRUE then FALSE)

#### Scenario: read_only admin is forbidden from shadow-ban

- **GIVEN** an authenticated `read_only` session (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/shadow-ban`
- **THEN** the response SHALL be forbidden AND no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

### Requirement: The new actions require a valid CSRF token

Each of `POST /admin/users/{id}/ban`, `/shadow-ban`, and `/shadow-unban` SHALL require a valid session CSRF token. A request with a missing or wrong CSRF token SHALL be rejected with no `users` mutation and no `admin_actions_log` row, BEFORE any role check or state change.

#### Scenario: Ban without a CSRF token is rejected

- **GIVEN** an authenticated `owner` session AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/ban` with no `_csrf` field
- **THEN** the request SHALL be rejected AND no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

#### Scenario: Shadow-ban with a wrong CSRF token is rejected

- **GIVEN** an authenticated write-role session AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/shadow-ban` with an incorrect `_csrf` value
- **THEN** the request SHALL be rejected AND no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

#### Scenario: CSRF is checked before the role gate

- **GIVEN** an authenticated `read_only` session (which the role gate would reject) presenting a missing/wrong CSRF token AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** the request SHALL be rejected as a CSRF violation (the CSRF gate runs before the role gate) AND no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

### Requirement: A malformed path identifier on the new action routes is handled safely

The system SHALL tolerate a malformed `{id}` path segment on `POST /admin/users/{id}/ban`, `/shadow-ban`, and `/shadow-unban` without a 500 and without any state change. A `{id}` that does not parse as a UUID SHALL be rejected with an inline error / 4xx response (NOT a 500), SHALL NOT mutate any `users` row, and SHALL NOT write any `admin_actions_log` row.

#### Scenario: Non-UUID id on the ban route is rejected without a 500 or state change

- **GIVEN** an authenticated authorized session with a valid CSRF token
- **WHEN** the client sends `POST /admin/users/not-a-uuid/ban`
- **THEN** the response status SHALL NOT be 500 (it SHALL be a 4xx / inline error) AND no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

#### Scenario: Non-UUID id on the shadow-ban route is rejected without a 500 or state change

- **GIVEN** an authenticated authorized session with a valid CSRF token
- **WHEN** the client sends `POST /admin/users/not-a-uuid/shadow-ban`
- **THEN** the response status SHALL NOT be 500 (it SHALL be a 4xx / inline error) AND no `users` row SHALL be mutated AND no `admin_actions_log` row SHALL be written

### Requirement: Permanent ban and shadow ban are rate-limited; un-shadow-ban is not

Permanent ban and shadow ban are destructive actions and SHALL enforce the shared `admin-destructive-action-rate-limit` cap (counted toward the per-admin 20/trailing-hour budget); at or over the cap they SHALL be rejected with no mutation and no audit row, surfaced as an inline "quota exceeded" state (not a 5xx). Un-shadow-ban is restorative and SHALL NOT be counted or capped.

#### Scenario: A permanent ban at the cap is rejected without effect

- **GIVEN** an authenticated `owner`/`admin` with exactly 20 destructive-action rows in the trailing hour (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** the response SHALL surface a "quota exceeded" state (not a 5xx) AND no `users` row SHALL be mutated AND no new `admin_actions_log` row SHALL be written

#### Scenario: Un-shadow-ban is allowed even at the cap

- **GIVEN** an authenticated write-role admin with 20 destructive-action rows in the trailing hour (valid CSRF) AND a shadow-banned target
- **WHEN** the client sends `POST /admin/users/{id}/shadow-unban`
- **THEN** the action SHALL apply normally (`is_shadow_banned = FALSE`) — the cap does not gate the restorative action

### Requirement: Each applied new action writes one immutable audit row attributed to the acting human admin

Each successfully applied new action SHALL write exactly one immutable `admin_actions_log` row attributed to the acting human admin (NEVER the `system` sentinel), with the distinct `action_type` `user_banned` (permanent ban), `user_shadow_banned` (shadow ban), or `user_shadow_unbanned` (un-shadow-ban), the relevant `before_state` / `after_state`, the forwarded client IP, and a NULL-tolerant `user_agent`. The admin-entered free-text reason (read from the form body after CSRF validation) SHALL be recorded in the audit row ONLY — never echoed to the offender. A rejected (ineligible / forbidden / no-op / over-cap) attempt SHALL write NO audit row.

#### Scenario: Permanent ban writes a user_banned row with before/after state

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND an eligible target with `is_banned = FALSE`
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** exactly one `admin_actions_log` row SHALL be written with `action_type = 'user_banned'`, `before_state` reflecting the prior state, and `after_state` reflecting `is_banned = TRUE, suspended_until = NULL`

#### Scenario: Shadow ban writes a user_shadow_banned row attributed to the human admin

- **GIVEN** an authenticated write-role session (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/shadow-ban`
- **THEN** exactly one `admin_actions_log` row SHALL be written with `action_type = 'user_shadow_banned'`, attributed to the acting admin's id (NOT the system sentinel)

#### Scenario: Un-shadow-ban writes a user_shadow_unbanned row

- **GIVEN** an authenticated write-role session (valid CSRF) AND a shadow-banned target
- **WHEN** the client sends `POST /admin/users/{id}/shadow-unban`
- **THEN** exactly one `admin_actions_log` row SHALL be written with `action_type = 'user_shadow_unbanned'`

#### Scenario: The audit row records the forwarded client IP and a NULL user_agent when omitted

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND an eligible target, the request carrying a forwarded client IP and NO user-agent header
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** the `user_banned` audit row SHALL record the forwarded client IP AND a NULL `user_agent`

### Requirement: Permanent ban inserts a sanitized account_action_applied notification; shadow-ban and un-shadow-ban insert none

A successful permanent ban SHALL insert exactly one `account_action_applied` notification for the target, reusing the report-queue ban notification: its `body_data` carries the sanitized fixed action/reason code (NOT the admin's free-text reason) and `actor_user_id` is NULL. A successful shadow ban SHALL insert NO notification (invisible by design). A successful un-shadow-ban SHALL insert NO notification.

#### Scenario: Permanent ban inserts one sanitized notification

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** exactly one `account_action_applied` notification SHALL be inserted for the target AND its `body_data` SHALL NOT contain the admin's free-text reason

#### Scenario: Shadow ban inserts no notification

- **GIVEN** an authenticated write-role session (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/shadow-ban`
- **THEN** NO notification SHALL be inserted for the target

#### Scenario: Un-shadow-ban inserts no notification

- **GIVEN** an authenticated write-role session (valid CSRF) AND a shadow-banned target
- **WHEN** the client sends `POST /admin/users/{id}/shadow-unban`
- **THEN** NO notification SHALL be inserted for the target

### Requirement: Each new action's state change, audit row, and notification commit atomically

Each new action's `users` update, its `admin_actions_log` row, and (for permanent ban) its notification SHALL commit together in one transaction. If the audit insert (or, for ban, the notification insert) fails, the `users` update SHALL roll back so no partial state is observable.

#### Scenario: Audit-insert failure rolls back the ban

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND an eligible target, with the audit insert forced to fail
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** the target's `is_banned` / `suspended_until` SHALL be unchanged (the `users` update rolled back) AND no notification SHALL persist

#### Scenario: Successful ban commits the update, the audit row, and the notification together

- **GIVEN** an authenticated `owner`/`admin` session (valid CSRF) AND an eligible target
- **WHEN** the client sends `POST /admin/users/{id}/ban`
- **THEN** the `users` update, the `user_banned` audit row, and the `account_action_applied` notification SHALL all be present after commit

### Requirement: Lifting a CSAM-origin ban by manual unban is restricted to the owner

`POST /admin/users/{id}/unban` SHALL require `role = 'owner'` when the target is `is_banned = TRUE` with `users.ban_origin = 'csam'`. The `owner`/`admin` tier for permanent bans does not apply to these bans. The rule closes the path around `admin-appeal-review`'s owner-only approval of CSAM-origin appeals: an `admin` cannot lift the same ban by manual unban.

The check SHALL run inside the unban transaction, after reading the target's locked state, like the existing moderator/permanent-ban check. A rejection SHALL respond HTTP 403 with a message naming the owner requirement, and write no state change and no `user_unbanned` audit row.

#### Scenario: An admin cannot unban a CSAM-origin ban
- **GIVEN** an authenticated session for an admin whose `role = 'admin'` (with a valid CSRF token)
- **AND** a target user with `is_banned = TRUE`, `suspended_until IS NULL`, `ban_origin = 'csam'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the response status SHALL be 403
- **AND** the target SHALL remain `is_banned = TRUE` AND no `user_unbanned` audit row SHALL be written

#### Scenario: The owner can unban a CSAM-origin ban
- **GIVEN** an authenticated session for an admin whose `role = 'owner'` (with a valid CSRF token) AND a target user with `ban_origin = 'csam'` and `is_banned = TRUE`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the request SHALL be authorized AND the target SHALL have `is_banned = FALSE`, `suspended_until = NULL`

#### Scenario: An admin can still unban an admin-origin permanent ban
- **GIVEN** an authenticated session for an admin whose `role = 'admin'` AND a permanently-banned target with `ban_origin = 'admin'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the request SHALL be authorized AND the target SHALL have `is_banned = FALSE`

