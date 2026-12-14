## 1. Schema

- [ ] 1.1 Add `V48__admin_users_enrollment.sql`: `enrollment_token_hash TEXT`, `enrollment_expires_at TIMESTAMPTZ`, `admin_users_enrollment_pair_check`, partial unique index `admin_users_enrollment_token_idx` (no `NOW()` in the predicate), `COMMENT ON COLUMN` for both (hash only, never the token)
- [ ] 1.2 `MigrationV48SmokeTest`: column shape + nullability, pair CHECK `23514`, duplicate hash `23505`, existing rows (incl. the V18 system actor) untouched

## 2. Backend: gate, limiter, audit, repository

- [ ] 2.1 `AdminRoleGate.requireOwner` (narrower set, same mechanism as `requireOwnerOrAdmin`)
- [ ] 2.2 `AdminAccountActionRateLimiter` (audit-log COUNT over the five `admin_account_*` action types, cap 10/h, caller-connection + own-connection overloads)
- [ ] 2.3 `AdminAuditLogger` connection-sharing methods: `admin_account_created`, `admin_account_enrollment_reissued`, `admin_account_deactivated`, `admin_account_reactivated`, `admin_account_role_changed`, `admin_account_enrolled` (`target_type = 'admin_user'`; states carry no secret)
- [ ] 2.4 `adminaccounts/AdminAccountValidation`: email / display name / role / password rules (design D12)
- [ ] 2.5 `adminaccounts/EnrollmentTokens`: 32-byte SecureRandom base64url token + SHA-256 hex, 24 h TTL; TOTP secret mint (20 bytes) + base32 + `otpauth://` URI
- [ ] 2.6 `adminaccounts/AdminAccountRepository`: list (excludes `SYSTEM_ACTOR_ID`, no secret columns, live-session count, status), `create`, `reissueEnrollment`, `deactivate`, `reactivate`, `changeRole` — each one transaction: one sorted `ORDER BY id … FOR UPDATE` lock of target + actor + sign-in-capable owners → actor re-check → no-op / last-owner checks → rate cap → mutation → session revocation → audit row; sealed outcomes; `findEnrollment(tokenHash)` + `completeEnrollment` (single conditional UPDATE + audit row)

## 3. Backend: routes + wiring

- [ ] 3.1 `routes/AdminAccountsRoute.kt`: `GET /admin/admin-accounts` (owner-only, dual-mode HTMX fragment / full page) and the five POSTs (CSRF → owner gate → validation → repository), one-time link panel, self-revocation → `HX-Redirect`/303 to `/admin/login` with cookie cleared, production guard on create + re-issue via the dev/test/staging allowlist (D10)
- [ ] 3.2 `auth/AdminEnrollmentRoutes.kt`: `GET`/`POST /admin/enroll/{token}` outside the session gate; per-IP `{scope:rate_admin_enroll}:{ip:…}` 10/15 min via `tryAcquireByKey`; uniform 404 for any invalid token; encrypted hidden secret; Argon2id inside the login credential gate; `Cache-Control: no-store` + `<meta name="referrer" content="no-referrer">`; a failed POST re-renders the submitted secret when it decrypts; 303 to `/admin/login?enrolled=1`
- [ ] 3.3 `AdminLoginRoutes` GET renders the enrollment-complete notice for `?enrolled=1` (MODIFIED `admin-login` delta)
- [ ] 3.4 `AdminModule.kt`: wire repository, limiter, both route sets (enrollment beside login, accounts inside `authenticate`); pass `environmentName`, `aesKeyProvider`, `loginRateLimiter`, `loginCredentialGate`

## 4. Templates + CSS

- [ ] 4.1 Mockup first: add frame 24 "Admin accounts" (list + create card + one-time link panel, frame 14/12 idioms, tag "Sudah ada" at archive) to `dev/mockups/nearyou-admin-mockup.html`; README inventory + section C; measure it with `dev/scripts/mockup-measure.sh … 24`
- [ ] 4.2 `admin-accounts.peb` + `admin-accounts-table.peb` (rows, role chip, status, per-row controls with `hx-confirm` on deactivate/role change, quota chip, create form, link panel)
- [ ] 4.3 `enroll.peb` (shell-less like login: email, base32 secret, `otpauth://` URI, password + confirm + code form, generic error, invalid-link 404 state)
- [ ] 4.4 `layout.peb`: owner-only "Admin accounts" item under Sistem (icon `key`); `login.peb`: enrollment-complete notice
- [ ] 4.5 `admin.css` only if the frame needs a class the panel lacks (re-pin `htmx.min.js.SHA256SUMS` on any static edit); no inline styles/scripts (`AdminTemplateStyleTest`)

