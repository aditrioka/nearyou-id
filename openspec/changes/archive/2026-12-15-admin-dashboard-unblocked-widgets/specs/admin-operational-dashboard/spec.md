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
- **AND** the page SHALL render the greeting, the three scaffold quick-link stat cards plus the Moderation queue card, and the operational widgets (active users, premium users by source, posts/signups/reports volume, top active cities, health check, database size with its growth trend, token reuse), each subject to its own omission rule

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
- they need new work under the 2026-12-03 staging scope cut (payments, images, attestation, analytics). A read of tables that already exist is not new work: the Premium widget reads the shipped billing tables, approved by the operator on 2026-12-14.

Each widget names its blocker category per `docs/12` §3: (a) operator-held input, (b) upstream or external dependency, (c) operator product decision. Decision 2026-12-03 is recorded on gate tracker #556.

The deferred cluster is:

| Widget | Blocker |
|---|---|
| Sentry error-rate embed | (a) a Sentry API credential the operator must issue, plus a client to read it |
| Amplitude funnel embed | (c) analytics scope cut, 2026-12-03 |
| Anomaly spike-alert banner | (b) its rule is per-user image delivery vs baseline; image upload is not built (scope cut 2026-12-03) |
| Realtime cost per MAU | (b) Supabase production billing metric, external |
| Attestation failure rate | (c) attestation scope cut, 2026-12-03 |
| CSAM detection events | (b) rows come only from image upload, which is not built (scope cut 2026-12-03) |
| RevenueCat webhook signature-fail count | (c) payments scope cut, 2026-12-03 (the failure is a log line only today) |
| Resend email delivery rate | (b) no Resend integration exists |

While these widgets are deferred, the dashboard SHALL NOT query `granted_entitlements` or `csam_detection_archive`, even though those tables exist.

The `follow-up` GitHub issue #303 SHALL track this cluster and reference this requirement, so a future change has a requirement to modify.

#### Scenario: Deferred tiles are not rendered and their sources are not queried

- **GIVEN** an authenticated session
- **WHEN** `GET /admin/` is served
- **THEN** the response SHALL be 200
- **AND** the response SHALL contain no CSAM-events tile, no attestation-failure tile, and no other deferred-cluster tile
- **AND** the dashboard SHALL issue no query against `granted_entitlements` or `csam_detection_archive`

#### Scenario: Deferral is tracked

- **WHEN** this change ships
- **THEN** the `follow-up`-labeled GitHub issue #303 SHALL remain open
- **AND** it SHALL enumerate the remaining deferred cluster and point at this requirement

### Requirement: Database-size widget

The dashboard SHALL render a database-size widget showing the current size of the database via `pg_database_size(current_database())`. If the `admin_app` role cannot execute `pg_database_size`, the widget SHALL be omitted rather than error the page.

The widget SHALL also show a growth trend, read from the `db_size_snapshots` table (one reading per UTC day, written by the retention worker): the average daily growth across the readings dated within the last 7 days up to today (UTC), computed as the newest reading minus the oldest, divided by the days between them, and shown signed, per day, in human-readable units. The trend row SHALL be omitted when fewer than two readings fall in that window, or when the role cannot read the table; neither case SHALL error the page. The window SHALL be bound from the server clock.

#### Scenario: Database size renders a current value

- **GIVEN** an authenticated session
- **WHEN** `GET /admin/` is served
- **THEN** the database-size widget SHALL show the current database size as a human-readable value

#### Scenario: Database-size widget is omitted when unavailable

- **GIVEN** an authenticated session
- **AND** the size query is unavailable (e.g. the `admin_app` role cannot execute `pg_database_size`)
- **WHEN** `GET /admin/` is served
- **THEN** the response status SHALL be 200 with the database-size widget omitted, and the page SHALL NOT error

#### Scenario: Growth averages the 7-day window per day

- **GIVEN** an authenticated session
- **AND** readings of 1 000 000 bytes 7 days ago, 1 500 000 bytes 4 days ago and 4 500 000 bytes today, plus one reading 14 days ago
- **WHEN** `GET /admin/` is served
- **THEN** the growth row SHALL show 500 000 bytes per day, as a signed human-readable value
- **AND** the reading from 14 days ago SHALL NOT affect it

