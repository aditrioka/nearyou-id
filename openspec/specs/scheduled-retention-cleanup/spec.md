# scheduled-retention-cleanup Specification

## Purpose
The scheduled-retention-cleanup capability is the OIDC-gated internal worker (`POST /internal/cleanup`, Cloud-Scheduler-invoked, gated on its own route subtree) that enforces the written data-retention windows via idempotent bulk `DELETE` sweeps — `refresh_tokens` (expired/stale, `docs/05` §112), `notifications` (90-day purge, §582), `user_fcm_tokens` (30-day stale, §1120), `login_events` (90-day "Session trail", `docs/06` § Retention), `admin_webauthn_challenges` (expired unconsumed, `docs/05` §750), the 1-year resolved-row retention of `moderation_queue` + `reports` (`docs/06` § Retention Policy; retention-enforcing deletes, no archive table — the moderation-decision audit trail is owned by `admin_actions_log`), and, since #548, the 30-day hard-delete of soft-deleted `posts` and the 1-year `post_edits` purge (both held while the post is under moderation), plus the removal of expired data-export archives from object storage (the object is deleted, then the row is marked `expired`), and, since #303, a fail-soft once-a-day upsert of the database size into `db_size_snapshots` for the admin dashboard's growth trend — returning per-sweep counts and emitting one structured `retention_cleanup` log line per run. It closes the UU-PDP data-minimization gap (personal data retained past policy), the stale-refresh-token security surface, and unbounded DB growth, and reuses the shipped internal-worker pattern (`suspension-unban-worker` / `privacy-flip-worker`): own-subtree OIDC gate, classified `500`, no per-row audit. It deliberately excludes the FCM on-send `404/410` single-token delete (owned by `fcm-push-dispatch`).
## Requirements
### Requirement: Scheduled refresh-token retention sweep

The system SHALL, on each `POST /internal/cleanup` invocation, delete from `refresh_tokens` every row that is either **expired** (`expires_at < NOW() - INTERVAL '1 day'`) or **stale** (`last_used_at < NOW() - INTERVAL '90 days'`), per `docs/05` §112. Rows already marked `revoked_at` SHALL also be deleted when they match a threshold (the sweep is not filtered by `revoked_at`). Rows inside both windows SHALL NOT be deleted.

#### Scenario: An expired refresh token is deleted
- **WHEN** the worker runs AND a `refresh_tokens` row has `expires_at` more than one day in the past
- **THEN** that row is deleted AND it is counted in `refresh_tokens_deleted`

#### Scenario: A long-unused refresh token is deleted
- **WHEN** the worker runs AND a `refresh_tokens` row has `last_used_at` more than 90 days in the past (even if `expires_at` has not yet passed)
- **THEN** that row is deleted AND it is counted in `refresh_tokens_deleted`

#### Scenario: A revoked-and-expired refresh token is deleted
- **WHEN** the worker runs AND a `refresh_tokens` row has `revoked_at` set AND `expires_at` more than one day in the past
- **THEN** that row is deleted (the sweep does not exclude revoked rows)

#### Scenario: A still-valid recently-used refresh token survives
- **WHEN** the worker runs AND a `refresh_tokens` row has `expires_at` in the future AND `last_used_at` within the last 90 days
- **THEN** that row is NOT deleted AND it is NOT counted in `refresh_tokens_deleted`

#### Scenario: A never-used token is governed only by its expiry (nullable last_used_at)
- **WHEN** the worker runs AND a `refresh_tokens` row has `last_used_at IS NULL` (never used)
- **THEN** the `last_used_at` stale predicate does NOT match it (a `NULL` comparison is not true), so it is deleted only if `expires_at` is more than one day in the past — a never-used row with `expires_at` still in the future survives, and a never-used row whose `expires_at` has passed is deleted via the expiry branch

### Requirement: Scheduled notifications retention purge

The system SHALL, on each `POST /internal/cleanup` invocation, delete from `notifications` every row whose `created_at < NOW() - INTERVAL '90 days'`, per `docs/05` §582. The purge SHALL be type-agnostic — no notification `type` is exempted — and SHALL NOT be filtered by `read_at`.

