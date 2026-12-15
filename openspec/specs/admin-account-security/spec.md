# admin-account-security Specification

## Purpose
The admin-account-security capability owns the "Account security" page (`GET /admin/security`), where every admin sees and manages only their own sign-in: their passkeys (register, name, remove) and their live sessions (list, revoke). It also owns the rules behind that page: single-use, short-lived WebAuthn challenges, the relying party taken from one setting (`ADMIN_WEBAUTHN_ORIGIN`) that fails closed, the recent sign-in needed to add or remove a passkey, and the requirement that outside local and staging environments an admin without a passkey reaches only this page and Logout. Every action writes an audit row without secrets. Signing in with a passkey belongs to `admin-login`; an owner's reset of another admin's sign-in belongs to `admin-account-management`.
## Requirements
### Requirement: GET /admin/security shows the signed-in admin their own passkeys and live sessions

The system SHALL serve `GET /admin/security` to every authenticated admin role as a page extending the shared base layout, per mockup frame 14 (`dev/mockups/nearyou-admin-mockup.html` `#f14`). It SHALL show only data of the session's own admin:

- **Passkeys**: label, added date, last-used date (an em dash when never used) and a Remove control for each `admin_webauthn_credentials` row, oldest first, plus the form that starts a registration. With no passkey the card SHALL say so. With exactly one it SHALL advise registering a second.
- **Active sessions**: started time, IP and user agent of each live `admin_sessions` row (`revoked_at IS NULL AND expires_at > NOW() AND last_active_at > NOW() - 30 minutes`), newest first. The session serving the request SHALL be marked `current` and SHALL have no Revoke control (Logout ends it); every other one SHALL have one.

The page SHALL name the account's current way to sign in: password + TOTP without a passkey, password + passkey with one.

An `HX-Request` SHALL receive the `#account-security` fragment alone; any other request the full page. The route SHALL write nothing except the session's activity refresh, SHALL use parameterized JDBC, and SHALL NOT render a credential public key, a session token hash or a CSRF token hash. Labels and user agents SHALL pass through Pebble autoescape.

#### Scenario: An admin sees their own passkeys and sessions only

- **GIVEN** admin A with one passkey labelled `Laptop` and two live sessions, and admin B with a passkey labelled `B-key` and a live session from `198.51.100.9`
- **WHEN** A requests `GET /admin/security`
- **THEN** the response SHALL be 200 and contain `Laptop` and both of A's sessions
- **AND** it SHALL contain neither `B-key` nor `198.51.100.9`

#### Scenario: Every role can open the page

- **WHEN** a session of role `owner`, `admin`, `moderator` or `read_only` requests `GET /admin/security`
- **THEN** each response SHALL be 200

#### Scenario: The current session is marked and not revocable

- **GIVEN** an admin with two live sessions
- **WHEN** the admin opens the page with one of them
- **THEN** that session's row SHALL show `current` and no Revoke control, and the other row SHALL have a Revoke control

#### Scenario: Ended sessions are not listed

- **GIVEN** an admin with one live, one revoked, one expired and one idle-timed-out session
- **WHEN** the admin opens the page
- **THEN** exactly one session row SHALL be shown

#### Scenario: A single passkey shows the second-passkey advice

- **WHEN** an admin with exactly one passkey opens the page
- **THEN** the page SHALL advise registering a second passkey, and with two passkeys it SHALL NOT

#### Scenario: The page names the current sign-in method

- **WHEN** an admin without a passkey opens the page, registers one and opens it again
- **THEN** the page SHALL first say password + TOTP, then password + passkey

#### Scenario: Markup in a label or a user agent is escaped

- **GIVEN** a passkey labelled `<script>x</script>` and a session whose user agent is `<img src=x>`
- **WHEN** the admin opens the page
- **THEN** both SHALL appear escaped and neither raw element SHALL be in the body

#### Scenario: An HTMX request gets the fragment and an anonymous one the login page

- **WHEN** an authenticated client requests the page with `HX-Request: true`
- **THEN** the body SHALL contain `id="account-security"` and SHALL NOT contain the layout's `<nav>`
- **AND** a request without a valid session SHALL be a 302 to `/admin/login`

