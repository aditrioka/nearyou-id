## 1. Setup

- [x] 1.0 **Human-required:** operator answers. D1–D4 and the 15-minute rule for owner writes approved 2026-12-15
- [x] 1.1 Add `webauthn4j-core` 0.32.1.RELEASE to `gradle/libs.versions.toml` and `:backend:ktor`; no test dependency (6.1 is JDK-only). Check the resolved tree: no downgrade of an existing dependency, Ktor stays 3.4.3
- [x] 1.2 `admin.webauthnOrigin` in `application.conf` (`${?ADMIN_WEBAUTHN_ORIGIN}`); `RelyingParty` parsing in `admin/accountsecurity/` (exact origin, host = RP ID, `https` outside local environments, local default, ERROR line when unavailable); pass it through `Application.kt` → `admin(...)`
- [x] 1.3 `deploy-staging.yml`: `ADMIN_WEBAUTHN_ORIGIN=https://api-staging.nearyou.id`
- [x] 1.4 Confirm no migration and no `dev/scripts/admin-app-grants.sql` change is needed (`admin_app` DML on both WebAuthn tables, including DELETE on credentials)

## 2. Backend: ceremonies and storage

- [x] 2.1 `accountsecurity/PasskeyCeremonies.kt`: creation and request options JSON, registration and assertion verification through webauthn4j (user verification required, ES256 + RS256, attestation none), COSE key to and from CBOR
- [x] 2.2 `accountsecurity/AccountSecurityRepository.kt`: challenge insert and single-statement claim; list own passkeys and live sessions; register / remove passkey (ending the other sessions) and revoke session, each one transaction that locks the admin row `FOR NO KEY UPDATE`, re-checks session and admin, keeps `webauthn_enrolled` in step and writes the audit row; passkey sign-in locks the same row, verifies, stores `sign_count` / `last_used_at` and inserts the session in one transaction
- [x] 2.3 `AdminUserRepository`: `hasPasskey` on the admin row (EXISTS on the credentials table); `SessionRepository` + `AdminPrincipal`: session `createdAt`; session INSERT for password + TOTP in a transaction that locks the admin row and re-checks active, password hash and no passkey
- [x] 2.4 `AdminAuditLogger`: passkey registered / removed, session revoked, sign-in reset, sessions revoked, passkey pending; login success `method`; failure reasons `passkey_failed`, `passkey_unavailable`

## 3. Backend: sign-in and session gate

- [x] 3.1 `AdminLoginRoutes`: extract session creation into one function used by both steps; passkey branch after a correct password (challenge, passkey page, keep throttle slots, pending audit row); empty TOTP = generic failure; `Sec-Fetch-Site` check on both posts
- [x] 3.2 `POST /admin/login/passkey`: IP slot before the database, claim, verify, session, hand back its own slot and the per-email ones, fixed failure message
- [x] 3.3 `AdminAuthProvider`: `passkeyRequired` + second provider that admits a session without a passkey; mount Account security + Logout under it and everything else under the strict one; `no-store` on the 302 to `/admin/security`; the same rule in `CsamWebhookRoutes.authenticateAdminInternal`
- [x] 3.4 `AdminModule.kt` wiring and the reviewed list of ungated routes in its comment

## 4. Backend: account surfaces

- [x] 4.1 `routes/AccountSecurityRoute.kt`: page, challenge, register, remove, revoke (CSRF → validation → recent sign-in → repository; fragment or full page)
- [x] 4.2 `AdminAccountRepository.resetSignIn` (reuses the enrollment token) and `revokeSessions`; recent sign-in for the writes that give access; passkey count in the list; both action types in `AdminAccountActionRateLimiter`; two routes in `AdminAccountsRoute`
- [x] 4.3 Remove the production guard (`ENROLLMENT_ENVIRONMENTS` use on create / re-issue, `MSG_PRODUCTION_GUARD`, `enrollmentAllowed`, the template branch); keep the allowlist as the "passkey optional" environments

## 5. Templates and static assets

- [x] 5.1 Vendored icons `security`, `passkey`, `devices`, `add` in `icons.peb`
- [x] 5.2 `account-security.peb` + `account-security-content.peb` from frame 14 and its annex (two cards, current sign-in method, confirm step, second-passkey advice, restricted-session explanation, `hx-confirm` on Remove and Revoke)
- [x] 5.3 `login.peb`: the passkey step as a second form, TOTP optional + hint; `layout.peb` nav item for every role; `admin-accounts-table.peb` passkey count + two controls; `admin-accounts.peb` without the guard
- [x] 5.4 `admin.js`: one delegated hook for both ceremonies, "not supported" and "cancelled" messages; `admin.css` only if a class is missing; re-pin `htmx.min.js.SHA256SUMS`

