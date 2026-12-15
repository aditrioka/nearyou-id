## 1. Schema

- [x] 1.1 Add `V48__admin_users_enrollment.sql`: `enrollment_token_hash TEXT`, `enrollment_expires_at TIMESTAMPTZ`, `admin_users_enrollment_pair_check`, partial unique index `admin_users_enrollment_token_idx` (no `NOW()` in the predicate), `COMMENT ON COLUMN` for both (hash only, never the token)
- [x] 1.2 `MigrationV48SmokeTest`: column shape + nullability, pair CHECK `23514`, duplicate hash `23505`, existing rows (incl. the V18 system actor) untouched

## 2. Backend: gate, limiter, audit, repository

- [x] 2.1 `AdminRoleGate.requireOwner` (narrower set, same mechanism as `requireOwnerOrAdmin`)
- [x] 2.2 `AdminAccountActionRateLimiter` (audit-log COUNT over the five `admin_account_*` action types, cap 10/h, caller-connection + own-connection overloads)
- [x] 2.3 `AdminAuditLogger` connection-sharing methods: `admin_account_created`, `admin_account_enrollment_reissued`, `admin_account_deactivated`, `admin_account_reactivated`, `admin_account_role_changed`, `admin_account_enrolled` (`target_type = 'admin_user'`; states carry no secret)
- [x] 2.4 `adminaccounts/AdminAccountValidation`: email / display name / role / password rules (design D12)
- [x] 2.5 `adminaccounts/EnrollmentTokens`: 32-byte SecureRandom base64url token + SHA-256 hex, 24 h TTL; TOTP secret mint (20 bytes) + base32 + `otpauth://` URI
- [x] 2.6 `adminaccounts/AdminAccountRepository`: list (excludes `SYSTEM_ACTOR_ID`, no secret columns, live-session count, status), `create`, `reissueEnrollment`, `deactivate`, `reactivate`, `changeRole` — each one transaction: one sorted `ORDER BY id … FOR NO KEY UPDATE` lock of target + actor + sign-in-capable owners → actor re-check → no-op / last-owner checks → rate cap → mutation → session revocation → audit row; sealed outcomes; `findEnrollment(tokenHash)` + `completeEnrollment` (single conditional UPDATE + audit row)

## 3. Backend: routes + wiring

- [x] 3.1 `routes/AdminAccountsRoute.kt`: `GET /admin/admin-accounts` (owner-only, dual-mode HTMX fragment / full page) and the five POSTs (CSRF → owner gate → validation → repository), one-time link panel, self-revocation → `HX-Redirect`/303 to `/admin/login` with cookie cleared, production guard on create + re-issue via the case-sensitive `test`/`dev`/`development`/`staging` allowlist (D10); a create answers 200 with the link (never a redirect); loopback hosts get an `http://host:port` link
- [x] 3.2 `auth/AdminEnrollmentRoutes.kt`: `GET`/`POST /admin/enroll/{token}` outside the session gate; per-IP `{scope:rate_admin_enroll}:{ip:…}` 10/15 min via `tryAcquireByKey`; uniform 404 for any invalid token; encrypted hidden secret; Argon2id inside the login credential gate; `Cache-Control: no-store` + `<meta name="referrer" content="no-referrer">`; a failed POST re-renders the submitted secret when it decrypts; credential gate without a permit in 2 s → 429 + `Retry-After: 60`; 303 to `/admin/login?enrolled=1`
  - Logs: the catch-all 500 log and the request log name the route template, and an unmatched path masks long opaque segments (`common/RequestLogging.loggableTarget`), so the token never reaches an application log (`SentryErrorCaptureTest`, `RequestLoggingTest`)
- [x] 3.3 `AdminLoginRoutes` GET renders the enrollment-complete notice for `?enrolled=1` (MODIFIED `admin-login` delta)
- [x] 3.4 `AdminModule.kt`: wire repository, limiter, both route sets (enrollment beside login, accounts inside `authenticate`); pass `environmentName`, `aesKeyProvider`, `loginRateLimiter`, `loginCredentialGate`
- [x] 3.5 MODIFIED deltas carried: `admin-panel-scaffold` cache-control (six ungated routes, enrollment `no-store`) + asset-version exception sentence; `admin-login` session-gate + CSRF exemption lists gain `/admin/enroll/{token}`

## 4. Templates + CSS

- [x] 4.1 Mockup first: add frame 24 "Admin accounts" (list + create card + one-time link panel, frame 14/12 idioms, tag "Sudah ada" at archive) to `dev/mockups/nearyou-admin-mockup.html`; README inventory + section C; measure it with `dev/scripts/mockup-measure.sh … 24`
- [x] 4.2 `admin-accounts.peb` + `admin-accounts-table.peb` (rows, role chip, status, per-row controls with `hx-confirm` on deactivate/role change, quota chip, create form, link panel)
- [x] 4.3 `enroll.peb` (shell-less like login: email, base32 secret, `otpauth://` URI, password + confirm + code form, generic error, invalid-link 404 state)
- [x] 4.4 `layout.peb`: owner-only "Admin accounts" item under Sistem (icon `key`); `login.peb`: enrollment-complete notice
- [x] 4.5 `admin.css` only if the frame needs a class the panel lacks (re-pin `htmx.min.js.SHA256SUMS` on any static edit); no inline styles/scripts (`AdminTemplateStyleTest`)

## 5. Tests (every spec scenario)

