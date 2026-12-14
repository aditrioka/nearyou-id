## Context

`admin_users` (V16) holds every admin: `email` (UNIQUE), `display_name`, `password_hash` (Argon2id), `totp_secret_encrypted` (AES-256-GCM, admin UUID as AAD), `role` (`owner`/`admin`/`moderator`/`read_only` CHECK), `is_active`. V18 seeds the `system` sentinel actor (`is_active = FALSE`, `read_only`) that worker audit rows attribute to. The first owner comes from `dev/scripts/admin-bootstrap/`; nothing in the panel writes `admin_users`.

The session gate (`AdminAuthProvider`) re-reads `admin_users.is_active` and `role` on every request, so a deactivated admin is already locked out at their next request and a role change already takes effect live. What is missing is the write surface itself, its audit trail, explicit session revocation (so a reactivation cannot revive old sessions and a role change rotates sessions per `docs/05` § Admin Session Cookie), and the last-owner guard.

The mockup board has no frame for this surface. Frame 14 (Account security, "Usulan") is the admin's *own* credentials page and stays out of scope.

## Goals / Non-Goals

**Goals:** owner-only create (with a self-service enrollment link), deactivate/reactivate, role change; last-owner guard; same-transaction session revocation and audit row; per-surface rate cap; no hard delete; no secret ever shown to the owner or written to a log/audit column.

**Non-Goals:** WebAuthn (frame 14, `docs/07` Layer 2); password/TOTP reset for an enrolled admin; email change; QR codes; a self-service "my sessions" page.

## Decisions

**D1 — Credential handover is a single-use enrollment link, not a one-time credential display.** The owner submits email + display name + role. The row is inserted with `password_hash` = Argon2id of a discarded random 32-byte secret (well-formed PHC string, the V18 precedent, so `PasswordHasher.verify` returns false instead of throwing) and `totp_secret_encrypted = NULL`. The response shows `https://<host>/admin/enroll/<token>` once. The new admin sets their own password and TOTP. Rejected alternative: display a generated temp password + TOTP secret to the owner — the owner would hold the new admin's credentials with no rotation path (there is no password-change feature). Residual risk: the owner could open the link themselves; the enrollment audit row records the completing IP + user agent.

**D2 — Token storage: two nullable columns on `admin_users`, not a new table (V48).** `enrollment_token_hash TEXT` (SHA-256 hex of the 32-byte SecureRandom token, base64url in the URL) and `enrollment_expires_at TIMESTAMPTZ`, with `CHECK ((enrollment_token_hash IS NULL) = (enrollment_expires_at IS NULL))` and `CREATE UNIQUE INDEX admin_users_enrollment_token_idx ON admin_users (enrollment_token_hash) WHERE enrollment_token_hash IS NOT NULL` (no `NOW()` in the predicate). A new table would need a new `admin_app` grant line and a staging re-provision; columns inherit the existing table-level grant. TTL 24 h. Re-issue overwrites both columns, so the previous link dies.

**D3 — The TOTP secret is minted per enrollment-page render and round-trips encrypted.** `GET /admin/enroll/{token}` generates a fresh 160-bit secret, shows it (base32 + `otpauth://totp/NearYou%20Admin:<email>?secret=…&issuer=NearYou%20Admin&algorithm=SHA1&digits=6&period=30`) and embeds `AesGcmCipher.encrypt(secret, key, adminUuid)` as a hidden field. `POST` decrypts it (GCM authentication rejects any tampered or other-admin value), verifies the 6-digit code with `TotpVerifier`, and stores the same ciphertext. So `GET` writes nothing, and `admin_users.totp_secret_encrypted` stays NULL until completion — the login flow's existing `totp_secret_missing` path keeps a pending account out without any login change. Reloading the page shows a new secret; the POST always carries the one that page displayed.

