## Context

`admin-operational-dashboard` (#296, archived 2026-06-13) shipped the dashboard and parked twelve widgets in one deferred requirement. #303 tracks them. Its design D5 deferred DAU/MAU and the health summary specifically, to keep the dashboard DB-only. A 2026-12-14 re-triage against `main` (STG-23) found that three of the parked widgets have a usable source today. The operator then approved two more on the same day: the Premium paid/referral tile, which reads the shipped billing tables, and the DB-size trend, which needs one small table (V49). The full per-widget triage table is in the STG-23 notes and is summarised under D5 below.

## Goals / Non-Goals

**Goals:**
- Ship the health summary, DAU/MAU, token-reuse, Premium paid/referral and DB-size trend widgets.
- Correct D5's wrong premise about Redis.
- Narrow the deferred requirement so it states the real reason for each item that stays parked.

**Non-Goals:**
- Any migration beyond the one snapshot table (V49).
- Any new vendor client.
- Any write path from the dashboard page. The one new write is the retention worker's daily snapshot upsert (D7).
- Any change to `/health/*` behaviour.
- Any change to reuse detection itself. The logout fix (D3) only stops sign-out from revoking a token reuse detection would otherwise catch.
- The widgets that stay deferred (D5).

## Decisions

### D1 — Health summary reuses the `/health/ready` probe runner in-process

`HealthRoutes.kt`'s `runReadyProbes` becomes `internal`, and `/health/ready` keeps calling it unchanged. The admin module takes a `readinessCheck: suspend () -> List<HealthCheck>` seam. `Application.kt` binds it to the same three probe beans, so the dashboard and `/health/ready` cannot drift: they share the same probes, budgets (500 / 200 / 1500 ms), outer 2 s cap and check order.

**Rejected:** an HTTP self-call to `/health/ready`. It spends the per-IP `/health` rate-limit budget, it goes back out through the Cloudflare/Cloud Run front door, and it adds failure modes the probes don't have.

The seam defaults to an empty list, and the card is omitted when the list is empty. Standalone admin wiring in tests renders no card.

The probes run after the stats load, sequentially. A solo-operator page can absorb the ≤2 s worst case. `// ponytail:` run them concurrently with the stats load if dashboard latency becomes a complaint.

The Postgres probe uses the main pool, not `admin_app`. That is deliberate: the widget reports app readiness, exactly as `/health/ready` does. No probe writes anything: Redis is `PING`, Postgres is `SELECT 1`, and Supabase is an HTTP GET.

### D2 — DAU / MAU is a labelled session-activity count from `refresh_tokens`

D5 named Redis "sliding-window session tracking" as the canonical source. In fact those keys are `timeline_offset:{user:…}:<session>` and `timeline_rolling:{user:…}`, one-hour TTL timeline caps. They hold no daily activity, so no DAU/MAU source exists in Redis.

The database does have one. `RefreshTokenService` inserts a `refresh_tokens` row for every sign-in, sign-up and rotation, and the access token lives 15 minutes, so any user active in a rolling window almost always issues a row inside it. The only miss is a user whose entire activity in the window fits inside an access token issued just before the window opened.

| Count | Query | Bound |
|---|---|---|
| DAU | `COUNT(DISTINCT user_id)` with `created_at` ≥ now − 24 h | Kotlin-bound clock, no `NOW()` |
| MAU | `COUNT(DISTINCT user_id)` with `created_at` ≥ now − 30 d | Kotlin-bound clock, no `NOW()` |

Retention keeps the window intact. The cleanup worker deletes a row only once `expires_at < NOW() − 1 day`, where `expires_at = created_at + 30 d`, or once `last_used_at` is 90 days old. Every row created in the last 30 days therefore still exists, with two exceptions. Hard-deleted accounts lose their rows, which is correct, since they are not active. `logout-all` deletes the caller's rows, so such a user drops out until their next sign-in. No mobile caller exists today, so this is a ceiling, not a skew.

**Rejected:**
- `login_events` (V35): it records the same sign-in/refresh events, but writes are best-effort, it carries IP and fingerprint columns, and `admin_app` has no grant, so a grant change and a staging re-provision would buy nothing.
- A posting-based proxy: it measures something else.

The card is titled **Active users** and its rows read **DAU · 24 h** and **MAU · 30 d**. A caption reads *sign-in or session refresh*, so the number never claims more than it measures.

`// ponytail:` `refresh_tokens` has no `created_at` index, so this is one seq scan per dashboard load over about 31 days of session rows. Staging is tiny. Add a `created_at` index when production row counts make the page slow.

### D3 — Token-reuse hits are derived from the revoke trace, made exact by a logout fix

Reuse detection (`RefreshTokenService.rotate`) calls `revokeFamily` when a row whose `used_at` is set is presented more than `REFRESH_OVERLAP_SECONDS` (30 s) after its first use. `revokeFamily` is its **only** caller. `markUsed` keeps the first use (`used_at = COALESCE(used_at, ?)`).

The other revoke writer, logout's `revoke(id)`, revoked whatever token the client presented. The first draft assumed that was always the current, unused token. Review found otherwise: a logout presenting a stale token (already rotated more than 30 s earlier, e.g. after a lost rotation response) left the same trace as a reuse. Any signed-in user could also inflate the count on purpose: sign in, rotate, wait 31 s, log out with the old token. The operator chose to fix the writer (2026-12-14). `RefreshTokenService.revokeSingle` now leaves a token first used more than 30 s ago unrevoked (`auth-session` MODIFIED). Such a token can no longer rotate, so nothing is lost. Leaving it unrevoked keeps reuse detection armed: a later replay still revokes the family and bumps `token_version`, where before it was silently rejected as already revoked. A token used inside the overlap is still revoked. Both sides compare whole seconds (`SECONDS.between` truncates), so a sign-out revoke lands before `used_at + 31 s` and a reuse revoke at or after it; the count starts at 31 s. A reuse-revoked family of a user who then calls `logout-all` drops out of the count, since that endpoint deletes rows.

So a reuse event is exactly a family with a row matching: `used_at IS NOT NULL AND revoked_at > used_at + 30 s`. The widget counts `COUNT(DISTINCT family_id)` with `revoked_at` ≥ now − 24 h. Several used rows in one revoked family count once, and a replay of an already-revoked family is rejected before any new revoke, so it cannot count twice.

The 30 s is bound from the `REFRESH_OVERLAP_SECONDS` constant, not re-typed.

**Guard.** A test seeds a logout-revoked unused token, which must not count, and a reuse-revoked three-row family, which counts as 1. A logout test drives the real flow: logout with a stale token leaves the count unchanged, and the later replay trips reuse detection and adds 1. The KDoc on `revokeFamily` / `revoke` points at this count. That KDoc is the review hook if a future change, such as a "sign out everywhere", starts revoking used rows. That change would then add a `revoked_reason` column.

**Rejected now:** adding `revoked_reason`, or a `security_events` table. Either means a migration plus a write-path change in auth, to record something the trace already identifies exactly.

Only the count is rendered. The log line keeps user id, family id, IP hash and user agent. The dashboard shows none of them.

### D4 — Layout follows the shipped cardlet idiom, not the mockup's KPI tiles

#296 translated frame 3's KPI tiles into `.cardlet` + `dl.kv` cards in titled sections. The new cards follow that translation so the page stays one idiom:

| Section | Card | Content |
|---|---|---|
| Activity | **Active users** (first, as DAU/MAU leads frame 3's KPI row) | DAU and MAU rows |
| System | **Health check** (before Database size) | `ALL GREEN` (`.st.ok`) or `DEGRADED` (`.st.err`), per frame 3, plus one row per check: name → `ok · N ms` or the error code |
| System | **Token reuse** (after Database size) | Count over the last 24 h, per frame 3's "Token reuse hits · last 24 h" |
| Activity | **Premium** (second) | Active, Paid, Referral rows, plus "No billing event" when that remainder is above 0 (D6) |
| System | Database size gains a **Growth · 7 d** row | Signed bytes per day, omitted with fewer than two readings (D7) |

The System section now renders whenever any of its cards does. Database size keeps its own omission rule. One `person` glyph is added to `icons.peb`. Health uses the existing `speed` glyph and token reuse the existing `key` glyph.

### D5 — What stays deferred, and why

| Widget | Status | Reason |
|---|---|---|
| RevenueCat signature-fail | Scope-cut | Payments (2026-12-03), and the failure is a log line only today. |
| CSAM detection events | (b) upstream: image upload not built (scope cut) | Images. `admin_app` has only an `(id, kominfo_reported_at)` column grant on the evidence table. |
| Attestation failure rate | Scope-cut | Attestation. |
| Amplitude funnel embed | Scope-cut | Analytics. |
| Anomaly spike banner | No source | `docs/02`'s rule is per-user image *delivery* vs baseline (Cloudflare Images monitoring). |
| Sentry error rate + embed | External | Needs a new Sentry API token plus an `:infra` client. Sentry refuses iframe embedding. |
| Realtime cost / MAU | External | Production-billing metric. |
| Resend delivery rate | No source | No Resend integration exists. |

All of these stay in the narrowed requirement, and #303 remains their tracker.

### D6 — Premium splits premium users by the source of their latest activating event

Premium is `subscription_status IN ('premium_active', 'premium_billing_retry')` on a live user: only `EXPIRATION` flips a user to free, so billing retry is still Premium. The split takes, per user, the newest `subscription_events` row of type `initial_purchase`, `renewal` or `grant`. "Newest" is by the event's own time, `entitlement_start` (RevenueCat's `purchased_at`), falling back to `created_at`. Ordering by `created_at` alone would let a late-delivered webhook flip a user, because RevenueCat retries can arrive out of order:

| Source of that row | Counts as |
|---|---|
| `paid` | Paid |
| `referral`, `manual_admin` | Referral |
| no such row | Active only, shown as "No billing event" |

The webhook writes the event and the status in one transaction, so "no such row" happens only when someone set the status by hand (`promote-staging-user.sh` on staging). One query: the users partial index `users_subscription_idx`, plus a `LATERAL ... LIMIT 1` that looks up `subscription_events_user_idx` by user and sorts that user's few rows.

`granted_entitlements` is not read. It is the referral worker's grant ledger, not the entitlement state, and it misses the admin manual grant, which writes no ledger row. The `GRANT` webhook echo with `source = 'referral'` covers both paths.

`// ponytail:` a paying subscriber whose newest event is a referral grant counts as Referral until their next renewal. Split on entitlement windows if that skew ever matters.

The 2026-12-03 scope cut deferred new payments work. This widget is a read of tables the shipped purchase loop already fills, and the operator approved it on 2026-12-14.

### D7 — DB-size trend: one snapshot a day from the retention worker

`db_size_snapshots (snapshot_date DATE PRIMARY KEY, size_bytes BIGINT NOT NULL)` (V49).

**Writer.** The daily retention worker (`/internal/cleanup`) upserts today's (UTC) row with `pg_database_size(current_database())` on the main pool, after the database sweeps and before the export step. The step is fail-soft: a failure logs `event=db_size_snapshot_failed` and the run carries on. The response body and the `retention_cleanup` INFO line are unchanged. A same-day re-run overwrites the day's reading.

**Reader.** The dashboard reads the readings dated within the last 7 days, up to today, over `admin_app`. The trend is the newest reading minus the oldest, divided by the days between them, rendered as `+18.0 MB/day` (frame 3's DB-size KPI). With fewer than two readings, or no grant, the row is omitted, as the size itself already is.

**Grant.** `admin_app` needs `GRANT SELECT ON db_size_snapshots` (one line in `admin-app-grants.sql`). On staging, `provision-admin-app-staging.sh` must be re-run after the deploy. Until then the row is simply absent. The deploy order is therefore safe either way.

**Rejected:**
- A separate scheduler job: another Cloud Scheduler entry for one statement a day.
- Writing from the dashboard: the page is read-only by requirement.
- A sparkline of absolute sizes: it renders as near-flat bars.

No retention sweep. One row a day is about 365 rows a year, with no personal data.

## Risks / Trade-offs

- **DAU/MAU is a proxy.** Mitigated by the label and caption (D2). Guest browsing is not counted, which is correct because the count covers authenticated users.
- **The token-reuse count can drift if a future writer revokes used rows.** Mitigated by the KDoc pointer, the logout-exclusion test and the stale-token logout test (D3).
- **Dashboard latency now includes the Supabase probe** (up to 1.5 s, usually under 0.5 s warm). It is capped at 2 s, and the dashboard is a solo-operator page.
- **Two seq scans over `refresh_tokens` per load.** Fine at staging scale. The upgrade path is in D2.
- **The Premium split follows the latest event, not the entitlement window.** See the ceiling noted in D6.
- **The DB-size trend depends on the worker running daily.** A missed day just widens the gap between readings, and the per-day average still holds.

## Migration Plan

`V49__db_size_snapshots.sql` creates the table. It is additive and has no backfill: the first reading lands on the next worker run, and the trend row appears from the second day.

Operator step on staging after the deploy: re-run `dev/scripts/provision-admin-app-staging.sh`, which adds the `admin_app` SELECT. Before that step the trend row is omitted and the rest of the dashboard is unaffected.

Rollback: revert the code. The table is harmless if left in place, and Flyway history keeps V49.

## Open Questions

None. The operator approved both pending items on 2026-12-14: the DB-size trend (D7) and the Premium tile (D6).
