# admin-account-management Specification

## Purpose
Owner-only management of admin accounts in the admin panel. An owner creates an admin through a single-use, 24-hour enrollment link (the new admin sets their own password and TOTP, so the owner never sees either), re-issues the link for an account that has not enrolled, deactivates or reactivates an account (accounts are never deleted), and changes an account's role. Deactivation and role change revoke the target's sessions in the same transaction, a race-safe guard keeps at least one sign-in-capable owner, and every action writes an `admin_actions_log` row and counts toward a cap of 10 per owner per hour. Creating or re-issuing a link is refused in production until WebAuthn ships.

## Requirements
### Requirement: Migration V48 adds the enrollment-link columns to admin_users

The Flyway migration `V48__admin_users_enrollment.sql` SHALL add two nullable columns to `admin_users`: `enrollment_token_hash TEXT` (the lowercase hex SHA-256 of the enrollment token; the token itself is never stored) and `enrollment_expires_at TIMESTAMPTZ`. It SHALL add the CHECK constraint `admin_users_enrollment_pair_check` requiring `(enrollment_token_hash IS NULL) = (enrollment_expires_at IS NULL)`, and the partial unique index `admin_users_enrollment_token_idx ON admin_users (enrollment_token_hash) WHERE enrollment_token_hash IS NOT NULL`. The index predicate SHALL NOT reference `NOW()`. The migration SHALL NOT change any existing column, add a table, or contain a `GRANT`/`REVOKE`.

#### Scenario: Columns exist and are nullable

- **WHEN** a test queries `information_schema.columns` for `admin_users` after migration
- **THEN** `enrollment_token_hash` (text) and `enrollment_expires_at` (timestamp with time zone) SHALL exist with `is_nullable = 'YES'` and no default

#### Scenario: Pair CHECK rejects a half-set enrollment

- **WHEN** an UPDATE sets `enrollment_token_hash` to a value while `enrollment_expires_at` stays NULL
- **THEN** Postgres SHALL reject it with SQLState `23514` naming `admin_users_enrollment_pair_check`

#### Scenario: Duplicate token hash is rejected

- **WHEN** two `admin_users` rows are given the same non-NULL `enrollment_token_hash`
- **THEN** the second write SHALL fail with SQLState `23505`

#### Scenario: Existing rows are unaffected

- **WHEN** the migration runs over existing `admin_users` rows (including the V18 `system` actor)
- **THEN** every existing row SHALL have both new columns NULL and its other columns unchanged

### Requirement: GET /admin/admin-accounts lists the admin accounts to owners only

