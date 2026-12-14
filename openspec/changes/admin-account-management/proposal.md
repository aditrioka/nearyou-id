## Why

Every admin account today is created out of band: an operator runs `dev/scripts/admin-bootstrap/` locally and pastes the generated `INSERT` into the Supabase SQL editor. There is no panel surface to add a second admin, take an admin's access away, or change an admin's role. Every one of those is a hand-written SQL `UPDATE` against `admin_users`, which writes no `admin_actions_log` row, leaves the target's live sessions running (the session gate re-reads `is_active` and `role` per request, but a reactivation within the 8 h cap would revive them), and has no guard against removing the last owner. The staging feature-complete list (STG-26) needs the owner to manage admin accounts from the panel with the same CSRF, role-gate, rate-cap and audit discipline as every other admin write.

## What Changes

- **New owner-only surface `GET /admin/admin-accounts`** (new capability `admin-account-management`): lists every admin account except the seeded `system` actor (display name, email, role chip, status — active / pending enrollment / enrollment link expired / deactivated — created, last sign-in, live-session count) with per-row controls and the acting owner's quota chip. Owner-only end to end: any other role gets 403 on the page and on every write; the sidebar shows the "Admin accounts" item to owners only.
- **Create an admin** (`POST /admin/admin-accounts`): email + display name + role. The row starts with an unknowable placeholder password hash and no TOTP secret, so it cannot sign in. The response shows a **single-use enrollment link** once (256-bit token, only its SHA-256 stored, 24 h TTL). The owner never sees the new admin's password or TOTP secret.
- **Enrollment** (`GET`/`POST /admin/enroll/{token}`, outside the session gate): the new admin sees their own TOTP secret (base32 + `otpauth://` URI), sets their own password, and confirms with a 6-digit code. Completion stores the Argon2id hash and the AES-256-GCM-encrypted secret, consumes the link, and writes an audit row. Per-IP throttled; the page is `no-store`.
- **Re-issue enrollment link** for an account that has not completed enrollment (lost or expired link).
- **Deactivate / reactivate** (`is_active`). Deactivation revokes every live session of the target in the same transaction and voids any pending enrollment link. Admin accounts are never hard-deleted.
- **Change role** (owner / admin / moderator / read_only). Revokes the target's live sessions in the same transaction (`docs/05` § Admin Session Cookie: "any change to `admin_users.role` rotates the affected admin's session cookies").
- **Last-owner protection**: a deactivation or demotion that would leave zero active owners is refused, race-safe (the active-owner rows are locked `FOR UPDATE` inside the mutation transaction).
- **Every account action writes one `admin_actions_log` row** in the same transaction; no password, password hash, TOTP secret, enrollment token or token hash reaches any column or log line.
- **Rate cap**: 10 account actions per acting owner per trailing hour, counted from `admin_actions_log` (the shipped per-surface limiter pattern), independent of the 20/h destructive budget.
- **Production guard**: until WebAuthn enrollment ships, creating an admin or re-issuing a link is refused unless `ktor.environment` is `test` / `dev` / `development` / `staging` (`docs/05`/`docs/07`: WebAuthn is mandatory before a second admin onboards). Declared as an explicit deferral requirement, tracked by #707.
- **Flyway `V48__admin_users_enrollment.sql`**: two nullable columns on `admin_users` (`enrollment_token_hash`, `enrollment_expires_at`), a both-or-neither CHECK, and a partial unique index on the token hash. No new table, so the `admin_app` grants need no re-run.
- **Mockup board**: new frame 24 "Admin accounts" (built from frame 14/12 idioms) + README inventory; frame counts move from 25 to 26.

## Capabilities

### New Capabilities
- `admin-account-management`: the owner-only admin-account surface: listing, create + enrollment link, enrollment completion, re-issue, deactivate / reactivate, role change, last-owner guard, session revocation, audit rows, rate cap, production guard, V48 schema.

### Modified Capabilities
- `admin-panel-scaffold`: "Shared base layout template exists and is extended by admin pages" — the Sistem group gains the owner-only "Admin accounts" nav item.
- `admin-login`: "Login form GET renders the unauthenticated login page" gains the `?enrolled=1` notice; "Login POST verifies Argon2id password and TOTP …" rewords the `totp_secret_missing` scenario (a pending account is now its normal case — behavior unchanged); "Session middleware validates the cookie …" and "CSRF middleware validates X-CSRF-Token …" add `/admin/enroll/{token}` to their exemption lists.
- `admin-panel-scaffold`: "Authenticated admin responses are never stored by the browser" — six ungated routes (the two enrollment routes set their own `no-store`); "Admin static asset URLs carry a content version" — the enrollment routes join the `Cache-Control` exception sentence.

## Impact

- **Code:** new `backend/ktor/.../admin/adminaccounts/` (`AdminAccountRepository` — list + transactional mutations + enrollment; `EnrollmentTokens` — token mint/hash; `AdminAccountValidation`), `admin/routes/AdminAccountsRoute.kt` (owner surface), `admin/auth/AdminEnrollmentRoutes.kt` (ungated enrollment), `admin/ratelimit/AdminAccountActionRateLimiter.kt`; `AdminRoleGate.requireOwner`; `AdminAuditLogger` account methods; `AdminModule.kt` wiring.
- **Templates:** new `admin-accounts.peb`, `admin-accounts-table.peb`, `enroll.peb`; `layout.peb` (owner-only nav item); `login.peb` (post-enrollment banner).
- **Schema:** `V48__admin_users_enrollment.sql`. Grants: none (`admin_app` already has table-level SELECT/INSERT/UPDATE on `admin_users` and `admin_sessions`).
- **Docs:** `docs/05` § Admin Users Schema (enrollment columns + flow; WebAuthn gate narrowed to production) + § Rate Limiting key table, `docs/07` § Core Features + Layer 2 (Admin Accounts, production guard), `docs/11` § 3.6 (the enrollment page's own `no-store`), `dev/scripts/admin-bootstrap/README.md` (bootstrap stays for the first owner only), `dev/mockups/` board + README, frame counts in `CLAUDE.md` / `openspec/project.md`.
- **Invariants:** admin sessions keep `csrf_token_hash` (session revocation only sets `revoked_at`); admin-user FKs unchanged (no hard delete, so `ON DELETE SET NULL` / `NO ACTION` never fire); Redis hash-tag key `{scope:rate_admin_enroll}:{ip:<hash>}` via `tryAcquireByKey` + `rateLimitIpHash`; parameterized JDBC only; Pebble autoescape on every value.
- **Out of scope:** WebAuthn enrollment and the own-account security page (frame 14); password / TOTP reset for an already-enrolled admin (recovery stays the bootstrap path); email change; QR rendering of the `otpauth://` URI (no QR dependency; manual entry).
