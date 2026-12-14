## MODIFIED Requirements

### Requirement: `GET /admin/` renders the read-only Operational Dashboard

The `/admin/` index page SHALL render the Operational Dashboard per admin mockup board frame 3. It is a read-only operational overview: it extends the shared admin base layout, is served through the authenticated-session middleware, and is HTMX-rendered with a plain-`GET` fallback.

The dashboard SHALL be viewable by **any** authenticated admin role (no role gate).

The dashboard SHALL be strictly read-only. Serving it SHALL NOT:
- write any `admin_actions_log` row;
- perform a CSRF-protected state change;
- mutate any table;
- write any Redis key.

It SHALL host, as its first widgets, the three quick-link stat cards from the scaffold landing plus the Moderation queue quick-link card. The operational widgets defined below follow them. All time arithmetic SHALL use UTC, computed server-side.

#### Scenario: Authenticated admin sees the dashboard

- **GIVEN** an authenticated admin session of any role (owner, admin, or moderator)
- **WHEN** `GET /admin/` is served
- **THEN** the response status SHALL be 200
- **AND** the page SHALL render the greeting, the three scaffold quick-link stat cards plus the Moderation queue card, and the operational widgets (active users, posts/signups/reports volume, top active cities, health check, database size, token reuse)

#### Scenario: Unauthenticated request redirects to login

- **WHEN** `GET /admin/` is requested without a valid admin session
- **THEN** the response SHALL redirect to `/admin/login` (the established index auth behavior is preserved)

#### Scenario: Viewing the dashboard writes nothing

- **GIVEN** an authenticated admin session
- **AND** a snapshot of the `admin_actions_log` row count
- **WHEN** `GET /admin/` is served
- **THEN** the `admin_actions_log` row count SHALL be unchanged (the dashboard performs no audit-logged or state-changing action)

### Requirement: Operational widgets whose data source does not yet exist are deferred

Operational widgets SHALL be deferred, SHALL NOT be rendered, and their sources SHALL NOT be queried or called when any of the following applies:
- their data source does not exist;
- their source is an external service with no configured client;
- they fall under the 2026-12-03 staging scope cut (payments, images, attestation, analytics).

The deferred cluster is:

Each widget names its blocker category per `docs/12` §3: (a) operator-held input, (b) upstream or external dependency, (c) operator product decision. Decision 2026-12-03 is recorded on gate tracker #556.

| Widget | Blocker |
|---|---|
| Sentry error-rate embed | (a) a Sentry API credential the operator must issue, plus a client to read it |
| Amplitude funnel embed | (c) analytics scope cut, 2026-12-03 |
| Anomaly spike-alert banner | (b) its rule is per-user image delivery vs baseline; image upload is not built (scope cut 2026-12-03) |
| Subscription paid-vs-referral breakdown | (c) payments scope cut, 2026-12-03 |
| Realtime cost per MAU | (b) Supabase production billing metric, external |
| Attestation failure rate | (c) attestation scope cut, 2026-12-03 |
| CSAM detection events | (b) rows come only from image upload, which is not built (scope cut 2026-12-03) |
| RevenueCat webhook signature-fail count | (c) payments scope cut, 2026-12-03 (the failure is a log line only today) |
| Resend email delivery rate | (b) no Resend integration exists |
| Database-size historical trend | (c) pending the operator: it needs a snapshot table, a migration |

While these widgets are deferred, the dashboard SHALL NOT query `subscription_events`, `granted_entitlements` or `csam_detection_archive`, even though those tables exist.

The `follow-up` GitHub issue #303 SHALL track this cluster and reference this requirement, so a future change has a requirement to modify.

#### Scenario: Deferred tiles are not rendered and their sources are not queried

- **GIVEN** an authenticated session
- **WHEN** `GET /admin/` is served
- **THEN** the response SHALL be 200
- **AND** the response SHALL contain no subscription-breakdown tile, no CSAM-events tile, no attestation-failure tile, and no other deferred-cluster tile
- **AND** the dashboard SHALL issue no query against `subscription_events`, `granted_entitlements` or `csam_detection_archive`

#### Scenario: Deferral is tracked

- **WHEN** this change ships
- **THEN** the `follow-up`-labeled GitHub issue #303 SHALL remain open
- **AND** it SHALL enumerate the remaining deferred cluster and point at this requirement

## ADDED Requirements

### Requirement: Health-check status widget

The dashboard SHALL render a health-check widget built from the same dependency probes that `GET /health/ready` runs, in the same order:

| Order | Check |
|---|---|
| 1 | `postgres` |
| 2 | `redis` |
| 3 | `supabase_realtime` |