#### Scenario: A notification older than 90 days is purged
- **WHEN** the worker runs AND a `notifications` row has `created_at` 91 days in the past
- **THEN** that row is deleted AND it is counted in `notifications_deleted`

#### Scenario: A notification within 90 days survives
- **WHEN** the worker runs AND a `notifications` row has `created_at` 89 days in the past
- **THEN** that row is NOT deleted AND it is NOT counted in `notifications_deleted`

#### Scenario: The purge does not exempt any notification type
- **WHEN** the worker runs AND a `notifications` row with `type = 'data_export_ready'` (or any other type) has `created_at` more than 90 days in the past
- **THEN** that row is deleted (no type is special-cased)

### Requirement: Scheduled FCM stale-token sweep

The system SHALL, on each `POST /internal/cleanup` invocation, delete from `user_fcm_tokens` every row whose `last_seen_at < NOW() - INTERVAL '30 days'`, per `docs/05` §1120.

#### Scenario: A token unseen for over 30 days is deleted
- **WHEN** the worker runs AND a `user_fcm_tokens` row has `last_seen_at` 31 days in the past
- **THEN** that row is deleted AND it is counted in `fcm_tokens_deleted`

#### Scenario: A recently-seen token survives
- **WHEN** the worker runs AND a `user_fcm_tokens` row has `last_seen_at` 29 days in the past
- **THEN** that row is NOT deleted AND it is NOT counted in `fcm_tokens_deleted`

### Requirement: The endpoint runs all sweeps per invocation and returns per-sweep counts

The system SHALL expose `POST /internal/cleanup` such that a single invocation runs all in-scope retention sweeps (refresh tokens, notifications, FCM tokens, login events, WebAuthn challenges, moderation queue, reports, soft-deleted posts, post edit history, expired export archives) and responds `200` with a JSON body reporting the count for each sweep: `{"refresh_tokens_deleted": <int>, "notifications_deleted": <int>, "fcm_tokens_deleted": <int>, "login_events_deleted": <int>, "webauthn_challenges_deleted": <int>, "moderation_queue_deleted": <int>, "reports_deleted": <int>, "posts_deleted": <int>, "post_edits_deleted": <int>, "export_archives_deleted": <int>}`. `export_archives_deleted` counts the requests whose object was deleted and whose row was marked `expired`. Each database sweep SHALL be an independent statement, and each export archive an independent delete-then-mark step, so that the failure of one does not roll back rows already reclaimed by another. The database sweeps SHALL run before the export-archive removal.

#### Scenario: A run reports a count for every sweep
- **WHEN** the worker is invoked AND each table contains some rows past its retention window
- **THEN** the response is `200` with `refresh_tokens_deleted`, `notifications_deleted`, `fcm_tokens_deleted`, `login_events_deleted`, `webauthn_challenges_deleted`, `moderation_queue_deleted`, `reports_deleted`, `posts_deleted`, `post_edits_deleted`, and `export_archives_deleted` each equal to the number of rows that sweep reclaimed

### Requirement: The worker is idempotent across re-runs

Because each sweep deletes the rows that exceed its threshold, and a removed export archive leaves its row `expired` with no key, a re-run with no newly-aged rows SHALL match zero rows. A run with nothing to delete SHALL return `200` with every count equal to `0`.

#### Scenario: A second immediate run is a no-op
- **WHEN** the worker is invoked a second time immediately after a run that deleted all currently-eligible rows, with no new rows having crossed any retention threshold in between
- **THEN** the response is `200` with `refresh_tokens_deleted = 0`, `notifications_deleted = 0`, `fcm_tokens_deleted = 0`, `login_events_deleted = 0`, `webauthn_challenges_deleted = 0`, `moderation_queue_deleted = 0`, `reports_deleted = 0`, `posts_deleted = 0`, `post_edits_deleted = 0`, and `export_archives_deleted = 0`

### Requirement: Each run emits one structured INFO log line