## 5. Tests (every spec scenario)

- [ ] 5.1 `AdminAccountsRouteTest` (`withAdminApp`, `admin_app` role): list statuses + system actor hidden + live-session count + expired-link status + no secrets + escaping + read-only; non-owner 403 (page + each POST) + no audit row; unauthenticated 302; CSRF-before-role-gate; malformed id 400; system actor not found; create (normalization, link hash matches, link not re-shown, duplicate case-insensitive, invalid inputs, cannot log in before enrollment); re-issue (old link dead, new works, refused when enrolled/deactivated); deactivate (session revoked → next request 302, voids link, no-op when inactive); reactivate (old cookie stays dead, fresh login works); role change (sessions revoked, audit before/after, same-role no-op, invalid role); last owner (self-deactivate, self-demote refused; two owners one steps down → redirect; deactivated owner and pending owner don't count; actor demoted mid-request → 403); last sign-in from the newest session; self-revocation `HX-Redirect` + cookie clear; quota (11th refused; destructive budget independent); audit rows carry no secret; production create + re-issue 403, staging create works; row count never decreases
- [ ] 5.2 `AdminEnrollmentRoutesTest`: valid GET renders secret + `no-store` + writes nothing; completion stores decryptable secret + verifiable hash + consumes link + one audit row + login succeeds; reuse 404; expired / unknown / deactivated identical 404 without email; wrong code / mismatch / short password write nothing and re-render the same secret; tampered + foreign ciphertext rejected; 11th request 429 + `Retry-After`; login `?enrolled=1` notice; enrollment audit row carries no secret
- [ ] 5.3 `AdminAccountRepositoryConcurrencyTest`: two owners demoting each other concurrently leave exactly one owner and the loser gets `LastOwner` (no deadlock error); two concurrent completions consume the link once
- [ ] 5.4 `AdminAccountValidationTest` + `EnrollmentTokensTest` (token entropy/length, hash, URI encoding)
- [ ] 5.5 Update the layout nav test (owner 18 / others 17, Admin accounts owner-only) and `AdminCacheControlTest` (the two enrollment routes join the reviewed ungated list and answer `no-store`)

## 6. Docs

- [ ] 6.1 `docs/05` § Admin Users Schema: V48 columns + enrollment flow + session rotation on deactivate; narrow "WebAuthn before the second admin onboards" to production (D10); § Rate Limiting key table gains `{scope:rate_admin_enroll}:{ip:…}`
- [ ] 6.2 `docs/07` § Core Features: "Admin Accounts — SHIPPED"; Layer 2: panel enrollment + production create guard until WebAuthn
- [ ] 6.3 `docs/11` § 3.6: the enrollment page's own `no-store` as the second out-of-gate `Cache-Control`
- [ ] 6.4 `dev/scripts/admin-bootstrap/README.md`: bootstrap is for the first owner (and recovery); later admins via the panel
- [ ] 6.5 Frame counts 25 → 26 in `CLAUDE.md`, `openspec/project.md`, `docs/11` § 3.6, `dev/mockups/README.md`; CLAUDE.md admin bullet mentions admin accounts

## 7. Verification + delivery

- [ ] 7.1 Gate after the hub's go: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test -Dkotest.tags='!network' --no-daemon`
- [ ] 7.2 Local admin E2E (`verify-loop`, slot B: Ktor 8182, PG 54332, Redis 63792): bootstrap owner + TOTP → create moderator → enroll via link → moderator signs in → role change kicks the session → deactivate kicks it → reactivate → last-owner refusal; Indonesian SEBELUM/SESUDAH panels to the evidence folder (never committed)
- [ ] 7.3 Four-lens review (general, security-and-invariant, OpenSpec/code-correctness, test-coverage; one sub-agent at a time); record `Review findings applied` in the PR body
- [ ] 7.4 Staging branch deploy (V48, operator-approved via the hub) + read-only smoke (owner page renders, non-owner 403); a temp admin only with operator approval, deactivated afterwards, never deleted
- [ ] 7.5 `/opsx:archive`, CI green, report "ready <SHA>" to the hub (no merge)
