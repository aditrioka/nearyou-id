## Why

The Operational Dashboard (`GET /admin/`, `admin-operational-dashboard`, #296) shipped every widget whose data source existed in June 2026. The rest went into one deferred cluster, tracked by follow-up [#303](https://github.com/aditrioka/nearyou-id/issues/303). The 2026-12-03 staging scope decision kept #303 in the feature-complete gate ("admin polish"). A re-triage against current `main` (2026-12-14) found three deferred widgets that can be built now, with no migration and no new dependency:

- **Health-check summary.** The `/health/ready` probes (Postgres, Redis, Supabase Realtime) are already beans in the same Ktor process as the admin module. Design D5 deferred this only to avoid the coupling. The operator now wants the summary on the home surface.
- **DAU / MAU.** Design D5 assumed the canonical source is Redis "sliding-window session tracking". That assumption is wrong: those Redis keys are one-hour timeline-cap counters (`docs/05` § Sliding Window Session Tracking) and hold no per-day activity. The database does keep a session-activity trail: `refresh_tokens.created_at` gets one row per sign-in and one per rotation, with a 15-minute access TTL. `admin_app` can already read it. D5's own reconciliation hook allows a clearly labelled proxy from such a column.
- **Refresh-token reuse hits.** Reuse detection writes only a log line (`security.token_reuse_detected`, #673). But the family-wide revoke is called only from the reuse branch of `RefreshTokenService.rotate`, so every reuse leaves an exact trace in `refresh_tokens`: a revoked row that had already been used, revoked after the 30-second overlap.

Everything else in the cluster stays deferred, and #303 stays open as its tracker. Each remaining item is scope-cut on 2026-12-03 (payments, images/CSAM, attestation, analytics), external or production-billing only (Sentry API, Realtime cost, Resend), or has no source at all.

## What Changes

- **Health-check status widget.** The dashboard runs the same three probes `/health/ready` runs, in-process, with the same per-probe budgets and 2 s outer cap. It renders an overall `ALL GREEN` / `DEGRADED` chip plus one row per check (ok + latency, or the probe's error code). It does no HTTP self-call and spends none of the `/health` rate-limit budget.
- **Active-users widget (DAU / MAU).** Shows distinct users with a `refresh_tokens` row created in the last 24 hours and the last 30 days. The card is labelled as a sign-in-or-refresh count, so it never claims more than it measures.
- **Token-reuse widget.** Shows the number of refresh-token families revoked by reuse detection in the last 24 hours. The count is derived from `refresh_tokens`, and only aggregate counts reach the page. Identity, IP hash and user agent stay in the log line.
- **Deferred requirement narrowed.** The deferred-cluster requirement is MODIFIED: DAU/MAU, health check and token reuse are removed from the cluster, and the stated reason for each remaining item is updated. Its negative guard now names the tables that exist but must not be queried (`subscription_events`, `granted_entitlements`, `csam_detection_archive`).
- **Index requirement updated.** The index requirement's scenario lists the new widgets.
- **Cross-reference.** `RefreshTokenRepository.revokeFamily` / `revoke` KDoc gets a pointer to the dashboard count, so a future writer that revokes used rows knows it changes the metric.

## Capabilities

### New Capabilities

(none)

### Modified Capabilities

- `admin-operational-dashboard`: three widgets are ADDED (health check, active users, token reuse). The index requirement and the deferred-cluster requirement are MODIFIED.

## Impact

- **Code:**
  - `admin/routes/AdminIndexStatsRepository.kt`: two aggregate reads over `refresh_tokens`.
  - `admin/routes/AdminIndexRoute.kt`: model keys plus a readiness-check seam.
  - `templates/admin/index.peb`: three cards. `icons.peb` gains one glyph.
  - `health/HealthRoutes.kt`: the probe runner becomes `internal` so the admin module reuses it.
  - `admin/AdminModule.kt` and `Application.kt`: wiring.
  - `JdbcRefreshTokenRepository` / `RefreshTokenRepository`: a KDoc pointer only.
- **Database:** none. No Flyway migration. `admin_app` already holds SELECT on `refresh_tokens`, so `dev/scripts/admin-app-grants.sql` is unchanged.
- **Invariants:**
  - Read-only stays true: no table write, no `admin_actions_log` row, no Redis key write.
  - The Redis probe is a `PING`.
  - No token material, `token_hash`, IP or user agent is read or rendered.
- **Visual contract:** admin board frame 3, translated to the shipped cardlet idiom of #296.
- **Docs:**
  - `docs/07-Operations.md` § Operational Dashboard status line.
  - The frame-3 caption on the admin board.
- **Issue:** #303 gets a progress comment and stays open for the remaining deferred cluster.