The system SHALL emit exactly one structured INFO log line per worker run, carrying the event marker `retention_cleanup`, the per-sweep counts (`refresh_tokens_deleted`, `notifications_deleted`, `fcm_tokens_deleted`, `login_events_deleted`, `webauthn_challenges_deleted`, `moderation_queue_deleted`, `reports_deleted`, `posts_deleted`, `post_edits_deleted`, `export_archives_deleted`), the number of failed or timed-out export-archive deletes (`export_archive_delete_failures`), whether the object store is configured (`export_store_configured`), and the run duration in milliseconds.

#### Scenario: A run logs its per-sweep counts and duration
- **WHEN** the worker completes a run
- **THEN** exactly one INFO log line is emitted with `event=retention_cleanup`, the ten per-sweep counts, `export_archive_delete_failures`, `export_store_configured`, and the run duration in milliseconds

### Requirement: The worker endpoint authenticates via OIDC on its own route subtree

The system SHALL gate `POST /internal/cleanup` with the internal-endpoint OIDC verifier installed on the `/cleanup` route subtree ONLY — never on the shared `/internal` node — so the gate cannot capture sibling internal endpoints that authenticate by a different mechanism (notably `/internal/revenuecat-webhook`, which authenticates via shared-secret Bearer + HMAC, not Google OIDC). A request without a valid OIDC identity token SHALL be rejected `401` and SHALL delete no rows.

#### Scenario: An unauthenticated call is rejected and deletes nothing
- **WHEN** `POST /internal/cleanup` is called without a valid OIDC identity token
- **THEN** the response status is `401` AND no row is deleted from any table

#### Scenario: The worker gate does not capture the sibling vendor-auth webhook
- **WHEN** the cleanup-worker OIDC gate is mounted under `/internal/cleanup` AND a RevenueCat webhook request arrives at `/internal/revenuecat-webhook`
- **THEN** the RevenueCat webhook is authenticated by its own shared-secret Bearer + HMAC path AND is NOT rejected `401` by the cleanup worker's OIDC gate

### Requirement: Handler failures return a classified error without leaking internals

On any exception thrown while processing the request, the endpoint SHALL respond `500` with body `{"error": "<classification>"}` where `<classification>` is one of `timeout`, `connection_refused`, `unknown`. The original exception SHALL be logged with full context at WARN but SHALL NOT appear in the response body.

#### Scenario: A database error is returned as a classified 500
- **WHEN** a sweep's query fails with a database timeout or connection error
- **THEN** the response status is `500` with `error` one of `timeout` / `connection_refused` / `unknown` AND the raw exception message does not appear in the response body

### Requirement: Scheduled WebAuthn-challenge cleanup sweep

The system SHALL, on each `POST /internal/cleanup` invocation, delete from `admin_webauthn_challenges` every row that is expired and unconsumed — `expires_at < NOW() - INTERVAL '1 day' AND consumed_at IS NULL` — verbatim per `docs/05` §750, returning its reclaimed-row count as `webauthn_challenges_deleted`. Consumed rows (`consumed_at IS NOT NULL`) SHALL NOT be deleted by this sweep (docs/05 prescribes only the unconsumed-expired cleanup; the predicate matches the `admin_webauthn_challenges_cleanup_idx` partial index shape). The sweep SHALL be an independent, idempotent bulk `DELETE` on its own statement, consistent with the sibling sweeps.

#### Scenario: An expired unconsumed challenge is deleted
- **WHEN** the worker runs AND an `admin_webauthn_challenges` row has `expires_at` more than one day in the past AND `consumed_at IS NULL`
- **THEN** that row is deleted AND it is counted in `webauthn_challenges_deleted`

#### Scenario: A recently-expired unconsumed challenge survives the 1-day grace
- **WHEN** the worker runs AND an `admin_webauthn_challenges` row has `expires_at` in the past but less than one day ago AND `consumed_at IS NULL`
- **THEN** that row is NOT deleted AND it is NOT counted in `webauthn_challenges_deleted`

#### Scenario: A consumed challenge is not touched regardless of age
- **WHEN** the worker runs AND an `admin_webauthn_challenges` row has `expires_at` more than one day in the past AND `consumed_at` set
- **THEN** that row is NOT deleted (the sweep is scoped to `consumed_at IS NULL`)

### Requirement: Scheduled moderation-queue and reports retention sweeps

