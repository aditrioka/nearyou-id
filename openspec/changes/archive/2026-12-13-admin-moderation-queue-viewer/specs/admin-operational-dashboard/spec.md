## ADDED Requirements

### Requirement: Moderation-queue quick-link card

The dashboard SHALL render, in the quick-links row next to the scaffold's Report queue card, a "Moderation queue" card showing the count of `moderation_queue` rows with `status = 'pending'` in the `admin-moderation-queue` scope (every trigger except `username_flagged` and `csam_detected`) and the relative age of the oldest such row, linking to `/admin/moderation-queue?status=pending`. With no pending in-scope row it SHALL render a zero count and the empty placeholder for the age. Like every dashboard widget it is read-only and viewable by any admin role.

#### Scenario: The card counts pending in-scope rows only
- **GIVEN** an authenticated session AND 2 `pending` `area_spam` rows, 1 `resolved` `area_spam` row, 1 `pending` `username_flagged` row, and 1 `pending` `csam_detected` row
- **WHEN** `GET /admin/` is served
- **THEN** the Moderation queue card SHALL show a pending count of 2 AND link to `/admin/moderation-queue?status=pending`

#### Scenario: Zero-state renders a zero count
- **GIVEN** an authenticated session AND no `pending` in-scope `moderation_queue` row
- **WHEN** `GET /admin/` is served
- **THEN** the Moderation queue card SHALL show a pending count of 0 and the empty placeholder for the oldest age

## MODIFIED Requirements

### Requirement: `GET /admin/` renders the read-only Operational Dashboard

The `/admin/` index page SHALL render the Operational Dashboard per admin mockup board frame 3 — a read-only operational overview that extends the shared admin base layout, is served through the authenticated-session middleware, and is HTMX-rendered with a plain-`GET` fallback. The dashboard SHALL be viewable by **any** authenticated admin role (no role gate). The dashboard SHALL be strictly read-only: serving it SHALL NOT write any `admin_actions_log` row, SHALL NOT perform a CSRF-protected state change, and SHALL NOT mutate any table. It SHALL host the three quick-link stat cards from the scaffold landing plus the Moderation queue quick-link card as its first widgets, followed by the operational widgets defined below; all time arithmetic SHALL use UTC, computed server-side.

#### Scenario: Authenticated admin sees the dashboard

- **GIVEN** an authenticated admin session of any role (owner, admin, or moderator)
- **WHEN** `GET /admin/` is served
- **THEN** the response status SHALL be 200
- **AND** the page SHALL render the greeting, the three scaffold quick-link stat cards plus the Moderation queue card, and the operational widgets (posts/signups/reports volume, top active cities, database size)

#### Scenario: Unauthenticated request redirects to login

- **WHEN** `GET /admin/` is requested without a valid admin session
- **THEN** the response SHALL redirect to `/admin/login` (the established index auth behavior is preserved)

#### Scenario: Viewing the dashboard writes nothing

- **GIVEN** an authenticated admin session
- **AND** a snapshot of the `admin_actions_log` row count
- **WHEN** `GET /admin/` is served
- **THEN** the `admin_actions_log` row count SHALL be unchanged (the dashboard performs no audit-logged or state-changing action)