### Requirement: An admin registers a passkey in two steps

`POST /admin/security/passkeys/challenge` (CSRF-gated) SHALL accept `label`, trimmed, 1–60 characters, with no control character; an invalid label SHALL be a 400-class in-band message with no write. For a valid label it SHALL insert one `admin_webauthn_challenges` row with `ceremony = 'registration'`, the admin's id, a 32-byte `SecureRandom` challenge and `expires_at = NOW() + 5 minutes`, and SHALL render the confirm step carrying the WebAuthn creation options: the configured relying party, `user.id` = the admin's UUID as 16 bytes, `user.name` = the admin's email, algorithms ES256 and RS256, `residentKey: "preferred"`, `userVerification: "required"`, `attestation: "none"`, and `excludeCredentials` listing the admin's existing credential ids.

`POST /admin/security/passkeys` (CSRF-gated) SHALL accept `challenge_id`, `label` (validated by the same rule, before the claim) and `credential` (the browser's registration response as JSON). It SHALL claim the challenge, verify the response with user verification required and only ES256 or RS256 accepted, against the claimed challenge and the configured origin and RP ID. Then in one transaction it SHALL lock the admin's row, refuse if the requesting session is revoked or the admin inactive, insert the credential (raw credential id, COSE public key, signature counter, label), set `admin_users.webauthn_enrolled = TRUE`, revoke every other session of the admin with `revoked_at IS NULL`, and write one audit row that records how many. The other sessions end because they were opened without the new passkey: without this, a session opened with phished TOTP would gain the whole panel when its owner registers. Any failure SHALL be an in-band message with no credential and no audit row. The credential SHALL always belong to the session's admin; no request field can name another.

#### Scenario: A passkey is registered

- **GIVEN** an admin signed in less than 15 minutes ago with no passkey
- **WHEN** the admin starts a registration labelled `Laptop` and posts a valid authenticator response
- **THEN** one `admin_webauthn_credentials` row SHALL exist for the admin with that credential id, label `Laptop` and a non-empty `public_key`
- **AND** `admin_users.webauthn_enrolled` SHALL be TRUE and the page SHALL list `Laptop`

#### Scenario: Registering signs the admin's other sessions out

- **GIVEN** an admin with the current session and two other live sessions
- **WHEN** the admin registers a passkey
- **THEN** the two other sessions' next requests SHALL be a 302 to `/admin/login`, the current session SHALL keep working, and the audit row SHALL record 2 sessions

#### Scenario: A registration that outlives its session writes nothing

- **GIVEN** a registration challenge issued to a session
- **WHEN** that session is revoked, or the admin deactivated, after the session gate admitted the finishing request and before its transaction starts (exercised at the repository level)
- **THEN** no credential and no audit row SHALL be written

#### Scenario: The options carry the required parameters

- **WHEN** an admin with one existing passkey starts a registration
- **THEN** the rendered options SHALL carry the configured RP ID, the stored challenge, `userVerification: "required"`, `attestation: "none"`, algorithms `-7` and `-257`, and that passkey's id in `excludeCredentials`

#### Scenario: A response for another origin, RP ID or challenge is refused

- **GIVEN** an authenticator whose unaltered response registers
- **WHEN** its response differs in exactly one thing: it was produced for origin `https://evil.example`, for another RP ID, or for another challenge
- **THEN** no credential and no audit row SHALL be written and the page SHALL say the passkey could not be registered

#### Scenario: A response without user verification is refused

- **WHEN** the authenticator response has the user-verified flag cleared
- **THEN** no credential SHALL be written

#### Scenario: Another admin's challenge cannot be used

- **GIVEN** a registration challenge issued to admin B
- **WHEN** admin A posts a response with B's `challenge_id`
- **THEN** nothing SHALL be written for A or B, and B's challenge SHALL stay unconsumed

#### Scenario: A credential id that is already registered is refused

- **GIVEN** a credential id that already exists for any admin
- **WHEN** a registration posts the same credential id
- **THEN** the response SHALL be the in-band failure message, not a 500, and the existing row SHALL be unchanged

#### Scenario: A synced passkey is accepted

- **WHEN** the response comes from a backup-eligible, backed-up authenticator whose signature counter is always 0
- **THEN** the passkey SHALL register, and SHALL sign the admin in twice in a row

#### Scenario: Only the two offered algorithms are accepted

- **WHEN** a response carries an RS256 key, and another one a key of an algorithm the options did not offer
- **THEN** the RS256 passkey SHALL register and sign in, and the other SHALL be refused

#### Scenario: Malformed input is refused without a server error

- **WHEN** `challenge_id` is not a UUID, or `credential` is empty, not JSON, or JSON of another shape
- **THEN** the response SHALL be the in-band failure message, and no credential and no audit row SHALL be written

#### Scenario: An invalid label is refused

- **WHEN** the label is blank, 61 characters long, or contains a control character
- **THEN** the response SHALL carry a 400-class status and no challenge row SHALL be inserted
- **AND** the same label on the finishing step SHALL be refused the same way, with no credential and the challenge unconsumed

### Requirement: WebAuthn challenges are single-use, short-lived and bound

Every ceremony SHALL use a fresh 32-byte `SecureRandom` challenge stored with its admin, its ceremony and a 5-minute expiry. A finishing request SHALL claim its challenge with one conditional UPDATE that sets `consumed_at` and matches only an unconsumed, unexpired row of the same ceremony, before verifying the response. A claimed challenge SHALL stay consumed whether or not verification succeeds. A registration claim SHALL also match the session's admin, so nobody can consume another admin's challenge. A challenge SHALL NOT be accepted for the other ceremony or for another admin.

#### Scenario: A challenge works once

- **GIVEN** a finishing request that succeeded, and separately one that failed verification
- **WHEN** either request is sent again with the same `challenge_id`
- **THEN** it SHALL be refused and nothing SHALL be written

#### Scenario: An expired challenge is refused

- **GIVEN** a challenge whose `expires_at` has passed
- **WHEN** an otherwise valid response is posted for it
- **THEN** it SHALL be refused, for registration and for sign-in

#### Scenario: A challenge cannot cross ceremonies

- **WHEN** a registration challenge id is posted to the sign-in step, or a sign-in challenge id to the registration step
- **THEN** the request SHALL be refused

#### Scenario: Two simultaneous uses of one challenge

- **WHEN** two identical valid sign-in responses for one challenge arrive at the same time
- **THEN** exactly one session SHALL be created

### Requirement: Adding or removing a passkey needs a recent sign-in

Starting a registration and removing a passkey SHALL be refused, with no write and an in-band message to sign in again, when the session was created more than 15 minutes ago. Viewing the page and revoking a session SHALL NOT need a recent sign-in.

#### Scenario: An older session cannot change passkeys

- **GIVEN** a live session created 16 minutes ago
- **WHEN** it starts a registration or removes a passkey
- **THEN** no challenge SHALL be inserted, no passkey SHALL be removed, and the response SHALL say to sign in again
- **AND** a session created 14 minutes ago SHALL be able to do both

#### Scenario: An older session can still revoke a session

- **GIVEN** a live session created 2 hours ago
- **WHEN** it revokes another session of the same admin
- **THEN** that session SHALL be revoked

### Requirement: An admin removes their own passkey

`POST /admin/security/passkeys/{id}/remove` (CSRF-gated) SHALL delete the credential only when it belongs to the session's admin, set `webauthn_enrolled` to whether a credential remains, revoke every other session of the admin with `revoked_at IS NULL`, and write one audit row, in one transaction that first refuses a revoked session or an inactive admin. The other sessions end because one of them may have been opened with the removed passkey. Where a passkey is required, removing the last one SHALL be refused in-band with no write, so an account never returns to password + TOTP there by itself; elsewhere it SHALL be allowed and the account returns to password + TOTP. An id that does not exist or belongs to another admin SHALL give the same in-band "not found" with no write; a malformed id SHALL be a 400. The current session SHALL stay signed in.

#### Scenario: Removing one of two passkeys

- **GIVEN** an admin with two passkeys
- **WHEN** they remove one
- **THEN** one row SHALL remain, `webauthn_enrolled` SHALL stay TRUE, and the removed passkey SHALL no longer sign in
- **AND** the admin's other sessions SHALL be revoked and the current one SHALL stay live

#### Scenario: The last passkey stays where one is required

- **GIVEN** environment `production` and an admin with one passkey
- **WHEN** they remove it, or an admin with two passkeys posts both removals at the same time from the same session
- **THEN** one credential row SHALL remain and the refused request SHALL write no audit row

#### Scenario: Removing the last passkey returns the account to TOTP

- **GIVEN** an admin with one passkey in an environment where passkeys are optional
- **WHEN** they remove it
- **THEN** `webauthn_enrolled` SHALL be FALSE and the next sign-in SHALL use password + TOTP

#### Scenario: Another admin's passkey cannot be removed

- **WHEN** admin A posts a removal of admin B's credential id
- **THEN** B's passkey SHALL remain, no audit row SHALL be written, and the response SHALL equal the one for an unknown id

### Requirement: An admin revokes their own other sessions

`POST /admin/security/sessions/{id}/revoke` (CSRF-gated) SHALL set `revoked_at = NOW()` on a live session of the session's admin and write one audit row in the same transaction. The current session SHALL be refused with a message to use Logout. A session that does not exist, belongs to another admin, or is no longer live SHALL give the same in-band "not found" with no write; a malformed id SHALL be a 400.

#### Scenario: A revoked session is signed out

- **GIVEN** an admin with sessions S1 (current) and S2
- **WHEN** S1 revokes S2
- **THEN** S2's next request SHALL be a 302 to `/admin/login`, S1 SHALL keep working, and one audit row SHALL be written

#### Scenario: Another admin's session cannot be revoked

- **WHEN** admin A posts a revoke of admin B's session id
- **THEN** B's session SHALL stay live, no audit row SHALL be written, and the response SHALL equal the one for an unknown id

#### Scenario: The current session is refused

- **WHEN** an admin posts a revoke of the session making the request
- **THEN** it SHALL stay live and the response SHALL point to Logout

### Requirement: A passkey is required outside local and staging environments

Unless `ktor.environment` is exactly one of `test`, `dev`, `development` or `staging` (compared case-sensitively), a session whose admin has no `admin_webauthn_credentials` row SHALL be restricted: it SHALL reach only the Account security routes and `POST /admin/logout`. Every other route behind the session gate SHALL answer such a session with a 302 to `/admin/security` before its handler runs, whatever the method. The page SHALL explain that a passkey is needed to use the panel. The restriction SHALL be evaluated on every request, so registering a passkey lifts it without a new sign-in. That 302 SHALL carry `Cache-Control: no-store`. In the four named environments no session SHALL be restricted. Whether an admin has a passkey SHALL be read from `admin_webauthn_credentials`, never from `webauthn_enrolled`. `POST /internal/csam-webhook` accepts an admin session outside the gate and applies the same rule itself (`internal-endpoint-auth`).

#### Scenario: Production without a passkey reaches only Account security

- **GIVEN** the admin module wired with environment `production` and an owner session without a passkey
- **WHEN** it requests `GET /admin/`, `GET /admin/admin-accounts` and `POST /admin/admin-accounts`
- **THEN** each response SHALL be a 302 to `/admin/security`, with no account data and no write
- **AND** `GET /admin/security` SHALL be 200 with the explanation, and `POST /admin/logout` SHALL work

#### Scenario: Every gated route is covered

- **GIVEN** environment `production` and a session without a passkey
- **WHEN** every route behind the session gate is requested
- **THEN** every one except the Account security routes and `POST /admin/logout` SHALL answer 302 to `/admin/security`

#### Scenario: Registering a passkey lifts the restriction

- **GIVEN** that restricted session
- **WHEN** it registers a passkey and then requests `GET /admin/`
- **THEN** the response SHALL be 200 in the same session

#### Scenario: A hand-edited flag changes nothing

- **GIVEN** environment `production`
- **WHEN** an admin without a passkey has `webauthn_enrolled = TRUE`, and another with a passkey has it FALSE
- **THEN** the first SHALL be restricted and the second SHALL NOT

#### Scenario: A misnamed environment is treated as production

- **GIVEN** the admin module wired with environment `prod`, `Staging` or an empty name
- **WHEN** a session without a passkey requests `GET /admin/`
- **THEN** the response SHALL be a 302 to `/admin/security`

#### Scenario: Staging does not restrict

- **GIVEN** the admin module wired with environment `staging`
- **WHEN** a session without a passkey requests `GET /admin/`
- **THEN** the response SHALL be 200

### Requirement: The relying party comes from one setting and fails closed

The origin and RP ID of every ceremony SHALL come from `admin.webauthnOrigin` (environment variable `ADMIN_WEBAUTHN_ORIGIN`), an origin with scheme, host and optional port only. The RP ID SHALL be that origin's exact host, never a parent domain, and SHALL NOT be derived from a request header. In `test`, `dev` and `development` an unset value SHALL default to `http://localhost:8080`. In every other environment an unset value, a malformed one, or one whose scheme is not `https` SHALL make passkeys unavailable: the application SHALL start, log one ERROR line naming the setting, refuse to start or finish a registration with an in-band message, and refuse passkey sign-in. It SHALL NOT fall back to TOTP for an account that has a passkey.

#### Scenario: The RP ID is the exact host

- **GIVEN** the setting `https://api-staging.nearyou.id`
- **WHEN** a ceremony starts
- **THEN** its options SHALL carry RP ID `api-staging.nearyou.id`, also when the request's `Host` header differs

#### Scenario: A missing origin in production fails closed

- **GIVEN** environment `production` with the setting unset, and an admin with a passkey
- **WHEN** the admin posts the correct password and a current TOTP code
- **THEN** no session SHALL be created
- **AND** an ERROR line naming `ADMIN_WEBAUTHN_ORIGIN` SHALL have been logged at startup

#### Scenario: A non-https origin is refused outside local environments

- **GIVEN** environment `staging` and the setting `http://api-staging.nearyou.id`
- **WHEN** an admin starts a registration
- **THEN** the response SHALL say passkeys are unavailable and no challenge SHALL be inserted

#### Scenario: A malformed origin is refused

- **WHEN** the setting is blank, or carries a path, a query or user info, or has no scheme
- **THEN** passkeys SHALL be unavailable outside local environments, and the application SHALL still start

### Requirement: Account security actions are audited without secrets

Each applied action SHALL write exactly one `admin_actions_log` row in the transaction of its mutation, with the acting admin, the client IP and the user agent: `admin_passkey_registered` and `admin_passkey_removed` (`target_type = 'admin_passkey'`, `target_id` = the credential row's UUID, the label in `after_state` or `before_state`, `sessions_revoked` in `after_state`), and `admin_session_revoked` (`target_type = 'admin_session'`, `target_id` = the session UUID). Refused, invalid, expired and not-found requests SHALL write none, except the CSRF gate's own `admin_csrf_violation` row. No audit column and no application log line SHALL contain a challenge, a credential id, a public key, a signature, the posted credential JSON or a session token.

#### Scenario: One row per applied action

- **GIVEN** an environment where passkeys are optional
- **WHEN** an admin revokes another session, then registers a passkey, then removes it
- **THEN** exactly one row of each action type SHALL exist, with the request's IP and user agent

#### Scenario: Nothing from the ceremony is logged

- **GIVEN** every log line is captured at all levels, the libraries' own loggers included
- **WHEN** an admin registers a passkey and signs in with it, one registration and one sign-in fail verification, and one registration repeats a stored credential id
- **THEN** no captured line and no audit column SHALL contain the challenge, the credential id or the public key (as base64url or hex), or the posted credential JSON

#### Scenario: A write without a CSRF token changes nothing

- **WHEN** any Account security POST is sent without the CSRF token
- **THEN** the response SHALL be 403, one `admin_csrf_violation` row SHALL be written, and no passkey, challenge or session SHALL change