## 6. Tests (every spec scenario)

- [x] 6.1 Test support: a software authenticator (`SoftwarePasskey`, JDK-only ES256) with switches for origin, RP ID, flags, counter, user handle and key, plus an RS256 and an unoffered algorithm; `withAdminApp(webauthnOrigin = …)`; `seedPasskey`; `seedSession(userAgent)`
- [x] 6.2 `PasskeyCeremoniesTest`, `RelyingPartyTest` (no database) and `AccountSecurityRouteTest`: `admin-account-security` page, register, remove, revoke, other sessions ended, revoked session mid-request, recent sign-in, audit, log capture, escaping, CSRF
- [x] 6.3 `AdminPasskeyLoginTest`: every `admin-login` passkey scenario incl. identical failure responses, concurrent use of one challenge, counter (and two assertions at once), synced passkey, throttle slots, cross-site posts. Repository level with its own pool (the `admin_app` test pool has 2 connections): sign-in racing a reset, password + TOTP overlapping a reset / first passkey / deactivation
- [x] 6.4 `AdminPasskeyRequiredTest`: production / misnamed / staging environments; enumerate every gated route in production without a passkey; lifting after registration; missing, malformed and non-https origin; hand-edited flag. Extract the route walker of `AdminCacheControlTest` for it. `CsamWebhookRoutesTest`: production owner without and with a passkey
- [x] 6.5 `AdminAccountsRouteTest`: reset (through to a new sign-in by link), sign-out-everywhere, list controls, cap, older owner session; replace the production-guard tests (seed a passkey where a production owner must act, keep the empty-name case); production create end to end. `AdminAccountRepositoryConcurrencyTest`: both new writes in `assertCannotWrite`, two owners resetting each other, no reset of the last owner
- [x] 6.6 Update `AdminLoginRouteTest`, `AdminPanelScaffoldAuthTest` (nav 19 / 18), `AdminCacheControlTest` (seven ungated routes, both providers), `AdminTemplateStyleTest` (every table in the scroll wrapper). The throttle and asset-link checks of the new pages live in `AdminPasskeyLoginTest`

## 7. Docs

- [x] 7.1 `docs/05`: § Admin Users Schema (passkey rule replaces the guard), § Admin Session Cookie + WebAuthn (ceremonies, claim-before-verify, two providers), rate-limit table (passkey step)
- [x] 7.2 `docs/07`: Account security in Core Features, Admin Accounts bullet, login throttle, the Cache-Control bullet (seven routes outside the gate), Layer 2 (no TOTP once a passkey exists, guard removed); `docs/08` Phase 3.5 item 4 shipped and the replay-test line; `docs/09` `webauthn4j-core` row; `docs/11` § 3.6 second provider
- [x] 7.3 `docs/10`: `ADMIN_WEBAUTHN_ORIGIN` for production and the order of first sign-in
- [x] 7.4 `dev/scripts/admin-bootstrap/README.md`: last-owner recovery SQL (passkeys, flag, sessions, audit row in one transaction); remove the production note
- [x] 7.5 Mockup board frame 14 as built (+ frame 1 hint, frame 24 controls and guard caption), tag "Sudah ada"; `dev/mockups/README.md`; frame counts in `CLAUDE.md` and `openspec/project.md`
- [x] 7.6 At archive, update the Purpose text of `admin-login` and `admin-account-management` (a delta cannot)

## 8. Verification and delivery

- [x] 8.1 Gate after the hub's go, on fresh containers as `main_app`: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :backend:ktor:installDist -Dkotest.tags='!network' --no-daemon`
- [x] 8.2 Local E2E in slot B with a virtual authenticator in Chrome: register, sign in with passkey, second passkey, remove, revoke, owner reset through the new link, sign-out-everywhere, production restriction, cancelled prompt, Back after a passkey sign-in and reload of the passkey page, both tables on a narrow window, browser without the WebAuthn JSON methods; before/after evidence outside the repo
- [x] 8.3 Four-lens review, at most two sub-agents at once; `Review findings applied` in the PR body
- [x] 8.4 Staging branch deploy in the hub's slot; smoke the page, session list and revoke with the staging smoke admin
- [x] 8.5 Passkey run on staging. Operator decision 2026-12-15: instead of the operator's own device, one temporary `read_only` admin with Chrome's virtual authenticator (register, sign in, TOTP refused, remove, owner reset, deactivate). A real device such as Touch ID stays untested on staging
- [x] 8.6 `/opsx:archive`; #707 closes from the PR body. CI on the archive commit and the `ready <SHA>` report follow the push (no merge)
