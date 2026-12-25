# 07 - Operations: Admin Panel

Internal operational tooling for NearYouID: admin panel stack, feature surface, multi-layer security model, database access pattern. Related: `04-Architecture.md` (infrastructure), `05-Implementation.md` (admin-related schemas), `06-Security-Privacy.md` (moderation policies), `08-Roadmap-Risk.md` (build phase 3.5 timeline).

> **Status (2026-06-06).** The Admin Panel is **PARTIALLY BUILT**. The `:backend:ktor` `admin` package mounts `/admin/*` (Pebble templating + HTMX client + vendored static assets + shared base layout). Shipped:
>
> - **Admin #3 `admin-login-argon2-totp`** — Argon2id + TOTP login → `__Host-admin_session` cookie + per-session CSRF gate; lifted the Admin #2 `KTOR_ENV != "production"` mount guard, so `/admin/*` is session-middleware-gated in all environments.
> - **Admin #4 `admin-actions-log-viewer`** — read-only `admin_actions_log` audit-trail viewer.
> - **Admin #5 `admin-suspend-unban-user-action`** — the panel's FIRST state-changing action: server-fixed 7-day suspend + manual unban under `/admin/users`; role-gated (`owner`/`admin`/`moderator`; permanent-ban unban `owner`/`admin` only), CSRF-gated, one immutable `admin_actions_log` row per applied action (atomic); suspend inserts a sanitized `account_action_applied` notification.
> - **Admin #6 `admin-report-queue`** + its in-row write-back **`admin-report-queue-resolution-actions`**, and the read-only **`admin-rejected-identifiers-viewer`** — full shipped surfaces in § Core Features; the rejected-identifiers manual-clear half is deferred to `admin-rejected-identifiers-clear-action`.
>
> Admin schema (V16 `admin-schema-bootstrap`, PR #107) is shipped; the lint invariants (`csrf_token_hash` required, admin-FK `ON DELETE SET NULL`) ARE Detekt-enforced. **What remains DESIGN**: `admin.nearyou.id` separate-Cloud-Run-service + IAP/Cloud Armor deployment (Phase 3.5 deployment task #2); a per-admin destructive-action rate limiter (deferred per `docs/08-Roadmap-Risk.md` § Pre-Launch + the Admin #5 design D11); the remaining § Core Features business features (full User Management search/profile/history page, Operational Dashboard, etc.) — those per-feature blocks stay forward-looking until each lands in its own change.
>
> The § Deployment Runbook and § Secret Management Runbook sections below ARE shipped — battle-tested against real Cloud Run incidents (PR #54) — and remain canonical.

---

## Admin Panel — DESIGN

### Stack

- Ktor server-side + Pebble/Freemarker + HTMX
- Module `admin-panel` with routes `/admin/*`
- Host: **separate subdomain** (`admin.nearyou.id`), NOT a path on the main service — reduces attack surface discovery. **Status 2026-10-03: not yet** — `/admin/*` is served by the single Cloud Run service on the API host (`api-staging.nearyou.id/admin/*`); the separate service + IAP (Open Decision #13) is unprovisioned ([`dev/audits/2026-10-03-architecture-review/REPORT.md`](../dev/audits/2026-10-03-architecture-review/REPORT.md) § 3).
- SSL/TLS via Cloudflare managed (zone-wide)
- Build time estimate: 2-3 weeks for MVP

### Data Access Pattern

The admin Ktor module connects to Supabase Postgres as a dedicated scoped DB role (`admin_app`), connection string in GCP Secret Manager (`admin-app-db-connection-string`), distinct from the main API's credentials. `Application.kt` mounts `admin(...)` on its own small pool (3 connections) built from that slot (env `ADMIN_APP_DB_CONNECTION_STRING`, a libpq URI); every environment except local dev/test refuses to boot without it, dev/test fall back to the main pool with a WARN (#546). Collaborators the main module builds and passes in (CSAM takedown service, data-export worker) keep the main pool:

- Row-level read/write on operational tables (`users`, `posts`, `post_replies`, `reports`, `moderation_queue`, etc.; SELECT + INSERT only on `admin_actions_log`); on `csam_detection_archive` only the Kominfo-stamp columns (column-level grants), since the CSAM list/detail/decrypt reads run on the main pool
- No DDL (schema changes only via Flyway through the dedicated migration service account)
- No DELETE / UPDATE / TRUNCATE on `admin_actions_log` — immutable at two layers: the role (`REVOKE` in the grants file) and, for every role's DML including the table owner's, the V43 triggers `admin_actions_log_immutable` + `admin_actions_log_no_truncate` (`P0001 admin_actions_log is append-only`). Only the table owner — the migrator (`postgres` on Supabase), bound to the pre-deploy migrate job and never to a serving container — keeps DDL (`DISABLE`/`DROP TRIGGER`, `ALTER TABLE`) and, on Supabase, `SET session_replication_role = replica` (allowed by `supautils`; the `set_config()` form is refused). Since #657 the main API runs as `main_app`, which owns nothing and is refused both (42501, `MigrationV47SmokeTest`); application code never issues either (source-scanned in `MigrationV43SmokeTest`). Break-glass for an approved purge (retention is 1 year minimum) is the owner's `ALTER TABLE admin_actions_log DISABLE TRIGGER …` in a reviewed one-off, re-enabled right after. Staging/production smoke teardowns still leave audit rows and deactivate temp admins (`is_active = FALSE`) instead of deleting them.
- Decrypt on `csam_detection_archive.encrypted_metadata` only via an admin-panel-only Ktor helper that pulls `csam-archive-aes-key` from GCP Secret Manager and audit-logs every decrypt

Direct SQL console access is never exposed to admin users — every administrative DB change goes through the Ktor admin module.

**Role provisioning (operational, not Flyway-managed).** The `admin_app` per-table grants + `REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log` are single-sourced in [`dev/scripts/admin-app-grants.sql`](../dev/scripts/admin-app-grants.sql) and applied out-of-band: Supabase is the canonical surface for role permissions, and a Flyway `REVOKE ... FROM admin_app` would fail the integration-test Postgres (`admin_app` is absent when Flyway runs on a fresh test database). Provision via the idempotent [`dev/scripts/provision-admin-app-staging.sh`](../dev/scripts/provision-admin-app-staging.sh) — Cloud Run Job; applies the grants file (enumerated per-table grants on base tables + views); role is `LOGIN`; no `ALTER DEFAULT PRIVILEGES`; no `BYPASSRLS`. The backend test harness applies the same file to a test `admin_app` role and runs every admin route suite through it, so a table the admin module touches without a grant fails CI — a new table needs its line in the file, then a re-run here. **Staging:** done 2026-05-17 (PR [#109](https://github.com/aditrioka/nearyou-id/pull/109)), re-applied 2026-12-12 for #546 (the V23–V42 table grants + CSAM column grants, via the Supabase MCP in one transaction); connection string at `staging-admin-app-db-connection-string` (the one slot the service binds, readable by its runtime SA) + 3 companion slots. **Production:** same script with `PROJECT_OVERRIDE=nearyou-production` + slot overrides; create the prod password slot first (it fail-fasts if absent). Precondition for any production admin code path writing `admin_actions_log`.

### Core Features

- **Report Queue** — **SHIPPED**. Triage viewer (Admin #6 `admin-report-queue`): `GET /admin/reports` — `reports` plus one representative `moderation_queue` row (`LEFT JOIN LATERAL`, never an `admin_flag` row: flags are triaged on the Moderation Queue); keyset-paginated newest-first; composable parameterized filters (status / target_type / reason_category / trigger / `from`–`to` date range / "post has edit history" — `has_edit_history=true` keeps only reports on posts with a `post_edits` row, `admin-report-queue-has-edit-history-filter`, #191); HTML-escaped HTMX render + plain-`GET` fallback; per-row deep-link to the `/admin/users` suspend/unban surface (offending user resolved by `target_type`). In-row resolution (SHIPPED, `admin-report-queue-resolution-actions`): `POST /admin/reports/{id}/resolve` (decision `actioned`/`dismissed` — bookkeeping) + `POST /admin/moderation-queue/{id}/resolve` applying the named enforcement atomically — **Hide/Dismiss** = `is_auto_hidden` toggle on post/reply; **Suspend** = the shipped 7-day suspend; **Ban** = permanent, owner/admin tier only; **Shadow ban** = `is_shadow_banned`, no user notification (stealth invariant) — CSRF + role-gated, one immutable `admin_actions_log` row per action, idempotent re-resolution. **Keep** on a `user` / `chat_message` target (no content flag to toggle) dismisses the queue row with no enforcement (`admin-moderation-queue-viewer`).
- **Moderation Queue** — **SHIPPED** (`admin-moderation-queue-viewer`, frame 4c): `GET /admin/moderation-queue` — every `moderation_queue` row, report-backed or not, so report-less rows (Layer-3 OpenAI moderation, trigger `perspective_api_high_score`; Layer-2 UU ITE keyword match, `area_spam`, login-source-spread `anomaly_detection`, `admin_flag`) are reviewable; excludes `username_flagged` (own oversight surface) and `csam_detected` (CSAM log). Keyset-paginated newest-first; filters status / trigger / target_type; per-row target state (visible / auto-hidden / deleted / redacted / gone), report count, writer notes, deep-links to the user, edit-history and chat-redaction surfaces. Pending rows resolve in-row through the same `POST /admin/moderation-queue/{id}/resolve` as the Report Queue (same CSRF, role gate, destructive-action cap, ban tier and `admin_actions_log` row). Dashboard quick-link card shows the pending count and oldest-pending age. **Flag for review** (`admin-flag-for-review`): `POST /admin/moderation-queue/flag` is the only writer of `admin_flag` rows. Write roles may flag a post, reply or user; a chat message needs owner/admin. A required note of 1–500 characters goes in. A pending flag is a no-op and a resolved one reopens. It is capped at 30 flags per admin per hour, separate from the destructive budget, and audited as `moderation_queue_flagged` (keyed to the queue row, `after_state.user_id` = the account the target belongs to). It enforces nothing and notifies no one. Entry points: the flag card on this page (bare ids), the user profile's Actions card, the post edit-history page and the chat redaction page.
- **User Management**: search by username/ID hash, profile + history, actions (warning, suspend 7 days via `suspended_until`, ban, shadow ban, unban, and Flag for review into the Moderation Queue). No direct username editing (handled per Premium Username Change Oversight below).
- **Hard Delete Queue** — **SHIPPED** (`admin-hard-delete-queue`, frame 15): `GET /admin/deletion-requests` — read-only, keyset-paginated **soonest-deadline-first**, `q` (username/UUID) + `source`-filterable list of accounts pending hard-delete (`deletion_requests` rows with `executed_at IS NULL AND cancelled_at IS NULL`), with a per-row countdown to the scheduled deadline; served by the existing `deletion_requests_scheduled_idx` partial index (no migration); HTML-escaped HTMX render + plain-`GET` fallback; identity-only PII (username deep-links to `/admin/users?q=`; the `users` JOIN tolerates a soft-deleted target, FK-guaranteed present via `ON DELETE CASCADE`). Plus a manual **expedite** write (`POST /admin/deletion-requests/{id}/expedite`; `owner`/`admin` + CSRF-gated, **required reason**, `hx-confirm` guard, rate-limited **10/admin/hour** on a distinct counter independent of the 20/hour destructive budget): it advances `scheduled_hard_delete_at` to `NOW()` so the **existing daily hard-delete worker** erases the account on its next run — the admin *schedules*, the worker *executes* (no synchronous tombstone/cascade in the route) — and writes one immutable `deletion_request_expedited` audit row, all in one transaction; rejected (no mutation, no audit row) for any already-executed / cancelled / already-due / unknown target. For UU PDP right-to-erasure oversight + support "delete me now" requests.
- **Data Export Queue** — **SHIPPED** (`admin-data-export-queue`, frame 16): the user-facing **producer** is `account-data-export` (`POST`/`GET /api/v1/account/export` + the OIDC `/internal/data-export-worker` gathers the § Data Export Scope Matrix (`06-Security-Privacy.md`), packs a JSON+CSV ZIP, uploads to R2 (24h signed URL), and delivers via the `data_export_ready` notification (the Resend email is skipped: the server stores no address); `data_export_requests` table, V30). The **admin surface** is `GET /admin/data-exports` — a keyset-paginated, **newest-`requested_at`-first**, `status` + `q` (username/UUID)-filterable list joined to `users` for the requester username, with the five DB statuses surfaced as **QUEUED / RUNNING / DELIVERED / EXPIRED / FAILED** and a delivered-via cell (the in-app notification) on `ready`; served by the existing `data_export_requests` indexes (no migration); HTML-escaped HTMX render + plain-`GET` fallback; **identity-only PII** — status only, never the archive contents / `r2_object_key` / signed URL (username deep-links to `/admin/users?q=`). Plus a manual **trigger** write (`POST /admin/data-exports/{id}/trigger`; `owner`/`admin` + CSRF-gated, **required reason**, `hx-confirm` guard, rate-limited **10/admin/hour** on a distinct counter independent of the 20/hour destructive budget): for a `failed`/`pending` row the scheduler missed, it re-enqueues where needed and drives the **producer's single-request pipeline** (one export path, two callers — not a second export path) so a stalled job delivers immediately, and writes one immutable `data_export_triggered` audit row in one transaction; a `processing`/`ready`/`expired`/unknown target (or a one-active-index collision on re-enqueue) is a benign idempotent no-op (no mutation, no audit row). For UU PDP 7-day-SLA accountability + support "where's my export?" triage. [#361](https://github.com/aditrioka/nearyou-id/issues/361) closed.
- **Operational Dashboard**: DAU/MAU, posts/hour, signups/hour, reports/hour, top 10 active cities, error rate (Sentry widget), anomaly spike alert, DB size trend, subscription source breakdown (paid vs referral), Realtime cost per MAU, refresh token reuse detection log, attestation failure rate, **CSAM detection events**, **Amplitude funnel embed**, health check status, RevenueCat webhook signature fail count, email delivery rate (Resend), `rejected_identifiers` insert rate, age gate rejection rate
  - **Status:** the read surface is shipped as `GET /admin/` (`admin-operational-dashboard`).
    - **#296 shipped:** posts / signups / reports per 24 h with per-hour sparklines, the age-gate rejection count, the `rejected_identifiers` card, top 10 cities over 7 days, and the current DB size.
    - **`admin-dashboard-unblocked-widgets` shipped:**
      - DAU / MAU, counted as distinct users with a sign-in or session refresh (`refresh_tokens`). It is not a Redis read: the Redis session keys are 1 h timeline caps.
      - Health check: the same in-process probes as `/health/ready`.
      - Refresh-token reuse hits in 24 h, derived from the reuse revoke trace.
      - Premium users split paid / referral, by the source of each user's latest purchase, renewal or grant event (`subscription_events`).
      - DB-size trend: average daily growth over 7 days, from `db_size_snapshots` (V49). The daily retention worker writes one reading per UTC day. `admin_app` needs its SELECT line from `dev/scripts/admin-app-grants.sql`; until that is applied, the row is omitted.
    - **Still deferred, tracked in [#303](https://github.com/aditrioka/nearyou-id/issues/303):** Sentry, Amplitude, the anomaly banner (image delivery), Realtime cost, attestation, CSAM events, RevenueCat signature failures, and Resend.
- **Moderation Actions Log**: immutable, kept without an end date, filter by admin/target/action. Reads `admin_actions_log`. Readable by every admin role, except that the state of owner/admin-restricted action types (`admin_chat_redaction`) is shown to owner/admin only.
- **Post Edit History**: full access via post detail page (reads `post_edits`); the page's one control, Flag for review, posts to the Moderation Queue flag route
- **Shadow Ban**: flag `is_shadow_banned`, enforced via views
- **Block User Registry** (read-only, for dispute resolution) — **SHIPPED** (`admin-block-registry`, mockup frame 12): `GET /admin/blocks` — search block pairs in `user_blocks` by username or user ID on either side; keyset-paginated newest-first over `(created_at, blocker_id, blocked_id)`; per-row bidirectional-block indicator (`EXISTS` reverse-pair); usernames deep-link to the per-user profile page `/admin/users/{id}` (#612); HTML-escaped HTMX render + plain-`GET` fallback; any authenticated admin role; strictly read-only (no create/remove block, no `admin_actions_log` write, no notification — enforcement stays in the product path via the bidirectional NOT-IN join). A `(created_at DESC, …)` keyset index is deferred until cardinality warrants it ([follow-up](https://github.com/aditrioka/nearyou-id/issues?q=label%3Afollow-up)).
- **Referral Manual Grant Path** — **SHIPPED** (`admin-referral-manual-grant`, frame 19): `GET/POST /admin/referral-grants` — for support tickets where the automated gate false-negatives a legitimate referral. Lookup (username/UUID) shows premium/subscription + referral context; the grant dispatches a 1-week promotional Premium entitlement via the existing `ReferralEntitlementGranter` RC port (stacking `GREATEST(current_entitlement_end, NOW()) + 7d`; fail-soft when RC is unconfigured; soft-deleted targets rejected) and writes **one immutable `admin_actions_log` row (`action_type = 'referral_manual_grant'`)** as the authoritative record. Premium activation + the `subscription_events` row stay owned by the existing GRANT **webhook echo** (`source='referral'`) — the admin path writes **neither** directly, and deliberately does **NOT** write `granted_entitlements` (counts against neither the inviter's 5-referral lifetime track nor the single lifetime inviter reward — support-desk remedy, not a referral-system action). `owner`/`admin` + CSRF-gated, required ticket reason, `hx-confirm`, rate-limited **10/admin/hour** on a distinct restorative counter; past grants render in a keyset-paginated viewer over the audit log.
- **Attestation Fallback Review**: manual review queue for legitimate users whose attestation failed
- **CSAM Detection Log Viewer**:
  - Search + filter CF email-notified events archived in `csam_detection_archive`
  - **Admin-triggered handler invocation** — primary MVP path for the downstream auto-action: admin pastes the matched URL / image_id from the CF email notification into `POST /admin/csam/takedown` (`owner`/`admin` + CSRF-gated), which triggers the fixed-policy handler **in-process via the shared `CsamDetectionService`** — the same sink as `/internal/csam-webhook`'s admin-session path, which remains the *external* admin-authenticated contract (no same-process HTTP self-call). Handler: hard-delete post, permanent ban + token_version bump, cascade-delete of the user's other posts, encrypted metadata archival (AES-256-GCM), Kominfo report queue. Audit-logged with full `before_state`/`after_state`.
  - Review unblock requests (CF-provided review path surfaced here)
  - File-to-Kominfo workflow (track `kominfo_report_id` on the archive row)
  - Once the Phase 2+ Cloudflare Worker auto-forward path is enabled, Worker-triggered events appear alongside admin-triggered ones; filter `source = 'cf_worker'` vs `'admin_manual'`
- **Subscription Grace Monitor** — **SHIPPED** (`admin-subscription-grace-monitor`, frame 18): `GET /admin/subscriptions/grace` — read list of users in `subscription_status = 'premium_billing_retry'` (the RevenueCat 7-day billing-retry grace), each row surfacing store/platform, the current-streak retry-since, the latest webhook event, and an already-expedited indicator; keyset-paginated newest-retry-first, composable `q` (username/UUID) + `store` filters, in-window count summary; index-served by the existing V2 partial index `users_subscription_idx` (no migration); any authenticated admin role reads; HTML-escaped HTMX render + plain-`GET` fallback; identity-only PII (username deep-links to `/admin/users?q=`). Plus a manual **expedite** bookkeeping write (`POST /admin/subscriptions/grace/{user_id}/expedite`; `owner`/`admin` + CSRF-gated; 20/hour-per-admin via a distinct `subscription_grace_expedite` counter on the audit-trail-as-ledger limiter, independent of the destructive budget; required support-ticket ref): it writes exactly one immutable `admin_actions_log` row and **does NOT mutate entitlement** — RevenueCat remains the sole source of truth (only an `EXPIRATION` event downgrades), so the before/after snapshots carry an identical `subscription_status`. For support tickets ("I was charged but premium stopped / the webhook is late"). The user-facing `subscription_billing_issue` notification already ships in the V10 catalog (webhook-emitted); this surface is admin-only.
- **Privacy Flip Monitor** — **SHIPPED** (`admin-privacy-flip-monitor`, frame 17): `GET /admin/privacy-flips` — list of users with `privacy_flip_scheduled_at IS NOT NULL`, classified per row as IN_WINDOW (`eval_instant < privacy_flip_scheduled_at` — the 72h downgrade window; while an account deletion is pending, the deadline is 30 days after the planned deletion, which is not a webhook bug) or OVERDUE (`privacy_flip_scheduled_at <= eval_instant` — past deadline but uncleared; a stuck-row / webhook-handler-bug signal surfaced beyond the canonical in-window predicate). Ascending keyset pagination over `(privacy_flip_scheduled_at, id)`; composable `status` (in_window/overdue) + `q` (UUID / exact username) filters; in-window-vs-overdue count summary (the OVERDUE total is the anomaly signal); index-served by the existing V2 partial index `users_privacy_flip_idx` (no migration); any authenticated admin role; HTML-escaped HTMX render + plain-`GET` fallback; identity-only PII (username deep-links to the `/admin/users?q=` lookup). For support tickets ("why is my profile still private / went public") and spotting webhook handler bugs (mass scheduling events, stuck rows past the deadline). The collection path is read-only. The in-panel **resolve** write is **SHIPPED** (`admin-privacy-flip-resolve`, resolved [#277](https://github.com/aditrioka/nearyou-id/issues/277)), replacing the out-of-band worker fix. `POST /admin/privacy-flips/{user_id}/resolve` is `owner`/`admin` + CSRF-gated, takes a **required reason**, has an `hx-confirm` guard, and is rate-limited at **10/admin/hour** on a distinct `privacy_flip_resolved` audit-ledger counter (independent of the 20/hour destructive budget). For one OVERDUE row (IN_WINDOW / already-cleared / unknown targets are a no-op), it re-checks `subscription_status` under the row lock. An exact `free` user gets the worker's flip applied (opt-in off + schedule cleared). Any premium-reading status, and a deleted account, only has the stale schedule cleared; the privacy opt-in is never reset. On a deleted account that opt-in keeps the posts hidden. Either branch writes one immutable `privacy_flip_resolved` audit row. Neither branch changes effective privacy. The worker itself now flips only `free` rows, so a premium-reading row (out-of-order webhook, [#606](https://github.com/aditrioka/nearyou-id/issues/606)) stays OVERDUE here for the resolve.
- **Chat Message Redaction**: admin-triggered write of `redacted_at` + `redacted_by` (atomicity CHECK couples the two; CSRF-token verified; `role IN ('owner', 'admin')` only) + `redaction_reason`, for severe violations (PII leak, doxxing). Audit-logged as `admin_chat_redaction`; affected conversation participants receive a `chat_message_redacted` notification; client renders redacted messages as user-facing "Pesan ini telah dihapus oleh moderator." The audit row's `before_state` keeps the original text. The audit-log viewer shows that state to owner/admin only; moderator/read_only see a placeholder (`admin-actions-log-viewer`). The reason field is visible to every role, so it states the violation and never quotes the message. The page also offers Flag for review (outside the redaction panel), which queues the message as `admin_flag` without redacting it.
- **Feature Flag Admin** — **PARTIALLY SHIPPED** (`admin-feature-flag-editor`, frame 20): `GET /admin/feature-flags` publishes single-flag writes to the Remote Config **Server template** (REST API against the `firebase-server` namespace + `If-Match` ETag concurrency — the Admin SDK can't publish the server template) for the flag/enum/integer surface (`image_upload_enabled`, `attestation_mode` enum, `search_enabled`, `perspective_api_enabled`, `premium_username_customization_enabled`, and the integers `premium_like_cap_override`, `premium_image_upload_cap_override` and `moderation_match_threshold`). Each write is owner/admin-role- + CSRF-gated, rate-limited (5/hour per admin, distinct from the 20/hour destructive cap), reason-required, value-validated, and audited as one immutable `feature_flag_toggled` row. The two content-moderation **wordlist** parameters (`moderation_profanity_list`, `moderation_uu_ite_list`) render **read-only** (count + version) on this page, each with an **"edit" link** to the dedicated wordlist editor. **Array-content editing SHIPPED** (`admin-moderation-wordlist-editor`, resolves [#305](https://github.com/aditrioka/nearyou-id/issues/305)): a per-list sub-surface (`GET /admin/feature-flags/wordlists/{list}` + `POST …` publish + `POST …/preview`) — searchable list, add-single (literal), bulk-CSV import (skips `#` comment + blank lines + duplicates with a report), and per-entry remove, all **staged into a previewed diff** (added/removed/resulting) before a single publish to the Server template via `RemoteConfigPublisher.publishServerStringList`. Owner/admin-role- + CSRF-gated (CSRF-before-role), reason-required, entry-normalized (trim, `Locale("id")` lowercase diacritics-preserved, dedup, per-entry ≤100 chars / list ≤10000), **empty-list-guarded** (an empty list would disable the layer + trip fallback), `If-Match`-concurrency-protected, rate-limited on a **distinct 10/hour-per-admin** bucket (separate from the 5/hour flag-toggle + 20/hour destructive caps), and audited as one immutable `moderation_wordlist_edited` row carrying a diff summary. Edits the Server template only (the Tier-3 repo `*.default.txt` + Tier-4 Secret Manager fallbacks stay on the quarterly legal-review path) and take effect after the ≤5-minute moderation cache TTL. The write seam lives in `:infra:remote-config` (`RemoteConfigPublisher`); no migration. **Operator-setup**: the existing `firebase-admin-sa` service account needs the Firebase Remote Config **write** IAM role on the bound project — until granted, a publish is refused with the "writes unavailable" message (graceful, never crashes). Without the credential itself the panel is read-only.
- **Rejected Identifiers Viewer** — read-only anti-abuse audit/triage half **SHIPPED** (`admin-rejected-identifiers-viewer`, PR #156): `GET /admin/rejected-identifiers` — keyset-paginated newest-first over `(rejected_at, id)`; composable `reason` / `identifier_type` / UTC-date filters; per-reason/per-type count summary (rejection-spike detection); hash-only PII discipline (surfaces only the one-way `identifier_hash`); any authenticated admin role. The **manual clear path** (remove a row for legitimate adult re-verification on support request) is **SHIPPED** (`admin-rejected-identifiers-clear-action`, resolved [#190](https://github.com/aditrioka/nearyou-id/issues/190)): `POST /admin/rejected-identifiers/{id}/clear` hard-deletes one row + writes one immutable `admin_actions_log` row (`rejected_identifier_cleared`, cleared row preserved in `before_state`), in one transaction; **owner/admin-only** + CSRF-gated + required reason + idempotent on not-found, rate-limited at a **dedicated 10 clears/admin/hour** cap (sourced from the audit trail — NOT the shared 20/hr destructive limiter, whose set is user-punitive; clearing is restorative). The per-row clear control renders only for owner/admin sessions. No migration. Replaces the prior out-of-band raw-SQL path.
- **Reserved Usernames Editor**:
  - Paginated list; filter by `source` (`seed_system` vs `admin_added`), search by substring
  - Add single entry (username + reason; source auto-set `admin_added`)
  - Bulk add via CSV upload (columns: username, reason); duplicates skipped with a report
  - Edit `reason` on `admin_added` rows (system-seed reason is read-only)
  - Remove only rows with `source = 'admin_added'`; `seed_system` rows blocked at the UI AND the DB trigger (belt-and-suspenders)
  - Every add/edit/remove writes an `admin_actions_log` row with `action_type` in `{'reserved_username_added', 'reserved_username_edited', 'reserved_username_removed'}`
  - Rate limit: 100 add/edit/remove per hour per admin
- **Premium Username Change Oversight**:
  - Read-only `username_history` viewer (filter by user, date range; search by old/new username) — **SHIPPED** (`admin-premium-username-oversight` + `admin-username-history-filters`): `q` (old/new handle substring), `user` (UUID, or the account's current handle, exact and case-insensitive) and `from`–`to` (UTC days, `to` inclusive), composed with AND, parsed leniently and kept across both "Load older" links
  - Surfaces `moderation_queue` entries with `trigger = 'username_flagged'` (profanity/UU ITE candidate rejections) for admin awareness + anomaly pattern detection
  - Resolution actions write back to `moderation_queue.resolution`: `accept_flagged_username` (override — candidate passes on re-submit) or `reject_flagged_username` (confirms the automated block); rate-limited 10/hour per admin; both write `admin_actions_log`
  - Manual release: force-release an old handle from the 30-day hold before `released_at` (edge case: impersonation complaint against a legitimately released handle); rate-limited 5/hour per admin, audit logged
- **Admin Accounts** — **SHIPPED** (`admin-account-management`, frame 24): `GET /admin/admin-accounts` — **owner-only** list of every admin account except the `system` actor (role, status Active / Pending enrollment / Enrollment link expired / Deactivated, last sign-in from the newest session, live-session count). Owner + CSRF-gated writes: **create** (email, display name, role) with a single-use **enrollment link** shown once (24 h; only the token's SHA-256 is stored), **re-issue** the link for an account that has not enrolled, **deactivate** / **reactivate**, **change role**, **reset sign-in** (for an admin who lost their passkey or authenticator app: deletes their passkeys, clears TOTP and password, ends their sessions and shows a new link), **sign out everywhere**. Deactivation and role change revoke the account's live sessions at once; accounts are never hard-deleted; the last sign-in-capable owner cannot be deactivated or demoted (row-locked guard). Rate-limited **10 account actions/owner/hour** on a distinct counter; one immutable `admin_account_*` audit row per action, never carrying a password, TOTP secret or token. The new admin opens `/admin/enroll/<token>` and sets their own password + TOTP (`admin_account_enrolled`). The writes that give access (create, re-issue, reactivate, change role, reset sign-in) need a sign-in at most 15 minutes old. An owner cannot reset or sign out their own account here. V48 adds the two enrollment columns.
- **Account security** — **SHIPPED** (`admin-account-security`, frame 14): `GET /admin/security`, for every role and only for the admin's own account. **Passkeys:** register (named, 1–60 characters), list, remove. Registering or removing one needs a sign-in at most 15 minutes old and ends the admin's other sessions; the last passkey cannot be removed where one is required. **Active sessions:** start, last activity, IP and browser of each live session, with **revoke** for the others. One audit row per action: `admin_passkey_registered`, `admin_passkey_removed`, `admin_session_revoked`. The page advises a second passkey while there is only one.

### Security (Defense in Depth)

**Decision to make in Pre-Phase 1**: IAP vs Cloud Armor + VPN. Primary recommendation is IAP (free, Google-managed); fall back to Cloud Armor if the workflow doesn't fit.

**Layer 1: Network (IAP primary)**:
- Separate Cloud Run service with Identity-Aware Proxy enabled
- IAP = Google-managed auth layer, allowlist specific Google accounts
- Free (IAP itself); Google Workspace NOT strictly required — IAP can allowlist individual Gmail addresses, Cloud Identity users, or Google Groups
- Zero-maintenance, strong auth

**Layer 1 fallback: Cloud Armor + VPN**:
- Cloud Armor WAF attached to Cloud Run
- Rules: GEO block allow only ID, deny other countries; rate limit 100 req/min per IP; OWASP rule set; bot signature block
- WireGuard/Tailscale VPN with static exit IP, Cloud Armor whitelist

**Layer 2: Application auth**:

- Admin identity in `admin_users`, `admin_webauthn_credentials`, `admin_webauthn_challenges` (5-min TTL ceremony state, consumed-guard against replay), `admin_sessions` — schemas in `05-Implementation.md`
- **Session cookie**: `__Host-admin_session`, Secure/HttpOnly/SameSite=Strict/Path=/, opaque 256-bit random token (SHA256 at rest); full mechanism + CSRF token flow in `05-Implementation.md`
- **CSRF protection**: every state-changing request carries an `X-CSRF-Token` header matching `admin_sessions.csrf_token_hash`; mismatch returns 403 + audit log `admin_csrf_violation`
- **Sign-in — SHIPPED** (`admin-account-security-passkeys`): email + Argon2id password, then a passkey (device or security key) once the account has one, else a TOTP code. With a passkey the TOTP code no longer signs in.
  - Rationale: TOTP is phishable (evilginx2 + fake login page); admins have destructive capability
  - **Required in production:** outside `test`/`dev`/`development`/`staging`, an admin without a passkey reaches only Account security and Logout until they register one
  - `ADMIN_WEBAUTHN_ORIGIN` is the exact origin admins use. Changing it makes every registered passkey useless. Unset or invalid: `event=admin_webauthn_unavailable` (ERROR) at startup, and nobody with a passkey can sign in
  - **Recovery:** sign in with a second passkey; else an owner's **Reset sign-in**; for the last owner, the SQL in `dev/scripts/admin-bootstrap/README.md`
  - A password that leaked shows as `admin_login_passkey_pending` without an `admin_login_success` after it. `event=admin_passkey_counter_regression` (WARN) can mean a cloned passkey
- **Panel enrollment — SHIPPED** (`admin-account-management`): later admins are created from `/admin/admin-accounts` and enroll through a single-use link (`/admin/enroll/<token>`: outside the session gate, CSRF-exempt, per-IP 10/15 min, `no-store`, Argon2id inside the login concurrency gate). The bootstrap script stays the path for the first owner and for recovery. In production a new admin's first session reaches only Account security until they register a passkey.
- **IP allowlist — SHIPPED, off by default** (`admin-ip-allowlist`). When on, every `/admin` route answers `403` to a client address outside the configured IPv4/IPv6 ranges, before the session gate, the login throttle and every handler. The admin-session path of `/internal/csam-webhook` is refused the same way; its Cloudflare Worker path never is. It is configured by the `admin-ip-allowlist` slot, never from the panel, and each change writes an `admin_ip_allowlist_changed` row to the audit log. Runbook, with the break-glass: § Secret Management Runbook → Admin IP allowlist.
- Session timeout 30 minutes idle (enforced via `admin_sessions.last_active_at`)
- **Login throttle — SHIPPED** (#532, `admin-security-headers-and-login-throttle`). Before any lookup or Argon2id verify, `POST /admin/login` passes:
  - a per-instance concurrency gate: 2 credential checks at once; anything waiting more than 2 s is shed;
  - per-IP 10/15 min;
  - per-email 5/15 min;
  - per-email lockout 20/24 h.

  `POST /admin/login/passkey` takes one more slot of the per-IP tier. A passkey sign-in keeps the password step's per-IP slot, so it costs one of the ten.

  Keys are listed in `05-Implementation.md` § Rate Limiting Layer 1. Only failures count (a successful login hands its slots back), so the `smoke-admin-*.sh` scripts' successful logins are free. The login smoke's one wrong-password POST per run still counts against the test email, and its phantom POST against the IP. So run it at most 5× per 15 min and **20× per 24 h** per test email. The 21st run in a day is 429'd on every step, including its successful login, until the oldest failure ages out or you use the break-glass below.

  A throttle returns 429 + `Retry-After` plus a banner, and a WARN `event=admin_login_throttled axis=<ip|email|email_lockout|concurrency>` in Cloud Logging. It fails open if Redis is down; the gate stays in force. The IP tier holds only while the origin-secret check is wired (§ Secret Management Runbook → Cloudflare origin secret); with the slot unset it is spoofable, so the email tiers and the gate are the bounds that always hold.

  **Break-glass when the operator's own address is locked out** (anyone who knows it can do this until IAP):
  1. Compute `h=$(printf %s "$EMAIL" | openssl dgst -sha256 -binary | openssl base64 -A | tr '+/' '-_' | tr -d '=')`.
  2. `DEL` `{scope:rate_admin_login}:{email:$h}` and `{scope:rate_admin_login_lockout}:{email:$h}`, plus `{scope:rate_admin_login}:{ip:$ih}` if the IP tier tripped, in the Upstash console. Compute that hash with `ih=$(printf %s "$IP" | openssl dgst -sha256 -r | cut -c1-16)`; this equals `IpHasher`, the first 8 digest bytes as hex. For an IPv6 address, hash its /64 instead: expand `::` to zero groups first, keep the first four groups lowercase without leading zeros (an all-zero group is `0`), then append `:0:0:0:0/64` (`2001:0DB8:1:2::5` → `IP=2001:db8:1:2:0:0:0:0/64`; `2001:db8::1:2:3:4` → `IP=2001:db8:0:0:0:0:0:0/64`; `rateLimitIpHash`, #620). An IPv4-mapped `::ffff:a.b.c.d` uses the plain `a.b.c.d`.
  3. If the attacker keeps re-filling the bucket, rotate the admin's `admin_users.email`. This is a human-gated DB write, and it orphans their keys.
- **Security response headers — SHIPPED** (#531). Every response carries the same set, attached host-wide at `CallSetup` because a path-prefix check is bypassable through router normalisation:
  - CSP `default-src 'self'; script-src 'self'; style-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'`;
  - `X-Frame-Options: DENY`;
  - `nosniff`;
  - `Referrer-Policy: same-origin`;
  - HSTS 1 y.

  Panel JS lives in the vendored `admin/static/admin.js`, and htmx is configured not to inject styles, eval, re-run swapped scripts or cache page snapshots in `localStorage`.
- **`Cache-Control: no-store` on authenticated admin responses — SHIPPED** (#660). The admin session gate adds it on its success path, so it covers every handler response behind the gate: pages, HTMX fragments, handler 4xx/5xx and the logout redirect. After logout, Back reaches the server (302 to login) instead of replaying the previous admin's page from the HTTP cache. Back/forward-cache handling of `no-store` pages varies by browser, so `admin.js` also reloads any admin page restored from that cache. The login page, the bare `/admin` redirect and `/admin/static/*` keep their caching, and the JWKS keeps `public, max-age=3600`. The layout links the static assets by content-versioned URLs (`?v=<first 12 hex digits of the SHA-256>`, #671), so a deploy that changes `admin.js` or `admin.css` gets a new URL past the browser and Cloudflare caches while unchanged assets stay cached. A request whose `v` is not the asset's current version (a rollout race between revisions) is answered `no-store`, so no cache keeps the mismatch. A revision from before this change has no such guard, so after its first rollout, or a rollback past it, purge `/admin/static/*` in Cloudflare if an admin sees a stale asset. `AdminCacheControlTest` walks every admin route and pins the seven routes allowed outside the gate: the four above, the enrollment link's `GET`/`POST /admin/enroll/{token}`, which set their own `no-store` (the page shows a TOTP secret), and `POST /admin/login/passkey`.
- Rate limit destructive actions: 20/hour per admin
- Rate limit feature flag toggle: 5/hour per admin (high-impact action)
- All actions auditable to `admin_actions_log` (schema canonical in `05-Implementation.md`)
- Admin login audit: IP, user agent, session start/end
- Session cookie rotates on role escalation (old session revoked; admin re-authenticates)

### Admin Actions Log (Reference)

Full schema lives in `05-Implementation.md`. Summary:

- Every destructive / high-impact admin operation writes an `admin_actions_log` row: `admin_id`, `action_type`, `target_type`, `target_id`, `reason`, `before_state`, `after_state`, `ip`, `user_agent`.
- Immutable for every role: V43 triggers reject UPDATE, DELETE and TRUNCATE (P0001); `admin_app` additionally has no UPDATE, DELETE or TRUNCATE grant.
- Retention: no end date, nothing purges it; queried in-app via the Moderation Actions Log UI.

---

## Deployment Runbook

### Recovery from a failed-revision sequence on Cloud Run

After a sequence of revisions fails the startup probe (e.g., a `--update-secrets` deploy with a wrong slot, then a follow-up fix), Cloud Run traffic routing can stay **pinned** to the last-known-good revision instead of tracking `LATEST` — later successful deploys create revisions that serve no traffic until released.

**Symptom**: a deploy succeeds (image build OK, revision created, startup probe green) yet serves NO traffic; `gcloud run services describe <service>` lists the new revision while the `traffic` field still routes 100% to an older one.

**Recovery (one command)**:

```bash
gcloud run services update-traffic <service> \
    --region=<region> \
    --to-latest
```

Precedent: `health-check-endpoints` (PR #54) § 11.5 negative-smoke hit this on the broken-Redis revision sequence; recovery from `00049-bsx` to `00053-n6v` required the `--to-latest` release.

### Internal worker schedules (Cloud Scheduler)

Every `/internal/*` job worker is **inert until a Cloud Scheduler job invokes it** — the route mounts at deploy time but nothing calls it on a cadence until the operator provisions the schedule. Each job authenticates with a **Google OIDC identity token** minted for the invoker service account `scheduler-invoker-<env>`, whose `audience` matches the internal-endpoint OIDC audience (`INTERNAL_OIDC_AUDIENCE`, the service URL); the same SA email MUST be listed in the `/internal/*` caller allowlist `INTERNAL_OIDC_ALLOWED_PRINCIPALS` (§ Caller allowlist below, [#544](https://github.com/aditrioka/nearyou-id/issues/544)), otherwise every job gets `403`. No secret slots are involved.

**Provisioning is one idempotent script** — [`dev/scripts/provision-schedulers.sh`](/dev/scripts/provision-schedulers.sh) creates or updates all nine jobs (SA, `run.invoker`, schedule, OIDC audience, retry policy), parameterised by `ENV_NAME` / `PROJECT_ID` / `API_HOST` so the same script provisions production later. Runbook (run, verify, pause/rollback, add a worker, legacy-SA retirement, cost): [`dev/docs/cloud-scheduler.md`](/dev/docs/cloud-scheduler.md). A new `/internal/*` worker ships with a row in the script's `JOBS` table **and** in the table below.

| Worker | Endpoint | Cadence (per spec) | Schedule (job `nearyou-<id>-<env>`) |
|--------|----------|---------|---------|
| Suspension unban (`suspension-unban-worker`) | `POST /internal/unban-worker` | daily at 04:00 WIB | `unban-worker` · `0 21 * * *` UTC |
| Privacy flip (`privacy-flip-worker`) | `POST /internal/privacy-flip-worker` | hourly | `privacy-flip-worker` · `0 * * * *` WIB |
| Login anomaly check (`auth-login-anomaly-detection`) | `POST /internal/login-anomaly-check` | trailing 1-hour window → hourly | `login-anomaly-check` · `0 * * * *` WIB |
| Data export (`account-data-export`) | `POST /internal/data-export-worker` | within the 7-day SLA (no cadence in spec) | `data-export-worker` · `45 * * * *` WIB |
| CSAM archive purge (`csam-detection`) | `POST /internal/csam-archive-purge` | daily | `csam-archive-purge` · `0 2 * * *` WIB |
| Orphan image cleanup (`orphan-image-cleanup`) | `POST /internal/cleanup-orphan-images` | daily, same SA as `/internal/cleanup` | `cleanup-orphan-images` · `30 2 * * *` WIB |
| **Retention cleanup** (`scheduled-retention-cleanup`) | `POST /internal/cleanup` | **daily** | `retention-cleanup` · `0 3 * * *` WIB |
| Account hard delete (`account-hard-delete-worker`) | `POST /internal/account-hard-delete-worker` | daily | `account-hard-delete-worker` · `30 3 * * *` WIB |
| Referral activity check (`referral-grant-worker`) | `POST /internal/referral-activity-check` | daily | `referral-activity-check` · `30 4 * * *` WIB (after the unban, so a lapsed suspension isn't read as a banned inviter) |

**Staging runs every job once a day, 03:55–04:09 WIB.** The table above is the production cadence. On staging the script schedules all nine jobs in one window around the unban instead, in the same order. The unban keeps its spec'd `0 21 * * *` UTC, and the referral check runs 9 minutes after it, past the unban's worst-case retry chain. Staging deploys with `--no-cpu-throttling`, so Cloud Run bills each wake for about 15 minutes of idle instance. The hourly jobs woke it twice an hour, about 13 hours a day for roughly 80 requests, which came to about Rp1 jt a month in October 2026. One wake a day (about 25 minutes) leaves most of the Cloud Run free tier for the weekday keep-warm ping, deploys and manual testing. What staging gives up: a data export requested during the day is processed at 04:03 the next morning, privacy flips land once a day, and the login-anomaly check only sees the hour before 04:02. To test a worker between windows, force-run its job: `gcloud scheduler jobs run nearyou-<id>-staging --location=asia-southeast1 --project=nearyou-staging`.

**Provisioning status 2026-10-04:** staging has **all 9** jobs, provisioned by the script ([#535](https://github.com/aditrioka/nearyou-id/issues/535)) on `scheduler-invoker-staging`; a forced run that day returned `200` from every worker and each logged its own `event=` line. Before that, only `unban-worker`, `privacy-flip-worker` and `login-anomaly-check` existed, created by hand on the legacy SA `unban-scheduler-staging`. No job uses the legacy SA any more. It keeps `run.invoker` until it's retired per the runbook. Production: none (no production project yet — Open Decision #36). **2026-10-29:** a re-run moved staging to the one daily window ([#608](https://github.com/aditrioka/nearyou-id/pull/608)).

The **retention cleanup** job runs every retention sweep on **one** daily schedule (design D2 — a single Scheduler job, not a daily+weekly split). Since #548 that includes the soft-deleted post purge (30 days), the post-edit-history purge (1 year) and the expired data-export archive removal, which deletes each archive's R2 object before marking its row `expired`. Without the R2 secrets the archive sweep is skipped and those rows stay `ready`; the run's `event=retention_cleanup` line then shows `export_store_configured=false`. Each R2 delete has a 10 s timeout and the archive step stops starting deletes after 30 s, so a hung R2 cannot push the run past Cloud Run's 60 s request timeout; failed or timed-out deletes are counted in `export_archive_delete_failures`, and those rows are retried on the next run. After the database sweeps, the job also records the day's database size into `db_size_snapshots` (V49), which feeds the admin dashboard's DB-size trend. That step is fail-soft: a failure logs `event=db_size_snapshot_failed` and the run carries on.

Rollback: pause or delete a job (`gcloud scheduler jobs pause|delete nearyou-<id>-<env> --location=<region>`) and that worker goes inert; a re-run of the script never resumes a paused job. Every worker is idempotent and the retention sweeps only delete rows (and expired export objects) already past their written retention window. Pausing stops future purges only: a purged post or edit comes back only from a database backup (`04-Architecture.md` § Backup Strategy; on staging that is the weekly dump), and a deleted R2 export object cannot be recovered. The only schema the sweeps added is V46's four indexes and V49's `db_size_snapshots` table; both are additive, and an older image still boots with them (Flyway ignores a future migration), so leave them in place. Pausing the job also stops the daily size readings, so the dashboard's growth row disappears once fewer than two readings remain in its 7-day window.

**Not in this table:** the database backup (Sunday 02:00 WIB) and its restore check (the 1st, 03:00 WIB). They are Cloud Run Jobs, not `/internal/*` endpoints, and have their own script and runbook: [`dev/docs/backup-restore.md`](/dev/docs/backup-restore.md).

#### Caller allowlist (`INTERNAL_OIDC_ALLOWED_PRINCIPALS`)

The Cloud Run service is `--allow-unauthenticated`, so Cloud Run IAM does not restrict who reaches `/internal/*`; the backend pins the caller instead (`internal-endpoint-auth`, #544). Beyond signature + audience + expiry, the token's `email` (with `email_verified = true`) must be in the comma-separated `INTERNAL_OIDC_ALLOWED_PRINCIPALS`. Any other Google principal — even one minting the right audience — gets `403 {"error":"principal_not_allowed"}` (WARN `event=internal_auth_rejected reason=principal_not_allowed`; the email is never logged).

- **Staging** (`deploy-staging.yml`): `scheduler-invoker-staging@nearyou-staging.iam.gserviceaccount.com` only — the SA `dev/scripts/provision-schedulers.sh` binds to all nine jobs (#535). The legacy `unban-scheduler-staging` SA ran the three pre-#535 jobs until the script moved them on 2026-10-04, so it was never allowlisted; retiring its `run.invoker` binding and the SA itself is in `dev/docs/cloud-scheduler.md` § Invoker identity and the caller allowlist.
- **Production:** set it to the prod scheduler SA before the first prod deploy. An empty value fails boot on staging/production (the revision is rejected and the previous one keeps serving); dev/test boot with a WARN and deny every caller.
- **Triage:** a job whose attempts return `403 principal_not_allowed` runs as an SA missing from the list; `401 audience_mismatch` means its `--oidc-token-audience` differs from `INTERNAL_OIDC_AUDIENCE`.

### Staging keep-warm ping (GitHub Actions)

Staging runs on free tiers that go idle: Supabase Free pauses a project after 7 idle days, and Upstash Free removes a database left idle. The Scheduler jobs above wake Cloud Run and query Postgres, but no worker touches Redis. [`.github/workflows/staging-keep-warm.yml`](/.github/workflows/staging-keep-warm.yml) covers all three ([#537](https://github.com/aditrioka/nearyou-id/issues/537)).

- **What:** one `GET https://api-staging.nearyou.id/health/ready` per weekday. The route runs `SELECT 1` on Postgres and `PING` on Redis, and its per-IP limiter writes a Redis counter, so one request wakes Cloud Run (`--min-instances=0`), Supabase and Upstash. Up to 5 attempts (30 s timeout each, 20 s apart, about 230 s worst case under the 5-minute job timeout) absorb a cold start; anything other than `200` fails the run.
- **When:** `17 1 * * 1-5` UTC = Mon–Fri 08:17 WIB, so the working day starts warm. The longest idle gap is Friday to Monday, about 3 days. The minute is off the top of the hour because GitHub delays or drops scheduled runs at `:00` under load.
- **Identity / cost:** none. No secrets, no checkout, no third-party actions, `permissions: {}`; it runs on a GitHub-hosted runner.
- **Manual wake-up:** `gh workflow run staging-keep-warm.yml` (or *Run workflow* in the Actions tab), e.g. before a QA session after a quiet spell.
- **Triage a red run:** the run log prints each attempt's HTTP code and the last body. Staging scales to zero, boot opens the `main_app` pool against Postgres (Flyway runs before deploys, in the `nearyou-migrate-staging` job), and the startup probe gates on `/health/ready` (`initialDelaySeconds=5,periodSeconds=10,failureThreshold=3` in `deploy-staging.yml`). So once a free tier has idled, no new instance becomes ready and the ping never reaches the app's own `503`.
  - **`HTTP 000` (timeout) or a `5xx` without a JSON body:** the usual shape of a paused Supabase project or a removed Upstash database. Read the Cloud Run logs of `nearyou-backend-staging` (console → Cloud Run → Logs) for connection or startup-probe failures; Flyway errors are under the `nearyou-migrate-staging` job's executions (console → Cloud Run → Jobs). Then check the Supabase dashboard (paused project: restore it) and the Upstash console (database gone: create a new one, put its URL in the `staging-redis-url` slot per § Secret Management Runbook, then redeploy). If the logs show instances passing the probe, the fault is in front of them: Cloudflare, or traffic pinned to an old revision (§ Recovery from a failed-revision sequence on Cloud Run).
  - **`4xx` (`403`, `429`):** the request was refused before the app served it. A `403` with an HTML body is most likely a Cloudflare challenge on the GitHub-hosted runner's IP, which becomes possible once staging DNS is proxied (Bucket 1, `08-Roadmap-Risk.md` Open Decision #36): check Cloudflare → Security → Events and let `/health/ready` through for that traffic. A `429` with the plain body `Too Many Requests` (and a `Retry-After` header) is the app's own per-IP `/health/*` limiter (60 per minute, `HealthRoutes.kt`); 5 attempts cannot trip it alone, so something else is sharing the client IP. Any other `429` is Cloud Run's "no available instance": with `--max-instances=1` the only instance is not ready, so triage it like `HTTP 000` above.
  - **`503` with a JSON body:** a store failed under an instance that was already up. The body lists each check (`postgres`, `redis`, `supabase_realtime`) with its `ok` flag; fix the false one as above.
  - After the fix, re-run with `gh workflow run staging-keep-warm.yml`.
- **Auto-disable:** GitHub turns off `schedule:` triggers in a public repo after 60 days with no repository activity. Re-enable with `gh workflow enable staging-keep-warm.yml`.
- **Rollback:** `gh workflow disable staging-keep-warm.yml`, or delete the file.
- **Production:** not needed. Production is planned on `--min-instances=1` and paid tiers that do not idle (Open Decision #36).

---

### Log settings for the Nearby request position

`GET /api/v1/timeline/nearby` carries the caller's position in its URL. The position is request-only (`06-Security-Privacy.md` § Retention Policy), so every environment needs these three steps before its first user request.

**1. Cloud Run request log.** The `_Default` log sink leaves this route out:

```bash
gcloud logging sinks update _Default --project=<project> \
    --add-exclusion='name=nearby-request-urls,filter=resource.type="cloud_run_revision" AND log_id("run.googleapis.com/requests") AND httpRequest.requestUrl:"/api/v1/timeline/nearby"'
```

Check it a few minutes later: request Nearby and another route, then read the request log. Only the other route is there. Cloud Run metrics still count the Nearby requests. The exclusion covers new entries only; older ones leave with the log's normal retention.

**2. Cloud Trace.** Cloud Run can create trace entries of its own, apart from the app's exporter. After the first Nearby requests, look in Cloud Trace for an entry that shows the query string. There should be none.

**3. Postgres log.** Compare these settings. They can differ per role, so run this as `main_app`, or read the server values and check that `main_app` has no override (`pg_roles.rolconfig`, `pg_db_role_setting`):

```sql
SELECT name, setting, unit FROM pg_settings
 WHERE name IN ('log_min_duration_statement', 'log_parameter_max_length_on_error', 'auto_explain.log_min_duration',
                'log_statement', 'log_min_duration_sample', 'log_transaction_sample_rate');
```

| Setting | Staging (server value, no override for `main_app`) | Needed |
|---|---|---|
| `log_min_duration_statement` | `-1` (off) | Off, or above the limit of the Nearby query |
| `log_parameter_max_length_on_error` | `0` | `0` |
| `auto_explain.log_min_duration` | `10000` ms | Off, not loaded, or above the limit of the Nearby query |
| `log_statement` | `ddl` | Any value except `all` |
| `log_min_duration_sample` | `-1` (off) | `-1` (off), or above the limit of the Nearby query |
| `log_transaction_sample_rate` | `0` (off) | `0` |

The limit of the Nearby query is 5 seconds (`QUERY_TIMEOUT_SECONDS` in `JdbcPostsTimelineRepository`). Creating a post runs one lookup by position with the same limit (`JdbcPostRepository.findPlacePosition`), so the same settings cover it.

- **Staging:** step 1 applied and checked on 2026-12-18. Steps 2 and 3 checked on 2026-12-20. Cloud Trace held no entries at all, so production has to repeat step 2.
- **Production:** all three steps when the project is created.

---

### Artifact Registry cleanup policy

Every staging deploy pushes a new `nearyou-backend-staging` image to the `nearyou-backend` repository. With no cleanup policy the repository had grown to 19 GB by October 2026 (977 versions since April), well past the 0.5 GB free tier. [`dev/scripts/artifact-registry-cleanup-policy.json`](/dev/scripts/artifact-registry-cleanup-policy.json) keeps the 30 most recent versions and deletes anything older than a day outside them. Thirty versions is about ten deploys, because each push stores an image index plus two child manifests. Artifact Registry never deletes a child manifest while its index is kept, so a kept image stays pullable, and the last ten deploys stay available for rollback. Cleanup runs in the background about once a day.

Apply it, or re-apply after editing the file:

```bash
gcloud artifacts repositories set-cleanup-policies nearyou-backend \
    --project=nearyou-staging --location=asia-southeast1 \
    --policy=dev/scripts/artifact-registry-cleanup-policy.json --no-dry-run
```

Production runs the same command with its own project once it exists.

## Secret Management Runbook

### Creating a new GCP Secret Manager slot

A new slot does NOT inherit sibling slots' IAM bindings: the Cloud Run runtime service account needs an explicit `roles/secretmanager.secretAccessor` grant, or the next deploy fails with `Permission denied on secret: projects/.../secrets/<slot>/versions/latest for Revision service account <sa>`.

**Procedure**:

```bash
# 1. Create the slot
gcloud secrets create <slot> --project=<project>

# 2. Add the value (or pipe via --data-file=-)
echo -n "<value>" | gcloud secrets versions add <slot> \
    --project=<project> \
    --data-file=-

# 3. Grant the Cloud Run runtime SA secretAccessor on the new slot
gcloud secrets add-iam-policy-binding <slot> \
    --project=<project> \
    --member="serviceAccount:<runtime-sa>" \
    --role=roles/secretmanager.secretAccessor
```

**Runtime service accounts** (filled per environment as provisioned):
- staging (`nearyou-staging` project): `nearyou-api-staging@nearyou-staging.iam.gserviceaccount.com` (#710). Instead of step 3 you can add the mapping to `deploy-staging.yml` and run `dev/scripts/provision-api-sa-staging.sh grant`, which grants every slot that file binds.
- production (`nearyou-production` project): its own `nearyou-api-prod`, never the default compute SA; created with the project (`10-Setup-Checklist.md`).

Rotating an existing slot's value needs no extra step — IAM is bound per-slot; only new-slot creation hits this. Precedent: `health-check-endpoints` (PR #54) task 11.1 surfaced the gap when adding the `staging-supabase-url` slot.

### Runtime service account of the API (#710)

The staging service runs as `nearyou-api-staging`: `secretAccessor` on the slots `deploy-staging.yml` binds, and no project role. The default compute SA it used before holds project `roles/editor`, which let code in the container start a job as the migrate SA and read the owner password. The Firebase Admin key in the container gave a second path to the same place, because Firebase grants its SA project-level `serviceAccountTokenCreator`.

`dev/scripts/provision-api-sa-staging.sh check` is read-only and shows which of the steps below are still open.

**Rollout, in this order.** Each step changes shared staging, so agree on the time first.

1. Create the SA and its grants. The running service does not change.
   ```bash
   dev/scripts/provision-api-sa-staging.sh grant
   ```
2. Rebase the branch on `main` and run `grant` again (it is idempotent, and `main` may have bound a new slot). Wait two minutes, then deploy the branch. Without the grants this deploy fails, and the old revision keeps serving.
   ```bash
   gh workflow run deploy-staging.yml --ref api-runtime-service-account
   ```
3. Check the new revision:
   - `check` prints `ok` for "the service runs as the API SA". If not, traffic may be pinned to an old revision: release it with `--to-latest` (§ Recovery from a failed-revision sequence on Cloud Run);
   - `https://api-staging.nearyou.id/health/ready` answers 200 and `/admin/` redirects to the login page;
   - the revision's logs hold no `PERMISSION_DENIED` and no `Permission denied on secret`;
   - Remote Config reads and one push notification work (both use the Firebase key).
4. Archive the change, rebase, run `grant` once more, and merge. The `main` deploy runs as the same SA.
5. Take the slots away from the compute SA. The script refuses while a revision with traffic or a tag runs as another SA.
   ```bash
   dev/scripts/provision-api-sa-staging.sh revoke-compute
   ```
   From here no revision that runs as the compute SA can start an instance. Roll back code by redeploying an earlier commit through the workflow. Before a traffic switch to such a revision, run `restore-compute` and wait two minutes.
6. Take the token role away from the Firebase SA, then repeat the Remote Config and push checks from step 3.
   ```bash
   gcloud projects remove-iam-policy-binding nearyou-staging --member=serviceAccount:firebase-adminsdk-fbsvc@nearyou-staging.iam.gserviceaccount.com --role=roles/iam.serviceAccountTokenCreator --condition=None
   ```
7. Confirm the end state: `dev/scripts/provision-api-sa-staging.sh check` exits 0.

**Rollback.** Undo only what was done, in this order.

1. After step 6, if push or Remote Config fails:
   ```bash
   gcloud projects add-iam-policy-binding nearyou-staging --member=serviceAccount:firebase-adminsdk-fbsvc@nearyou-staging.iam.gserviceaccount.com --role=roles/iam.serviceAccountTokenCreator --condition=None
   ```
2. After step 5, give the compute SA the service's slots back and wait two minutes:
   ```bash
   dev/scripts/provision-api-sa-staging.sh restore-compute
   ```
3. After step 2 or 4, put the service back on the compute SA. Release pinned traffic first, or the new revision gets none. Name the SA explicitly: a deploy without `--service-account` keeps the one the service already has.
   ```bash
   gcloud run services update-traffic nearyou-backend-staging --project=nearyou-staging --region=asia-southeast1 --to-latest
   ```
   ```bash
   gcloud run services update nearyou-backend-staging --project=nearyou-staging --region=asia-southeast1 --service-account=27815942904-compute@developer.gserviceaccount.com
   ```
   `check` then names the compute SA as the one that serves.
4. After step 4, also revert the commit on `main`, or the next deploy switches back.
5. After step 1 alone nothing needs undoing: an unused SA with no key does no harm.

`restore-compute` covers the 25 slots the service binds. Before step 5 the compute SA also read nine that it does not: `staging-admin-app-db-password`, `-url` and `-user`, `staging-amplitude-api-key`, `staging-content-moderation-fallback-list`, `staging-csam-archive-aes-key`, `staging-db-url`, `staging-db-user` and `staging-r2-endpoint-url`. A slot that the deploy binds later gets its grant from `grant`.

The compute SA keeps `roles/editor`. After step 5 only Cloud Build's default and three unused jobs (`seed-smoke-user-1777144017`, `seed-smoke-user-1777144091`, `dev-openai-latency-50`) still name it.

### Cloudflare rules and the app's session (#677)

The mobile app ends the session on two answers, and only when they carry our error body (`auth-session` § "A refused refresh is recognisable as the server's own answer"): a `401` or `403` on `POST /api/v1/auth/refresh`, and a `401` that any other route repeats after a successful refresh. So a Cloudflare rule for the API host (custom error rule, WAF response, Worker) must not:

- replace those answers: a dead session would never end, and the app would only show a network error;
- answer them itself with `{"error":{"code":"<text>"}}`: every user it reaches would be signed out;
- block, challenge or drop answers on the refresh route alone. Dead sessions would never end, and live ones would: if our server rotated the token before the answer was lost, a later replay counts as token theft and signs the user out on every device.

### Cloudflare origin secret (`cloudflare-origin-secret`, #530)

`ClientIpExtractor` trusts `CF-Connecting-IP` only when the request carries `X-Origin-Verify: <secret>`, a header that only our Cloudflare zone's Transform Rule sets (`05-Implementation.md` § Client IP Extraction). The same value lives in two places, the Secret Manager slot and the Transform Rule, and **must never be printed, pasted into chat, or typed by an agent**.

**First-time setup (staging; production repeats it with the unprefixed slot).** Do this before any deploy that maps the slot: `--set-secrets` against a missing slot fails the deploy.

```bash
# 1. Create the slot straight from the generator (value never shown)
openssl rand -hex 32 | tr -d '\n' | gcloud secrets create staging-cloudflare-origin-secret \
    --project=nearyou-staging --replication-policy=automatic --data-file=-

# 2. Grant the runtime SA (new slots don't inherit bindings — see above)
gcloud secrets add-iam-policy-binding staging-cloudflare-origin-secret --project=nearyou-staging \
    --member="serviceAccount:nearyou-api-staging@nearyou-staging.iam.gserviceaccount.com" \
    --role=roles/secretmanager.secretAccessor

# 3. Put the value on the clipboard only
gcloud secrets versions access latest --secret=staging-cloudflare-origin-secret \
    --project=nearyou-staging | pbcopy
```

4. Cloudflare dashboard → `nearyou.id` → Rules → Transform Rules → **Modify Request Header** → Create rule:
   - name `api-staging: origin secret (#530)`
   - custom filter expression `http.host eq "api-staging.nearyou.id"`
   - action **Set static**: header `X-Origin-Verify`, value = paste (⌘V)
   - Deploy.
5. Clear the clipboard: `pbcopy < /dev/null`.
6. Deploy (merge, or re-run `deploy-staging.yml`). Cloud Logging and Sentry must **not** show `event=client_ip_origin_secret_unset` for the new revision.
7. Smoke: `dev/scripts/smoke-client-ip-origin-check.sh` (needs a network whose public IP stays stable for one connection; it also reads Cloud Logging). Re-run it after every rotation or Transform Rule edit: a slot/rule mismatch is otherwise silent and only shows as spurious 429s, or as a `403` on the whole admin panel while the admin IP allowlist is on.

**Order matters.** Have the rule in place before (or together with) the first deploy that maps the slot. With the slot set but no rule, every Cloudflare-proxied request fails the check and is keyed on a Cloudflare edge IP, so many users share one limiter bucket.

**Before a rotation or a rollback, turn the admin IP allowlist off** (below). A mismatch makes every admin look like a Cloudflare edge address, which the allowlist refuses, and an unset secret lets a client choose the address the allowlist checks. After a rotation, turn it back on once the step 7 smoke passes. After a rollback, leave it off until the secret is set again.

**Rotation (no mismatch window).**
1. Add a version holding `NEW,OLD` without printing either value. The subshell keeps both values out of your shell afterwards:
   ```bash
   (
   OLD=$(gcloud secrets versions access latest --secret=staging-cloudflare-origin-secret --project=nearyou-staging)
   NEW=$(openssl rand -hex 32)
   printf '%s,%s' "$NEW" "$OLD" | gcloud secrets versions add staging-cloudflare-origin-secret --project=nearyou-staging --data-file=-
   printf '%s' "$NEW" | pbcopy
   )
   ```
   Redeploy.
2. Edit the Transform Rule value: paste NEW, deploy the rule, then `pbcopy < /dev/null`.
3. Add a version holding only `NEW` (`gcloud secrets versions access latest --secret=staging-cloudflare-origin-secret --project=nearyou-staging | cut -d, -f1 | tr -d '\n' | gcloud secrets versions add staging-cloudflare-origin-secret --project=nearyou-staging --data-file=-`), then redeploy.

**Rollback.** Add a version holding just a comma (`printf ',' | gcloud secrets versions add staging-cloudflare-origin-secret --project=nearyou-staging --data-file=-`; Secret Manager may refuse an empty payload, and a comma-only value parses to no secrets) and redeploy. The extractor returns to unset mode (pre-#530 behaviour; on staging/production it logs `event=client_ip_origin_secret_unset` at ERROR, so Sentry shows it until the secret is back). Do not delete the slot while the mapping exists, because that fails deploys. Toggling the DNS record to DNS-only is also safe: the check then fails, and the IP comes from the rightmost `X-Forwarded-For` hop, which is the real client when traffic is not proxied.

### Admin IP allowlist (`admin-ip-allowlist`)

The slot holds `off`, or comma-separated IPv4/IPv6 addresses and CIDR ranges. The backend reads it once per instance start. While it is on, every `/admin` route and the admin-session path of `/internal/csam-webhook` answer `403` to any other address. The examples use staging; production uses the unprefixed slot.

`gcloud run` needs Python 3.10 or newer. If it crashes with `CommandLoadFailure`, point `CLOUDSDK_PYTHON` at one.

**First-time setup.** Do this before any deploy that maps the slot: `--set-secrets` against a missing slot fails the deploy.

```bash
printf 'off' | gcloud secrets create staging-admin-ip-allowlist \
    --project=nearyou-staging --replication-policy=automatic --data-file=-
gcloud secrets add-iam-policy-binding staging-admin-ip-allowlist --project=nearyou-staging \
    --member="serviceAccount:nearyou-api-staging@nearyou-staging.iam.gserviceaccount.com" \
    --role=roles/secretmanager.secretAccessor
```

**Before turning it on, check all five:**
1. The Cloudflare origin secret is set and matches the Transform Rule: the smoke in step 7 above passes. Without it a client can choose the address the allowlist checks.
2. You reach the panel from a fixed egress address, and the ranges cover it, such as a VPN exit address. **Do not turn the allowlist on from a network without one.** Do not list the address you happen to have now: behind CGNAT it can change with every connection. Run check 2 below, then compare with the addresses of your past logins in the panel's audit log. More than one address of the same family in either place means the network is not fixed. A single address is not proof: confirm with the VPN or network provider that it is reserved for you.
3. Both families are listed if your network has IPv4 and IPv6. The browser picks one by itself.
4. No Cloudflare range is listed. Those addresses belong to every Cloudflare customer.
5. No other revision carries a traffic tag: it keeps its own URL and its own list. Remove any `tag` that check 5 below shows with `gcloud run services update-traffic … --remove-tags=<tag>`.

Check 2, ten connections per address family. Expect one line per family you use:

```bash
for family in -4 -6; do
    for i in 1 2 3 4 5 6 7 8 9 10; do
        curl "$family" -s https://api-staging.nearyou.id/cdn-cgi/trace | grep '^ip='
    done | sort | uniq -c
done
```

Check 5, no entry has a `tag`:

```bash
gcloud run services describe nearyou-backend-staging --project=nearyou-staging \
    --region=asia-southeast1 --format='yaml(status.traffic)'
```

**Turn it on, or change the ranges.** An instance reads the slot when it starts, so a new version takes effect at the next cold start, even without a deploy. Force a new revision to apply it now:

```bash
printf '<range>,<range>' | gcloud secrets versions add staging-admin-ip-allowlist \
    --project=nearyou-staging --data-file=-
gcloud run services update-traffic nearyou-backend-staging --project=nearyou-staging \
    --region=asia-southeast1 --to-latest
gcloud run services update nearyou-backend-staging --project=nearyou-staging \
    --region=asia-southeast1 --update-secrets=ADMIN_IP_ALLOWLIST=staging-admin-ip-allowlist:latest
```

Then check Cloud Logging for `event=admin_ip_allowlist state=on ranges=<n> invalid_entries=0`. Each `event=admin_ip_allowlist_invalid_entry slot=admin-ip-allowlist position=<n>` line is an entry that was skipped. If every entry is invalid, the allowlist is on with an empty list and refuses everyone; the API outside the admin surfaces is not affected.

**Break-glass (locked out of the panel).** The panel answers `403` with "Access to the admin panel is restricted to approved networks." Run the same three commands with `off` as the value. This needs GCP access only: no admin session, no database write, and it works from any address.

```bash
printf 'off' | gcloud secrets versions add staging-admin-ip-allowlist \
    --project=nearyou-staging --data-file=-
gcloud run services update-traffic nearyou-backend-staging --project=nearyou-staging \
    --region=asia-southeast1 --to-latest
gcloud run services update nearyou-backend-staging --project=nearyou-staging \
    --region=asia-southeast1 --update-secrets=ADMIN_IP_ALLOWLIST=staging-admin-ip-allowlist:latest
```

Then check Cloud Logging for `event=admin_ip_allowlist state=off`, and that `/admin/login` loads.

Run all three, in this order. The second one matters when the service is pinned to a named revision, for example after a `--no-traffic` deploy: Cloud Run then retires a new revision without starting it, and `--to-latest` means the latest *ready* revision, so running it last could pick an older one that still refuses you. The third one creates the revision that reads your `off`. It also binds the variable to `latest` again, in case a test left it on a numbered version. Do not delete the slot or disable its latest version either: instances then fail to start.

**Why was I refused?** Each refusal logs `event=admin_ip_allowlist_denied client_ip=<address>` with the address the backend saw:
- an address of yours outside the list: add its range, or connect through the VPN;
- an address in a [Cloudflare range](https://www.cloudflare.com/ips/): the origin secret and the Transform Rule disagree;
- an address in `240.0.0.0/4`: Cloudflare Pseudo IPv4 is set to "Overwrite headers" (`05-Implementation.md` § Client IP Extraction).

**Who changed it.** The panel's audit log shows what changed and when (`admin_ip_allowlist_changed`, as the system actor, with the Cloud Run revision as the reason). Who added the slot version is in the GCP Admin Activity log, which is always on and kept for 400 days:

```bash
gcloud logging read --project=nearyou-staging --freshness=400d \
    'protoPayload.methodName="google.cloud.secretmanager.v1.SecretManagerService.AddSecretVersion" AND protoPayload.resourceName:"staging-admin-ip-allowlist"' \
    --format='table(timestamp, protoPayload.authenticationInfo.principalEmail, protoPayload.resourceName)'
```

## Moderation Runbook

### Updating the keyword wordlists

The text-moderation pipeline (per [`openspec/specs/content-moderation-keyword-lists/spec.md`](../openspec/specs/content-moderation-keyword-lists/spec.md)) reads two operator-managed lists from Firebase Remote Config:

- `moderation_profanity_list` — Layer 1 profanity blocklist (sync REJECT 4xx).
- `moderation_uu_ite_list` — Layer 2 UU ITE wordlist (sync soft-flag → `moderation_queue` row).
- `moderation_match_threshold` — distinct-match count before Layer 2 flags (default 3, runtime-tunable, clamped to `[1, 10000]`).

**Preferred path — in-panel editor** (`admin-moderation-wordlist-editor`): edit `moderation_profanity_list` / `moderation_uu_ite_list` from the admin panel at `/admin/feature-flags` → the per-list **"edit"** link → stage adds/removes (or bulk-CSV import) → **Preview diff** → supply a reason → **Publish**. This is owner/admin- + CSRF-gated, audit-logged (`moderation_wordlist_edited`), rate-limited (10/hour/admin), and empty-list-guarded — preferred over the raw Console because the change is governed + audited. The edit takes effect after the ≤5-min Redis cache TTL (same as below). The editor touches **only** the Remote Config Server template; the repo `*.default.txt` Tier-3 fallback + the Tier-4 Secret Manager slot still follow the Console / Secret-Manager procedure below (updated at the quarterly legal review).

**Fallback path — Firebase Console** (still required for the Tier-3/Tier-4 fallback lists, and usable for the Server list if the panel is unavailable):

1. Open the Firebase Console for the relevant environment (staging / production) → Remote Config → Parameters.
2. **Switch to the Server template** (Client / Server selector in the dropdown next to the "Parameters / Conditions" tabs) — the backend reads via `getServerTemplate()`; Client-template parameters are NOT visible to it.
3. Edit `moderation_profanity_list` (or `moderation_uu_ite_list`) — a JSON array of strings, e.g., `["badword1","badword2"]`. Save + Publish.
4. After the 5-min Redis cache TTL elapses, the next moderator call refreshes from Remote Config and emits the new list.
5. Verify: post a test sentinel keyword via the relevant API → expect 400 (`content_moderated_profanity`) or 201 + `moderation_queue` row, per layer.

**Important:** the quarterly UU ITE legal-advisor review per [`docs/06-Security-Privacy.md`](06-Security-Privacy.md) updates BOTH the Remote Config parameter AND the repo-committed [`backend/ktor/src/main/resources/moderation/uu_ite.default.txt`](../backend/ktor/src/main/resources/moderation/uu_ite.default.txt), so a Remote Config outage falls back to a recent-and-vetted list via Tier 3 of the loader cascade. Same for the profanity list + [`backend/ktor/src/main/resources/moderation/profanity.default.txt`](../backend/ktor/src/main/resources/moderation/profanity.default.txt).

**Tier 4 (`content-moderation-fallback-list` Secret Manager slot)** — last-resort safety net: a JSON document `{"profanity":[...],"uu_ite":[...]}` for the catastrophic case where both Remote Config AND the repo file are unavailable. Update via the standard "Creating a new GCP Secret Manager slot" / existing-slot rotation procedure above.

### Boot-time integrity prime

On `Application.module()` startup the loader fires `load(ProfanityList)` + `load(UuIteList)` once each in a non-blocking coroutine, priming the Redis cache and verifying Tier 3 integrity pre-traffic. A missing or corrupt repo resource surfaces a Sentry WARN with `event=moderation_list_fallback tier=repo_file to=secret_manager` BEFORE the first user-content-write request, rather than degrading the first user's submission.
