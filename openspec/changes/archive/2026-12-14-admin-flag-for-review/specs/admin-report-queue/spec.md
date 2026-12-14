## MODIFIED Requirements

### Requirement: moderation_queue context attached as a single representative row

The system SHALL attach `moderation_queue` context to each report via a single representative row selected by `LEFT JOIN LATERAL (… ORDER BY priority ASC, created_at DESC LIMIT 1)` keyed on the report's `(target_type, target_id)`, over the target's rows other than `trigger = 'admin_flag'`. An admin flag (capability `admin-moderation-queue`) is triaged on the Moderation Queue: it is written after report time, so as a candidate it would win the `created_at DESC` tie-break and take the report row's resolve form away from the report-driven row. When a representative row exists, the rendered report row SHALL display its `trigger`, `priority`, and queue `status`. When no `moderation_queue` row exists for the report's target (e.g. a report below the 3-reporter auto-hide threshold), the report row SHALL render without queue context and SHALL NOT error. A target with multiple `moderation_queue` rows (multiple triggers) SHALL produce exactly one display row for each report (no fan-out).

#### Scenario: Report with a moderation_queue row shows trigger, priority, and queue status
- **GIVEN** an authenticated session AND a report whose `(target_type, target_id)` has a `moderation_queue` row with `trigger = auto_hide_3_reports` and `status = pending`
- **WHEN** `GET /admin/reports` is served
- **THEN** that report's rendered row SHALL display the queue `trigger`, `priority`, and queue `status`

#### Scenario: Report without a moderation_queue row renders without queue context
- **GIVEN** an authenticated session AND a report whose `(target_type, target_id)` has NO `moderation_queue` row
- **WHEN** `GET /admin/reports` is served
- **THEN** that report's row SHALL render successfully with no queue context (no trigger/priority) and SHALL NOT error

#### Scenario: Multiple queue triggers for one target do not fan out the report row
- **GIVEN** an authenticated session AND a single report whose target has two `moderation_queue` rows (two distinct `trigger` values)
- **WHEN** `GET /admin/reports` is served
- **THEN** exactly ONE display row SHALL be rendered for that report (the representative queue row, ordered `priority ASC, created_at DESC`), not two

#### Scenario: An admin flag on a reported target does not become the representative row
- **GIVEN** an authenticated session AND a report whose target has a `pending` `auto_hide_3_reports` row AND a newer `pending` `admin_flag` row with the same priority
- **WHEN** `GET /admin/reports` is served
- **THEN** that report's row SHALL show the `auto_hide_3_reports` row as its queue context AND its resolve form SHALL target that row's id, not the flag's

#### Scenario: A reported target whose only queue row is an admin flag renders without queue context
- **GIVEN** an authenticated session AND a report whose target has only an `admin_flag` row
- **WHEN** `GET /admin/reports` is served
- **THEN** that report's row SHALL render with no queue context AND SHALL NOT error
