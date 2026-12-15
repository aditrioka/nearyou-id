## Why

The admin panel signs in with a password and a TOTP code. TOTP can be phished: a fake login page relays the code within its 90-second window, and an admin session can ban users, redact messages and export data. `docs/07` Layer 2 therefore makes WebAuthn mandatory before a second admin works in production, and [#704](https://github.com/aditrioka/nearyou-id/pull/704) shipped admin creation with a production guard that only this change can lift ([#707](https://github.com/aditrioka/nearyou-id/issues/707)). Admins also have no way to see where they are signed in or to end a session they do not recognise. Mockup frame 14 covers both. The tables have existed since V16, but no sign-in code uses them.

## What Changes

The operator approved D1–D4 on 2026-12-15, including the 15-minute recent sign-in for the owner writes that give access (`design.md`).

- **New page `GET /admin/security` "Account security"** (new capability `admin-account-security`, mockup frame 14), for every role, showing only the signed-in admin's own data: their current way to sign in, their passkeys (label, added, last used, Remove) and their live sessions (started, IP, agent, Revoke; the current one is marked and is ended with Logout).
- **Register a passkey**: name it, then confirm with the device. Several passkeys per admin are allowed. Adding or removing a passkey needs a sign-in from the last 15 minutes and ends the admin's other sessions.
- **Sign in with a passkey** (D1): an account with a passkey signs in with password, then passkey. Its TOTP code no longer works. An account without a passkey keeps password + TOTP, and one that loses its last passkey returns to it. `docs/07` § Layer 2 ("TOTP backup only") is amended to say so.
- **Passkey required in production** (D2): outside local and staging, an admin without a passkey can sign in with password + TOTP but reaches only Account security and Logout until they register one.
- **Production guard on admin creation removed.** Creating an admin and re-issuing a link work in every environment, because the new admin cannot use the panel in production without a passkey. Because the guard goes, the owner writes that give access (create, re-issue, reactivate, role change, reset) now need a sign-in from the last 15 minutes. Closes #707.
- **Lost passkey** (D3): another passkey of the same admin, or an owner's **Reset sign-in** on Admin accounts (clears passkeys, TOTP and password, ends every session, shows a new enrollment link valid for 24 hours). An owner cannot reset their own account or the last active owner this way. The last owner's recovery is a documented SQL step next to the bootstrap script.
- **Owner action "Sign out everywhere"** (D4) on Admin accounts, for another admin's sessions.
- **Audit rows** for passkey registered / removed, session revoked, sign-in reset and sessions revoked by an owner, and a correct password that reached the passkey page; login rows record the method. The two owner actions count toward the existing 10-per-hour account quota.
- **New non-secret setting `ADMIN_WEBAUTHN_ORIGIN`**: the exact admin origin passkeys are bound to. Unset outside local environments, passkeys are unavailable and the panel fails closed.
- **New dependency `webauthn4j-core`** in `:backend:ktor`.
- **Both sign-in posts refuse requests from another site** (`Sec-Fetch-Site`).
- **`POST /internal/csam-webhook`** accepts an admin session outside the panel's gate, so it applies the passkey requirement itself.
- **A password + TOTP sign-in re-checks the account under a row lock** before it creates the session, so one already in flight cannot outlive a reset or a first passkey.
- **No Flyway migration and no grant change.**

## Capabilities

### New Capabilities
- `admin-account-security`: the Account security page, passkey registration and removal, own-session list and revoke, the production passkey requirement, the relying-party setting, the challenge rules, and the audit rows.

### Modified Capabilities
- `admin-login`: login page (TOTP optional on the form), login POST (passkey branch), no-enumeration contract, audit row, session middleware (restricted session, ungated route list), CSRF exemption list, throttle; new requirement for the passkey step `POST /admin/login/passkey`.
- `admin-account-management`: list (passkey count, two owner controls), account writes, hourly cap, audit; the production guard requirement is removed and replaced by "create and re-issue work in every environment"; new requirements for the two owner actions.
- `admin-panel-scaffold`: the Sistem nav group gains Account security for every role; the list of ungated admin routes gains `POST /admin/login/passkey`; the `no-store` and asset-version rules cover both session gates.
- `admin-schema`: the WebAuthn challenge rule becomes claim-before-verify, and both ceremonies set `admin_id` (text only, no schema change).
- `internal-endpoint-auth`: the admin path of `/internal/csam-webhook` refuses a session without a required passkey.

## Impact

- **Code:** new `backend/ktor/.../admin/accountsecurity/` (passkey ceremony service, repository) and `admin/routes/AccountSecurityRoute.kt`; changes in `admin/auth/` (`AdminLoginRoutes`, `AdminAuthPlugin`, `SessionRepository`, `AdminUserRepository`, `AdminAuditLogger`), `admin/adminaccounts/AdminAccountRepository.kt`, `admin/routes/AdminAccountsRoute.kt`, `admin/ratelimit/AdminAccountActionRateLimiter.kt`, `AdminModule.kt`, `Application.kt`, `application.conf`, `moderation/csam/CsamWebhookRoutes.kt`.
- **Templates and static:** new `account-security.peb` + fragment; the passkey step is a second form in `login.peb`; `layout.peb`, `admin-accounts*.peb`, `icons.peb`; `admin.js` (one ceremony hook); SHA256SUMS re-pin.
- **Deploy:** `deploy-staging.yml` sets `ADMIN_WEBAUTHN_ORIGIN=https://api-staging.nearyou.id`. Production sets `https://admin.nearyou.id` at go-live (`docs/10`).
- **Cross-layer (`docs/12`):** the vertical slice is backend + admin panel and is complete here. Mobile is not applicable: admins have no mobile surface and no API response changes.
- **Docs:** `docs/05` § Admin Users Schema, § Admin Session Cookie + WebAuthn and the rate-limit table; `docs/07` Core Features (Account security, Admin Accounts bullet, login throttle) + Layer 2 ("TOTP backup only" becomes "no TOTP once a passkey exists"); `docs/08` Phase 3.5 item 4 and the replay-test line; `docs/09` library row; `docs/11` § 3.6 (second provider); `docs/10` production checklist; `dev/scripts/admin-bootstrap/README.md`; mockup board frame 14 and README; frame counts in `CLAUDE.md` and `openspec/project.md`.
- **Invariants:** every session still has a `csrf_token_hash`; client IP comes from `call.clientIp`; limiter keys keep the `{scope:…}:{ip:…}` shape; parameterized JDBC; no vendor SDK (webauthn4j is a protocol library, design D2).
- **Out of scope:** usernameless sign-in, attestation/authenticator allowlists, password or TOTP change for an enrolled admin, viewing another admin's individual sessions.
