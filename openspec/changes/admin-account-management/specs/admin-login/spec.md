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