The system SHALL, on each `POST /internal/cleanup` invocation, enforce the 1-year resolved-row retention windows of `docs/06` § Retention Policy ("Moderation queue (resolved rows) | 1 year"; "Reports (resolved) | 1 year") via two independent, idempotent bulk `DELETE` sweeps:

- `moderation_queue`: delete every row with `status = 'resolved' AND resolved_at < NOW() - INTERVAL '1 year'`, counted as `moderation_queue_deleted`.
- `reports`: delete every row with `status IN ('actioned', 'dismissed') AND reviewed_at < NOW() - INTERVAL '1 year'` (the two resolved states of the `reports.status` CHECK — there is no `resolved` value), counted as `reports_deleted`.

The retention clock SHALL start at resolution (`resolved_at` / `reviewed_at`), not submission. Rows with `status = 'pending'` SHALL NOT be deleted regardless of age. A resolved-status row whose resolution timestamp is `NULL` SHALL NOT be deleted (a `NULL` comparison is not true — fail-safe). The sweeps SHALL delete without any copy-to-archive step: the moderation-decision audit trail is owned by `admin_actions_log` under its own 1-year window, and retaining reporter PII past the written window would violate the data-minimization posture this capability enforces.

#### Scenario: A resolved moderation-queue row older than one year is deleted
- **WHEN** the worker runs AND a `moderation_queue` row has `status = 'resolved'` AND `resolved_at` more than one year in the past
- **THEN** that row is deleted AND it is counted in `moderation_queue_deleted`

#### Scenario: A recently-resolved moderation-queue row survives
- **WHEN** the worker runs AND a `moderation_queue` row has `status = 'resolved'` AND `resolved_at` within the last year
- **THEN** that row is NOT deleted AND it is NOT counted in `moderation_queue_deleted`

#### Scenario: A pending moderation-queue row survives regardless of age
- **WHEN** the worker runs AND a `moderation_queue` row has `status = 'pending'` AND `created_at` more than one year in the past
- **THEN** that row is NOT deleted (the sweep is scoped to resolved rows; the retention clock starts at resolution)

#### Scenario: An actioned report older than one year is deleted
- **WHEN** the worker runs AND a `reports` row has `status = 'actioned'` AND `reviewed_at` more than one year in the past
- **THEN** that row is deleted AND it is counted in `reports_deleted`

#### Scenario: A dismissed report older than one year is deleted
- **WHEN** the worker runs AND a `reports` row has `status = 'dismissed'` AND `reviewed_at` more than one year in the past
- **THEN** that row is deleted AND it is counted in `reports_deleted`

#### Scenario: A recently-resolved report survives
- **WHEN** the worker runs AND a `reports` row has `status = 'actioned'` (or `'dismissed'`) AND `reviewed_at` within the last year
- **THEN** that row is NOT deleted AND it is NOT counted in `reports_deleted`

#### Scenario: A pending report survives regardless of age
- **WHEN** the worker runs AND a `reports` row has `status = 'pending'` AND `created_at` more than one year in the past
- **THEN** that row is NOT deleted AND it is NOT counted in `reports_deleted`

#### Scenario: No archive copy is made
- **WHEN** the worker deletes a resolved `moderation_queue` or `reports` row past its retention window
- **THEN** the row is removed without being copied to any archive table (the audit trail lives in `admin_actions_log`)

### Requirement: Scheduled login-events retention sweep

The system SHALL, on each `POST /internal/cleanup` invocation, delete from `login_events` every row whose `occurred_at < NOW() - INTERVAL '90 days'` — the canonical "Session trail | 90 days auto-purge" window (`docs/06` § Retention Policy). The sweep SHALL be an independent, idempotent bulk `DELETE` returning its reclaimed-row count (`login_events_deleted`), consistent with the other three sweeps, and SHALL run on its own statement so a failure does not roll back a sibling sweep's reclaimed rows.

#### Scenario: A login event older than 90 days is purged
- **WHEN** the worker runs AND a `login_events` row has `occurred_at` 91 days in the past
- **THEN** that row is deleted AND it is counted in `login_events_deleted`

#### Scenario: A login event within 90 days survives
- **WHEN** the worker runs AND a `login_events` row has `occurred_at` 89 days in the past
- **THEN** that row is NOT deleted AND it is NOT counted in `login_events_deleted`

