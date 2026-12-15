## Why

The Operational Dashboard (`GET /admin/`, `admin-operational-dashboard`, #296) shipped every widget whose data source existed in June 2026. The rest went into one deferred cluster, tracked by follow-up [#303](https://github.com/aditrioka/nearyou-id/issues/303). The 2026-12-03 staging scope decision kept #303 in the feature-complete gate ("admin polish"). A re-triage against current `main` (2026-12-14) found three deferred widgets that can be built now, with no migration and no new dependency. The operator then approved two more on the same day (Premium tile, DB-size trend):

- **Health-check summary.** The `/health/ready` probes (Postgres, Redis, Supabase Realtime) are already beans in the same Ktor process as the admin module. Design D5 deferred this only to avoid the coupling. The operator now wants the summary on the home surface.
- **DAU / MAU.** Design D5 assumed the canonical source is Redis "sliding-window session tracking". That assumption is wrong: those Redis keys are one-hour timeline-cap counters (`docs/05` § Sliding Window Session Tracking) and hold no per-day activity. The database does keep a session-activity trail: `refresh_tokens.created_at` gets one row per sign-in and one per rotation, with a 15-minute access TTL. `admin_app` can already read it. D5's own reconciliation hook allows a clearly labelled proxy from such a column.
- **Refresh-token reuse hits.** Reuse detection writes only a log line (`security.token_reuse_detected`, #673). But the family-wide revoke is called only from the reuse branch of `RefreshTokenService.rotate`, so every reuse leaves an exact trace in `refresh_tokens`: a revoked row that had already been used, revoked after the 30-second overlap.

- **Premium paid · referral.** The shipped purchase loop already writes `users.subscription_status` and one `subscription_events` row per purchase, renewal and referral grant, and `admin_app` already reads both. The breakdown is a read; the 2026-12-03 scope cut deferred new payments work, not reads of what shipped. Operator-approved 2026-12-14.
- **DB-size trend.** No history exists: the dashboard shows only the live `pg_database_size`. A one-row-per-day table (V49), written by the daily retention worker, gives the trend. Operator-approved 2026-12-14.

Everything else in the cluster stays deferred, and #303 stays open as its tracker. Each remaining item is scope-cut on 2026-12-03 (RevenueCat signature-fail, images/CSAM, attestation, analytics), external or production-billing only (Sentry API, Realtime cost, Resend), or has no source at all.

## What Changes

- **Health-check status widget.** The dashboard runs the same three probes `/health/ready` runs, in-process, with the same per-probe budgets and 2 s outer cap. It renders an overall `ALL GREEN` / `DEGRADED` chip plus one row per check (ok + latency, or the probe's error code). It does no HTTP self-call and spends none of the `/health` rate-limit budget.
- **Active-users widget (DAU / MAU).** Shows distinct users with a `refresh_tokens` row created in the last 24 hours and the last 30 days. The card is labelled as a sign-in-or-refresh count, so it never claims more than it measures.
- **Token-reuse widget.** Shows the number of refresh-token families revoked by reuse detection in the last 24 hours. The count is derived from `refresh_tokens`, and only aggregate counts reach the page. Identity, IP hash and user agent stay in the log line.
- **Premium widget.** Shows Active / Paid / Referral premium users, split by the source of each user's latest purchase, renewal or grant, plus a "No billing event" remainder when a status was set without one.
- **DB-size trend.** A new `db_size_snapshots` table (V49). The retention worker upserts today's reading after its database sweeps, fail-soft. The database-size widget (MODIFIED) adds a `Growth · 7 d` row, for example `+18.0 MB/day`.
- **Deferred requirement narrowed.** The deferred-cluster requirement is MODIFIED: DAU/MAU, health check, token reuse, the subscription breakdown and the DB-size trend are removed from the cluster, and the stated reason for each remaining item is updated. Its negative guard now names the tables that exist but must not be queried (`granted_entitlements`, `csam_detection_archive`).
- **Index requirement updated.** The index requirement's scenario lists the new widgets.
- **Cross-reference.** `RefreshTokenRepository.revokeFamily` / `revoke` KDoc gets a pointer to the dashboard count, so a future writer that revokes used rows knows it changes the metric.
- **Logout leaves a stale token unrevoked (review finding, operator-approved 2026-12-14).** `POST /api/v1/auth/logout` presenting a token first used more than 30 s ago no longer revokes it. Such a token can no longer rotate, and a later replay still trips reuse detection. Without this, a stale-token logout looked like a reuse and inflated the count.

## Capabilities

### New Capabilities

(none)

### Modified Capabilities

- `admin-operational-dashboard`: four widgets are ADDED (health check, active users, token reuse, Premium). The index, database-size and deferred-cluster requirements are MODIFIED.
- `scheduled-retention-cleanup`: ADDED, each run records the day's database size (fail-soft; response body and log line unchanged).
- `auth-session`: the "Logout endpoints" requirement is MODIFIED; a token used past the overlap window is left unrevoked.

## Impact

- **Code:**
  - `admin/routes/AdminIndexStatsRepository.kt`: two aggregate reads over `refresh_tokens`, the Premium split, the DB growth read.
  - `admin/retention/RetentionCleanupRepository.kt` + `RetentionCleanupWorker.kt`: the daily snapshot upsert.
  - `admin/routes/AdminIndexRoute.kt`: model keys plus a readiness-check seam.
  - `templates/admin/index.peb`: four cards plus the growth row. `icons.peb` gains one glyph.
  - `health/HealthRoutes.kt`: the probe runner becomes `internal` so the admin module reuses it.
  - `admin/AdminModule.kt` and `Application.kt`: wiring.
  - `RefreshTokenRepository` (interface): a KDoc pointer only.
  - `auth/session/RefreshTokenService.kt`: `revokeSingle` skips a token used past the overlap window.
- **Database:** `V49__db_size_snapshots.sql` (one table, no backfill). `dev/scripts/admin-app-grants.sql` gains `GRANT SELECT ON db_size_snapshots TO admin_app`. `admin_app` already holds SELECT on `refresh_tokens`, `users` and `subscription_events`.
- **Operator step (staging):** after the deploy, re-run `dev/scripts/provision-admin-app-staging.sh` to apply the new grant. Until then the growth row is omitted and nothing else changes.
- **Invariants:**
  - Read-only stays true for the page: no table write, no `admin_actions_log` row, no Redis key write. The snapshot is written by the worker, not the page.
  - The Redis probe is a `PING`.
  - No token material, `token_hash`, IP or user agent is read or rendered.
- **Visual contract:** admin board frame 3, translated to the shipped cardlet idiom of #296.
- **Docs:**
  - `docs/07-Operations.md` § Operational Dashboard status line and the retention runbook.
  - `docs/05` session table (logout rule) and § Cleanup line; `docs/11` § 3.1 (retention owns the snapshot table).
  - The frame-3 caption on the admin board.
- **Issue:** #303 gets a progress comment and stays open for the remaining deferred cluster.
