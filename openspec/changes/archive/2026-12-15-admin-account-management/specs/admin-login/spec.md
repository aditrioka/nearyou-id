## MODIFIED Requirements

### Requirement: Login form GET renders the unauthenticated login page

The system SHALL serve `GET /admin/login` as an unauthenticated route returning HTTP 200 with an HTML login form. The form SHALL contain three input fields — `email`, `password`, and `totp` (the 6-digit TOTP code) — and a submit button. The form's `action` attribute SHALL be `/admin/login` with `method="POST"`. The page SHALL extend the shared admin base layout (per the `admin-panel-scaffold` capability). When the request carries the query parameter `enrolled=1` (the redirect target of a completed `admin-account-management` enrollment), the page SHALL additionally render a fixed, non-error "Enrollment complete — sign in" notice above the form; any other value, or its absence, renders no notice. The notice is static text and discloses nothing about any account. The login page MUST NOT render the CSRF meta tag (no session exists yet). The page loads the vendored `admin.js` like every admin page, but `admin.js` registers its HTMX CSRF configRequest listener only when that meta tag is present, so the login page registers none.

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

### Requirement: Login POST verifies Argon2id password and TOTP and creates a session on success

The system SHALL accept `POST /admin/login` with form-encoded `email`, `password`, and `totp` fields. On successful verification (admin exists AND `is_active = TRUE` AND password matches AND TOTP code matches AND `totp_secret_encrypted IS NOT NULL`), the system SHALL:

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

### Requirement: Session middleware validates the cookie on every authenticated request

The system SHALL gate every `/admin/*` route (except `GET /admin/login`, `POST /admin/login`, `GET /admin/static/*`, and `GET`/`POST /admin/enroll/{token}` — the single-use enrollment link of `admin-account-management`, authorized by its path token) behind a session validation middleware. The middleware SHALL:

1. Read the `__Host-admin_session` cookie. If absent, redirect (302) to `/admin/login`.
2. Compute SHA-256 of the cookie value.
3. SELECT the `admin_sessions` row where `session_token_hash = <computed-hash>` (parameterized query). If no row, redirect (302) to `/admin/login`.
4. Validate the row: `revoked_at IS NULL` AND `expires_at > NOW()` AND `last_active_at > NOW() - INTERVAL '30 minutes'`. If any condition fails, redirect (302) to `/admin/login` (do not extend the session).
5. UPDATE `last_active_at = NOW()` for the row.
6. Populate `call.principal` with `AdminPrincipal(admin_id, role)` for downstream route handlers.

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

The system SHALL gate every state-changing request (HTTP method ∈ `{POST, PUT, PATCH, DELETE}`) under `/admin/*` (EXCEPT `POST /admin/login` and `POST /admin/enroll/{token}`, which are pre-session and exempt; the enrollment POST is authorized by its single-use path token per `admin-account-management`) with a CSRF validation middleware. The middleware SHALL accept the CSRF token from EITHER the `X-CSRF-Token` request header OR the `_csrf` form field. The header SHALL take precedence if both are present. The middleware SHALL compute SHA-256 of the submitted token and compare (constant-time via `MessageDigest.isEqual`) against the current session's `admin_sessions.csrf_token_hash`. Mismatch SHALL return HTTP 403 and write an audit row with `action_type = 'admin_csrf_violation'` (per the audit-log requirement below).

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
