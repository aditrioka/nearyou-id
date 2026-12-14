## ADDED Requirements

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

## MODIFIED Requirements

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
