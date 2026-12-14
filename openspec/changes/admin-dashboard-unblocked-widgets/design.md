## Context

`admin-operational-dashboard` (#296, archived 2026-06-13) shipped the dashboard and parked twelve widgets in one deferred requirement. #303 tracks them. Its design D5 deferred DAU/MAU and the health summary specifically, to keep the dashboard DB-only. A 2026-12-14 re-triage against `main` (STG-23) found that three of the parked widgets have a usable source today. The full per-widget triage table is in the STG-23 notes and is summarised under D5 below.

## Goals / Non-Goals

**Goals:**
- Ship the health summary, DAU/MAU and token-reuse widgets.
- Correct D5's wrong premise about Redis.
- Narrow the deferred requirement so it states the real reason for each item that stays parked.

**Non-Goals:**
- Any migration.
- Any new vendor client.
- Any write path.
- Any change to `/health/*` behaviour.
- Any change to reuse-detection behaviour.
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

Retention keeps the window intact. The cleanup worker deletes a row only once `expires_at < NOW() − 1 day`, where `expires_at = created_at + 30 d`, or once `last_used_at` is 90 days old. Every row created in the last 30 days therefore still exists. Hard-deleted accounts lose their rows, which is correct, since they are not active.

**Rejected:**
- `login_events` (V35): it records the same sign-in/refresh events, but writes are best-effort, it carries IP and fingerprint columns, and `admin_app` has no grant, so a grant change and a staging re-provision would buy nothing.
- A posting-based proxy: it measures something else.

The card is titled **Active users** and its rows read **DAU · 24 h** and **MAU · 30 d**. A caption reads *sign-in or session refresh*, so the number never claims more than it measures.

`// ponytail:` `refresh_tokens` has no `created_at` index, so this is one seq scan per dashboard load over about 31 days of session rows. Staging is tiny. Add a `created_at` index when production row counts make the page slow.

### D3 — Token-reuse hits are derived from the revoke trace, exact under today's writers

Reuse detection (`RefreshTokenService.rotate`) calls `revokeFamily` when a row whose `used_at` is set is presented more than `REFRESH_OVERLAP_SECONDS` (30 s) after its first use. `revokeFamily` is its **only** caller. The other revoke writer, logout's `revoke(id)`, revokes the presented current token, whose `used_at` is NULL. `markUsed` keeps the first use (`used_at = COALESCE(used_at, ?)`).

So a reuse event is exactly a family with a row matching: `used_at IS NOT NULL AND revoked_at > used_at + 30 s`. The widget counts `COUNT(DISTINCT family_id)` with `revoked_at` ≥ now − 24 h. Several used rows in one revoked family count once, and a replay of an already-revoked family is rejected before any new revoke, so it cannot count twice.

The 30 s is bound from the `REFRESH_OVERLAP_SECONDS` constant, not re-typed.

**Guard.** A test seeds a logout-revoked unused token, which must not count, and a reuse-revoked three-row family, which counts as 1. The KDoc on `revokeFamily` / `revoke` points at this count. That KDoc is the review hook if a future change, such as a "sign out everywhere", starts revoking used rows. That change would then add a `revoked_reason` column.

**Rejected now:** adding `revoked_reason`, or a `security_events` table. Either means a migration plus a write-path change in auth, to record something the trace already identifies exactly.

Only the count is rendered. The log line keeps user id, family id, IP hash and user agent. The dashboard shows none of them.

### D4 — Layout follows the shipped cardlet idiom, not the mockup's KPI tiles

#296 translated frame 3's KPI tiles into `.cardlet` + `dl.kv` cards in titled sections. The new cards follow that translation so the page stays one idiom:

| Section | Card | Content |
|---|---|---|
| Activity | **Active users** (first, as DAU/MAU leads frame 3's KPI row) | DAU and MAU rows |
| System | **Health check** (before Database size) | `ALL GREEN` (`.st.ok`) or `DEGRADED` (`.st.err`), per frame 3, plus one row per check: name → `ok · N ms` or the error code |
| System | **Token reuse** (after Database size) | Count over the last 24 h, per frame 3's "Token reuse hits · last 24 h" |

The System section now renders whenever any of its cards does. Database size keeps its own omission rule. One `person` glyph is added to `icons.peb`. Health uses the existing `speed` glyph and token reuse the existing `key` glyph.

### D5 — What stays deferred, and why

| Widget | Status | Reason |
|---|---|---|
| Subscription paid-vs-referral; RevenueCat signature-fail | Scope-cut | Payments (2026-12-03). The latter is also a log line only. |
| CSAM detection events | Scope-cut | Images. `admin_app` has only an `(id, kominfo_reported_at)` column grant on the evidence table. |
| Attestation failure rate | Scope-cut | Attestation. |
| Amplitude funnel embed | Scope-cut | Analytics. |
| Anomaly spike banner | No source | `docs/02`'s rule is per-user image *delivery* vs baseline (Cloudflare Images monitoring). |
| Sentry error rate + embed | External | Needs a new Sentry API token plus an `:infra` client. Sentry refuses iframe embedding. |
| Realtime cost / MAU | External | Production-billing metric. |
| Resend delivery rate | No source | No Resend integration exists. |
| DB-size trend | Pending | Needs a snapshot table (migration). |

All of these stay in the narrowed requirement, and #303 remains their tracker.

## Risks / Trade-offs

- **DAU/MAU is a proxy.** Mitigated by the label and caption (D2). Guest browsing is not counted, which is correct because the count covers authenticated users.
- **The token-reuse count can drift if a future writer revokes used rows.** Mitigated by the KDoc pointer and the logout-exclusion test (D3).
- **Dashboard latency now includes the Supabase probe** (up to 1.5 s, usually under 0.5 s warm). It is capped at 2 s, and the dashboard is a solo-operator page.
- **Two seq scans over `refresh_tokens` per load.** Fine at staging scale. The upgrade path is in D2.

## Migration Plan

No migration. Deploy is code-only, and rollback is a revert.

## Open Questions

Pending the operator (via the STG hub), each extending this change if accepted:
1. DB-size trend: needs a `db_size_snapshots` table (migration V48+), written daily by the existing `/internal/cleanup` worker.
2. Premium-active (paid · referral) tile: the sources and grants exist, but it falls inside the payments scope-cut.