- [x] 5.0 Test fixtures: `withAdminApp(environmentName = …)`; `seedSession(createdAt = …)`; `AdminAccountTestSupport.withOnlyOwners(keep)` — the last-owner guard counts owners database-wide and the shared test DB holds other suites' owners (`seedAdmin` defaults to `owner`), so last-owner tests park every other sign-in-capable owner (`is_active = FALSE`) and restore them in `finally` (Kotest runs specs sequentially)
- [x] 5.1 `AdminAccountsRouteTest` (`withAdminApp`, `admin_app` role, last-owner cases inside `withOnlyOwners`): list statuses + system actor hidden + live-session count + expired-link status + no secrets + escaping + read-only; quota chip `n/10` + last-owner note; HTMX fragment vs full page; non-owner 403 (page + each POST) + no audit row; unauthenticated 302; CSRF-before-role-gate with a `moderator` session (403 + one `admin_csrf_violation` row); malformed id 400; system actor not found; create (normalization, link hash matches, link not re-shown, non-HTMX create answers 200 full page with the link, duplicate case-insensitive, invalid inputs, cannot log in before enrollment); re-issue (old link dead, new works, refused when enrolled/deactivated); deactivate (session revoked → next request 302, voids link, no-op when inactive); reactivate (old cookie stays dead, fresh login works, no-op when active); role change (sessions revoked, audit before/after, same-role no-op, invalid role, deactivated account's role changes); last owner (self-deactivate, self-demote refused; two owners one steps down → redirect; deactivated owner and pending owner don't count; actor demoted mid-request → 403); last sign-in from the newest session; self-revocation `HX-Redirect` + cookie clear, and the non-HTMX 303; quota (11th refused; destructive budget independent); audit rows carry the request IP + user agent and no secret; captured log lines (logback `ListAppender`, all levels) carry no token / hash / password / base32 secret; production create + re-issue 403 with the explanation in place of the form, `prod` guarded too, deactivate + role change still apply in production, staging create works; row count never decreases
- [x] 5.2 `AdminEnrollmentRoutesTest`: valid GET renders secret + `no-store` + writes nothing; completion stores decryptable secret + verifiable hash + consumes link + one audit row + login succeeds; reuse 404; expired / unknown / deactivated identical 404 without email; wrong code / mismatch / short password write nothing and re-render the same secret; tampered + foreign ciphertext rejected; `no-referrer` meta; 11th request 429 + `Retry-After`; saturated credential gate (zero-permit `Semaphore`) → 429 + `Retry-After: 60`, nothing written; completion POST without any CSRF token succeeds (no `admin_csrf_violation` row); login `?enrolled=1` notice; enrollment audit row carries no secret
- [x] 5.3 `AdminAccountRepositoryConcurrencyTest` (repository level, inside `withOnlyOwners`, both calls released together by a barrier, repeated N times): two last owners stepping down at once (self-demote + self-deactivate) → one applies, the other `LastOwner`; two owners demoting each other → one applies, the other `ActorNotOwner` (403); neither run surfaces `40P01` or any other exception; actor demoted between gate and transaction → `ActorNotOwner`, nothing written; two concurrent completions consume the link once
- [x] 5.4 `AdminAccountValidationTest` (incl. the `EnrollmentTokens` cases: token entropy/length, hash; the `otpauth://` label encoding is pinned in `AdminEnrollmentRoutesTest`); boundaries: display name whitespace-only / 100 / 101, email 320 / 321 chars / two `@` / embedded space, password 11 / 12 / 1024 / 1025
- [x] 5.5 Update the layout nav test (owner 18 / others 17, Admin accounts owner-only) and `AdminCacheControlTest` (the two enrollment routes join the reviewed ungated list and answer `no-store` incl. the invalid-link 404; the `Cache-Control` setter scan admits `AdminEnrollmentRoutes.kt`)

## 6. Docs

- [x] 6.1 `docs/05` § Admin Users Schema: V48 columns + enrollment flow + session rotation on deactivate; narrow "WebAuthn before the second admin onboards" to production (D10); § Rate Limiting key table gains `{scope:rate_admin_enroll}:{ip:…}`
- [x] 6.2 `docs/07` § Core Features: "Admin Accounts — SHIPPED"; Layer 2: panel enrollment + production create guard until WebAuthn
- [x] 6.3 `docs/11` § 3.6: the enrollment page's own `no-store` as the second out-of-gate `Cache-Control`
- [x] 6.4 `dev/scripts/admin-bootstrap/README.md`: bootstrap is for the first owner (and recovery); later admins via the panel
- [x] 6.5 Frame counts 25 → 26 in `CLAUDE.md`, `openspec/project.md`, `docs/11` § 3.6, `dev/mockups/README.md`; CLAUDE.md admin bullet mentions admin accounts

## 7. Verification + delivery

- [x] 7.1 Gate after the hub's go: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test -Dkotest.tags='!network' --no-daemon`
- [x] 7.2 Local admin E2E (`verify-loop`, slot B: Ktor 8182, PG 54332, Redis 63792): bootstrap owner + TOTP → create moderator → enroll via link → moderator signs in → role change kicks the session → deactivate kicks it → reactivate → last-owner refusal; Indonesian SEBELUM/SESUDAH panels to the evidence folder (never committed)
- [x] 7.3 Four-lens review (general, security-and-invariant, OpenSpec/code-correctness, test-coverage; one sub-agent at a time); record `Review findings applied` in the PR body
- [x] 7.4 Staging branch deploy (V48, operator-approved via the hub) + read-only smoke (owner page renders, non-owner 403); a temp admin only with operator approval, deactivated afterwards, never deleted — deploy run 49465920644 green at 5f6ba598 (V48 installed_rank 47, `/health/ready` 200); `dev/scripts/smoke-admin-account-management.sh` passed all six checks. No temp admin (operator chose read-only), so the non-owner 403 is pinned by `AdminAccountsRouteTest` and the local E2E instead
- [x] 7.5 `/opsx:archive`, CI green, report "ready <SHA>" to the hub (no merge)