#### Scenario: A login event at exactly 90 days survives (strict-less boundary)
- **WHEN** the worker runs AND a `login_events` row has `occurred_at` exactly 90 days in the past
- **THEN** that row is NOT deleted (the predicate is `occurred_at < NOW() - INTERVAL '90 days'` — strictly less, so the exactly-90-day boundary survives)

### Requirement: Scheduled soft-deleted post purge

The system SHALL, on each `POST /internal/cleanup` invocation, hard-delete every `posts` row whose `deleted_at < NOW() - INTERVAL '30 days'` (`docs/06` § Retention Policy, "Soft-deleted post: 30 days then hard delete"), except a post **under moderation**. A post is under moderation while a `reports` row with `status = 'pending'`, or a `moderation_queue` row with `status = 'pending'` and a `trigger` other than `csam_detected`, targets the post itself (`target_type = 'post'`, `target_id = posts.id`) or one of the post's replies (`target_type = 'reply'`, `target_id` = a `post_replies.id` whose `post_id = posts.id`). An exempt post SHALL be purged on the first run after the last such report or queue row is resolved. A `csam_detected` queue row SHALL NOT exempt a post: it is never resolved, and `csam_detection_archive` holds its evidence. A live post (`deleted_at IS NULL`) SHALL never be deleted.

The purge relies on the existing foreign keys, and SHALL NOT itself delete or rewrite any other table:
- `post_likes`, `post_replies` and `post_edits` rows of the post cascade.
- `chat_messages.embedded_post_id` and `embedded_post_edit_id` are set NULL, and the message's `embedded_post_snapshot` is kept.
- `reports`, `moderation_queue` and `notifications` rows that name the post by their polymorphic `target_id` (no FK) are kept, under their own retention windows.

The sweep predicate SHALL be served by the partial index `posts_deleted_at_idx ON posts (deleted_at) WHERE deleted_at IS NOT NULL` (V46). The per-row FK lookups the purges fire SHALL be index-served too: `post_replies (post_id)`, and `chat_messages (embedded_post_id)` / `chat_messages (embedded_post_edit_id)` partial on `IS NOT NULL` (V46).

#### Scenario: A post soft-deleted over 30 days ago is purged with its children
- **GIVEN** a post P with `deleted_at` 31 days ago, a like, a reply and an edit-history row, and no pending report
- **WHEN** the worker runs
- **THEN** P no longer exists AND its `post_likes`, `post_replies` and `post_edits` rows no longer exist AND `posts_deleted` counts P

#### Scenario: A post soft-deleted within 30 days survives
- **GIVEN** a post with `deleted_at` 29 days ago
- **WHEN** the worker runs
- **THEN** the post still exists

#### Scenario: A live post is never purged regardless of age
- **GIVEN** a post created two years ago with `deleted_at IS NULL`
- **WHEN** the worker runs
- **THEN** the post still exists

#### Scenario: A pending report on the post holds it past 30 days
- **GIVEN** a post P with `deleted_at` 31 days ago AND a `pending` report targeting P
- **WHEN** the worker runs
- **THEN** P still exists

#### Scenario: A pending report on one of its replies holds the post
- **GIVEN** a post P with `deleted_at` 31 days ago AND a reply R on P AND a `pending` report targeting R
- **WHEN** the worker runs
- **THEN** P and R still exist

#### Scenario: Resolved reports do not hold the post and are themselves kept
- **GIVEN** a post P with `deleted_at` 31 days ago AND only an `actioned` report and a `dismissed` report targeting P, each reviewed recently
- **WHEN** the worker runs
- **THEN** P no longer exists AND both report rows still exist

#### Scenario: A pending moderation-queue row on the post or one of its replies holds the post
- **GIVEN** a post P with `deleted_at` 31 days ago AND a `pending` `admin_flag` queue row targeting P AND a post Q with `deleted_at` 31 days ago whose reply R has a `pending` `auto_hide_3_reports` queue row AND no pending report on either
- **WHEN** the worker runs
- **THEN** P, Q and R still exist

