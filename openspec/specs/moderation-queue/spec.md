# moderation-queue Specification

## Purpose

The moderation-queue capability defines the admin-triage table that surfaces content needing human review. Rows carry `(target_type, target_id, trigger)` with the `trigger` enum reserving 7 values (`auto_hide_3_reports`, `perspective_api_high_score`, `uu_ite_keyword_match`, `admin_flag`, `csam_detected`, `anomaly_detection`, `username_flagged`) at V9 for forward-compatibility. V9 shipped only the first writer (the reports auto-hide path); writers for later triggers landed in subsequent changes, and V36 extended the enum with `area_spam`. UNIQUE `(target_type, target_id, trigger)` makes enqueueing idempotent so duplicate triggers do not flood the queue, and the `resolved_by` admin-FK (`ON DELETE SET NULL`) was backfilled by the V16 admin-users migration. Only authenticated admin-panel surfaces read the queue.
## Requirements
### Requirement: moderation_queue table created via Flyway V9

Migration `V9__reports_moderation.sql` SHALL create the `moderation_queue` table verbatim-aligned with `docs/05-Implementation.md` §789–814 with columns:
- `id UUID PRIMARY KEY DEFAULT gen_random_uuid()`
- `target_type VARCHAR(16) NOT NULL CHECK (target_type IN ('post', 'reply', 'user', 'chat_message'))`
- `target_id UUID NOT NULL`
- `trigger VARCHAR(32) NOT NULL CHECK (trigger IN ('auto_hide_3_reports', 'perspective_api_high_score', 'uu_ite_keyword_match', 'admin_flag', 'csam_detected', 'anomaly_detection', 'username_flagged'))`
- `status VARCHAR(16) NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'resolved'))`
- `resolution VARCHAR(32) CHECK (resolution IS NULL OR resolution IN ('keep', 'hide', 'delete', 'shadow_ban_author', 'suspend_author_7d', 'ban_author', 'accept_flagged_username', 'reject_flagged_username'))` (nullable)
- `priority SMALLINT NOT NULL DEFAULT 5`
- `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
- `resolved_at TIMESTAMPTZ` (nullable)
- `resolved_by UUID` (nullable; FK to `admin_users(id) ON DELETE SET NULL` shipped via the V16 `admin-schema-bootstrap` migration; the FK is validated via `ADD CONSTRAINT ... NOT VALID + VALIDATE CONSTRAINT`)
- `notes TEXT` (nullable)
- `UNIQUE (target_type, target_id, trigger)`

Plus two indexes:
- `moderation_queue_status_idx ON moderation_queue(status, priority, created_at)`
- `moderation_queue_target_idx ON moderation_queue(target_type, target_id)`

The `resolved_by` column carries a `COMMENT ON COLUMN` describing its FK to `admin_users(id) ON DELETE SET NULL`. The V9 migration shipped the column with a deferral comment ("deferred to the Phase 3.5 admin-users migration"); V16 replaces that comment with the now-shipped FK description (mirrors the `reports.reviewed_by` pattern).

#### Scenario: Table created in same migration as reports
- **WHEN** Flyway runs `V9__reports_moderation.sql` against a DB at V8
- **THEN** both `reports` and `moderation_queue` tables exist after the migration succeeds

#### Scenario: All canonical columns present
- **WHEN** querying `information_schema.columns WHERE table_name = 'moderation_queue'`
- **THEN** every column above is present with its documented type, nullability, and default

#### Scenario: UNIQUE constraint on (target_type, target_id, trigger)
- **WHEN** two INSERTs attempt the same `(target_type, target_id, trigger)` tuple
- **THEN** the second INSERT fails with SQLSTATE `23505` (unique-violation)

#### Scenario: target_type CHECK rejects out-of-enum value
- **WHEN** an INSERT supplies `target_type = 'dm'`
- **THEN** the INSERT fails with a check-constraint violation

#### Scenario: Full trigger enum ships at V9 (forward-compatible)
- **WHEN** an INSERT supplies `trigger` from any of the 7 enum values
- **THEN** the INSERT succeeds (each value in `('auto_hide_3_reports', 'perspective_api_high_score', 'uu_ite_keyword_match', 'admin_flag', 'csam_detected', 'anomaly_detection', 'username_flagged')` passes the CHECK)

#### Scenario: trigger CHECK rejects out-of-enum value
- **WHEN** an INSERT supplies `trigger = 'spam_pattern_detected'`
- **THEN** the INSERT fails with a check-constraint violation

#### Scenario: status CHECK rejects out-of-enum value
- **WHEN** an INSERT supplies `status = 'in_review'`
- **THEN** the INSERT fails with a check-constraint violation

#### Scenario: Full resolution enum ships at V9 (forward-compatible)
- **WHEN** an UPDATE supplies `resolution` from any of the 8 enum values
- **THEN** the UPDATE succeeds (each value in `('keep', 'hide', 'delete', 'shadow_ban_author', 'suspend_author_7d', 'ban_author', 'accept_flagged_username', 'reject_flagged_username')` passes the CHECK)

#### Scenario: resolution CHECK allows NULL
- **WHEN** an INSERT omits `resolution` (leaving it NULL)
- **THEN** the CHECK constraint is satisfied

#### Scenario: resolution CHECK rejects out-of-enum non-NULL value
- **WHEN** an UPDATE supplies `resolution = 'escalate_to_legal'`
- **THEN** the UPDATE fails with a check-constraint violation

#### Scenario: priority defaults to 5
- **WHEN** an INSERT omits `priority`
- **THEN** the inserted row has `priority = 5`

#### Scenario: Both indexes exist
- **WHEN** querying `pg_indexes WHERE tablename = 'moderation_queue'`
- **THEN** the result contains `moderation_queue_status_idx` AND `moderation_queue_target_idx`

#### Scenario: resolved_by FK exists post-V16 and is validated
- **WHEN** the integration-test Kotest spec queries `pg_constraint` for `moderation_queue` with `contype = 'f'` AND `conname = 'moderation_queue_resolved_by_fkey'`
- **THEN** exactly one row is returned with `confrelid` referencing `admin_users` AND `confdeltype = 'n'` (`ON DELETE SET NULL`) AND `convalidated = true`

#### Scenario: resolved_by deferred-comment text removed post-V16
- **WHEN** querying `pg_description` for the `resolved_by` column of `moderation_queue`
- **THEN** the comment does NOT contain the substring `'deferred to the Phase 3.5 admin-users migration'` AND describes the now-shipped FK relationship (mentions `admin_users(id)` AND `SET NULL`)

### Requirement: V9 writes auto_hide_3_reports rows only

The V9 change ships exactly one writer into `moderation_queue`: the reports auto-hide path (see `reports` capability). That path MUST insert rows with `trigger = 'auto_hide_3_reports'`. No other trigger value is written by V9 code. Future changes (Phase 2 Perspective API, Phase 3.5 admin-flag, Phase 4 CSAM / anomaly / username-flagged) introduce their own writers.

#### Scenario: Only auto_hide_3_reports rows written in V9
- **WHEN** the V9-era codebase is fully deployed and `moderation_queue` has been populated
- **THEN** every row's `trigger` column equals `'auto_hide_3_reports'`

#### Scenario: No writer path exists for the other 6 trigger values in V9
- **WHEN** searching the `backend/ktor/src/main/kotlin/id/nearyou/app/moderation/` tree for inserts into `moderation_queue`
- **THEN** all insert statements use the literal `'auto_hide_3_reports'` as the `trigger` value (no parameterized path reaching other enum values from V9 code)

### Requirement: Idempotent insert via ON CONFLICT DO NOTHING

The reports auto-hide writer MUST use `INSERT INTO moderation_queue (target_type, target_id, trigger) VALUES (?, ?, 'auto_hide_3_reports') ON CONFLICT (target_type, target_id, trigger) DO NOTHING`. Repeat submissions that cross the threshold again (e.g., 4th, 5th reporter, or a racing concurrent submission) MUST NOT produce duplicate queue rows.

#### Scenario: Second auto-hide attempt on same target is a no-op
- **WHEN** the threshold has already been crossed (queue row exists) AND a 4th aged reporter submits
- **THEN** the `INSERT ... ON CONFLICT DO NOTHING` succeeds as a no-op AND `SELECT COUNT(*) FROM moderation_queue WHERE target_type = ? AND target_id = ? AND trigger = 'auto_hide_3_reports'` returns exactly 1

#### Scenario: Concurrent race — both INSERTs attempt, only one row persists
- **WHEN** two concurrent reports both cross the threshold on the same target (tx A and tx B)
- **THEN** exactly one `moderation_queue` row exists for that (target_type, target_id, 'auto_hide_3_reports') tuple AND neither transaction fails

### Requirement: Priority stays at default for V9 writes

V9 MUST NOT customize `priority` on auto-hide inserts; the default value of 5 is authoritative. Future changes MAY introduce tiered priorities (e.g., CSAM writes with `priority = 1`), but V9 does not.

#### Scenario: auto_hide_3_reports rows have priority = 5
- **WHEN** querying `SELECT priority FROM moderation_queue WHERE trigger = 'auto_hide_3_reports'`
- **THEN** every returned row has `priority = 5`

### Requirement: moderation_queue.trigger enum extended with `area_spam` (V36)

Migration `V36__moderation_queue_area_spam_trigger.sql` SHALL extend the `moderation_queue.trigger` CHECK enum with the value `area_spam`, raising the allowed set to 8 values: `auto_hide_3_reports`, `perspective_api_high_score`, `uu_ite_keyword_match`, `admin_flag`, `csam_detected`, `anomaly_detection`, `username_flagged`, `area_spam`. Because the V9 enum is an inline column CHECK (auto-named `moderation_queue_trigger_check`), the migration SHALL perform `ALTER TABLE moderation_queue DROP CONSTRAINT moderation_queue_trigger_check, ADD CONSTRAINT moderation_queue_trigger_check CHECK (trigger IN ( … 8 values …))`. The extension is additive — existing rows are untouched and all seven previously-valid values continue to pass — so the V9 forward-compatibility scenarios remain valid. The `area_spam` trigger denotes the Layer 4 per-area anti-local-spam control and is DISTINCT from the reserved `anomaly_detection` value (which is earmarked for the separate per-user behavioral-baseline mechanism); the two SHALL NOT be conflated.

#### Scenario: area_spam insert succeeds after V36
- **WHEN** an INSERT supplies `trigger = 'area_spam'` against a DB migrated to V36
- **THEN** the INSERT succeeds (the value passes the extended CHECK)

#### Scenario: All eight trigger values are accepted after V36
- **WHEN** an INSERT supplies `trigger` from any of the eight values (`auto_hide_3_reports`, `perspective_api_high_score`, `uu_ite_keyword_match`, `admin_flag`, `csam_detected`, `anomaly_detection`, `username_flagged`, `area_spam`)
- **THEN** the INSERT succeeds

#### Scenario: Out-of-enum trigger still rejected after V36
- **WHEN** an INSERT supplies `trigger = 'spam_pattern_detected'` against a DB migrated to V36
- **THEN** the INSERT fails with a check-constraint violation (the extension added only `area_spam`, not arbitrary values)

#### Scenario: Pre-V36 rows remain valid
- **WHEN** the V36 migration runs against a DB that already holds `moderation_queue` rows with any of the seven original trigger values
- **THEN** the migration succeeds AND all existing rows remain present and valid (additive constraint change, no data rewrite)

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