#### Scenario: Growth is omitted with fewer than two readings

- **GIVEN** an authenticated session
- **AND** only one reading dated within the last 7 days
- **WHEN** `GET /admin/` is served
- **THEN** the response status SHALL be 200
- **AND** the database-size widget SHALL show the current size with no growth row

## ADDED Requirements

### Requirement: Premium widget splits premium users by entitlement source

The dashboard SHALL render a Premium widget with three counts over users that are not soft-deleted and whose `subscription_status` is `premium_active` or `premium_billing_retry`:

| Count | Definition |
|---|---|
| Active | All such users |
| Paid | Those whose latest `subscription_events` row of type `initial_purchase`, `renewal` or `grant` has `source = 'paid'` |
| Referral | Those whose latest such row has `source` `referral` or `manual_admin` |

"Latest" SHALL be ordered by the event's own time (`entitlement_start`, RevenueCat's purchase time), falling back to `created_at` when it is null, so a webhook delivered out of order SHALL NOT change the split.

Banned and shadow-banned users are counted: the status is their entitlement, whatever their moderation state. A user with no such event (for example, a status set by hand on staging) SHALL count in Active only, and the widget SHALL then show that remainder as a separate "No billing event" row. The widget SHALL render only aggregate counts and no user identity, and SHALL NOT read `granted_entitlements`.

#### Scenario: Users split by the source of their latest activating event

- **GIVEN** an authenticated session
- **AND** five premium users:
  - one whose only event is a paid `initial_purchase`;
  - one whose only event is a referral `grant`;
  - one in `premium_billing_retry` whose paid `renewal` was followed by a `billing_issue`;
  - one whose paid `initial_purchase` was followed by a later referral `grant`;
  - one with no event
- **AND** a free user with a paid event, and a soft-deleted premium user
- **WHEN** `GET /admin/` is served
- **THEN** those users SHALL add 5 to Active, 2 to Paid and 2 to Referral

#### Scenario: A late-delivered webhook does not flip the split

- **GIVEN** an authenticated session
- **AND** a premium user whose referral `grant` has an `entitlement_start` 2 days ago
- **AND** a paid `initial_purchase` for the same user with an `entitlement_start` 10 days ago, processed (`created_at`) after the grant
- **WHEN** `GET /admin/` is served
- **THEN** that user SHALL count as Referral

#### Scenario: Users with no billing event are shown as a remainder

- **GIVEN** an authenticated session
- **AND** premium users of whom some have no activating event
- **WHEN** `GET /admin/` is served
- **THEN** the widget SHALL show a "No billing event" row with Active minus Paid minus Referral
- **AND** the row SHALL be absent when that remainder is 0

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

A `refresh_tokens` row is issued on every sign-in, sign-up and token rotation. The widget SHALL be labelled as a count of users with a sign-in or session refresh. Soft-deleted users (`deleted_at IS NOT NULL`) SHALL NOT be counted; banned and shadow-banned users are counted, as the widget measures session activity. `logout-all` deletes the caller's rows, so such a user drops out until their next sign-in. It SHALL NOT read Redis. Window starts SHALL be bound from the server clock, not `NOW()`. The widget SHALL render only the two aggregate counts and no user identity.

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

#### Scenario: A soft-deleted user is not counted

- **GIVEN** an authenticated session
- **AND** a soft-deleted user with a `refresh_tokens` row created 1 hour ago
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
- `revoked_at` is at least `used_at` plus the refresh overlap window (`REFRESH_OVERLAP_SECONDS`) plus one second. Reuse detection compares whole seconds, so it revokes from 31 s after first use, and a sign-out revoke within the overlap lands before that.

Each family SHALL count at most once.

A token revoked by sign-out SHALL NOT be counted: sign-out never revokes a token first used more than the overlap window ago (`auth-session` § Logout endpoints), and a sign-out revoke of a token used inside the window lands within it.

`logout-all` deletes the caller's rows, so a reuse-revoked family of a user who then signs out everywhere drops out of the count.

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