#### Scenario: A pending CSAM queue row and resolved queue rows do not hold the post
- **GIVEN** a post P with `deleted_at` 31 days ago AND a `pending` `csam_detected` queue row and a `resolved` queue row targeting P AND no pending report
- **WHEN** the worker runs
- **THEN** P no longer exists AND both queue rows still exist

#### Scenario: A chat share of the purged post keeps its snapshot
- **GIVEN** a chat message embedding post P (non-null `embedded_post_id` and `embedded_post_snapshot`) AND P has `deleted_at` 31 days ago
- **WHEN** the worker runs
- **THEN** the message still exists with `embedded_post_id IS NULL` AND its `embedded_post_snapshot` unchanged

#### Scenario: The purge predicate is index-served
- **WHEN** the purge's `deleted_at` predicate is planned with sequential scans disabled
- **THEN** the plan reads `posts` through `posts_deleted_at_idx`

#### Scenario: The cascade lookups are index-served
- **WHEN** the lookups `post_replies.post_id = $1`, `chat_messages.embedded_post_id = $1` and `chat_messages.embedded_post_edit_id = $1` are planned with sequential scans disabled
- **THEN** each plan reads through its V46 index (`post_replies_post_id_idx`, `chat_messages_embedded_post_idx`, `chat_messages_embedded_post_edit_idx`), never a sequential scan

### Requirement: Scheduled post-edit-history purge

The system SHALL, on each `POST /internal/cleanup` invocation, delete every `post_edits` row whose `edited_at < NOW() - INTERVAL '1 year'` (`docs/06` § Retention Policy, "Post edit history: 1 year"), except the rows of a post under moderation, as defined for the soft-deleted post purge (a pending report, or a pending non-`csam_detected` queue row, on the post or one of its replies). Rows edited within the last year SHALL survive. The purge applies whether the post is live or soft-deleted. `chat_messages.embedded_post_edit_id` references to a purged row are set NULL by the existing FK, and the snapshot is kept.

Because the edited indicator (`editedAt`) and the edit-history read both derive from `post_edits`, a post whose every edit has aged out SHALL read as unedited, with an empty history.

#### Scenario: An edit older than one year is purged and a newer one survives
- **GIVEN** a live post with one `post_edits` row edited 13 months ago and one edited 11 months ago
- **WHEN** the worker runs
- **THEN** the 13-month row no longer exists AND the 11-month row still exists AND `post_edits_deleted` counts the 13-month row

#### Scenario: A pending report holds the post's edit history
- **GIVEN** a post with a `post_edits` row edited 13 months ago AND a `pending` report targeting the post
- **WHEN** the worker runs
- **THEN** the edit row still exists

#### Scenario: A pending reply report or queue row holds the post's edit history
- **GIVEN** a post P with a `post_edits` row edited 13 months ago and a `pending` report on one of its replies AND a post Q with a `post_edits` row edited 13 months ago and a `pending` `admin_flag` queue row targeting Q
- **WHEN** the worker runs
- **THEN** both edit rows still exist

#### Scenario: A post whose edits all aged out reads as unedited
- **GIVEN** a live post whose only `post_edits` row was edited 13 months ago
- **WHEN** the worker runs
- **THEN** the post's `MAX(post_edits.edited_at)` (the edited-indicator source) is NULL

#### Scenario: A chat share pinned to a purged edit keeps its snapshot
- **GIVEN** a chat message whose `embedded_post_edit_id` points at a `post_edits` row edited 13 months ago
- **WHEN** the worker runs
- **THEN** the message still exists with `embedded_post_edit_id IS NULL` AND its `embedded_post_snapshot` unchanged

### Requirement: Scheduled expired export-archive removal

The system SHALL, on each `POST /internal/cleanup` invocation and only when the object store is configured, remove the stored archive of every `data_export_requests` row that has `status = 'ready'`, `download_expires_at < NOW()` and a non-NULL `r2_object_key`. Removal proceeds in this order for each row:

1. Delete the object at `r2_object_key` through the object-store port.
2. Only after that delete succeeds, set the row to `status = 'expired'` and `r2_object_key = NULL`, guarded on the row still being `ready` with the same key.

