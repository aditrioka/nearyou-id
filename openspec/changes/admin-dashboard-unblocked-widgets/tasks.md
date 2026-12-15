## 1. Health-check widget

- [x] 1.1 Make `runReadyProbes` in `health/HealthRoutes.kt` `internal`; `/health/ready` behaviour unchanged
- [x] 1.2 Add a `readinessCheck: suspend () -> List<HealthCheck>` parameter to `Application.admin(...)` (default `{ emptyList() }`) and thread it to `adminIndex`
- [x] 1.3 Bind it in `Application.kt` to `runReadyProbes(postgresProbe, redisProbe, supabaseProbe)` (the same beans `/health/ready` uses)
- [x] 1.4 Route model: `healthPresent`, `healthAllOk`, `healthChecks` (name + `ok · N ms` or the error code)

## 2. Active-users + token-reuse aggregates

- [x] 2.1 `AdminIndexStatsRepository`: DAU / MAU (`COUNT(DISTINCT user_id)` over `refresh_tokens.created_at`, 24 h / 30 d, clock-bound)
- [x] 2.2 `AdminIndexStatsRepository`: token-reuse families (`COUNT(DISTINCT family_id)`, `used_at IS NOT NULL AND revoked_at >= ? AND revoked_at > used_at + overlap`, overlap bound from `REFRESH_OVERLAP_SECONDS`)
- [x] 2.3 KDoc pointer on `RefreshTokenRepository.revokeFamily` / `revoke` to the dashboard count (design D3)

## 2b. Premium + DB-size trend (operator-approved 2026-12-14)

- [x] 2b.1 `V49__db_size_snapshots.sql` (`snapshot_date` PK, `size_bytes`); `admin-app-grants.sql` gains the `admin_app` SELECT line
- [x] 2b.2 `RetentionCleanupRepository.recordDbSizeSnapshot` (UTC-day upsert) + worker step after the DB sweeps, fail-soft with `event=db_size_snapshot_failed`; test fakes updated
- [x] 2b.3 `AdminIndexStatsRepository`: Premium split by the latest activating event's source (design D6); 7-day growth per day from the snapshots, fail-soft on a missing grant (D7)
- [x] 2b.4 Route model: `premium*` keys and the "No billing event" remainder; `dbGrowth` via `growthPerDay`

## 3. Template

- [x] 3.1 `index.peb`: Active users card first in Activity; Health check card before Database size and Token reuse card after it in System (the System section now always renders: the token-reuse card has no omit path)
- [x] 3.2 `icons.peb`: add the `person` glyph
- [x] 3.3 Update the template header comment (deferred list)
- [x] 3.4 `index.peb`: Premium card second in Activity (`workspace_premium` glyph); `Growth · 7 d` row in the Database size card

## 4. Tests

- [x] 4.1 Repository: DAU/MAU distinct-user count (three rotations → 1; 10-day row → MAU only)
- [x] 4.2 Repository: rows older than 30 days excluded; zero state
- [x] 4.3 Repository: one reuse-revoked three-row family → 1; sign-out-revoked unused token → 0; reuse 25 h ago → 0
- [x] 4.4 Template: health ALL GREEN with three rows; DEGRADED shows the error code; omitted when unwired
- [x] 4.5 Template: active-users and token-reuse cards render their counts and the proxy caption; deferred-cluster absence list updated (drop DAU/MAU, keep the rest)
- [x] 4.6 Route: page is 200 with a failing probe (DEGRADED) and writes no `admin_actions_log` row
- [x] 4.7 Route/repository: negative guard, no query against `granted_entitlements` or `csam_detection_archive`
- [x] 4.8 Repository: Premium split (paid / referral / latest-wins / billing retry / no-event / free / soft-deleted), asserted as deltas
- [x] 4.9 Repository: growth averages the 7-day window; null with one reading in the window
- [x] 4.10 Retention: same-day re-run keeps one snapshot row; a failed snapshot does not stop the export step; call order puts the snapshot between the sweeps and the exports
- [x] 4.11 Template + format: Premium card, "No billing event" row only when present, growth row only when present, `growthPerDay` signs
- [x] 4.12 Route over `admin_app`: Premium card and growth row render (proves the grant line)
- [ ] 4.13 Review fixes: a soft-deleted user is excluded from DAU/MAU; the Premium split orders by event time (an out-of-order webhook does not flip a user)
- [ ] 4.14 Logout (`auth-session` MODIFIED, operator-approved): a token used inside the overlap is still revoked; one used past it is left, the reuse count is unchanged, and a later replay still revokes the family and bumps `token_version`
- [ ] 4.15 Review fixes (test-coverage lens): upsert overwrite, growth omitted on a read failure, Premium non-activating event + `manual_admin` + shadow-banned, remainder arithmetic over `admin_app`, snapshot-failure WARN line, reuse boundary at 31 s, `revokeSingle` whole-second boundary, shadow-banned DAU

## 5. Docs

- [x] 5.1 `docs/07-Operations.md` § Operational Dashboard: shipped vs deferred status
- [x] 5.2 Admin board frame 3 caption: move DAU/MAU, health check and token reuse to shipped
- [x] 5.3 `docs/07` status + frame 3 caption: Premium paid · referral and the DB-size trend move to shipped

## 6. Verification

- [x] 6.1 Gate (after the hub's go): `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test -Dkotest.tags='!network' --no-daemon`
- [x] 6.2 Local admin E2E (slot C: Ktor 8183, PG 54333, Redis 63793): SEBELUM / SESUDAH panels of `/admin/`, including a DEGRADED health state and a seeded token-reuse family
- [ ] 6.3 Review lenses per CLAUDE.md (one review sub-agent at a time)
- [ ] 6.4 Staging read-only smoke of `/admin/` in the hub's staging slot
- [ ] 6.5 Operator (via hub): re-run `dev/scripts/provision-admin-app-staging.sh` after the V49 deploy, then confirm the growth row appears once two daily readings exist

## 7. Archive

- [ ] 7.1 `/opsx:archive`: sync the three deltas; update the dashboard Purpose line (DAU/MAU, health, token reuse, Premium and the 7-day DB-size growth no longer deferred) and the retention Purpose line (each run also records the day's database size)
- [ ] 7.2 #303: progress comment listing what shipped and what remains; keep it open; remove `burning-down`
