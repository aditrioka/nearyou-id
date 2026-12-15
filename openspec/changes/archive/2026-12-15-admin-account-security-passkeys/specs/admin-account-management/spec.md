## ADDED Requirements

### Requirement: An owner resets another admin's sign-in

`POST /admin/admin-accounts/{id}/reset-sign-in` SHALL apply to an active, enrolled account other than the acting owner's. In one transaction it SHALL delete every `admin_webauthn_credentials` row of the target, set `webauthn_enrolled = FALSE`, clear the TOTP secret, replace the password hash with the unusable placeholder, revoke every session with `revoked_at IS NULL`, store a fresh enrollment token (24 h, single use, as in "Creating an admin issues a single-use enrollment link") and write one `admin_account_sign_in_reset` row whose `after_state` records the number of passkeys removed, the number of sessions revoked and the link's expiry. The response SHALL show the new link once. The account is then pending enrollment: its owner sets a new password and TOTP through the link and registers a new passkey.

Everything is reset together because one lost phone usually holds both the passkey and the authenticator app. The acting owner as target SHALL be refused in-band, pointing to Account security. The last active, enrolled owner SHALL never be reset: that owner is always the acting one, and the transaction checks it again under the row lock. They recover with the SQL in `dev/scripts/admin-bootstrap/README.md`. A pending, deactivated or unknown account SHALL be refused in-band with no write.

While the link is open, the target's next request SHALL be a 302 to `/admin/login`, and their old password SHALL get the same fixed failure as a wrong one, so nothing on the login page reveals the reset; the owner sends the link over a private channel. If the link expires unused, the account SHALL stay active and unable to sign in, listed as `Enrollment link expired`, until an owner re-issues a link.

#### Scenario: Reset ends the old credentials and shows a link

- **GIVEN** an admin A with two passkeys and two live sessions
- **WHEN** an owner resets A's sign-in
- **THEN** A SHALL have no credential row, `webauthn_enrolled = FALSE`, no TOTP secret and no live session, and the response SHALL show one enrollment link
- **AND** A's old password, TOTP code and passkeys SHALL not sign in
- **AND** one audit row SHALL record 2 passkeys and 2 sessions, without the token or its hash

#### Scenario: The admin signs in again through the link

- **GIVEN** a reset account and its link
- **WHEN** the admin completes the enrollment with a new password and TOTP and signs in
- **THEN** a session SHALL be created for the same `admin_users` row, with its role unchanged

#### Scenario: An owner cannot reset their own sign-in here

- **WHEN** an owner posts a reset for their own account
- **THEN** their credentials and session SHALL be unchanged and no audit row SHALL be written

#### Scenario: The last active owner cannot be reset

- **GIVEN** exactly one active, enrolled owner (exercised at the repository level: through the route, the own-account check refuses first)
- **WHEN** a reset of that owner runs
- **THEN** it SHALL be refused, their credentials and sessions SHALL be unchanged and no audit row SHALL be written

#### Scenario: A reset link that expires unused needs a re-issue

- **GIVEN** an account that was reset and whose link has expired
- **WHEN** the link is opened, the admin signs in with the old credentials, and an owner views the list
- **THEN** the link SHALL show the fixed invalid-link page, the sign-in SHALL get the fixed failure, and the row SHALL show `Enrollment link expired` with the re-issue control

#### Scenario: A pending or deactivated account is refused

- **WHEN** an owner posts a reset for an account that has not enrolled, is deactivated, or does not exist
- **THEN** nothing SHALL change and no audit row SHALL be written

#### Scenario: A non-owner cannot reset a sign-in

- **WHEN** an `admin`-role session posts a reset for another account
- **THEN** the response SHALL be 403 and that account SHALL be unchanged

#### Scenario: Two owners reset each other at the same time

- **GIVEN** two active, enrolled owners
- **WHEN** each resets the other's sign-in at the same time
- **THEN** exactly one reset SHALL be applied, and the owner it did not reach SHALL still be able to sign in

### Requirement: An owner signs another admin out everywhere

`POST /admin/admin-accounts/{id}/revoke-sessions` SHALL, in one transaction, set `revoked_at = NOW()` on every session of the target with `revoked_at IS NULL` and write one `admin_account_sessions_revoked` row whose `after_state` records the number revoked. The target's password, TOTP, passkeys, role and active state SHALL be unchanged. The acting owner as target SHALL be refused in-band, pointing to Account security. A target with no unrevoked session SHALL be an in-band no-op with no write.

#### Scenario: Every session of the target ends