The system SHALL serve `GET /admin/admin-accounts` inside the `authenticate(ADMIN_AUTH_NAME)` block. Only a session whose admin role is `owner` MAY view it; any other role SHALL receive HTTP 403 with no account data, and an unauthenticated request SHALL be redirected to `/admin/login` by the session gate. For an owner it SHALL return 200 with a page extending the shared base layout that lists every `admin_users` row except the seeded `system` actor (`SYSTEM_ACTOR_ID`), ordered by `created_at` ascending, each showing display name, email, a role chip, a status, created time, last sign-in time (the newest `admin_sessions.created_at` of the account — `admin_users.last_login_at` is never written — or an em dash when it has no session), and the count of the account's live sessions (`revoked_at IS NULL AND expires_at > NOW() AND last_active_at > NOW() - 30 minutes`). Status SHALL be exactly one of: `Deactivated` (`is_active = FALSE`), `Pending enrollment` (active, `totp_secret_encrypted IS NULL`, link not expired), `Enrollment link expired` (active, `totp_secret_encrypted IS NULL`, link NULL or expired), `Active` (otherwise). The page SHALL also show the create form, the per-row controls the row's state allows (the last sign-in-capable owner's row shows a "Last active owner — cannot be removed" note instead of deactivate/role controls; a deactivated row offers Reactivate only, though the role route still applies to it), and the acting owner's account-action quota chip (`<used>/10 this hour`). An `HX-Request` SHALL receive the table fragment alone; any other request the full page. The route SHALL be read-only (no `admin_actions_log` row, no mutation), SHALL use parameterized JDBC, and SHALL never select or render `password_hash`, `totp_secret_encrypted` or `enrollment_token_hash`. Every rendered value SHALL pass through Pebble autoescape.

#### Scenario: Owner sees every account except the system actor

- **GIVEN** an owner session and admin rows for an owner, a moderator, a deactivated admin and a pending-enrollment admin
- **WHEN** the owner requests `GET /admin/admin-accounts`
- **THEN** the response SHALL be 200 and list those four accounts with statuses `Active`, `Active`, `Deactivated`, `Pending enrollment`
- **AND** the body SHALL NOT contain the `system` actor's email

#### Scenario: Non-owner roles are refused

- **GIVEN** a session whose role is `admin`, `moderator` or `read_only`
- **WHEN** it requests `GET /admin/admin-accounts`
- **THEN** the response SHALL be 403 and SHALL NOT contain any admin email

#### Scenario: Unauthenticated request redirects to login

- **WHEN** a request without a valid `__Host-admin_session` cookie asks for `GET /admin/admin-accounts`
- **THEN** the response SHALL be 302 with `Location: /admin/login`

#### Scenario: Last sign-in comes from the newest session

- **GIVEN** an admin with sessions created at T1 and T2 (T2 later), and an admin with no session
- **WHEN** the owner views the page
- **THEN** the first admin's row SHALL show T2 as its last sign-in and the second admin's row an em dash

#### Scenario: The quota chip and the last-owner note render

- **GIVEN** owner O is the only sign-in-capable owner and has 3 account-action audit rows in the last hour
- **WHEN** O views the page
- **THEN** the quota chip SHALL show `3/10`
- **AND** O's row SHALL show "Last active owner — cannot be removed" and no deactivate or role control

#### Scenario: An HTMX request gets the table fragment

- **WHEN** the owner requests the page with `HX-Request: true`
- **THEN** the response SHALL contain the accounts table and SHALL NOT contain the layout's `<nav>`

#### Scenario: Live-session count counts only live sessions

- **GIVEN** an admin with one live session, one revoked session and one idle-expired session
- **WHEN** the owner views the page
- **THEN** that row SHALL show a live-session count of 1

#### Scenario: An expired link shows as expired

- **GIVEN** an active admin with `totp_secret_encrypted IS NULL` whose `enrollment_expires_at` is in the past
- **WHEN** the owner views the page
- **THEN** that row's status SHALL be `Enrollment link expired` and it SHALL offer the re-issue control

#### Scenario: Viewing writes nothing and leaks no secret

- **WHEN** the owner views the page
- **THEN** the `admin_actions_log` row count SHALL be unchanged
- **AND** the body SHALL NOT contain any account's `password_hash`, `enrollment_token_hash` or encrypted TOTP bytes

#### Scenario: Markup in a display name is escaped

- **GIVEN** an admin whose display name is `<script>x</script>`
- **WHEN** the owner views the page
- **THEN** the body SHALL contain the escaped text and SHALL NOT contain a raw `<script>x</script>` element

### Requirement: Account writes are CSRF-gated and owner-gated

Every state-changing account route (`POST /admin/admin-accounts`, `POST /admin/admin-accounts/{id}/reissue-enrollment`, `POST /admin/admin-accounts/{id}/deactivate`, `POST /admin/admin-accounts/{id}/reactivate`, `POST /admin/admin-accounts/{id}/role`) SHALL call `AdminCsrfGate.validateCsrf` first (mismatch → 403 + one `admin_csrf_violation` row, no other write), then the owner gate (`AdminRoleGate.requireOwner`; non-owner → 403, no write, no audit row), then validate input (invalid → 400-class in-band message, no write), then run the repository transaction. Inside that transaction the acting admin's row SHALL be re-read under the row lock; when the actor is no longer an active, enrolled `owner` (demoted or deactivated by a concurrent request) the write SHALL be refused with 403 and nothing written. A malformed `{id}` SHALL be a 400 with no write; an `{id}` naming no account, or naming the `system` actor, SHALL be an in-band "not found" with no write.

#### Scenario: Missing CSRF token is rejected before the role gate

- **GIVEN** a `moderator` session (which the owner gate would refuse without an audit row)
- **WHEN** it posts to `/admin/admin-accounts/{id}/deactivate` without the CSRF token
- **THEN** the response SHALL be 403, the target SHALL stay active, and exactly one `admin_csrf_violation` row SHALL be written, which shows the CSRF gate ran first

#### Scenario: A non-owner write is refused with no audit row

- **GIVEN** an `admin`-role session with a valid CSRF token
- **WHEN** it posts a role change for another account
- **THEN** the response SHALL be 403, the target's role SHALL be unchanged, and no `admin_account_*` row SHALL be written

#### Scenario: The system actor cannot be targeted

- **WHEN** an owner posts `/admin/admin-accounts/<SYSTEM_ACTOR_ID>/reactivate`
- **THEN** the system actor SHALL stay `is_active = FALSE` and the response SHALL be the in-band not-found message with no audit row

#### Scenario: An actor demoted mid-request cannot write

- **GIVEN** an acting owner whose account was demoted to `admin` after the route's owner gate passed (exercised at the repository level: through the route, the owner gate refuses first)
- **WHEN** the repository transaction runs
- **THEN** the write SHALL be refused with 403 and no row or audit row SHALL be written

#### Scenario: A malformed id is a 400

- **WHEN** an owner posts `/admin/admin-accounts/not-a-uuid/deactivate` with a valid CSRF token
- **THEN** the response SHALL be 400 and nothing SHALL be written

### Requirement: Creating an admin issues a single-use enrollment link

`POST /admin/admin-accounts` SHALL accept `email`, `display_name` and `role`. Email SHALL be trimmed and lowercased, at most 320 characters, contain exactly one `@` with non-empty local and domain parts, and contain no whitespace or control character. Display name SHALL be trimmed, 1–100 characters, with no control character. Role SHALL be one of `owner`, `admin`, `moderator`, `read_only`. When an account whose `lower(email)` equals the normalized email already exists (active or not), the request SHALL be refused in-band with no write. Otherwise, in one transaction, the system SHALL insert an `admin_users` row with that email, display name and role, `is_active = TRUE`, `totp_secret_encrypted = NULL`, a `password_hash` that is the Argon2id hash of a discarded SecureRandom secret, and an enrollment token: 32 SecureRandom bytes, base64url without padding, with only its SHA-256 hex stored in `enrollment_token_hash` and `enrollment_expires_at = NOW() + 24 hours`; and it SHALL write one `admin_account_created` audit row. The response SHALL be a 200 (the table fragment for an `HX-Request`, the full page otherwise — never a redirect, which would lose the link) showing the enrollment URL `https://<request host>/admin/enroll/<token>` once, together with its expiry; for a loopback host (`localhost`, `127.0.0.1`) the URL SHALL be `http://<host>:<port>/admin/enroll/<token>`, for local development. The token SHALL NOT be retrievable afterwards.

#### Scenario: Create inserts a pending account and shows the link once

- **GIVEN** an owner session with a valid CSRF token
- **WHEN** it posts `email=New.Mod@Example.com`, `display_name=New Mod`, `role=moderator`
- **THEN** an `admin_users` row SHALL exist with email `new.mod@example.com`, role `moderator`, `is_active = TRUE`, `totp_secret_encrypted IS NULL`, a non-NULL `enrollment_token_hash` and an `enrollment_expires_at` about 24 hours ahead
- **AND** the response body SHALL contain an `/admin/enroll/<token>` URL whose SHA-256 hex equals the stored `enrollment_token_hash`
- **AND** a later `GET /admin/admin-accounts` SHALL NOT contain that token

#### Scenario: A create without HTMX answers the full page with the link

- **WHEN** an owner posts a valid create without `HX-Request`
- **THEN** the response SHALL be 200, render the full page, and contain the one-time `/admin/enroll/<token>` URL

#### Scenario: Duplicate email is refused case-insensitively

- **GIVEN** an existing account with email `Oka@Example.com`
- **WHEN** an owner posts a create with `email=oka@example.com`
- **THEN** no row SHALL be inserted, no audit row SHALL be written, and the response SHALL say the email is already in use

#### Scenario: Invalid input is refused with no write

- **WHEN** an owner posts a create with `role=superuser`, or an email without `@`, or a 101-character display name
- **THEN** no row SHALL be inserted and no audit row SHALL be written

#### Scenario: The created account cannot sign in before enrollment

- **GIVEN** an account just created through this route
- **WHEN** a login is attempted with its email and any password and code
- **THEN** the login SHALL fail with the generic no-enumeration error and no session SHALL be created

### Requirement: The enrollment link lets the new admin set their own password and TOTP

The system SHALL serve `GET /admin/enroll/{token}` and `POST /admin/enroll/{token}` OUTSIDE the session gate and WITHOUT the CSRF gate (the 256-bit path token is the capability). A token is valid when its SHA-256 hex matches an `enrollment_token_hash` whose row is `is_active = TRUE`, has `totp_secret_encrypted IS NULL` and has `enrollment_expires_at > NOW()`. Any other token (unknown, expired, consumed, re-issued, deactivated, malformed) SHALL receive the same 404 page with no account detail. For a valid token, `GET` SHALL generate a fresh 160-bit TOTP secret, show it as base32 and as an `otpauth://totp/` URI (issuer `NearYou Admin`, SHA1, 6 digits, 30 s) together with the account's email, and embed the secret AES-256-GCM-encrypted with the account UUID as AAD in a hidden form field; `GET` SHALL write nothing. `POST` SHALL require `password` (12–1024 characters) equal to `password_confirm`, a hidden secret field that decrypts under the account UUID, and a `code` that `TotpVerifier` accepts for that secret; any failure SHALL re-render the form with a generic message and write nothing. When the submitted hidden field decrypts, the re-rendered form SHALL show that same secret and carry that same ciphertext (so an authenticator already set up from the page keeps working); only when it does not decrypt SHALL a fresh secret be minted. Both enrollment responses SHALL also set the document referrer policy to `no-referrer` (a `<meta name="referrer">`), so the token path never travels in a `Referer` header, not even to the panel's own static assets. On success, in one transaction, it SHALL run a single conditional UPDATE setting the Argon2id `password_hash`, the submitted `totp_secret_encrypted` ciphertext, and NULL enrollment columns, guarded by the token hash, `enrollment_expires_at > NOW()`, `is_active` and `totp_secret_encrypted IS NULL`; and write one `admin_account_enrolled` audit row whose actor and target are the enrolling account. Zero rows updated SHALL be answered as an invalid link. Success SHALL redirect (303) to `/admin/login?enrolled=1`, where the login page shows a "Enrollment complete — sign in" notice. Both enrollment responses SHALL carry `Cache-Control: no-store`.

#### Scenario: Valid link renders the TOTP secret and writes nothing

- **GIVEN** a pending account with a valid enrollment token
- **WHEN** `GET /admin/enroll/<token>` is requested
- **THEN** the response SHALL be 200 with `Cache-Control: no-store`, show the account's email, a 32-character base32 secret and an `otpauth://totp/` URI
- **AND** the page SHALL carry `<meta name="referrer" content="no-referrer">`
- **AND** the `admin_users` row and `admin_actions_log` SHALL be unchanged

#### Scenario: Completing enrollment stores the credentials and consumes the link

- **GIVEN** the enrollment page for a pending account
- **WHEN** the form is posted with a 16-character password, the same confirmation, the page's hidden secret and the current TOTP code for that secret
- **THEN** the response SHALL be 303 to `/admin/login?enrolled=1`
- **AND** the row's `totp_secret_encrypted` SHALL decrypt (AAD = account UUID) to the displayed secret, `password_hash` SHALL verify the posted password, and both enrollment columns SHALL be NULL
- **AND** exactly one `admin_account_enrolled` row SHALL exist with `admin_id` and `target_id` equal to the account id
- **AND** a login with that email, password and a current code SHALL succeed

#### Scenario: A consumed link cannot be reused

- **GIVEN** a completed enrollment
- **WHEN** the same `/admin/enroll/<token>` is requested again (GET or POST)
- **THEN** the response SHALL be the 404 invalid-link page and nothing SHALL be written

#### Scenario: Expired, unknown and deactivated links get the same 404

- **WHEN** the link is expired, or names no account, or belongs to a deactivated account
- **THEN** each response SHALL be the identical 404 page and SHALL NOT contain any email

#### Scenario: Wrong code, mismatched confirmation or short password writes nothing

- **WHEN** the form is posted with a wrong TOTP code, or a confirmation that differs, or an 11-character password
- **THEN** the form SHALL be re-rendered with a generic error, the row SHALL keep `totp_secret_encrypted IS NULL` and its token, and no audit row SHALL be written
- **AND** the re-rendered form SHALL show the same base32 secret as the page that was submitted

#### Scenario: A tampered or foreign secret field is rejected

- **WHEN** the hidden secret field is altered, or carries a ciphertext minted for a different account
- **THEN** decryption SHALL fail, the form SHALL be re-rendered with the generic error, and nothing SHALL be written

#### Scenario: Concurrent completions consume the link once

- **WHEN** two valid completion POSTs for the same token race
- **THEN** exactly one SHALL succeed and write one `admin_account_enrolled` row, and the other SHALL get the invalid-link response

#### Scenario: Login page shows the enrollment-complete notice

- **WHEN** `GET /admin/login?enrolled=1` is requested
- **THEN** the login page SHALL show the enrollment-complete notice

### Requirement: The enrollment endpoint is throttled per client IP

Before any token lookup, `GET` and `POST /admin/enroll/{token}` SHALL acquire a slot from the shared `RateLimiter` with `tryAcquireByKey` on key `{scope:rate_admin_enroll}:{ip:<rateLimitIpHash(clientIp)>}`, capacity 10 per rolling 15 minutes. An exhausted bucket SHALL answer 429 with a `Retry-After` header and no DB access. The limiter's fail-open contract (`rate-limit-infrastructure`) applies: a limiter that cannot reach Redis admits the request. The Argon2id hash of the new password SHALL run inside the login credential-check concurrency gate; when no permit frees up within 2 seconds the POST SHALL answer 429 with `Retry-After: 60` and write nothing, as login does.

#### Scenario: The eleventh request in 15 minutes is throttled

- **GIVEN** ten enrollment requests from one client IP in the window
- **WHEN** an eleventh arrives
- **THEN** the response SHALL be 429 with a `Retry-After` header and SHALL NOT reveal whether the token is valid

#### Scenario: A saturated credential gate sheds the completion

- **GIVEN** the credential-check gate has no free permit
- **WHEN** a valid completion POST arrives and no permit frees up within 2 seconds
- **THEN** the response SHALL be 429 with `Retry-After: 60`, the row SHALL keep its token and `totp_secret_encrypted IS NULL`, and no audit row SHALL be written

### Requirement: The owner can re-issue an enrollment link for an unenrolled account

`POST /admin/admin-accounts/{id}/reissue-enrollment` SHALL, for an active account with `totp_secret_encrypted IS NULL`, replace `enrollment_token_hash` and `enrollment_expires_at` with a freshly minted token (same rules as create), write one `admin_account_enrollment_reissued` audit row (after_state carries the new expiry, never the token or hash), and show the new link once. The previous link SHALL stop working. For an enrolled account (`totp_secret_encrypted IS NOT NULL`) or a deactivated account the request SHALL be refused in-band with no write.

#### Scenario: Re-issue replaces the link

- **GIVEN** a pending account with link L1
- **WHEN** the owner re-issues
- **THEN** the response SHALL show a new link L2, `GET /admin/enroll/L1` SHALL be the 404 page, and `GET /admin/enroll/L2` SHALL render the enrollment form

#### Scenario: Re-issue is refused for an enrolled account

- **GIVEN** an account that completed enrollment
- **WHEN** the owner re-issues for it
- **THEN** its enrollment columns SHALL stay NULL, its credentials SHALL be unchanged, and no audit row SHALL be written

#### Scenario: Re-issue is refused for a deactivated account

- **GIVEN** a deactivated account that never enrolled
- **WHEN** the owner re-issues for it
- **THEN** its enrollment columns SHALL stay NULL and no audit row SHALL be written

### Requirement: Deactivation revokes the account's live sessions and reactivation restores access

`POST /admin/admin-accounts/{id}/deactivate` SHALL, in one transaction on an active account, set `is_active = FALSE`, NULL both enrollment columns, set `revoked_at = NOW()` on every `admin_sessions` row of the account with `revoked_at IS NULL`, and write one `admin_account_deactivated` audit row (before/after `is_active`, `sessions_revoked` count). `POST /admin/admin-accounts/{id}/reactivate` SHALL, on a deactivated account, set `is_active = TRUE` and write one `admin_account_reactivated` row; it SHALL NOT un-revoke any session. Deactivating an already-deactivated account, or reactivating an active one, SHALL be an in-band no-op with no audit row. No route SHALL delete an `admin_users` row.

#### Scenario: Deactivation kills a live session immediately

- **GIVEN** a moderator with a live session cookie C
- **WHEN** the owner deactivates the moderator
- **THEN** the moderator's session row SHALL have `revoked_at` set
- **AND** the moderator's next request with cookie C SHALL be redirected to `/admin/login`

#### Scenario: Reactivation does not revive old sessions

- **GIVEN** a deactivated moderator whose old session cookie C was revoked by the deactivation
- **WHEN** the owner reactivates the moderator
- **THEN** `is_active` SHALL be TRUE and a request with cookie C SHALL still be redirected to `/admin/login`
- **AND** a fresh login by the moderator SHALL succeed

#### Scenario: Deactivation voids a pending enrollment link

- **GIVEN** a pending account with a valid link
- **WHEN** the owner deactivates it
- **THEN** the link SHALL return the 404 invalid-link page and the enrollment columns SHALL be NULL

#### Scenario: Deactivating an inactive account or reactivating an active one is a no-op

- **WHEN** the owner deactivates an already-deactivated account, or reactivates an active one
- **THEN** the account SHALL be unchanged, no session SHALL be revoked, and no audit row SHALL be written

#### Scenario: No account row is ever deleted

- **WHEN** any account action runs
- **THEN** the `admin_users` row count SHALL never decrease

### Requirement: A role change takes effect at once and rotates the target's sessions

`POST /admin/admin-accounts/{id}/role` with `role` ∈ {`owner`, `admin`, `moderator`, `read_only`} SHALL, in one transaction, update the account's role, revoke every live session of the account (as deactivation does), and write one `admin_account_role_changed` audit row (before/after `role`, `sessions_revoked`). Posting the account's current role SHALL be an in-band no-op with no audit row. An invalid role value SHALL be refused with no write. A role change on a deactivated account SHALL apply (it has no live session to revoke) and takes effect if the account is reactivated.

#### Scenario: Promotion revokes sessions and grants access on next sign-in

- **GIVEN** a moderator with a live session
- **WHEN** the owner changes the moderator's role to `admin`
- **THEN** the role SHALL be `admin`, the moderator's session SHALL be revoked, and one `admin_account_role_changed` row SHALL record `moderator` → `admin`

#### Scenario: Same role is a no-op

- **WHEN** the owner posts the account's current role
- **THEN** nothing SHALL be written and no session SHALL be revoked

#### Scenario: A deactivated account's role can change

- **GIVEN** a deactivated moderator
- **WHEN** the owner changes its role to `read_only`
- **THEN** the role SHALL be `read_only`, the account SHALL stay deactivated, and one `admin_account_role_changed` row SHALL be written

### Requirement: The system never leaves zero active owners

A deactivation of a sign-in-capable owner, or a role change of one to a non-owner role, SHALL be refused in-band with no write and no audit row when it would leave no other account with `role = 'owner' AND is_active = TRUE AND totp_secret_encrypted IS NOT NULL`. A pending (unenrolled) owner cannot sign in and SHALL NOT count. The check SHALL lock — in one `ORDER BY id … FOR NO KEY UPDATE` statement, so every transaction takes its row locks in the same order — the target, the acting owner and every sign-in-capable owner inside the mutation transaction, so concurrent removals serialize instead of both passing or deadlocking. The transaction that waits re-reads the committed rows: when the winner removed the other last owner it gets the in-band last-owner refusal, and when the winner demoted or deactivated its actor it gets the 403 actor refusal. Reactivation and promotion to owner need no check.

#### Scenario: The last owner cannot deactivate themselves

- **GIVEN** O is the only sign-in-capable owner
- **WHEN** O posts a deactivation of their own account
- **THEN** O SHALL stay active with role `owner`, O's session SHALL stay live, and the response SHALL say the last owner cannot be removed

#### Scenario: The last owner cannot demote themselves

- **GIVEN** O is the only sign-in-capable owner
- **WHEN** O posts a role change of their own account to `admin`
- **THEN** O's role SHALL stay `owner` and nothing SHALL be written

#### Scenario: With two owners one may step down

- **GIVEN** O1 and O2 are the only sign-in-capable owners
- **WHEN** O1 demotes themselves to `admin`
- **THEN** O1's role SHALL be `admin`, O1's sessions SHALL be revoked, and O1's response SHALL send them to `/admin/login`

#### Scenario: Two last owners stepping down concurrently leave one owner

- **GIVEN** O1 and O2 are the only sign-in-capable owners
- **WHEN** O1 demotes themselves and O2 deactivates themselves concurrently
- **THEN** exactly one of the two SHALL apply and exactly one sign-in-capable owner SHALL remain
- **AND** the other request SHALL receive the in-band last-owner refusal, not a deadlock or other server error

#### Scenario: Two owners demoting each other concurrently leave one owner

- **GIVEN** O1 and O2 are the only sign-in-capable owners
- **WHEN** O1 demotes O2 and O2 demotes O1 concurrently
- **THEN** exactly one demotion SHALL apply and exactly one sign-in-capable owner SHALL remain
- **AND** the other request SHALL be refused with 403 because its actor is no longer an owner, not with a deadlock or other server error

#### Scenario: A deactivated owner does not count

- **GIVEN** O1 is the only active sign-in-capable owner and O2 is a deactivated owner
- **WHEN** O1 deactivates themselves
- **THEN** the request SHALL be refused

#### Scenario: A pending owner does not count

- **GIVEN** O1 is the only sign-in-capable owner and X is an active owner who has not completed enrollment
- **WHEN** O1 deactivates or demotes themselves
- **THEN** the request SHALL be refused and O1 SHALL stay an active owner

### Requirement: An action that revokes the acting owner's own session ends that session cleanly

When a deactivation or role change revokes the acting owner's own session (a self-action that passed the last-owner guard), the response SHALL clear the `__Host-admin_session` cookie and send the browser to `/admin/login`: `HX-Redirect: /admin/login` for an `HX-Request`, a 303 with `Location: /admin/login` otherwise.

#### Scenario: Self-demotion redirects to login

- **GIVEN** two active owners and an HTMX request from O1 demoting O1 to `moderator`
- **WHEN** the request completes
- **THEN** the response SHALL carry `HX-Redirect: /admin/login` and a `Set-Cookie` clearing `__Host-admin_session`

#### Scenario: Self-deactivation without HTMX redirects with 303

- **GIVEN** two sign-in-capable owners and a non-HTMX form post from O1 deactivating O1
- **WHEN** the request completes
- **THEN** the response SHALL be 303 with `Location: /admin/login` and a `Set-Cookie` clearing `__Host-admin_session`

### Requirement: Account actions are capped at 10 per owner per trailing hour

Before applying create, re-issue, deactivate, reactivate or role change, the transaction SHALL count the acting admin's `admin_actions_log` rows with `action_type` in (`admin_account_created`, `admin_account_enrollment_reissued`, `admin_account_deactivated`, `admin_account_reactivated`, `admin_account_role_changed`) and `created_at > NOW() - INTERVAL '1 hour'`; at 10 or more the action SHALL be refused in-band with no mutation and no audit row. The cap is independent of the 20/hour destructive-action budget; `admin_account_enrolled` rows do not count. The page's quota chip SHALL show the same count.

#### Scenario: The eleventh action in an hour is refused

- **GIVEN** an owner with 10 account-action audit rows in the last hour
- **WHEN** the owner posts a deactivation of another account
- **THEN** the target SHALL stay active, no audit row SHALL be written, and the response SHALL say the hourly quota is used up

#### Scenario: Destructive budget is independent

- **GIVEN** an owner at 20 destructive actions in the last hour and 0 account actions
- **WHEN** the owner changes another account's role
- **THEN** the change SHALL apply

### Requirement: Every applied account action writes exactly one audit row and no secret

Each applied create, re-issue, deactivate, reactivate, role change and enrollment completion SHALL write exactly one `admin_actions_log` row in the same transaction as its mutation, with `target_type = 'admin_user'`, `target_id` = the account UUID, the client IP and user agent. Refused, no-op, throttled and invalid requests SHALL write none. No audit column, `after_state`, `before_state`, response body (other than the one-time link and the enrollment page's own secret) or application log line SHALL contain a password, a password hash, a TOTP secret (plain or encrypted), an enrollment token or its hash.

#### Scenario: Create audit row carries no secret

- **WHEN** an owner creates an account
- **THEN** the `admin_account_created` row's `after_state` SHALL contain the email, display name and role
- **AND** its `ip` and `user_agent` SHALL be the request's client IP and `User-Agent`
- **AND** no column of that row SHALL contain the enrollment token, its hash, or the placeholder password hash

#### Scenario: Enrollment audit row carries no secret

- **WHEN** an account completes enrollment with password P
- **THEN** no column of the `admin_account_enrolled` row SHALL contain P, the new password hash, the TOTP secret or its ciphertext

#### Scenario: Application logs carry no secret

- **GIVEN** every application log line is captured at all levels
- **WHEN** an owner creates an account and the account completes enrollment with password P
- **THEN** no captured line SHALL contain the enrollment token, its hash, P, or the base32 TOTP secret

### Requirement: Creating an admin is refused in production until WebAuthn enrollment ships

While WebAuthn enrollment is not implemented (`docs/05` § Admin Users Schema, `docs/07` Layer 2: WebAuthn is mandatory before a second admin onboards), `POST /admin/admin-accounts` and `POST /admin/admin-accounts/{id}/reissue-enrollment` SHALL be refused with HTTP 403 and an explanatory message, with no write and no audit row, unless `ktor.environment` is exactly one of `test`, `dev`, `development` (the local environments the rest of the app recognises) or `staging` — an allowlist compared case-sensitively, so a misnamed or default `production` environment stays guarded. In those four environments create and re-issue SHALL work as specified. A guarded page SHALL render the same explanation in place of the create form. Deactivate, reactivate and role change are unaffected. The WebAuthn change SHALL MODIFY this requirement to lift the guard. Deferral blocker category (`docs/12` §3): (c) operator-pending product decision — STG-26 decision D2 (2026-12-14) keeps WebAuthn enrollment (mockup frame 14) out of this change; tracked by issue #707.

#### Scenario: Production refuses create

- **GIVEN** the admin module wired with environment `production` and an owner session
- **WHEN** the owner posts a valid create
- **THEN** the response SHALL be 403, no `admin_users` row SHALL be inserted, and no audit row SHALL be written
- **AND** a re-issue posted for a pending account SHALL also be 403 with no write
- **AND** the page SHALL show the explanation in place of the create form

#### Scenario: A misnamed environment stays guarded

- **GIVEN** the admin module wired with environment `prod`
- **WHEN** an owner posts a valid create
- **THEN** the response SHALL be 403 and nothing SHALL be written

#### Scenario: Deactivate and role change still work in production

- **GIVEN** the admin module wired with environment `production`
- **WHEN** an owner deactivates one account and changes another's role
- **THEN** both SHALL apply

#### Scenario: Staging allows create

- **GIVEN** the admin module wired with environment `staging`
- **WHEN** an owner posts a valid create
- **THEN** the account SHALL be created and the enrollment link shown

