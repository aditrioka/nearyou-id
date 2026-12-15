# admin-login Specification

## Purpose

The `admin-login` capability owns the admin panel's authentication path — the first end-to-end admin login for the `/admin/` route subtree scaffolded by `admin-panel-scaffold`. It verifies an Argon2id password plus a mandatory second factor: a passkey (WebAuthn) for an account that has one registered, otherwise an RFC 6238 TOTP code (the passkeys themselves are managed under `admin-account-security`). It establishes an opaque `__Host-admin_session` cookie (256-bit token, SHA-256 at rest) with an HMAC-derived per-session CSRF token, and gates every authenticated `/admin/` request behind fail-closed session-validation + CSRF middleware. It audit-logs every login attempt + CSRF violation to `admin_actions_log`, throttles the login POST before any lookup or hash work (a per-instance credential-check concurrency gate plus per-IP, per-email and sustained per-email lockout tiers counting failed attempts only, answered `429` + `Retry-After`), returns a no-enumeration response on every failure path (with timing equalization), decrypts `admin_users.totp_secret_encrypted` via AES-256-GCM (admin-UUID AAD), and replaces the `admin-panel-scaffold` unauthenticated-mount posture (the `KTOR_ENV` guard is removed — this auth gate is what makes the subtree production-safe). It unblocks every operationally-load-bearing admin write (audit-log viewer, suspend/unban, etc.).

See [`docs/08-Roadmap-Risk.md`](../../../docs/08-Roadmap-Risk.md) Phase 3.5 §3 (the roadmap source), [`docs/05-Implementation.md` § Admin Session Cookie + WebAuthn](../../../docs/05-Implementation.md) + [`docs/07-Operations.md` § Admin Login / Security](../../../docs/07-Operations.md) for the canonical session-cookie + Argon2id + TOTP contract, and the `admin-schema` capability for the `admin_users` / `admin_sessions` / `admin_actions_log` tables this capability writes.
## Requirements
### Requirement: Login form GET renders the unauthenticated login page

The system SHALL serve `GET /admin/login` as an unauthenticated route returning HTTP 200 with an HTML login form. The form SHALL contain three input fields — `email`, `password`, and `totp` (the 6-digit TOTP code) — and a submit button. The `totp` input SHALL NOT be `required`, and its hint SHALL say to leave it empty when the account signs in with a passkey; the server still treats an empty code as a failure for an account without a passkey. The form's `action` attribute SHALL be `/admin/login` with `method="POST"`. The page SHALL extend the shared admin base layout (per the `admin-panel-scaffold` capability). When the request carries the query parameter `enrolled=1` (the redirect target of a completed `admin-account-management` enrollment), the page SHALL additionally render a fixed, non-error "Enrollment complete — sign in" notice above the form; any other value, or its absence, renders no notice. The notice is static text and discloses nothing about any account. The login page MUST NOT render the CSRF meta tag (no session exists yet). The page loads the vendored `admin.js` like every admin page, but `admin.js` registers its HTMX CSRF configRequest listener only when that meta tag is present, so the login page registers none.

The page's presentation SHALL follow the admin mockup board frame 1 (`dev/mockups/nearyou-admin-mockup.html` `#f01`, per [`docs/11-Engineering-Standards.md`](../../../../../docs/11-Engineering-Standards.md) § 3.6):
- a centered card with the brand logo only, and no "Admin login" heading text;
- a leading vendored inline-SVG icon on each of the three inputs (mail for email, key for password, timer for TOTP);
- a placeholder hint on each of the three inputs: an example address for email, a password hint for password, and the existing `6-digit code` hint for TOTP (operator request 2026-06-12);
- a trailing show/hide visibility toggle on the password input, implemented as a `<button type="button">` that flips the input's `type` between `password` and `text`;
- when the generic error message is rendered, a leading icon inside the error banner.

The toggle is wired by the vendored panel script `/admin/static/admin.js`, which the base layout loads, and not by an inline `<script>` block (the panel runs under CSP `script-src 'self'`, per the `admin-panel-scaffold` capability). It has no HTMX dependency, and without JS the input simply stays masked.

The error banner SHALL remain a single generic slot whose rendered bytes are identical on every failure path. The presentation MUST NOT introduce any per-failure-path markup variation: the no-enumeration requirement of this capability is unchanged and continues to gate this.

#### Scenario: Login page renders with all three input fields

- **WHEN** an unauthenticated client sends `GET /admin/login`
- **THEN** the response status SHALL be 200
- **AND** the response body SHALL contain `<input ... name="email" ...>`, `<input ... name="password" ...>`, AND `<input ... name="totp" ...>` (attribute order tolerant; the spec asserts presence of all three name attributes)
- **AND** the response body SHALL contain a `<form ... action="/admin/login" method="POST" ...>` tag (attribute order tolerant)

#### Scenario: Login page presentation matches mockup frame 1

- **WHEN** an unauthenticated client sends `GET /admin/login`
- **THEN** the response body SHALL NOT contain an "Admin login" heading text
- **AND** each of the three inputs SHALL be accompanied by its leading inline-SVG icon, identified by `data-icon` attribute (`mail` / `key` / `timer`)
- **AND** each of the three inputs SHALL carry a `placeholder` hint (email example address / password hint / `6-digit code`)
- **AND** the password field SHALL include a visibility-toggle `<button type="button">` with an inline-SVG icon (`data-icon="visibility"`)
- **AND** the page SHALL load the vendored `/admin/static/admin.js` via `<script src>` and SHALL NOT contain an inline `<script>` block
- **AND** the served `/admin/static/admin.js` SHALL contain the toggle wiring (binding `#pw-toggle` and flipping `type="password"` ↔ `type="text"`)

#### Scenario: Error banner renders with icon and identical bytes on every failure path

- **WHEN** a login POST fails (any failure path: wrong password, wrong TOTP, unknown email, inactive admin)
- **THEN** the re-rendered login page SHALL contain the generic error banner with its leading inline-SVG icon (`data-icon="error"`)
- **AND** the error banner markup SHALL be byte-identical across all failure paths — this scenario complements (does not replace) the existing "All failure paths return identical body, status, and headers" scenario under the no-enumeration requirement, which remains the owning byte-equality test

#### Scenario: Enrollment-complete notice renders only for enrolled=1

- **WHEN** an unauthenticated client sends `GET /admin/login?enrolled=1`
- **THEN** the response status SHALL be 200 and the body SHALL contain the "Enrollment complete — sign in" notice
- **AND** `GET /admin/login` without the parameter SHALL NOT contain that notice

#### Scenario: Login page does not include CSRF meta tag

- **WHEN** an unauthenticated client sends `GET /admin/login`
- **THEN** the response body SHALL NOT contain a `<meta name="csrf-token" ...>` tag (no session ⇒ no CSRF token to surface)

#### Scenario: Authenticated client GETting /admin/login is redirected to /admin/