A failed delete SHALL leave that row unchanged for the next run, and SHALL be logged at WARN without the key or any URL. A failed delete SHALL NOT fail the run or stop the remaining rows. Each delete SHALL be bounded by a timeout, and a timed-out delete counts as a failed delete. Once the step has spent its time budget it SHALL start no further delete; the remaining rows wait for the next run. Together these keep a hung object store from pushing the run past the request timeout. When the object store is unconfigured, the sweep SHALL touch no row. Rows that are unexpired, `pending`, `processing`, `failed`, or already `expired` SHALL NOT be touched.

#### Scenario: An expired export's object is deleted and the row is marked expired
- **GIVEN** a `ready` request whose `download_expires_at` passed an hour ago, with key K
- **WHEN** the worker runs with a configured object store
- **THEN** the object store received a delete for K AND the row has `status = 'expired'` and `r2_object_key IS NULL` AND `export_archives_deleted` counts it

#### Scenario: An unexpired export is untouched
- **GIVEN** a `ready` request whose `download_expires_at` is an hour ahead
- **WHEN** the worker runs with a configured object store
- **THEN** no delete was issued for its key AND the row is still `ready` with its key

#### Scenario: A failed object delete leaves the row for the next run
- **GIVEN** two expired `ready` requests AND the object store fails the delete of the first one's key
- **WHEN** the worker runs
- **THEN** the run responds `200` AND the first row is still `ready` with its key AND the second row is `expired` with no key AND `export_archives_deleted` counts only the second

#### Scenario: A hung object delete times out and leaves its row
- **GIVEN** two expired `ready` requests AND the object store never answers the delete of the first one's key
- **WHEN** the worker runs
- **THEN** the first delete times out AND the first row is still `ready` with its key AND the second row is `expired` with no key

#### Scenario: No delete starts after the step's time budget is spent
- **GIVEN** an expired `ready` request AND an export step whose time budget is already spent
- **WHEN** the worker reaches the export step
- **THEN** no delete is issued AND the row is still `ready` with its key

#### Scenario: An unconfigured object store touches no row
- **GIVEN** an expired `ready` request
- **WHEN** the worker runs with the unconfigured (no-op) object store
- **THEN** the row is still `ready` with its key AND `export_archives_deleted = 0`

### Requirement: The soft-deleted post purge does not reap attached images

The soft-deleted post purge SHALL NOT delete or rewrite the `image_uploads` ledger row, or the Cloudflare Images object, of a purged post's `image_id`. Image upload is in the 2026-12-03 scope cut (#381), and reaping a purged post's image belongs to the change that ships it, which MODIFIES this requirement.

#### Scenario: A purged post's image ledger row is left as it was
- **GIVEN** a post P with `deleted_at` 31 days ago carrying `image_id = I` AND an `image_uploads` row for I with `status = 'attached'`
- **WHEN** the worker runs
- **THEN** P no longer exists AND the `image_uploads` row for I still exists with `status = 'attached'`

### Requirement: Each run records the day's database size

Each worker run SHALL upsert one `db_size_snapshots` row for the current UTC date, holding `pg_database_size(current_database())`, so that the admin dashboard can show a database-size growth trend. The step SHALL run after the database sweeps and before the export-archive removal. A second run on the same UTC date SHALL overwrite that date's reading, so the table holds at most one row per date.

The step SHALL be fail-soft: if it fails, the worker SHALL emit one WARN log line with `event=db_size_snapshot_failed` and the error class, and SHALL continue the run. The response body and the `retention_cleanup` INFO log line SHALL NOT change.

#### Scenario: A run records today's size and a same-day re-run keeps one row

- **WHEN** the worker runs twice on the same UTC date
- **THEN** exactly one `db_size_snapshots` row SHALL exist for that date
- **AND** its `size_bytes` SHALL be greater than 0

#### Scenario: A failed snapshot does not fail the run

- **GIVEN** the snapshot step throws
- **WHEN** the worker runs with an expired export archive pending
- **THEN** the run SHALL complete
- **AND** the export-archive removal SHALL still run, leaving that export `expired`

#### Scenario: The snapshot runs between the database sweeps and the export removal

- **WHEN** the worker runs
- **THEN** the snapshot step SHALL run after the post-edit sweep and before the export archives are listed