- **GIVEN** an admin A with three live sessions
- **WHEN** an owner signs A out everywhere
- **THEN** each of the three sessions' next request SHALL be a 302 to `/admin/login`, A SHALL be able to sign in again, and one audit row SHALL record 3 sessions

#### Scenario: An owner cannot sign themselves out here

- **WHEN** an owner posts the action for their own account
- **THEN** their session SHALL stay live and no audit row SHALL be written

#### Scenario: No session to revoke writes nothing

- **WHEN** an owner posts the action for an account without an unrevoked session
- **THEN** no audit row SHALL be written

### Requirement: Creating an admin and re-issuing a link work in every environment

`POST /admin/admin-accounts` and `POST /admin/admin-accounts/{id}/reissue-enrollment` SHALL behave the same in every environment. The rule that an admin needs a passkey before working in production is enforced at the session gate (`admin-account-security` "A passkey is required outside local and staging environments"), for the acting owner and for the new admin alike.

#### Scenario: Production creates an admin who must register a passkey first

- **GIVEN** environment `production` and an owner session with a passkey
- **WHEN** the owner creates an admin, and the new admin enrolls through the link and signs in with password + TOTP
- **THEN** the account SHALL be created and the link shown
- **AND** the new admin's session SHALL reach `GET /admin/security` and be sent there from `GET /admin/`

#### Scenario: An owner without a passkey cannot create an admin in production

- **GIVEN** environment `production` and an owner session without a passkey
- **WHEN** it posts a valid create
- **THEN** the response SHALL be a 302 to `/admin/security` and no `admin_users` row SHALL be inserted

## MODIFIED Requirements

### Requirement: GET /admin/admin-accounts lists the admin accounts to owners only

The system SHALL serve `GET /admin/admin-accounts` inside the `authenticate(ADMIN_AUTH_NAME)` block. Only a session whose admin role is `owner` MAY view it; any other role SHALL receive HTTP 403 with no account data, and an unauthenticated request SHALL be redirected to `/admin/login` by the session gate. For an owner it SHALL return 200 with a page extending the shared base layout that lists every `admin_users` row except the seeded `system` actor (`SYSTEM_ACTOR_ID`), ordered by `created_at` ascending, each showing display name, email, a role chip, a status, created time, last sign-in time (the newest `admin_sessions.created_at` of the account — `admin_users.last_login_at` is never written — or an em dash when it has no session), the count of the account's live sessions (`revoked_at IS NULL AND expires_at > NOW() AND last_active_at > NOW() - 30 minutes`), and the count of its passkeys. Status SHALL be exactly one of: `Deactivated` (`is_active = FALSE`), `Pending enrollment` (active, `totp_secret_encrypted IS NULL`, link not expired), `Enrollment link expired` (active, `totp_secret_encrypted IS NULL`, link NULL or expired), `Active` (otherwise). The page SHALL also show the create form, the per-row controls the row's state allows (the last sign-in-capable owner's row shows a "Last active owner — cannot be removed" note instead of deactivate/role controls; a deactivated row offers Reactivate only, though the role route still applies to it; "Reset sign-in" is offered on an active, enrolled row and "Sign out everywhere" on an active row with at least one live session, neither of them on the viewing owner's own row), and the acting owner's account-action quota chip (`<used>/10 this hour`). An `HX-Request` SHALL receive the table fragment alone; any other request the full page. The route SHALL be read-only (no `admin_actions_log` row, no mutation), SHALL use parameterized JDBC, and SHALL never select or render `password_hash`, `totp_secret_encrypted` or `enrollment_token_hash`. Every rendered value SHALL pass through Pebble autoescape.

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

#### Scenario: Passkey count and the two sign-in controls

- **GIVEN** the viewing owner with a passkey and a live session, an active enrolled admin A with two passkeys and one live session, and a pending admin B
- **WHEN** the owner views the page
- **THEN** A's row SHALL show 2 passkeys, "Reset sign-in" and "Sign out everywhere"
- **AND** B's row and the owner's own row SHALL show neither control

### Requirement: Account writes are CSRF-gated and owner-gated

Every state-changing account route (`POST /admin/admin-accounts`, `POST /admin/admin-accounts/{id}/reissue-enrollment`, `POST /admin/admin-accounts/{id}/deactivate`, `POST /admin/admin-accounts/{id}/reactivate`, `POST /admin/admin-accounts/{id}/role`, `POST /admin/admin-accounts/{id}/reset-sign-in`, `POST /admin/admin-accounts/{id}/revoke-sessions`) SHALL call `AdminCsrfGate.validateCsrf` first (mismatch → 403 + one `admin_csrf_violation` row, no other write), then the owner gate (`AdminRoleGate.requireOwner`; non-owner → 403, no write, no audit row), then validate input (invalid → 400-class in-band message, no write), then run the repository transaction. Inside that transaction the acting admin's row SHALL be re-read under the row lock; when the actor is no longer an active, enrolled `owner` (demoted or deactivated by a concurrent request) the write SHALL be refused with 403 and nothing written. A malformed `{id}` SHALL be a 400 with no write; an `{id}` naming no account, or naming the `system` actor, SHALL be an in-band "not found" with no write.

