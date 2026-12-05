## MODIFIED Requirements

### Requirement: AutoHide outcome flips `is_auto_hidden` and writes queue row in one SQL transaction (with soft-delete guard)

When `moderator.moderate(...)` returns `Outcome.AutoHide(score)`, the orchestrator SHALL execute — inside ONE SQL transaction with a single COMMIT:
1. `UPDATE posts SET is_auto_hidden = TRUE WHERE id = ? AND deleted_at IS NULL` (or `UPDATE post_replies SET is_auto_hidden = TRUE WHERE id = ? AND deleted_at IS NULL` when `targetType = REPLY`)
2. `INSERT INTO moderation_queue (target_type, target_id, trigger, ...) VALUES (..., 'perspective_api_high_score', ...) ON CONFLICT (target_type, target_id, trigger) DO NOTHING`

Both statements run in the same transaction; if either fails, the transaction is rolled back and neither applies. Idempotent retries are safe via the ON CONFLICT clause (the second invocation's UPDATE is a no-op since the flag is already TRUE; its INSERT is conflict-suppressed).

**Trigger string preservation:** The `moderation_queue` row's `trigger` SHALL be the canonical string `'perspective_api_high_score'` per the V9 Flyway migration (`backend/ktor/src/main/resources/db/migration/V9__reports_moderation.sql:81`). The string retains the historical `perspective_api_*` prefix per the vendor-swap historical-artifact carve-out — the CHECK constraint enum was fixed at V9 before the vendor swap; renaming requires a Flyway migration. The underlying classifier is now OpenAI Moderation. No new Flyway migration is needed for this change.

The `AND deleted_at IS NULL` predicate on the UPDATE matches the canonical V9 writer pattern documented at [`backend/ktor/src/main/resources/db/migration/V9__reports_moderation.sql:36`](../../../../../backend/ktor/src/main/resources/db/migration/V9__reports_moderation.sql) — without it, the async Layer 3 dispatch would flip the `is_auto_hidden` flag on a row its author already soft-deleted.

If the UPDATE matches zero rows (the author soft-deleted the row between INSERT and dispatch: own-reply delete always allowed this for replies, and `post-deletion` now allows it for posts), the orchestrator SHALL still execute the INSERT in the same transaction and COMMIT, leaving the deleted row's `is_auto_hidden` untouched, and emit a structured INFO log noting the soft-deleted target. The queue row retains the evidence of a high-severity verdict the author pre-empted by deleting, matching the FlagOnly path, which already queues a soft-deleted target. The admin report queue is report-driven, so it does not list a report-less queue row; a queue-driven admin view is tracked in #624. No Sentry event is emitted. A report filed later against the deleted post itself still gets `404 target_not_found` (the `reports` target check requires `deleted_at IS NULL`, unchanged); a victim can still report the author's account.

The `moderation_queue` row's `priority` field SHALL be set to a value matching the existing `auto_hide_3_reports` priority (whatever value the V9 trigger sets — verify at implementation time). The row's `status` SHALL be the default unreviewed state (typically `'pending'`).

#### Scenario: AutoHide writes both the flip and the queue row in one transaction
- **WHEN** `moderator.moderate(POST, U, content)` produces `Outcome.AutoHide(score = 0.92)`
- **THEN** the SQL transaction emits both `UPDATE posts SET is_auto_hidden = TRUE WHERE id = U AND deleted_at IS NULL` AND `INSERT INTO moderation_queue (target_type, target_id, trigger, ...) VALUES ('post', U, 'perspective_api_high_score', ...) ON CONFLICT DO NOTHING` AND a single COMMIT (atomicity verifiable via JDBC statement spy)

#### Scenario: AutoHide for reply target updates `post_replies` not `posts`
- **WHEN** `moderator.moderate(REPLY, R, content)` produces `Outcome.AutoHide(score = 0.85)`
- **THEN** the SQL transaction emits `UPDATE post_replies SET is_auto_hidden = TRUE WHERE id = R AND deleted_at IS NULL` (NOT `UPDATE posts ...`) AND `INSERT INTO moderation_queue (target_type, target_id, trigger, ...) VALUES ('reply', R, 'perspective_api_high_score', ...) ON CONFLICT DO NOTHING`

#### Scenario: Soft-deleted target still gets a queue row without the flip
- **GIVEN** the post (id `U`) was soft-deleted (`UPDATE posts SET deleted_at = NOW()`) between the user's INSERT and the async Layer 3 dispatch
- **WHEN** `moderator.moderate(POST, U, content)` produces `Outcome.AutoHide(score = 0.92)`
- **THEN** `UPDATE posts SET is_auto_hidden = TRUE WHERE id = U AND deleted_at IS NULL` returns `0` (no rows affected, the flag stays `FALSE`) AND `INSERT INTO moderation_queue (target_type, target_id, trigger, ...) VALUES ('post', U, 'perspective_api_high_score', ...) ON CONFLICT DO NOTHING` still runs in the same transaction and commits, leaving exactly one queue row (a retry stays one row) AND a structured INFO log line is emitted noting the soft-deleted target AND no Sentry event is emitted

#### Scenario: Soft-deleted reply still gets a queue row without the flip
- **GIVEN** the reply (id `R`) was soft-deleted by its author before the async Layer 3 dispatch
- **WHEN** `moderator.moderate(REPLY, R, content)` produces `Outcome.AutoHide(score = 0.92)`
- **THEN** `UPDATE post_replies SET is_auto_hidden = TRUE WHERE id = R AND deleted_at IS NULL` returns `0` (the flag stays `FALSE`) AND exactly one `moderation_queue` row `('reply', R, 'perspective_api_high_score')` is committed

#### Scenario: AutoHide idempotent retry does not double-write queue
- **GIVEN** `moderator.moderate(POST, U, content)` previously wrote a `moderation_queue` row with `(target_type, target_id, trigger) = ('post', U, 'perspective_api_high_score')` AND a retry for the same target produces another `Outcome.AutoHide`
- **WHEN** the second invocation attempts the queue INSERT
- **THEN** the `ON CONFLICT (target_type, target_id, trigger) DO NOTHING` clause suppresses the duplicate AND the queue contains exactly one row for that target+trigger AND `is_auto_hidden` remains TRUE (the second `UPDATE posts SET is_auto_hidden = TRUE` is a no-op, idempotent)

#### Scenario: Concurrent AutoHide invocations collapse to one queue row
- **GIVEN** two concurrent transactions T1 and T2 each produce `Outcome.AutoHide` for the same `(target_type='post', target_id=P)` (e.g., a retry race where two dispatches for the same post fire nearly simultaneously)
- **WHEN** both transactions execute their UPDATE + INSERT pair AND both COMMIT
- **THEN** exactly one `moderation_queue` row exists for `(target_type='post', target_id=P, trigger='perspective_api_high_score')` AND neither transaction surfaces a unique-violation error to the orchestrator

#### Scenario: Atomicity rollback when queue INSERT fails mid-transaction
- **GIVEN** a test fixture configured to throw a SQL exception during the queue `INSERT` step (e.g., a triggered `RuntimeException` from a JDBC interceptor)
- **WHEN** `moderator.moderate(POST, U, content)` produces `Outcome.AutoHide` and attempts the transactional UPDATE+INSERT
- **THEN** the SQL transaction rolls back AND a re-SELECT of the post row shows `is_auto_hidden = FALSE` (the UPDATE was not committed) AND the `moderation_queue` table contains zero rows for `(target_type='post', target_id=U, trigger='perspective_api_high_score')`