The probes SHALL use the same per-probe timeouts and the same 2-second outer cap as `/health/ready`. The widget SHALL call them in-process, not via an HTTP request to `/health/ready`, and SHALL NOT consume the `/health` per-IP rate-limit budget.

The widget SHALL show:
- an overall status of `ALL GREEN` when every check is ok, and `DEGRADED` otherwise;
- one row per check, showing either its latency in milliseconds (ok) or its probe error code (not ok).

A failed or timed-out probe SHALL NOT fail the page. When no probe runner is wired, the widget SHALL be omitted.

#### Scenario: All probes healthy

- **GIVEN** an authenticated session
- **AND** all three probes report ok
- **WHEN** `GET /admin/` is served
- **THEN** the health-check widget SHALL show `ALL GREEN`
- **AND** it SHALL show one row each for `postgres`, `redis` and `supabase_realtime` with their latencies

#### Scenario: A failing probe degrades the widget, not the page

- **GIVEN** an authenticated session
- **AND** the `supabase_realtime` probe reports not ok with error code `timeout`
- **WHEN** `GET /admin/` is served
- **THEN** the response status SHALL be 200
- **AND** the health-check widget SHALL show `DEGRADED`
- **AND** the `supabase_realtime` row SHALL show `timeout`

#### Scenario: Unwired probe runner omits the widget

- **GIVEN** an authenticated session on an admin wiring with no probe runner
- **WHEN** `GET /admin/` is served
- **THEN** the response status SHALL be 200
- **AND** no health-check widget SHALL be rendered

### Requirement: Active-users widget counts users with session activity

The dashboard SHALL render an active-users widget with two counts:

| Count | Definition |
|---|---|
| DAU | Distinct `refresh_tokens.user_id` with a row `created_at` in the last 24 hours |
| MAU | The same, over the last 30 days |

A `refresh_tokens` row is issued on every sign-in, sign-up and token rotation. The widget SHALL be labelled as a count of users with a sign-in or session refresh. It SHALL NOT read Redis. Window starts SHALL be bound from the server clock, not `NOW()`. The widget SHALL render only the two aggregate counts and no user identity.

#### Scenario: A user with several rotations counts once

- **GIVEN** an authenticated session
- **AND** one user has three `refresh_tokens` rows created in the last 24 hours
- **AND** a second user has one row created 10 days ago
- **WHEN** `GET /admin/` is served
- **THEN** the active-users widget SHALL show a DAU of 1 and a MAU of 2

#### Scenario: Rows outside the 30-day window are excluded

- **GIVEN** an authenticated session
- **AND** a user whose only `refresh_tokens` row was created 31 days ago
- **WHEN** `GET /admin/` is served
- **THEN** that user SHALL NOT be counted in DAU or MAU

#### Scenario: Zero-state renders zero counts

- **GIVEN** an authenticated session against a database with no `refresh_tokens` row created in the last 30 days
- **WHEN** `GET /admin/` is served
- **THEN** the active-users widget SHALL render a DAU of 0 and a MAU of 0

### Requirement: Token-reuse widget counts refresh-token families revoked by reuse detection

The dashboard SHALL render a token-reuse widget showing how many refresh-token families were revoked by reuse detection in the last 24 hours.

A family counts when it has a `refresh_tokens` row that meets all of these conditions:
- `used_at` is not null;
- `revoked_at` is within the window;
- `revoked_at` is later than `used_at` plus the refresh overlap window (`REFRESH_OVERLAP_SECONDS`).

Each family SHALL count at most once.

A token revoked by sign-out SHALL NOT be counted: sign-out revokes the current, unused token.

The widget SHALL render only the count. It SHALL NOT render any user id, family id, IP hash, user agent or token material.

#### Scenario: One reuse event counts once

- **GIVEN** an authenticated session
- **AND** a three-row family whose first two rows were used and whose rows were all revoked together 2 minutes after the reused row's first use, 1 hour ago
- **WHEN** `GET /admin/` is served
- **THEN** the token-reuse widget SHALL show 1

#### Scenario: A sign-out revoke is not counted

- **GIVEN** an authenticated session
- **AND** a family whose only revoked row has a null `used_at` (revoked by sign-out 1 hour ago)
- **WHEN** `GET /admin/` is served
- **THEN** the token-reuse widget SHALL show 0

#### Scenario: Reuse outside the window is excluded

- **GIVEN** an authenticated session
- **AND** a family revoked by reuse detection 25 hours ago
- **WHEN** `GET /admin/` is served
- **THEN** that family SHALL NOT be counted