The writes that give access (create, re-issue, reactivate, role change, reset sign-in) SHALL also be refused in-band, with no write and a message to sign in again, when the acting owner's session was created more than 15 minutes ago, so a stolen or unattended owner session cannot create a lasting way in. Deactivate and sign-out-everywhere take access away and SHALL NOT need a recent sign-in. Every write SHALL re-check, under the lock it takes on the accounts, that the acting owner's session is still unrevoked, and SHALL otherwise answer 403 with no write: an owner who was reset or signed out while the request was in flight can no longer act.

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

#### Scenario: An owner whose session was revoked mid-request cannot write

- **GIVEN** an owner request that passed the session gate and whose session is then revoked, the owner staying active
- **WHEN** the write runs (each of create, re-issue, deactivate, reactivate, role change, reset sign-in and sign-out-everywhere; exercised at the repository level)
- **THEN** nothing SHALL change, no audit row SHALL be written, and the outcome SHALL be the one the route answers with 403

#### Scenario: An older owner session can take access away but not give it

- **GIVEN** a live owner session created 16 minutes ago
- **WHEN** it posts a valid create, re-issue, reactivate, role change and reset sign-in, each for a target that would otherwise accept it
- **THEN** nothing SHALL change, no audit row SHALL be written, and each response SHALL say to sign in again
- **AND** a deactivate and a sign-out-everywhere from the same session SHALL be applied

### Requirement: Account actions are capped at 10 per owner per trailing hour

Before applying create, re-issue, deactivate, reactivate, role change, sign-in reset or sign-out-everywhere, the transaction SHALL count the acting admin's `admin_actions_log` rows with `action_type` in (`admin_account_created`, `admin_account_enrollment_reissued`, `admin_account_deactivated`, `admin_account_reactivated`, `admin_account_role_changed`, `admin_account_sign_in_reset`, `admin_account_sessions_revoked`) and `created_at > NOW() - INTERVAL '1 hour'`; at 10 or more the action SHALL be refused in-band with no mutation and no audit row. The cap is independent of the 20/hour destructive-action budget; `admin_account_enrolled` rows do not count. The page's quota chip SHALL show the same count.

#### Scenario: The eleventh action in an hour is refused

- **GIVEN** an owner with 10 account-action audit rows in the last hour
- **WHEN** the owner posts a deactivation of another account
- **THEN** the target SHALL stay active, no audit row SHALL be written, and the response SHALL say the hourly quota is used up

#### Scenario: Destructive budget is independent

- **GIVEN** an owner at 20 destructive actions in the last hour and 0 account actions
- **WHEN** the owner changes another account's role
- **THEN** the change SHALL apply

#### Scenario: The sign-in actions share the cap

- **GIVEN** an owner with 10 account-action audit rows in the last hour, two of them `admin_account_sign_in_reset`
- **WHEN** the owner posts a sign-in reset or a sign-out-everywhere for another admin
- **THEN** nothing SHALL change and the response SHALL say the hourly quota is used up

### Requirement: Every applied account action writes exactly one audit row and no secret

Each applied create, re-issue, deactivate, reactivate, role change, sign-in reset, sign-out-everywhere and enrollment completion SHALL write exactly one `admin_actions_log` row in the same transaction as its mutation, with `target_type = 'admin_user'`, `target_id` = the account UUID, the client IP and user agent. Refused, no-op, throttled and invalid requests SHALL write none. No audit column, `after_state`, `before_state`, response body (other than the one-time link and the enrollment page's own secret) or application log line SHALL contain a password, a password hash, a TOTP secret (plain or encrypted), an enrollment token or its hash, or a passkey's credential id or public key.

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

## REMOVED Requirements

### Requirement: Creating an admin is refused in production until WebAuthn enrollment ships

**Reason**: WebAuthn enrollment ships with this change. A passkey is now required at the session gate outside local and staging environments, which enforces the `docs/07` Layer 2 rule for every admin instead of blocking account creation.

**Migration**: None. Create and re-issue work in every environment per "Creating an admin and re-issuing a link work in every environment"; `ADMIN_WEBAUTHN_ORIGIN` must be set in production. Closes issue #707.