- **GIVEN** an authenticated session exists for the requesting client
- **WHEN** the client sends `GET /admin/login` carrying the valid `__Host-admin_session` cookie
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/`

#### Scenario: The TOTP field can be left empty

- **WHEN** an unauthenticated client sends `GET /admin/login`
- **THEN** the `totp` input SHALL NOT carry the `required` attribute
- **AND** its hint SHALL mention leaving it empty when signing in with a passkey

### Requirement: Login POST verifies Argon2id password and TOTP and creates a session on success

The system SHALL accept `POST /admin/login` with form-encoded `email`, `password`, and `totp` fields.

**Account with a passkey.** When the admin exists, is active, the password matches and the admin has at least one `admin_webauthn_credentials` row, then, unless passkeys are unavailable (`admin-account-security` "The relying party comes from one setting and fails closed"), the system SHALL ignore the `totp` field, SHALL NOT create a session, and SHALL answer HTTP 200 with the passkey page of Requirement "The passkey step completes the sign-in". A correct TOTP code SHALL NOT sign such an account in, in any environment; while passkeys are unavailable it gets the generic error page.

**Account without a passkey.** On successful verification (admin exists AND `is_active = TRUE` AND password matches AND TOTP code matches AND `totp_secret_encrypted IS NOT NULL`), the system SHALL create the session in one transaction that first locks the admin's row and re-checks that the admin is still active, still has the password hash that was verified, and still has no passkey; if not, the attempt SHALL be answered as a credential failure. It SHALL:

1. INSERT a row into `admin_sessions` populating `admin_id` (the matched admin's UUID), `session_token_hash` (SHA-256 of a newly-generated 256-bit random session token), `csrf_token_hash` (SHA-256 of the per-session CSRF token — see the amendment note below), `ip` (from `call.clientIp` per the `client-ip-extraction` capability — sanitized to a valid IP literal or the `0.0.0.0` sentinel so a non-literal resolved IP cannot throw at the `INET` cast), `user_agent` (from the request's `User-Agent` header, NULL if absent), `expires_at` (= NOW() + INTERVAL '8 hours'), `last_active_at` (= NOW()). `revoked_at` SHALL be left NULL.

> **AMENDED (apply phase, 2026-05-29):** the CSRF token is NOT an independent random value but is **HMAC-SHA256-derived from the session token** with a server-side secret key (`admin-csrf-hmac-key` slot): `csrfToken = base64url(HMAC-SHA256(key, sessionToken))`. This is the canonical "Signed Double-Submit Cookie" pattern (2026 OWASP CSRF Cheat Sheet) and is required because the authenticated layout must re-render the plaintext CSRF token on every page load while the schema stores only the hash — derivation lets the server recompute it without persisting a second secret. Per-login rotation (fresh session token ⇒ fresh CSRF) + no-per-request-rotation are preserved. See `design.md` D5 for the full rationale + the dated re-check that selected HMAC over plain hashing.
2. Set the `__Host-admin_session` response cookie with the plaintext session token as its value (base64url-encoded). Cookie attributes per Requirement "Cookie format meets security invariants" below.
3. Navigate the client to `/admin/`, **dual-mode by client type** (AMENDED apply-phase 2026-05-29 — see below):
   - **HTMX-driven submit** (request carries `HX-Request: true`): return HTTP 200 with the `HX-Redirect: /admin/` header (HTMX reads the header + does a full page reload to the authenticated index).
   - **Plain browser form POST** (no `HX-Request` header): return HTTP 303 See Other with `Location: /admin/` (standard POST-redirect-GET). `HX-Redirect` is an HTMX-only header a plain browser ignores, so a 200 + HX-Redirect would leave a real browser on a blank 200 body despite the session cookie being set. `login.peb` is a plain form (progressive enhancement — login works without JS), so the 303 path is the primary one; the HX-Redirect path serves any future `hx-post` login form.

> **AMENDED (apply phase, 2026-05-29):** the original spec said "200 + HX-Redirect" unconditionally. Manual-browser-testing analysis surfaced that a plain `<form method=POST>` submit (which `login.peb` uses) does NOT route through HTMX, so the HTMX-only `HX-Redirect` header is ignored and the browser shows a blank page on success. Resolved via the dual-mode above (a dated re-check confirmed HX-Redirect is canonical only when HTMX processes the response; POST-redirect-GET 303 is canonical for plain server-rendered form posts). See `design.md` D6a.

Password verification SHALL use Argon2id via the `com.password4j:password4j` library with the parameters tuned per `design.md` Decision 2. TOTP verification SHALL use RFC 6238 via the `dev.samstevens.totp:totp` library with SHA-1, 30-second step, 6 digits, and ±1 step skew tolerance per `design.md` Decision 3. The TOTP secret SHALL be decrypted from `admin_users.totp_secret_encrypted` via AES-256-GCM using the key sourced from GCP Secret Manager slot `admin-totp-secret-aes-key` (or `staging-admin-totp-secret-aes-key` in staging), read via the bare-slot `secrets.resolve("admin-totp-secret-aes-key")` (the deploy binds the env-namespaced slot; `secretKey(env, name)` only names it for diagnostics).

#### Scenario: Login succeeds with valid credentials

- **GIVEN** an `admin_users` row exists with `email = 'oka@nearyou.id'`, a known Argon2id `password_hash`, a known AES-256-GCM-encrypted `totp_secret_encrypted`, `is_active = TRUE`, `role = 'owner'`
- **WHEN** the client sends `POST /admin/login` (plain browser form, no `HX-Request`) with form fields `email=oka@nearyou.id&password=<correct>&totp=<current-code>`
- **THEN** the response status SHALL be 303 See Other with `Location: /admin/` (the plain-browser POST-redirect-GET path; an `HX-Request: true` submit instead returns 200 + `HX-Redirect: /admin/` per the dual-mode amendment above)
- **AND** the response SHALL include a `Set-Cookie` header for `__Host-admin_session=...`
- **AND** a new `admin_sessions` row SHALL exist with `admin_id = <oka-uuid>`, `session_token_hash` = SHA-256 of the cookie value, `csrf_token_hash` non-null, `expires_at` ≈ NOW() + 8h (±10s for clock tolerance), `last_active_at` ≈ NOW(), `revoked_at IS NULL`

#### Scenario: Login fails when password is wrong

- **GIVEN** the same admin row as the success scenario
- **WHEN** the client sends `POST /admin/login` with form fields `email=oka@nearyou.id&password=<wrong>&totp=<current-code>`
- **THEN** the response status SHALL be 200
- **AND** the response SHALL NOT include any `Set-Cookie` header for `__Host-admin_session`
- **AND** no new `admin_sessions` row SHALL be created
- **AND** the response body SHALL contain the generic error message defined in Requirement "Login POST returns no-enumeration response on every failure path"

#### Scenario: Login fails when TOTP code is wrong

- **GIVEN** the same admin row as the success scenario
- **WHEN** the client sends `POST /admin/login` with form fields `email=oka@nearyou.id&password=<correct>&totp=<wrong>`
- **THEN** the response status SHALL be 200
- **AND** the response SHALL NOT include any `Set-Cookie` header for `__Host-admin_session`
- **AND** no new `admin_sessions` row SHALL be created
- **AND** the response body SHALL contain the generic error message

#### Scenario: Login fails when admin is_active is FALSE

- **GIVEN** an `admin_users` row exists with `is_active = FALSE`
- **WHEN** the client sends `POST /admin/login` with that admin's correct email + password + TOTP
- **THEN** the response status SHALL be 200
- **AND** the response SHALL NOT include any `Set-Cookie` header for `__Host-admin_session`
- **AND** no new `admin_sessions` row SHALL be created
- **AND** the response body SHALL contain the generic error message (same as wrong-password / wrong-TOTP scenarios above)

#### Scenario: Login fails when totp_secret_encrypted is NULL

- **GIVEN** an `admin_users` row exists with `is_active = TRUE` and `totp_secret_encrypted IS NULL` (an account created through `admin-account-management` that has not completed enrollment, or a partially provisioned bootstrap row)
- **WHEN** the client sends `POST /admin/login` with that admin's correct email + password + any TOTP code
- **THEN** the response status SHALL be 200
- **AND** the response SHALL NOT include any `Set-Cookie` header for `__Host-admin_session`
- **AND** no new `admin_sessions` row SHALL be created
- **AND** the response body SHALL contain the generic error message

#### Scenario: Login uses parameterized query for admin lookup

- **WHEN** the login handler queries `admin_users` by email
- **THEN** the query SHALL be a JDBC `PreparedStatement` with `email` bound as a parameter (NOT a string-interpolated query)
- **AND** the query SHALL include `is_active = TRUE` in the WHERE clause (so deactivated admins are not selected at all)

#### Scenario: A passkey account is not signed in by password and TOTP

- **GIVEN** an active admin with a TOTP secret and one passkey
- **WHEN** the client POSTs the correct email, password and current TOTP code
- **THEN** the response SHALL be 200 with the passkey page, with no `Set-Cookie` for `__Host-admin_session`
- **AND** no `admin_sessions` row SHALL be created, and one unconsumed `authentication` challenge SHALL exist for that admin

#### Scenario: An empty TOTP code fails for an account without a passkey

- **GIVEN** an active admin without a passkey
- **WHEN** the client POSTs the correct email and password with an empty `totp`
- **THEN** the response SHALL be the generic error page and no session SHALL be created

#### Scenario: A sign-in that overlaps a reset or a first passkey creates no session

- **GIVEN** a password + TOTP sign-in whose credentials were verified but whose session is not inserted yet
- **WHEN** the admin's first passkey is registered, an owner resets the sign-in, or the admin is deactivated, and that change commits first (exercised at the repository level)
- **THEN** no session SHALL be created, and the response SHALL be the generic error page

### Requirement: Login POST returns no-enumeration response on every failure path

The system SHALL return the SAME response shape for every login failure mode — wrong email (admin not found), wrong password, wrong TOTP code, `is_active = FALSE`, or `totp_secret_encrypted IS NULL`. The response SHALL be HTTP 200 with the login form re-rendered, displaying the generic error message: `"Email, password, or code is incorrect."` (the exact wording is normative; implementation MAY translate to Bahasa Indonesia in a future change, but the no-distinguishing-marker contract is the spec invariant). The response SHALL NOT include any header, body marker, or status difference that would let the requester distinguish which failure mode occurred. An empty TOTP code, and a correct password for a passkey account while passkeys are unavailable (`admin-account-security`), are failure modes of this kind.

The passkey page is shown only after a correct password, so for an account with a passkey it confirms that the password is right. That is the accepted property of a two-step sign-in: the password alone no longer signs in. A wrong password for a passkey account SHALL stay indistinguishable from every other failure, so nobody without the password can learn that an account has a passkey.

To prevent timing-side-channel enumeration, the login handler SHALL ALWAYS run Argon2id verify regardless of whether the email exists. When the email is not found in `admin_users`, the handler SHALL verify the submitted password against a fixed sentinel Argon2id hash (a hardcoded valid hash with the same tuned parameters as production hashes, generated once at proposal time). When the password verification step fails (wrong password OR sentinel match against a non-existent admin), the handler SHALL ALSO run a TOTP verify against a fixed sentinel TOTP secret so the wall-time profile of `password_mismatch` matches `totp_mismatch`.

#### Scenario: All failure paths return identical body, status, and headers

- **GIVEN** a population of failure cases — (a) email not in `admin_users`, (b) email present + wrong password, (c) email present + correct password + wrong TOTP, (d) email present + `is_active = FALSE`, (e) email present + `totp_secret_encrypted IS NULL`
- **WHEN** each case POSTs to `/admin/login`
- **THEN** every response SHALL have status 200
- **AND** every response body SHALL contain the substring `Email, password, or code is incorrect.`
- **AND** no response SHALL include a header or body marker that distinguishes which failure occurred (no `X-Failure-Reason` header, no failure-specific HTML class, no debug message)

#### Scenario: Timing equalization runs Argon2id verify on email-not-found

- **GIVEN** no `admin_users` row exists with `email = 'phantom@nearyou.id'`
- **WHEN** the client sends `POST /admin/login` with `email=phantom@nearyou.id&password=anything&totp=000000`
- **THEN** the handler SHALL run an Argon2id verify against the sentinel hash before responding
- **AND** the wall-time of the response SHALL be approximately equal to the wall-time of a wrong-password response for an existing admin (the spec asserts behavioral indistinguishability; the concrete statistical-bound mechanics live at `tasks.md` task 11.5 which currently asserts MEDIAN wall-time difference ≤ 200ms across 30 samples per arm, `@Tag("benchmark")` to mitigate CI flakiness)

#### Scenario: Sentinel hash is a valid Argon2id hash with current parameters

- **WHEN** the test suite inspects the source-declared sentinel hash constant
- **THEN** the constant SHALL parse as a valid Argon2id hash via `Password.check(<any-string>, <sentinel>).withArgon2()` (returns a boolean without throwing)
- **AND** the parsed hash SHALL declare the same memory, iterations, and parallelism parameters as `PasswordHasher`'s production configuration

#### Scenario: A wrong password does not reveal that an account has a passkey

- **GIVEN** an admin with a passkey and an admin without one
- **WHEN** each receives a POST with a wrong password, once with an empty `totp` and once with six digits
- **THEN** all four responses SHALL have the same status, headers and body

### Requirement: Login POST writes audit row when an admin actor is identified

The system SHALL insert a row into `admin_actions_log` for every login attempt WHERE an admin row was matched (success OR matched-but-failed paths). Successful logins SHALL be logged with `action_type = 'admin_login_success'`, `admin_id` = the matched admin's UUID, `ip` from `call.clientIp`, `user_agent` from request header (NULL-tolerant), and `after_state` JSON containing the session metadata (`session_id`, `expires_at`, `last_active_at`) and `method` (`totp` or `passkey`, the second factor used) but NEVER the plaintext token, the CSRF token, or any hash thereof.

Failed logins matched to an admin row SHALL be logged with `action_type = 'admin_login_failure'`, `admin_id` = the matched admin's UUID, `ip`, `user_agent`, and `reason` ∈ `{'password_mismatch', 'totp_mismatch', 'inactive_admin', 'totp_secret_missing', 'passkey_failed', 'passkey_unavailable'}`. `passkey_failed` is a passkey step whose challenge named an admin but whose response did not verify; `passkey_unavailable` is either step of a passkey account's sign-in while passkeys are unavailable: a correct password, or a passkey step whose challenge named an admin. A correct password that leads to the passkey page is neither a success nor a failure yet: it SHALL write one row with `action_type = 'admin_login_passkey_pending'`, so a password that leaked stays visible in the audit log when nobody completes the second step. The audit row SHALL NOT contain the submitted password, the submitted TOTP code, or any value derived from them (no hash of submitted password, no truncation).

The `email_not_found` failure mode (the submitted email did not resolve to any `admin_users` row, regardless of `is_active` state) is NOT written to `admin_actions_log` per `design.md` Decision 14 — the V16 schema's `admin_actions_log.admin_id NOT NULL` invariant forbids unowned audit rows, and an attacker probing for valid admin emails is not an admin actor. Instead, the system SHALL emit a structured INFO log line at the application logger (Sentry + Cloud Logging reach) carrying fields `event=admin_login_attempt_email_not_found`, `ip`, `user_agent`, `email_hash` (SHA-256 of the submitted email, base64url-encoded, so the same email is correlatable across attempts without exposing plaintext), `timestamp`.

#### Scenario: Successful login writes admin_login_success audit row

- **WHEN** a login succeeds (per the success scenario in the verification requirement)
- **THEN** an `admin_actions_log` row SHALL exist with `action_type = 'admin_login_success'`
- **AND** `admin_id` = the matched admin's UUID
- **AND** `ip` = the value from `call.clientIp`
- **AND** `user_agent` = the request's `User-Agent` header value (or NULL when absent)
- **AND** `after_state` SHALL be a JSON object containing `session_id`, `expires_at`, `last_active_at` keys (and MAY contain other non-secret session metadata)
- **AND** `after_state` SHALL NOT contain `session_token`, `csrf_token`, `password`, `totp`, or any key whose value matches the plaintext or hash of those values (verified by scanning the JSON for any substring match against the test fixtures' known values, including SHA-256 of the cookie value)

#### Scenario: Audit row records NULL user_agent when the request omitted the header

- **WHEN** a login attempt POSTs `/admin/login` with no `User-Agent` request header
- **AND** an `admin_actions_log` row is written for the attempt (success or matched-but-failed)
- **THEN** the row's `user_agent` column SHALL be NULL

#### Scenario: Audit row records the forwarded client IP (CF-Connecting-IP)

- **GIVEN** the request carries `CF-Connecting-IP: 1.2.3.4` that the `client-ip-extraction` capability trusts (a matching `X-Origin-Verify`, or the origin-secret slot unset)
- **WHEN** a login attempt POSTs `/admin/login` and an audit row is written
- **THEN** the row's `ip` column SHALL be `1.2.3.4` (NOT the Cloudflare edge IP that would appear as the rightmost `X-Forwarded-For` hop or as the socket peer `remoteAddress`)

#### Scenario: Email-not-found does NOT write to admin_actions_log

- **GIVEN** no `admin_users` row exists with `email = 'phantom@nearyou.id'`
- **WHEN** the client sends `POST /admin/login` with `email=phantom@nearyou.id&password=anything&totp=000000`
- **THEN** no new `admin_actions_log` row SHALL be inserted (the `admin_id NOT NULL` invariant from V16 forbids it; per design.md D14, this attempt is captured at the application logger instead)
- **AND** the response body SHALL still contain the generic error message (no-enumeration contract preserved at the HTTP layer)

#### Scenario: Email-not-found writes a structured INFO log line at the application logger

- **GIVEN** no `admin_users` row exists with `email = 'phantom@nearyou.id'`
- **WHEN** the client sends `POST /admin/login` with `email=phantom@nearyou.id&password=anything&totp=000000`
- **AND** the application's log capture (via Logback `ListAppender` or equivalent) captures emitted log lines
- **THEN** an INFO-level log line SHALL be captured carrying the substring `event=admin_login_attempt_email_not_found`
- **AND** the log line SHALL include the `ip`, `user_agent`, and `email_hash` fields
- **AND** the log line SHALL NOT include the plaintext email (only its SHA-256 hash)
- **AND** the log line SHALL NOT include the submitted password or TOTP code

#### Scenario: Password mismatch failure records the matched admin's UUID

- **WHEN** a login fails because the password does not match
- **THEN** an `admin_actions_log` row SHALL exist with `action_type = 'admin_login_failure'`
- **AND** `admin_id` = the matched admin's UUID (the email did resolve to an admin row; only the password failed)
- **AND** `reason = 'password_mismatch'`

#### Scenario: TOTP mismatch failure records reason and admin

- **WHEN** a login fails because the TOTP code does not match
- **THEN** an `admin_actions_log` row SHALL exist with `action_type = 'admin_login_failure'`, `admin_id` = the matched admin's UUID, `reason = 'totp_mismatch'`

#### Scenario: Inactive admin failure records reason

- **WHEN** a login fails because the matched admin has `is_active = FALSE`
- **THEN** an `admin_actions_log` row SHALL exist with `action_type = 'admin_login_failure'`, `admin_id` = the matched admin's UUID, `reason = 'inactive_admin'`

#### Scenario: TOTP secret missing failure records reason

- **WHEN** a login fails because the matched admin's `totp_secret_encrypted` is NULL
- **THEN** an `admin_actions_log` row SHALL exist with `action_type = 'admin_login_failure'`, `admin_id` = the matched admin's UUID, `reason = 'totp_secret_missing'`

#### Scenario: Audit row never contains submitted password or TOTP

- **WHEN** a login attempt fails with the submitted password `'P@ssw0rd!Secret'` and TOTP `'123456'`
- **THEN** no value in the resulting `admin_actions_log` row SHALL contain the substring `'P@ssw0rd!Secret'`
- **AND** no value SHALL contain the substring `'123456'`
- **AND** no hash of `'P@ssw0rd!Secret'` SHALL appear in any column (verified by checking `reason`, `before_state`, `after_state` JSON values against the test fixtures' known plaintexts AND their SHA-256, MD5, and Argon2id hashes)

#### Scenario: The success row names the second factor

- **WHEN** one admin signs in with a TOTP code and another with a passkey
- **THEN** their `admin_login_success` rows SHALL carry `after_state.method` = `totp` and `passkey` respectively

#### Scenario: A failed passkey step is audited

- **GIVEN** an admin at the passkey page
- **WHEN** a response that does not verify is posted for their challenge
- **THEN** one `admin_login_failure` row SHALL exist with that `admin_id` and `reason = 'passkey_failed'`, containing neither the challenge nor any part of the posted response

#### Scenario: A correct password without a passkey step is visible in the audit log

- **WHEN** a correct password leads to the passkey page and nothing follows
- **THEN** exactly one `admin_login_passkey_pending` row SHALL exist for that admin, with the IP and user agent, and no `admin_login_success` or `admin_login_failure` row

#### Scenario: A sign-in while passkeys are unavailable is audited

- **GIVEN** an admin with a passkey, in an environment where `ADMIN_WEBAUTHN_ORIGIN` is unusable
- **WHEN** the correct password is posted
- **THEN** the response SHALL equal the one for a wrong password, and one `admin_login_failure` row SHALL carry `reason = 'passkey_unavailable'`

### Requirement: __Host-admin_session cookie format meets security invariants

The system SHALL set the session cookie with name `__Host-admin_session` and the following attributes: `Secure`, `HttpOnly`, `SameSite=Strict`, `Path=/`. The cookie SHALL NOT carry a `Domain` attribute (required by the `__Host-` prefix per RFC 6265bis §4.1.3.2). The cookie value SHALL be the base64url-encoding of a 256-bit (32-byte) random token generated via `java.security.SecureRandom`. The plaintext token SHALL never be persisted; only its SHA-256 hash is stored in `admin_sessions.session_token_hash` per the canonical schema in [`docs/05-Implementation.md`](../../../../../docs/05-Implementation.md). The `Max-Age` attribute SHALL be the number of seconds until the session's `expires_at` (so the browser drops the cookie when the absolute cap is hit).

#### Scenario: Cookie sets __Host- prefix and required attributes

- **WHEN** a login succeeds
- **THEN** the `Set-Cookie` header SHALL begin with `__Host-admin_session=`
- **AND** the header SHALL contain the attributes `Secure`, `HttpOnly`, `SameSite=Strict`, `Path=/`
- **AND** the header SHALL NOT contain a `Domain=` attribute (`__Host-` prefix requirement)

#### Scenario: Cookie value is a 43-character base64url string (256 bits of entropy)

- **WHEN** a login succeeds and the `Set-Cookie` header is parsed
- **THEN** the cookie value (after the `=` and before the first `;`) SHALL match the regular expression `^[A-Za-z0-9_-]{43}$` (43 chars = 32 bytes × 8 / 6, with base64url's `-` and `_` substituting for `+` and `/`, and padding stripped)

#### Scenario: SHA-256 of cookie value matches admin_sessions.session_token_hash

- **WHEN** a login succeeds with cookie value `<plaintext-token>`
- **AND** the `admin_sessions` row inserted for that login has `session_token_hash = <stored-hash>`
- **THEN** the SHA-256 of `<plaintext-token>` SHALL equal `<stored-hash>` (constant-time equality via `MessageDigest.isEqual`)

#### Scenario: Max-Age aligns with expires_at

- **WHEN** a login succeeds with `expires_at = T + 8h`
- **THEN** the `Set-Cookie` header SHALL include `Max-Age=` with a value within ±60 seconds of 28800 (8 hours in seconds)

### Requirement: Session middleware validates the cookie on every authenticated request

The system SHALL gate every `/admin/*` route (except `GET /admin/login`, `POST /admin/login`, `POST /admin/login/passkey`, `GET /admin/static/*`, and `GET`/`POST /admin/enroll/{token}` — the single-use enrollment link of `admin-account-management`, authorized by its path token) behind a session validation middleware. The middleware SHALL:

1. Read the `__Host-admin_session` cookie. If absent, redirect (302) to `/admin/login`.
2. Compute SHA-256 of the cookie value.
3. SELECT the `admin_sessions` row where `session_token_hash = <computed-hash>` (parameterized query). If no row, redirect (302) to `/admin/login`.
4. Validate the row: `revoked_at IS NULL` AND `expires_at > NOW()` AND `last_active_at > NOW() - INTERVAL '30 minutes'`. If any condition fails, redirect (302) to `/admin/login` (do not extend the session).
5. Where a passkey is required and the admin has none, admit the session only to the Account security routes and `POST /admin/logout`; on every other route answer 302 to `/admin/security`, with `Cache-Control: no-store` and without populating a principal (`admin-account-security` "A passkey is required outside local and staging environments").
6. UPDATE `last_active_at = NOW()` for the row.
7. Populate `call.principal` with `AdminPrincipal(admin_id, role)` for downstream route handlers.

#### Scenario: Request without session cookie redirects to /admin/login

- **WHEN** a client sends `GET /admin/` with no `Cookie` header (or with no `__Host-admin_session` cookie)
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/login`

#### Scenario: Request with valid session returns the route's content and refreshes last_active_at

- **GIVEN** an active session exists with `last_active_at = T0` where `T0 > NOW() - INTERVAL '30 minutes'`
- **WHEN** the client sends `GET /admin/` carrying the valid `__Host-admin_session` cookie
- **THEN** the response status SHALL be 200 (the route's normal response)
- **AND** after the response is sent, the `admin_sessions.last_active_at` for that session SHALL be ≥ T0 (refreshed to ≈ NOW())

#### Scenario: Request with expired session (expires_at < NOW()) redirects to login

- **GIVEN** a session row exists with `expires_at < NOW()` (absolute cap exceeded)
- **WHEN** the client sends `GET /admin/` carrying that session's cookie
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/login`
- **AND** the `admin_sessions.last_active_at` SHALL NOT be refreshed (the session is dead)

#### Scenario: Request with idle session (last_active_at > 30 minutes ago) redirects to login

- **GIVEN** a session row exists with `last_active_at < NOW() - INTERVAL '30 minutes'` AND `revoked_at IS NULL` AND `expires_at > NOW()`
- **WHEN** the client sends `GET /admin/` carrying that session's cookie
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/login`

#### Scenario: Request with revoked session redirects to login

- **GIVEN** a session row exists with `revoked_at IS NOT NULL`
- **WHEN** the client sends `GET /admin/` carrying that session's cookie
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/login`

#### Scenario: Session middleware uses parameterized query for token-hash lookup

- **WHEN** the session middleware SELECTs from `admin_sessions`
- **THEN** the query SHALL be a JDBC `PreparedStatement` with `session_token_hash` bound as a parameter (NOT string-interpolated)

#### Scenario: Session middleware fails CLOSED on DB exception

- **GIVEN** the `admin_sessions` SELECT query throws (connection pool exhausted, Postgres restart, JDBC timeout, etc.)
- **WHEN** the client sends `GET /admin/` with a session cookie
- **THEN** the response status SHALL be 302 (or 500 — both signal closed; what SHALL NOT happen is status 200)
- **AND** the `Location` header (if status 302) SHALL be `/admin/login`
- **AND** the principal SHALL NOT be populated (downstream route handlers do not receive a valid session)
- **AND** the failure SHALL be logged at WARN level at the application logger so operators see the DB outage signal (per `design.md` Decision 16)

#### Scenario: Session middleware does not extend an idle-timed-out session via last_active_at refresh

- **GIVEN** a session row with `last_active_at` AT EXACTLY `NOW() - INTERVAL '30 minutes 1 second'` (just past the sliding idle threshold)
- **WHEN** the client sends `GET /admin/` carrying that session's cookie
- **THEN** the session middleware SHALL classify the session as idle-timed-out
- **AND** the response SHALL be 302 to `/admin/login`
- **AND** the `last_active_at` column SHALL NOT be refreshed to `NOW()` (a dead session must not be revived by the same request that's being rejected)

#### Scenario: Forged cookie that hashes to no admin_sessions row redirects to login

- **GIVEN** the client sends a well-formed cookie value (43-character base64url string matching the cookie format regex) that has NEVER been issued — i.e., its SHA-256 hash does not match any row in `admin_sessions`
- **WHEN** the request reaches the session middleware
- **THEN** the response SHALL be 302 to `/admin/login`
- **AND** no `admin_sessions.last_active_at` row SHALL be updated
- **AND** the response SHALL clear the cookie (the browser MAY have cached an attacker-supplied value; clearing it terminates the loop)

### Requirement: CSRF middleware validates X-CSRF-Token on state-changing requests

The system SHALL gate every state-changing request (HTTP method ∈ `{POST, PUT, PATCH, DELETE}`) under `/admin/*` (EXCEPT `POST /admin/login`, `POST /admin/login/passkey` and `POST /admin/enroll/{token}`, which are pre-session and exempt; the passkey step is authorized by its single-use challenge and the authenticator's signature over it, the enrollment POST by its single-use path token per `admin-account-management`) with a CSRF validation middleware. The middleware SHALL accept the CSRF token from EITHER the `X-CSRF-Token` request header OR the `_csrf` form field. The header SHALL take precedence if both are present. The middleware SHALL compute SHA-256 of the submitted token and compare (constant-time via `MessageDigest.isEqual`) against the current session's `admin_sessions.csrf_token_hash`. Mismatch SHALL return HTTP 403 and write an audit row with `action_type = 'admin_csrf_violation'` (per the audit-log requirement below).

#### Scenario: State-changing request without CSRF token returns 403

- **GIVEN** an authenticated session
- **WHEN** the client sends `POST /admin/logout` with no `X-CSRF-Token` header and no `_csrf` form field
- **THEN** the response status SHALL be 403

#### Scenario: State-changing request with wrong CSRF token returns 403

- **GIVEN** an authenticated session
- **WHEN** the client sends `POST /admin/logout` with `X-CSRF-Token: <wrong-value>` header
- **THEN** the response status SHALL be 403

#### Scenario: State-changing request with correct CSRF token succeeds

- **GIVEN** an authenticated session with stored `csrf_token_hash = SHA-256(<plaintext-csrf>)`
- **WHEN** the client sends `POST /admin/logout` with `X-CSRF-Token: <plaintext-csrf>` header
- **THEN** the CSRF middleware SHALL pass the request through to the route handler (status 200, 302, or whatever the route returns)

#### Scenario: CSRF token accepted from _csrf form field if header absent

- **GIVEN** an authenticated session with stored `csrf_token_hash = SHA-256(<plaintext-csrf>)`
- **WHEN** the client sends `POST /admin/some-state-change` with form field `_csrf=<plaintext-csrf>` and no `X-CSRF-Token` header
- **THEN** the CSRF middleware SHALL pass the request through to the route handler

#### Scenario: Header takes precedence over form field

- **GIVEN** an authenticated session with stored `csrf_token_hash = SHA-256(<plaintext-csrf>)`
- **WHEN** the client sends a state-changing request with `X-CSRF-Token: <plaintext-csrf>` header AND `_csrf=<different-value>` form field
- **THEN** the request SHALL be accepted (header `<plaintext-csrf>` matches; form field value is ignored)

#### Scenario: Login POST is exempt from CSRF middleware

- **WHEN** the client sends `POST /admin/login` with no `X-CSRF-Token` header
- **THEN** the CSRF middleware SHALL NOT reject the request
- **AND** the login route handler SHALL receive the request (and produce its normal success or failure response per the Login requirement above)

#### Scenario: Enrollment POST is exempt from CSRF middleware

- **GIVEN** a pending account with a valid enrollment token
- **WHEN** the client sends a valid completion `POST /admin/enroll/<token>` with no `X-CSRF-Token` header and no `_csrf` field
- **THEN** the CSRF middleware SHALL NOT reject the request and no `admin_csrf_violation` row SHALL be written
- **AND** the enrollment handler SHALL complete the enrollment (303 to `/admin/login?enrolled=1`)

#### Scenario: GET requests are not gated by CSRF middleware

- **GIVEN** an authenticated session
- **WHEN** the client sends `GET /admin/` (idempotent method) with no `X-CSRF-Token` header
- **THEN** the request SHALL pass through to the route handler (status 200)

#### Scenario: CSRF token does NOT rotate per request — same token accepted across multiple in-flight state-changing requests

- **GIVEN** an authenticated session with stored `csrf_token_hash = SHA-256(<plaintext-csrf>)`
- **WHEN** the client sends TWO sequential state-changing requests `POST /admin/<any-test-route>` AND `POST /admin/<any-other-test-route>` with `X-CSRF-Token: <plaintext-csrf>` on BOTH
- **THEN** both requests SHALL pass the CSRF middleware (per the per-login-rotation contract in `design.md` D6 — the same token is reusable until the next successful login regenerates it)
- **AND** the `admin_sessions.csrf_token_hash` SHALL NOT have changed between the two requests (verified by SELECT after request 1 and after request 2)
- **AND** no `admin_csrf_violation` audit row SHALL be written

#### Scenario: CSRF token regenerates only on successful login (not on per-request use)

- **GIVEN** an authenticated session with `csrf_token_hash = SHA-256(<token-A>)`
- **WHEN** the client performs a successful state-changing request with `X-CSRF-Token: <token-A>` (e.g., a synthetic test route that doesn't terminate the session)
- **THEN** the `admin_sessions.csrf_token_hash` SHALL remain `SHA-256(<token-A>)` (no rotation on use)
- **AND** the next subsequent state-changing request with `X-CSRF-Token: <token-A>` SHALL also succeed

#### Scenario: The passkey step is exempt from CSRF middleware

- **GIVEN** an unconsumed sign-in challenge
- **WHEN** the client sends a valid `POST /admin/login/passkey` with no `X-CSRF-Token` header and no `_csrf` field
- **THEN** the request SHALL NOT be rejected by the CSRF middleware and no `admin_csrf_violation` row SHALL be written

### Requirement: CSRF mismatch writes admin_csrf_violation audit row

The system SHALL insert a row into `admin_actions_log` whenever the CSRF middleware rejects a request. The row SHALL have `action_type = 'admin_csrf_violation'`, `admin_id` = the session's admin UUID (if a session was found), `target_type = 'csrf'`, `reason` describing the mismatch shape (one of `'missing_token'`, `'header_mismatch'`, `'form_field_mismatch'`), `ip`, `user_agent`. The audit row SHALL NOT contain the submitted CSRF token value (raw or hashed).

#### Scenario: Missing-token rejection writes audit row

- **GIVEN** an authenticated session
- **WHEN** the client sends a state-changing request with neither header nor form field
- **AND** the CSRF middleware returns 403
- **THEN** an `admin_actions_log` row SHALL exist with `action_type = 'admin_csrf_violation'`, `admin_id` = the session admin's UUID, `target_type = 'csrf'`, `reason = 'missing_token'`

#### Scenario: Header-mismatch rejection writes audit row

- **GIVEN** an authenticated session
- **WHEN** the client sends a state-changing request with `X-CSRF-Token: <wrong>` (and no form field)
- **AND** the CSRF middleware returns 403
- **THEN** an `admin_actions_log` row SHALL exist with `reason = 'header_mismatch'`

#### Scenario: Audit row never contains the submitted CSRF token

- **WHEN** a CSRF violation is logged with the submitted token `'wrong-csrf-token-value-here'`
- **THEN** no column in the resulting `admin_actions_log` row SHALL contain the substring `'wrong-csrf-token-value-here'`

### Requirement: Logout POST revokes session, clears cookie, and writes audit row

The system SHALL accept `POST /admin/logout` as a CSRF-required authenticated route. The handler SHALL UPDATE the current session's row to set `revoked_at = NOW()` and SHALL set a response cookie that clears `__Host-admin_session` (empty value, `Max-Age=0`, same other attributes as the original cookie so the browser drops it). The handler SHALL write an `admin_actions_log` row with `action_type = 'admin_logout'`, `admin_id` = the session admin's UUID, `ip`, `user_agent`. The handler SHALL respond with status 302 and `Location: /admin/login`.

#### Scenario: Logout sets revoked_at, clears cookie, redirects

- **GIVEN** an authenticated session with `revoked_at IS NULL`
- **WHEN** the client sends `POST /admin/logout` with the valid session cookie + valid `X-CSRF-Token`
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/login`
- **AND** the response SHALL include a `Set-Cookie` header with `__Host-admin_session=` (empty value) and `Max-Age=0`
- **AND** the `admin_sessions` row for that session SHALL have `revoked_at` ≈ NOW() (±10s tolerance)

#### Scenario: Logout writes admin_logout audit row

- **WHEN** a logout succeeds
- **THEN** an `admin_actions_log` row SHALL exist with `action_type = 'admin_logout'`, `admin_id` = the session admin's UUID

#### Scenario: Logout is idempotent against already-revoked sessions

- **GIVEN** a session that was already revoked (e.g., by a prior logout in another tab) `revoked_at IS NOT NULL`
- **WHEN** the client sends `POST /admin/logout` with the now-revoked session cookie + a previously-valid CSRF token
- **THEN** the session middleware SHALL first reject the request (302 to `/admin/login`) because `revoked_at IS NOT NULL` makes the session invalid (per the session middleware requirement)
- **AND** the logout route handler SHALL NOT be reached, so no new `admin_actions_log` row SHALL be written
- **AND** the response SHALL clear the cookie regardless (the redirect response from the session middleware does NOT need to set the clear-cookie header — the browser already considers the session invalid because the server keeps rejecting it)

### Requirement: TOTP secret decryption uses AES-256-GCM with key from GCP Secret Manager and admin-UUID AAD binding

The system SHALL decrypt `admin_users.totp_secret_encrypted` at login-verify time via `javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")`. The AES-256 key SHALL be sourced via `secrets.resolve("admin-totp-secret-aes-key")` (the bare slot name; env var `ADMIN_TOTP_SECRET_AES_KEY`, which the deploy binds to the `KTOR_ENV`-namespaced secret slot — `staging-admin-totp-secret-aes-key` in staging, `admin-totp-secret-aes-key` in production); `secretKey(env, "admin-totp-secret-aes-key")` names that slot only in the missing-secret error and is never passed to `resolve()`. The ciphertext format SHALL be `BYTEA = nonce (12 bytes) || ciphertext || auth_tag (16 bytes)` per `design.md` Decision 1. The GCM authentication tag SHALL be verified — if verification fails (tampered ciphertext, wrong key, or AAD mismatch), the decryption SHALL throw and the login attempt SHALL be treated as `totp_secret_missing` (the bootstrap procedure produces valid ciphertext; a tamper signals storage corruption or row-swap, not a normal login flow).

The admin's UUID (`admin_users.id`, as 16 raw bytes from the UUID's most-significant + least-significant longs) SHALL be bound as Additional Authenticated Data (AAD) via `Cipher.updateAAD(adminUuidBytes)` before the `doFinal()` call on BOTH the encrypt and decrypt paths (per `design.md` Decision 1). This prevents a DB-write attacker from swapping admin A's encrypted TOTP secret into admin B's `totp_secret_encrypted` column — the AAD mismatch produces an `AEADBadTagException` on decrypt.

#### Scenario: AES-GCM round-trip on a known-secret fixture succeeds

- **GIVEN** a test fixture with `secret = SecureRandom.nextBytes(20)`, `key = SecureRandom.nextBytes(32)`, and ciphertext produced by the inverse encrypt helper
- **WHEN** `AesGcmCipher.decrypt(ciphertext, key)` is called
- **THEN** the result SHALL equal the original `secret`

#### Scenario: AES-GCM decryption fails on tampered ciphertext

- **GIVEN** a valid ciphertext produced by the encrypt helper
- **WHEN** any byte in the auth_tag region is flipped
- **AND** `AesGcmCipher.decrypt(tamperedCiphertext, key)` is called
- **THEN** the method SHALL throw a Java cryptography exception (`AEADBadTagException` or equivalent)

#### Scenario: Key is sourced via secretKey helper, not a hardcoded constant

- **WHEN** the source code is grep'd for the literal AES key value
- **THEN** no match SHALL exist outside test fixtures (the key value is sourced exclusively via `secrets.resolve("admin-totp-secret-aes-key")` at runtime)

#### Scenario: secret slot name matches the env-namespaced helper convention

- **WHEN** `KTOR_ENV = 'staging'`, the `secretKey(env, "admin-totp-secret-aes-key")` call SHALL name the GCP Secret Manager slot `staging-admin-totp-secret-aes-key`
- **AND** when `KTOR_ENV = 'production'`, it SHALL name `admin-totp-secret-aes-key` (unprefixed, per the project's secret-namespacing convention)

#### Scenario: AAD-bound encrypt-decrypt round-trip succeeds when the admin UUID matches

- **GIVEN** a test fixture with `secret = SecureRandom.nextBytes(20)`, `key = SecureRandom.nextBytes(32)`, `adminUuid = UUID.randomUUID()`, and ciphertext produced by `AesGcmCipher.encrypt(secret, key, adminUuidAsBytes(adminUuid))`
- **WHEN** `AesGcmCipher.decrypt(ciphertext, key, adminUuidAsBytes(adminUuid))` is called with the SAME admin UUID
- **THEN** the result SHALL equal the original `secret`

#### Scenario: AAD-bound decrypt FAILS when the admin UUID is swapped

- **GIVEN** a ciphertext encrypted with `adminUuid = A` AAD
- **WHEN** `AesGcmCipher.decrypt(ciphertext, key, adminUuidAsBytes(B))` is called with a different admin UUID (`B != A`)
- **THEN** the method SHALL throw `AEADBadTagException` (or equivalent JCA exception)

#### Scenario: AES-GCM decryption fails on wrong-length key

- **GIVEN** a valid ciphertext encrypted with a 256-bit (32-byte) key + correct AAD
- **WHEN** `AesGcmCipher.decrypt(ciphertext, key=SecureRandom.nextBytes(16), aad=...)` is called with a 128-bit (16-byte) key
- **THEN** the method SHALL throw `InvalidKeyException` (or equivalent JCA exception indicating the key length is unsupported)
- **AND** a misconfigured GCP Secret Manager slot SHALL fail loudly at login-verify time, not silently produce a wrong-decrypt result

### Requirement: Authenticated layout includes CSRF meta tag and HTMX configRequest hook

The system SHALL render `<meta name="csrf-token" content="${csrfToken}">` in the `<head>` of every authenticated admin page, where `csrfToken` is the plaintext CSRF token associated with the current session.

The `htmx:configRequest` hook SHALL live in the vendored panel script `/admin/static/admin.js` (loaded by the base layout on every admin page), not in an inline `<script>` block. The hook copies the meta tag's content into the `X-CSRF-Token` request header on every HTMX request. It SHALL register its listener only when the `csrf-token` meta tag is present in the document, and SHALL read the meta tag's content at request time so a per-login rotation propagates without a page reload.

Unauthenticated pages (including `/admin/login`) SHALL NOT render the meta tag. Consequently they register no `htmx:configRequest` listener.

#### Scenario: Authenticated page renders the CSRF meta tag

- **GIVEN** an authenticated session
- **WHEN** the client sends `GET /admin/`
- **THEN** the response body SHALL contain `<meta name="csrf-token" content="...">` in the `<head>` (attribute order tolerant)
- **AND** the `content` attribute value SHALL match the plaintext CSRF token associated with the session (verifiable by SHA-256-ing the value and checking equality against the session's `csrf_token_hash`)

#### Scenario: Authenticated page loads the vendored HTMX configRequest hook

- **GIVEN** an authenticated session
- **WHEN** the client sends `GET /admin/`
- **THEN** the response body SHALL contain a `<script src="/admin/static/admin.js" ...>` tag and SHALL NOT contain an inline `<script>` block
- **AND** the served `/admin/static/admin.js` SHALL register an `htmx:configRequest` event listener that sets the header from the meta tag's content (literal substring `evt.detail.headers['X-CSRF-Token']` OR `evt.detail.headers["X-CSRF-Token"]` MUST appear in the script)
- **AND** that registration SHALL be guarded by the presence of `meta[name="csrf-token"]`

#### Scenario: Unauthenticated login page does NOT render the CSRF meta tag or JS hook

- **WHEN** an unauthenticated client sends `GET /admin/login`
- **THEN** the response body SHALL NOT contain `<meta name="csrf-token"` (substring)
- **AND** the response body SHALL NOT contain the substring `htmx:configRequest` (the hook's registration lives in `admin.js` behind the meta-tag guard, so no listener is registered on this page)

### Requirement: All admin auth comparisons are constant-time

The system SHALL use constant-time comparison primitives for every secret-derived comparison in the admin auth path. Session-token and CSRF-token hash comparisons SHALL use `java.security.MessageDigest.isEqual(byte[] a, byte[] b)`. Password verification SHALL use Password4j's `Password.check(...)` API (library-internal constant-time). TOTP verification SHALL use samstevens java-totp's `CodeVerifier.isValidCode(...)` API (library-internal constant-time). The admin auth code SHALL NOT use raw `==` / `.equals(...)` / `String.equals(...)` / `Arrays.equals(byte[] a, byte[] b)` for any comparison whose operands derive from a secret (password, TOTP code, session token, CSRF token, or any hash thereof).

#### Scenario: Source code does not use Arrays.equals on secret-derived bytes

- **WHEN** the test suite scans the admin auth source files (`backend/ktor/src/main/kotlin/id/nearyou/app/admin/auth/**/*.kt`) for the import `java.util.Arrays.equals` or unqualified `Arrays.equals(`
- **THEN** no match SHALL exist (the helper either uses `MessageDigest.isEqual` for hash compares, or library APIs)

#### Scenario: Source code does not use String.equals on token values

- **WHEN** the test suite scans the admin auth source for `String.equals(` invocations on values typed as `SessionToken`, `CsrfToken`, or `byte[]`
- **THEN** no match SHALL exist (the type system + naming convention catches this; the scan is a backstop)

#### Scenario: MessageDigest.isEqual is the canonical hash compare

- **WHEN** the test suite scans the admin auth source for byte-array equality compares
- **THEN** the canonical pattern SHALL be `MessageDigest.isEqual(a, b)` (verified by grepping for the literal `MessageDigest.isEqual` substring)

#### Scenario: Source scan catches Kotlin operator-form equality on secret-named locals

- **WHEN** the test suite scans the admin auth source for `==` operator usage on locals/parameters whose name matches `*token*` / `*hash*` / `*csrf*` (case-insensitive)
- **THEN** no match SHALL exist (Kotlin's `==` desugars to `.equals(...)` which is NOT constant-time; named-token variables SHALL only be compared via `MessageDigest.isEqual` or via library APIs)

### Requirement: Argon2id verification uses tuned parameters with documented benchmark

The system SHALL configure Password4j's `Argon2Function` with memory, iterations, and parallelism parameters tuned per `design.md` Decision 2. The parameters SHALL meet the OWASP minimums (memory ≥ 15 MiB, iterations ≥ 2, parallelism = 1) and SHALL be tuned so that a single `Password.check(...)` invocation on the local dev machine completes in approximately 400-800 milliseconds (the benchmark range; documented via a `@benchmark` comment in `PasswordHasher.kt` recording the measured mean and date).

#### Scenario: Configured parameters meet OWASP minimums

- **WHEN** the test suite inspects the `PasswordHasher` Kotlin constants
- **THEN** `memoryInKib ≥ 15 * 1024` (15 MiB)
- **AND** `iterations ≥ 2`
- **AND** `parallelism = 1`

#### Scenario: Benchmark test asserts verify time within range

- **WHEN** the benchmark Kotest spec runs `Password.check(plaintext, hash)` 10 times with the configured parameters
- **THEN** the mean wall time SHALL be ≥ 300ms (lower bound — some headroom from the 400ms target to tolerate CI variability)
- **AND** the mean wall time SHALL be ≤ 2000ms (upper bound — catches accidental over-tuning; the target is 400-800ms but CI machines vary)

### Requirement: TOTP verification uses RFC 6238 with SHA-1 / 30s / 6 digits / ±1 step skew

The system SHALL configure samstevens java-totp's `CodeVerifier` with `HashingAlgorithm.SHA1`, `timePeriod = 30` seconds, `digits = 6`, and `allowedTimePeriodDiscrepancy = 1` (so codes from the previous, current, or next step are accepted — 90-second total window per RFC 6238 §5.2 + Google Authenticator default compatibility).

#### Scenario: Configured TOTP parameters match docs

- **WHEN** the test suite inspects the `TotpVerifier` Kotlin constants
- **THEN** the algorithm SHALL be SHA-1
- **AND** the step period SHALL be 30 seconds
- **AND** the digit count SHALL be 6
- **AND** the skew tolerance SHALL be ±1 step

#### Scenario: Code generated for the current step verifies

- **GIVEN** a TOTP secret, a known timestamp `T`, and the canonical RFC 6238 generator function
- **WHEN** the verifier checks the generated code against the secret at time `T`
- **THEN** the verification SHALL return TRUE

#### Scenario: Code from one step ago verifies (skew tolerance)

- **GIVEN** the same fixture as above
- **WHEN** the verifier checks the code generated at `T - 30s` against the secret at time `T`
- **THEN** the verification SHALL return TRUE

#### Scenario: Code from two steps ago fails (skew exceeded)

- **GIVEN** the same fixture
- **WHEN** the verifier checks the code generated at `T - 60s` against the secret at time `T`
- **THEN** the verification SHALL return FALSE

#### Scenario: Code from one step ahead verifies (forward skew)

- **GIVEN** the same fixture
- **WHEN** the verifier checks the code generated at `T + 30s` against the secret at time `T`
- **THEN** the verification SHALL return TRUE

### Requirement: Login input handling tolerates Unicode and rejects malformed shapes safely

The login form fields SHALL handle Unicode email + Unicode password inputs (UTF-8 round-trip through the Argon2id verify path). For an account without a passkey, the `totp` field SHALL be validated for shape — exactly 6 digits, no leading/trailing whitespace silently accepted (whitespace SHALL be rejected via the no-enumeration generic error message); for an account with a passkey its content is ignored. Oversized inputs (>10 MiB per field) SHALL be rejected at the Ktor request-parse layer (Ktor's default `ApplicationCallPipeline.Setup` size limit) without reaching the auth handler. The `errorMessage` rendering context for `login.peb` SHALL pass through Pebble's HTML escape on render — even though the current message is a fixed string, the template SHALL escape it so a future change that interpolates user input cannot inject HTML.

#### Scenario: Unicode email + Unicode password round-trip through Argon2id verify

- **GIVEN** an `admin_users` row exists with `email = 'oka.テスト@nearyou.id'` (Unicode email) and a known Argon2id `password_hash` for the Unicode password `'p@ssword.テスト'`
- **WHEN** the client sends `POST /admin/login` with `email=oka.テスト@nearyou.id&password=p@ssword.テスト&totp=<current-code>`
- **THEN** the response SHALL succeed per the verification requirement (login succeeds)
- **AND** the audit row SHALL record the matched admin's UUID + the Unicode email is NOT recorded plaintext anywhere

#### Scenario: TOTP code with leading whitespace is rejected

- **WHEN** the client sends `POST /admin/login` with valid email + password + `totp=' 123456'` (leading space) or `'123456 '` (trailing space)
- **THEN** the response SHALL be the generic no-enumeration error (matching the wrong-TOTP shape)
- **AND** the audit row SHALL be `admin_login_failure` with `reason = 'totp_mismatch'` (NOT silently stripped to `'123456'`)

#### Scenario: Pebble template escapes the errorMessage variable

- **WHEN** the login template is rendered with `errorMessage = '<script>alert(1)</script>'` (an XSS payload — only happens if a future change interpolates user input)
- **THEN** the rendered HTML SHALL contain the entity-escaped form `&lt;script&gt;alert(1)&lt;/script&gt;`
- **AND** the rendered HTML SHALL NOT contain the raw `<script>` substring

#### Scenario: Oversized email field is rejected without reaching auth handler

- **WHEN** the client sends `POST /admin/login` with `email=<10MB string>` and otherwise-valid fields
- **THEN** the request SHALL be rejected at the request-parse layer (status 413 Payload Too Large OR 400 Bad Request — exact code depends on Ktor's parse-error handling)
- **AND** no `admin_users` SELECT SHALL be executed
- **AND** no `admin_actions_log` row SHALL be written

### Requirement: Login POST is throttled per client IP and per submitted email

The system SHALL throttle `POST /admin/login` through the shared `RateLimiter.tryAcquireByKey` sliding-window primitive (the `rate-limit-infrastructure` capability). The throttle runs after the form is parsed and the oversized-field 400 guard has run, and BEFORE any `admin_users` lookup, Argon2id verify, TOTP verify, session insert or audit-row write. It applies three tiers, in this order:

1. **Per client IP**: at most 10 attempts per rolling 15 minutes, keyed `{scope:rate_admin_login}:{ip:<hashed-ip>}`, where `<hashed-ip>` is `rateLimitIpHash(call.clientIp)`: the `IpHasher` hash of the client IP, with an IPv6 address bucketed by its /64 (`rate-limit-infrastructure`), never the raw IP.
2. **Per submitted email (burst)**: at most 5 attempts per rolling 15 minutes, keyed `{scope:rate_admin_login}:{email:<email-hash>}`, where `<email-hash>` is the SHA-256 base64url hash of the exact submitted `email` field (the same `email_hash` the email-not-found log line carries; no case folding, since the admin lookup is an exact match).
3. **Per submitted email (sustained lockout)**: at most 20 attempts per rolling 24 hours, keyed `{scope:rate_admin_login_lockout}:{email:<email-hash>}`.

The first tier that is exhausted SHALL answer, and later tiers SHALL NOT be consulted for that attempt. So a throttled attempt has used one slot in each earlier tier and none in any later tier. Only failed attempts SHALL count: when the credential checks succeed and a session is created, the attempt SHALL hand back the slot it took in each of the three tiers. That way password + TOTP sign-ins by the operator and the staging smoke scripts never consume throttle budget. An account with a passkey is the one exception: its password step SHALL keep its three slots when it shows the passkey page, and the passkey step hands back only the two per-email ones, when it creates the session (below). A completed passkey sign-in therefore leaves one entry in the IP tier. None of the keys is a daily-quota key (no `_day` scope suffix): they are rolling windows, not WIB-staggered calendar-day resets.

`POST /admin/login/passkey` SHALL take one slot in tier 1 (per client IP) before any database access, and a throttled passkey step SHALL get the same 429 answer and WARN line (`axis=ip`, with the fields it has; it carries no email). When it creates a session it SHALL hand back that slot and the two per-email slots of the password step; when it fails, all of them stay counted. The password step's IP slot SHALL stay counted until its window passes: the client IP can change between the steps, and returning a slot from the new address would erase someone else's failed attempt.

Independently of the rate tiers, at most 2 login credential checks SHALL run at once per application instance. A credential check is everything from the throttle tiers through the Argon2id and TOTP verifies. The per-IP tier alone cannot bound concurrent Argon2id work. An attacker who holds many real addresses (an IPv6 range wider than a /64, a proxy pool) gets a fresh IP bucket per /64 or per IPv4 address. While the `cloudflare-origin-secret` slot is unset, `call.clientIp` also still trusts a client-supplied `CF-Connecting-IP` (the fail-soft mode of the `client-ip-extraction` capability). So this gate is what keeps a many-address spray from exhausting instance memory (19 MiB per verify against a ~128 MiB heap) or CPU. A POST that cannot obtain a permit within 2 seconds SHALL be shed: it is answered as a throttled attempt with `axis=concurrency` and `Retry-After: 60`, before any limiter call, `admin_users` lookup or hash work. A permit SHALL be returned on every outcome (success, credential failure, throttle, error), so the gate never leaks capacity.

A throttled (or shed) attempt SHALL:
- respond `429 Too Many Requests` with a `Retry-After` header carrying the exhausted tier's retry-after in whole seconds;
- re-render the login page with the throttle message `Too many login attempts. Try again in N min.` (N = Retry-After seconds divided by 60, rounded up) in the login page's single error-banner slot;
- emit one structured WARN line at the application logger carrying `event=admin_login_throttled`, `axis` ∈ {`ip`, `email`, `email_lockout`, `concurrency`}, `email_hash`, `ip`, `user_agent` and `retry_after_s`. The client-controlled `ip` and `user_agent` values SHALL be emitted quoted, with `"`, `\`, CR and LF escaped, so a crafted header cannot forge additional fields. The line SHALL NOT carry the plaintext email, the submitted password or the submitted TOTP code;
- write NO `admin_actions_log` row: no admin actor has been identified, and V16's `admin_id NOT NULL` forbids an unowned row, consistent with design D14's email-not-found path;
- create no session and set no cookie, even when the submitted credentials are correct.

Because every tier is evaluated before the account lookup, the throttled response (status, headers and body) SHALL be identical whether or not the submitted email belongs to an admin. Throttling is not a credential failure mode, and the 200 no-enumeration contract for credential failures is unchanged.

The throttle SHALL fail open, consistent with `rate-limit-infrastructure`. When the limiter admits because Redis is unreachable (the `RedisRateLimiter` fail-soft path) or because the environment binds `NoOpRateLimiter`, the login proceeds through the normal credential checks. The admin module SHALL receive its limiter as a required wiring parameter (no default), and production wiring SHALL pass the shared env-aware rate limiter.

#### Scenario: Eleventh attempt from one IP within 15 minutes is throttled

- **GIVEN** 10 login attempts from client IP `203.0.113.7` within the last 15 minutes, each with a different email
- **WHEN** an 11th attempt arrives from `203.0.113.7` with a fresh email
- **THEN** the response status SHALL be 429
- **AND** the response SHALL carry a `Retry-After` header whose value is a positive integer number of seconds no greater than 900
- **AND** the response body SHALL contain the throttle message and the login form

#### Scenario: Sixth attempt for one email within 15 minutes is throttled across IPs

- **GIVEN** 5 login attempts for `email=target@nearyou.id` within the last 15 minutes, each from a different client IP
- **WHEN** a 6th attempt for `target@nearyou.id` arrives from yet another client IP
- **THEN** the response status SHALL be 429 with a `Retry-After` header no greater than 900 seconds

#### Scenario: Sustained attempts on one email trip the 24-hour lockout tier

- **GIVEN** 20 failed attempts for one email over the last 24 hours, spaced so that no 15-minute window holds more than 5
- **WHEN** a 21st attempt for that email arrives in a fresh 15-minute window
- **THEN** the response status SHALL be 429
- **AND** the `Retry-After` value SHALL exceed 900 seconds (the lockout tier answered, not the burst tier)
- **AND** the emitted log line SHALL carry `axis=email_lockout`

#### Scenario: A throttled attempt with correct credentials does not log in

- **GIVEN** an active admin whose email has exhausted its burst tier
- **WHEN** the client POSTs that admin's correct email, password and current TOTP code
- **THEN** the response status SHALL be 429
- **AND** no `Set-Cookie: __Host-admin_session` header SHALL be present
- **AND** no `admin_sessions` row and no `admin_actions_log` row SHALL be inserted for the attempt

#### Scenario: Throttled response is identical for an existing and a phantom email

- **GIVEN** an existing admin email and a phantom email (no `admin_users` row), each with an exhausted burst tier
- **WHEN** one more attempt is POSTed for each
- **THEN** both responses SHALL have status 429
- **AND** both bodies SHALL be byte-identical when the `Retry-After`-derived minute count is equal
- **AND** neither response SHALL carry a header or body marker that distinguishes the two

#### Scenario: Throttled attempt emits the structured WARN line and no audit row

- **GIVEN** the application's log capture (Logback `ListAppender` or equivalent)
- **WHEN** an attempt is throttled on the email burst tier with password `P@ssw0rd!Secret` and TOTP `123456`
- **THEN** a WARN-level line SHALL be captured containing `event=admin_login_throttled`, `axis=email`, `email_hash=`, `ip=`, `user_agent=` and `retry_after_s=`
- **AND** the line SHALL NOT contain the plaintext submitted email, `P@ssw0rd!Secret` or `123456`
- **AND** no `admin_actions_log` row SHALL be inserted for the attempt

#### Scenario: Client-controlled log fields cannot forge extra fields

- **GIVEN** an attempt throttled on the IP tier whose `User-Agent` header carries `throttle-probe axis=email "x`
- **WHEN** the throttle WARN line is emitted
- **THEN** the line SHALL carry `user_agent="throttle-probe axis=email \"x"` (quoted, inner quote escaped) and a quoted `ip`
- **AND** the line SHALL contain exactly one unquoted `axis=` field: the tier that actually answered

#### Scenario: A non-IP CF-Connecting-IP never keys the IP tier

- **GIVEN** the IP-tier bucket for the raw string `203.0.113.7 axis=email "x` is full
- **WHEN** an attempt for an unknown email carries that string as `CF-Connecting-IP`
- **THEN** the attempt SHALL NOT be throttled: `call.clientIp` never resolves to a value that is not an IP literal from a header rung (`client-ip-extraction`)

#### Scenario: A successful login hands its slots back

- **GIVEN** an active admin
- **WHEN** the admin logs in successfully 6 times within 15 minutes from one client IP
- **THEN** none of the 6 attempts SHALL be throttled
- **AND** afterwards the IP, email-burst and email-lockout buckets for that IP and email SHALL each be empty

#### Scenario: A credential check beyond the concurrency gate is shed before any other work

- **GIVEN** every credential-check permit is held by in-flight checks for longer than the 2-second wait
- **WHEN** another login POST arrives
- **THEN** the response SHALL be 429 with `Retry-After: 60` and the throttle message
- **AND** the limiter SHALL NOT have been called for this attempt, and the emitted WARN line SHALL carry `axis=concurrency`

#### Scenario: The concurrency gate never leaks a permit

- **WHEN** a sequence of login POSTs ends in a success, a wrong password, an unknown email, an oversized field (400) and a throttle (429)
- **THEN** afterwards every credential-check permit SHALL be available again

#### Scenario: Throttle keys use the hash-tag shape and never the raw IP

- **WHEN** an attempt from client IP `203.0.113.7` with email `target@nearyou.id` passes through all three tiers
- **THEN** the limiter SHALL be called with exactly the keys `{scope:rate_admin_login}:{ip:<IpHasher.hash("203.0.113.7")>}`, `{scope:rate_admin_login}:{email:<sha256-base64url("target@nearyou.id")>}` and `{scope:rate_admin_login_lockout}:{email:<same hash>}`, in that order
- **AND** no key SHALL contain the substring `203.0.113.7` or `target@nearyou.id`

#### Scenario: An IP-throttled attempt consumes no email slot

- **GIVEN** client IP `203.0.113.7` has exhausted its IP tier
- **WHEN** it POSTs an attempt for `target@nearyou.id`
- **THEN** the response status SHALL be 429 and the email tiers SHALL NOT be consulted
- **AND** a subsequent attempt for `target@nearyou.id` from a different, unthrottled IP SHALL still be admitted to the credential checks (its burst tier is untouched)

#### Scenario: Throttle fails open when the limiter admits

- **GIVEN** the admin module is wired with a limiter that always admits (the `NoOpRateLimiter` binding, the same outcome `RedisRateLimiter` returns when Redis is unreachable)
- **WHEN** 12 attempts arrive from one client IP for one email within a minute
- **THEN** no response SHALL have status 429
- **AND** every attempt SHALL receive the normal credential-check outcome (the generic 200 error page for wrong credentials)

#### Scenario: Oversized fields are rejected before the throttle

- **WHEN** a login POST carries an `email` field longer than the oversized-input limit
- **THEN** the response SHALL be the existing 400, and no throttle slot SHALL be consumed

#### Scenario: A completed passkey sign-in costs one IP slot

- **GIVEN** an admin with a passkey
- **WHEN** they sign in with password and passkey from one client IP
- **THEN** afterwards the email-burst and email-lockout buckets SHALL be empty and the IP bucket SHALL hold one entry

#### Scenario: An abandoned passkey step stays counted

- **GIVEN** an admin with a passkey
- **WHEN** the correct password is posted 5 times within 15 minutes and no passkey step follows
- **THEN** the 6th password POST for that email SHALL be answered 429

#### Scenario: A failed passkey step keeps every slot

- **GIVEN** an admin at the passkey page
- **WHEN** a response that does not verify is posted
- **THEN** the IP bucket SHALL hold two entries, and the email-burst and email-lockout buckets one each

#### Scenario: An address change between the steps erases nobody's entry

- **GIVEN** the password step posted from IP A, and IP B holding one failed attempt by someone else
- **WHEN** the passkey step completes from IP B
- **THEN** IP A SHALL hold one entry and IP B SHALL still hold its one failed attempt

#### Scenario: The passkey step is throttled per IP before the database

- **GIVEN** a client IP that has exhausted tier 1
- **WHEN** it posts a valid passkey response
- **THEN** the response SHALL be 429 with `Retry-After`, the challenge SHALL stay unconsumed, and no session SHALL be created

### Requirement: The passkey step completes the sign-in

After a correct password for an account with a passkey, the system SHALL insert one `authentication` challenge for that admin and render a page in the login layout that carries the WebAuthn request options (the configured RP ID, the challenge, `allowCredentials` = that admin's credential ids, `userVerification: "required"`), a button that starts the browser's passkey prompt, and a link back to `/admin/login`. Cancelling the prompt SHALL leave the button usable without a server request.

`POST /admin/login/passkey` SHALL accept `challenge_id` and `credential` (the browser's assertion as JSON). It SHALL create a session only when all of these hold: the challenge is claimed (`admin-account-security` "WebAuthn challenges are single-use, short-lived and bound"); its admin is still active; the credential belongs to that admin; a returned user handle equals that admin's UUID; and the assertion verifies against the stored public key, the claimed challenge, the configured origin and RP ID, with user verification. A signature counter that does not increase SHALL be refused unless both the stored and the received counter are 0. Verification, the update of `sign_count` and `last_used_at`, and the session INSERT SHALL run in one transaction that first locks the admin's row, so a session is either created before an owner's reset and revoked by it, or not created at all, and two assertions cannot both pass against one stored counter. A refused counter SHALL also emit one WARN line `event=admin_passkey_counter_regression` with the `admin_id`, the sign of a cloned authenticator. Session, cookie, audit row and navigation SHALL be exactly those of "Login POST verifies Argon2id password and TOTP and creates a session on success".

Every failure SHALL answer HTTP 200 with the login page and one fixed message, `Passkey sign-in failed or expired. Sign in again.`, whatever the cause, with no cookie and no session. An unknown, expired or already used challenge identifies no admin, so it SHALL write no audit row and SHALL emit one structured INFO line `event=admin_login_passkey_challenge_invalid` with `ip` and `user_agent`.

`POST /admin/login` and `POST /admin/login/passkey` SHALL answer 403, before any throttle slot or database access, when the browser marks the request as coming from another site (`Sec-Fetch-Site` is `cross-site` or `same-site`), so another page cannot sign a visitor into an account of its choosing. A request without that header is served normally.

#### Scenario: Password then passkey signs in

- **GIVEN** an active admin with one passkey
- **WHEN** the client posts the correct password, then a valid assertion for the returned challenge
- **THEN** the second response SHALL be 303 to `/admin/` (200 with `HX-Redirect: /admin/` for an `HX-Request`) and set `__Host-admin_session`
- **AND** one `admin_sessions` row SHALL exist for that admin, and the credential's `last_used_at` SHALL be set and its `sign_count` SHALL be the received counter

#### Scenario: The passkey page offers only that admin's credentials

- **GIVEN** admin A with two passkeys and admin B with one
- **WHEN** A's correct password is posted
- **THEN** the options SHALL list exactly A's two credential ids and `userVerification: "required"`

#### Scenario: Another admin's passkey is refused

- **GIVEN** a challenge issued for admin A
- **WHEN** a valid assertion from admin B's passkey is posted for it
- **THEN** no session SHALL be created for A or B

#### Scenario: A phished or altered response is refused

- **GIVEN** a passkey that has just signed its admin in
- **WHEN** it answers fresh challenges with exactly one thing wrong each time: another origin, another RP ID, another challenge, a broken signature, or no user verification
- **THEN** each response SHALL be the login page with the fixed message, and no session SHALL be created

#### Scenario: The user handle is checked when present

- **WHEN** a valid assertion carries a user handle that is not the admin's UUID
- **THEN** no session SHALL be created
- **AND** a valid assertion without a user handle SHALL sign in

#### Scenario: A counter that goes back is refused

- **GIVEN** a credential with stored `sign_count = 10`
- **WHEN** a valid assertion with counter 10, 9 or 0 is posted
- **THEN** no session SHALL be created, `sign_count` SHALL stay 10, and one WARN line with `event=admin_passkey_counter_regression` SHALL be captured

#### Scenario: An admin deactivated between the steps is refused

- **GIVEN** an admin who is deactivated after the passkey page was shown
- **WHEN** a valid assertion is posted
- **THEN** no session SHALL be created and the audit row SHALL carry `reason = 'inactive_admin'`

#### Scenario: A removed passkey is refused

- **GIVEN** a passkey removed after the passkey page was shown
- **WHEN** a valid assertion from it is posted
- **THEN** no session SHALL be created

#### Scenario: A reset that commits first stops the sign-in

- **GIVEN** an admin at the passkey page
- **WHEN** an owner resets that admin's sign-in and a valid assertion is posted afterwards
- **THEN** no session SHALL be created

#### Scenario: A sign-in racing a reset leaves no live session

- **GIVEN** a verified sign-in and an owner's reset of the same admin started at the same time (exercised at the repository level, many rounds)
- **WHEN** both have finished
- **THEN** the admin SHALL have no live session, whichever came first

#### Scenario: Two assertions cannot both pass against one counter value

- **GIVEN** a credential with stored `sign_count = 10` and two open challenges
- **WHEN** two valid assertions with counter 11, one per challenge, arrive at the same time
- **THEN** exactly one session SHALL be created

#### Scenario: Another site cannot post either sign-in step

- **WHEN** a valid password post, and a valid passkey post, each carry `Sec-Fetch-Site: cross-site`, and then `same-site`
- **THEN** each response SHALL be 403, the challenge SHALL stay unconsumed, no throttle slot SHALL be taken and no session SHALL be created
- **AND** the same posts with `Sec-Fetch-Site: same-origin`, or without the header, SHALL succeed

#### Scenario: Every failure looks the same

- **WHEN** the step is posted with an unknown `challenge_id`, a malformed one, an expired and an already used challenge, an invalid assertion, a counter that goes back, a removed passkey, a deactivated admin, and a `credential` that is not JSON
- **THEN** every response SHALL have the same status, headers and body

#### Scenario: A challenge nobody owns writes no audit row

- **WHEN** the step is posted with an unknown, an expired and an already used `challenge_id`
- **THEN** each SHALL emit one INFO line with `event=admin_login_passkey_challenge_invalid`, and none SHALL write an `admin_actions_log` row

#### Scenario: The page works under the panel's CSP

- **WHEN** the passkey page is served
- **THEN** it SHALL contain no inline `<script>` and no inline `style`, and the prompt SHALL be started by `/admin/static/admin.js`
- **AND** in a browser without the WebAuthn JSON methods that script SHALL show a "not supported" message, and after a cancelled prompt the button SHALL work again (both checked in a browser)