**D4 — Completion is a single conditional UPDATE.** `UPDATE admin_users SET password_hash = ?, totp_secret_encrypted = ?, enrollment_token_hash = NULL, enrollment_expires_at = NULL WHERE id = ? AND enrollment_token_hash = ? AND enrollment_expires_at > NOW() AND is_active AND totp_secret_encrypted IS NULL`, plus the `admin_account_enrolled` audit row (actor = the enrolling admin) in the same transaction. Zero rows updated (a concurrent completion, an expiry, a deactivation, a re-issue) is the generic "link invalid or expired" answer. Argon2id hashing runs before the transaction, inside the login credential-check semaphore (`loginCredentialGate`, #532 D11) so enrollment cannot exceed the 2-concurrent-hash memory budget.

**D5 — The enrollment endpoint sits outside the session gate, CSRF-exempt, throttled, `no-store`.** Like `POST /admin/login` (admin-login D7) there is no session to bind a CSRF token to; the 256-bit path token is the capability, and `SameSite`/CSRF concerns do not apply to a request that must already know it. A per-IP limiter `{scope:rate_admin_enroll}:{ip:<rateLimitIpHash>}` 10 / 15 min via `RateLimiter.tryAcquireByKey` runs before any DB lookup (fail-open on Redis loss, the limiter's contract). Both responses set `Cache-Control: no-store` because the page shows a TOTP secret; this is the second admin-module `Cache-Control` outside the session gate, so `docs/11` § 3.6 is amended and `AdminCacheControlTest`'s reviewed ungated list gains the two routes. `Referrer-Policy: same-origin` (host-wide, #531) keeps the token out of cross-origin `Referer`s. Every invalid/expired/consumed/deactivated token gets the same 404 page (no state disclosure).

**D6 — Owner gate is a third `AdminRoleGate` function with a narrower set, not a new mechanism.** `requireOwner(call)` mirrors `requireOwnerOrAdmin`. The surface is owner-only end to end (the page lists every admin's email and live-session count). Order on writes stays CSRF → role gate → input validation → repository transaction (the shipped order).

**D7 — Last-owner guard locks the active owners.** Inside the mutation transaction: `SELECT … FROM admin_users WHERE id = ? FOR UPDATE` on the target, then, when the target is an active owner and the action would remove that (deactivate, or a role change away from `owner`), `SELECT id FROM admin_users WHERE role = 'owner' AND is_active ORDER BY id FOR UPDATE` and refuse when it returns ≤ 1 row. Two owners demoting each other concurrently serialize on the row locks; the second re-evaluates the `WHERE` against the committed row and sees one owner. Reactivation and promotion only add owners and need no check. Because the acting owner is itself an active owner, the guard only ever fires on a self-demotion or self-deactivation, which is exactly the "can't remove yourself as the last owner" rule.

**D8 — Same-transaction session revocation.** Deactivate and role change run `UPDATE admin_sessions SET revoked_at = NOW() WHERE admin_id = ? AND revoked_at IS NULL` in the mutation transaction and record the revoked count in `after_state`. Deactivation also clears the enrollment columns. When the target is the acting owner, the response sends them to `/admin/login` (`HX-Redirect` for htmx, 303 otherwise) with the session cookie cleared, since their own session is now revoked.

**D9 — Rate cap: `AdminAccountActionRateLimiter`, 10 per acting owner per trailing hour.** A fourth-or-later instantiation of the `DestructiveActionRateLimiter` audit-log-COUNT pattern over `admin_account_created`, `admin_account_enrollment_reissued`, `admin_account_deactivated`, `admin_account_reactivated`, `admin_account_role_changed`, checked on the mutation's connection; the same ±1 soft-cap tolerance. 10/h matches the other low-volume restorative/administrative counters (expedite, trigger, referral grant). Independent of the 20/h destructive budget. `admin_account_enrolled` (written by the new admin) does not count. No-op outcomes (same role, already active, last-owner refusal, not found) write nothing and do not count.

**D10 — Production guard on create (declared deferral).** `docs/05` § Admin Users Schema and `docs/07` Layer 2 require WebAuthn before a second admin onboards; WebAuthn is not built. Create (and therefore re-issue, which only applies to accounts create made) answers 403 with an explanatory message when `ktor.environment = production`. Dev/test/staging create freely. Lifting the guard is the WebAuthn change's job, which MODIFIES this requirement.

**D11 — Layering follows the admin-module precedent.** Route (parse/validate/gate/respond) → repository that owns the transaction and writes the audit row through `AdminAuditLogger`'s connection-sharing methods (`ReservedUsernamesRepository`, `UserModerationRepository`). Not a new pattern; no Pattern Registry amendment.

**D12 — Input normalization.** Email: trimmed, lowercased, ≤ 320 chars, exactly one `@` with non-empty sides and no whitespace/control characters; duplicate check is `lower(email) = ?` so a mixed-case bootstrap row still collides. Display name: trimmed, 1–100 chars (VARCHAR(100)), no control characters. Role: one of the four CHECK values. Password: 12–1024 chars (1024 = the login field cap), must equal the confirmation. Invalid input is a 400-class in-band message with no write.

**D13 — Audit row shapes.** `target_type = 'admin_user'`, `target_id` = the target UUID. `before_state`/`after_state` carry only `{email, display_name, role, is_active}` subsets plus `sessions_revoked` / `enrollment_expires_at` where relevant. The token, its hash, the password, the hash and the TOTP secret never appear. The `system` actor (`SYSTEM_ACTOR_ID`) is excluded from the listing and is "not found" to every mutation.

## Risks / Trade-offs

- [Owner can self-complete an enrollment link] → audit row records the completing IP/UA; WebAuthn (D10) closes this before production multi-admin.
- [Token in URL lands in proxy/Cloud Run request logs] → 24 h TTL, single use, voided by re-issue/deactivation; `CallLogging` logs the route template only (#522).
- [Soft rate cap can over-admit by one under concurrency] → same accepted trade-off as every audit-log-count limiter (design D1 of `admin-destructive-action-rate-limit`).
- [Manual base32 entry instead of a QR code] → acceptable for a handful of admins; a QR needs a new dependency.

## Migration Plan

`V48__admin_users_enrollment.sql` is additive (nullable columns, CHECK holds for existing rows, partial index). Staging picks it up on the branch deploy (operator-approved, migration-bearing). Rollback = leave the columns (no reader outside this feature).

## Open Questions

None (D1, D3/D10 and the mockup frame were operator decisions routed through the hub).
