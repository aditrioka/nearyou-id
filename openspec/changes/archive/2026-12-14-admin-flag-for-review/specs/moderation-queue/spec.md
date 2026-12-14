## ADDED Requirements

### Requirement: admin_flag rows are written only by the admin flag action, as an idempotent upsert that reopens a resolved flag

The only writer of `trigger = 'admin_flag'` rows SHALL be the admin flag action `POST /admin/moderation-queue/flag` (capability `admin-moderation-queue`). No user-facing route, worker, or automated moderation layer SHALL write an `admin_flag` row.

The writer SHALL keep at most one `admin_flag` row per `(target_type, target_id)`, relying on the V9 `UNIQUE (target_type, target_id, trigger)`. Inside one transaction it SHALL lock the existing `admin_flag` row for the target, if any, with `SELECT … FOR UPDATE`, and then:
- **No row:** INSERT `(target_type, target_id, 'admin_flag', notes)` with `ON CONFLICT (target_type, target_id, trigger) DO NOTHING`. If the conflict path took effect because a concurrent flag inserted first, the call SHALL be a no-op.
- **`pending` row:** the call SHALL be a no-op that changes nothing, including the existing `notes`.
- **`resolved` row:** the writer SHALL reopen it with `status = 'pending'`, `resolution = NULL`, `resolved_by = NULL`, `resolved_at = NULL`, `notes =` the new note, and `created_at = NOW()`. This is the same reopen shape the `username_flagged` writer uses.

The writer SHALL leave `priority` at its default of 5.

#### Scenario: The first flag inserts one pending row
- **GIVEN** a post with no `moderation_queue` row
- **WHEN** an admin flags the post with a note
- **THEN** exactly one row exists for `(post, <post_id>, admin_flag)` with `status = 'pending'`, `notes` equal to the note, `priority = 5`, and `resolution`, `resolved_by` and `resolved_at` NULL

#### Scenario: A repeat flag on a pending row changes nothing
- **GIVEN** a pending `admin_flag` row for a target with note `A`
- **WHEN** an admin flags the same target with note `B`
- **THEN** `SELECT COUNT(*)` for that `(target_type, target_id, 'admin_flag')` returns 1 AND the row's `notes` is still `A` AND its `created_at` is unchanged

#### Scenario: A flag on a resolved row reopens it
- **GIVEN** an `admin_flag` row for a target resolved with `resolution = 'keep'` by admin `X`
- **WHEN** an admin flags the same target with note `C`
- **THEN** the same row (same `id`) has `status = 'pending'`, `resolution`, `resolved_by` and `resolved_at` NULL, `notes = 'C'`, and a `created_at` later than before

#### Scenario: Concurrent first flags persist one row and neither errors
- **WHEN** two transactions flag the same target concurrently and neither sees an existing row
- **THEN** exactly one `admin_flag` row exists for the target AND neither transaction fails AND exactly one of the two calls reports a flag

#### Scenario: No other code path writes an admin_flag row
- **WHEN** the backend main sources are scanned for SQL that INSERTs or UPDATEs `moderation_queue` with the literal `'admin_flag'`
- **THEN** the only match SHALL be in `ModerationQueueFlagRepository`

#### Scenario: A flag coexists with other triggers on the same target
- **GIVEN** a post with a pending `uu_ite_keyword_match` row
- **WHEN** an admin flags the post
- **THEN** a separate `admin_flag` row is inserted AND the `uu_ite_keyword_match` row is unchanged

## MODIFIED Requirements

### Requirement: moderation_queue is read only by authenticated admin-panel surfaces

V9 shipped `moderation_queue` write-only (no reader endpoint); the Phase 3.5 admin panel now owns every reader. No user-facing endpoint (any `/api/v1/*` route serving the mobile clients) SHALL read or return `moderation_queue` rows. The only HTTP surfaces that read `moderation_queue` SHALL be routes under `/admin/*` behind the admin session middleware (and its CSRF gate for writes), each owned by its own admin capability:

- `admin-moderation-queue` — `GET /admin/moderation-queue` lists the queue rows themselves (report or no report), excluding the `username_flagged` and `csam_detected` triggers that have their own surfaces; its flag action (`POST /admin/moderation-queue/flag`) reads and locks the target's existing `admin_flag` row (`SELECT … FOR UPDATE`) before inserting or reopening it.
- `admin-report-queue` — `GET /admin/reports` attaches the representative `moderation_queue` context (never an `admin_flag` row) to the report-queue listing, and its queue-resolution action (`POST /admin/moderation-queue/{id}/resolve`, also used by the `admin-moderation-queue` viewer) reads and transitions the queue row (the per-report `POST /admin/reports/{id}/resolve` updates `reports` only).
- `admin-premium-username-oversight` — `GET /admin/username-oversight` lists the `username_flagged` rows, and `POST /admin/username-oversight/flags/{queue_id}/resolve` reads the row it resolves.
- `admin-operational-dashboard` — `GET /admin/` counts the pending rows in the `admin-moderation-queue` scope.

A new reader SHALL land as an admin capability under `/admin/*`, never as a user-facing route.

#### Scenario: No user-facing route returns moderation_queue rows

- **WHEN** inspecting the backend's `/api/v1/*` route handlers and the repositories they call
- **THEN** none reads `moderation_queue` (every `SELECT` against it sits behind an `/admin/*` route), so no user-facing response can contain `moderation_queue` rows

#### Scenario: The admin readers sit behind the admin session

- **WHEN** a request without a valid admin session calls `GET /admin/reports`, `GET /admin/moderation-queue`, or `GET /admin/username-oversight`
- **THEN** the response redirects to `/admin/login` AND no `moderation_queue` content is disclosed
