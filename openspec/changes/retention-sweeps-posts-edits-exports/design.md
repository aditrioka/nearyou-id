## Context

`scheduled-retention-cleanup` runs seven threshold `DELETE`s from `POST /internal/cleanup`, one statement each on its own auto-commit connection. Staging's Cloud Scheduler job `nearyou-retention-cleanup-staging` calls it once a day. This change adds three windows from `docs/06` § Retention Policy that the worker never enforced. One of them, the export archive, lives in object storage, not Postgres.

Read-only staging state, 2026-12-14:
- 2 soft-deleted posts, none older than 30 days.
- 1 `post_edits` row, younger than 1 year.
- 7 `ready` export rows with an `exports/…` key, 5 of them past `download_expires_at` since October. So the export bucket is live on staging.

## Goals / Non-Goals

**Goals:** enforce the three written windows from the existing worker; keep moderation evidence while a report is pending; never orphan an export object by dropping its key early; make the status read's URL die with the download window.

**Non-Goals:**
- Reaping a purged post's Cloudflare image (image upload is scope-cut, #381).
- Purging soft-deleted replies (not a `docs/06` row).
- A new scheduler or a new internal route.
- Changing the `data_export_ready` notification's URL (it is minted at `ready` time with the full 24 h, which already ends at the deadline).

## Decisions

**D1 — All retention SQL stays in `RetentionCleanupRepository`; the worker owns the object delete.** The capability already sweeps other features' tables (`notifications`, `reports`, `moderation_queue`, `refresh_tokens`) from one repository, so every retention window is in one file. The export removal needs the `ObjectStore` port, a side effect beyond SQL, so `RetentionCleanupWorker` takes the `ObjectStore` (already bound in `Application.kt` for the export producer). It asks the repository for the expired rows, deletes each object, then asks the repository to mark that row. Alternative considered: a `DataExportService.reapExpired()` called by the worker. That would keep the table inside the `account` feature, but it splits the retention windows across two features and hides one from the retention spec. Rejected for the single-file precedent. `docs/11` §3.1 (cross-feature access goes through the owning feature) now records this as the one retention exception: retention SQL may delete past-window rows in any feature's tables and make the export-archive `ready` → `expired` transition, and nothing else.

**D2 — The post exemption: a `pending` report, or a `pending` moderation-queue row other than `csam_detected`, on the post or on one of its replies.**
- *Replies:* the purge cascades `post_replies`, and the report queue resolves a reply report's action user through `post_replies`. So a pending reply report would lose its target mid-review.
- *Pending `moderation_queue` rows, except `csam_detected`:* the 2026-12-05 amendment on #548 ruled queue rows out because report-less rows (Layer-3, `uu_ite`, `area_spam`) never surfaced in admin, so they would have kept posts forever. #624 closed that gap on 2026-12-13: the queue viewer now lists and resolves them. Leaving them out would break enforcement. A moderator who marks the 3 reports `actioned` (bookkeeping) leaves the `auto_hide_3_reports` row for the sanction. Once the post is purged, the queue's suspend, ban or shadow-ban cannot resolve the author (`RejectedAuthorUnresolvable`). An `admin_flag` raised on day 29 would likewise vanish on day 30. `csam_detected` rows stay excluded: they are never resolved (an already-enforced takedown, excluded from the viewer), and `csam_detection_archive` holds the evidence.
- *CSAM:* the legal-preservation record is `csam_detection_archive`, which by spec never relied on the `posts` row.
- *Edit history:* the `post_edits` sweep uses the same exemption, because the edit history is what a moderator checks on a reported or flagged post (the report queue's edit-history filter and link).
- *No age cap:* both queues are actively triaged, and keeping evidence for an open item is the purpose that justifies keeping it. Revisit only if pending items start ageing past months.

**D3 — Export removal: delete the object first, then mark the row; fail soft per row.**
- For each `ready` row past its deadline with a key, the worker calls `ObjectStore.delete(key)`, then `UPDATE … SET status = 'expired', r2_object_key = NULL WHERE id = ? AND status = 'ready' AND r2_object_key = ?`.
- *Crash between the two steps:* the row stays `ready` with its key, and the next run deletes again. S3 `DeleteObject` on a missing key succeeds, so the retry is safe.
- *Delete throws:* WARN `event=retention_export_archive_delete_failed` with the error class only (the key embeds the request id; no key, no URL), leave the row, carry on with the next one. One unreachable object must not block the database sweeps or fail the run.
- *Unconfigured store (`NoOpObjectStore`):* the sweep reads no rows. Marking them would drop the only pointer to an object a later-configured store could still delete.
- *Hung store:* each delete runs under a 10 s `withTimeoutOrNull` (the AWS Kotlin SDK is suspend-native, so the timeout cancels the call), and no delete starts once the step has used 30 s. A timeout counts as a failed delete. Without these, one hung R2 call could push the run past Cloud Run's 60 s request timeout, and the Scheduler would retry the whole run into the same hang. The run's log line counts `export_archive_delete_failures` and shows `export_store_configured`, so "nothing due", "R2 failing" and "R2 unconfigured" read differently.
- *Unbounded per run:* `ponytail:` exports are rare (one active request per user, five processed per worker run), so a day's expired rows is a handful of deletes; the 30 s budget caps a backlog, and the rest goes to the next run.

**D4 — Clamp the status read's presign TTL to the time left.** `DataExportService.status` presigns for `min(24 h, download_expires_at − now)`. When less than one second is left, it returns no URL: R2's presign floor is 1 s, and the row is effectively expired anyway. The persisted and derived `expired` states already return no URL. The worker's own presign at `ready` time is unchanged, since its 24 h TTL coincides with the deadline.

**D5 — V46: a partial index for the posts predicate and indexes for the FK cascades; none for the `post_edits` predicate.**
- *Posts:* `posts` is the widest and largest table, with two geography columns, a tsvector and trigram GIN. Soft-deleted rows are a small fraction. `CREATE INDEX posts_deleted_at_idx ON posts (deleted_at) WHERE deleted_at IS NOT NULL` makes the sweep an index range scan, because a strict `<` on `deleted_at` implies `deleted_at IS NOT NULL`. An EXPLAIN test pins it. The predicate has no `NOW()` (partial-index invariant). The index is small and only written when a post is soft-deleted.
- *`post_edits`:* every row eventually ages out, the table is narrow, and edits are Premium-only and rate-limited. `ponytail:` a daily scan is fine there. Add `(edited_at)` if the sweep's duration shows up in the `retention_cleanup` log.
- *FK cascades:* each deleted post or edit fires one referential lookup per referencing table. `post_likes` (PK leads with `post_id`) and `post_edits` (`post_edits_post_id_idx`) are covered. `post_replies_post_idx` is partial on `deleted_at IS NULL`, so it cannot find a purged post's soft-deleted replies, and `chat_messages` has no index on `embedded_post_id` or `embedded_post_edit_id`. Without indexes every purged row would scan `post_replies` or `chat_messages`, the largest table, and the first post-edit purge a year after launch would do that once per year-old edit. V46 adds a full `post_replies (post_id)` index and two partial `chat_messages` indexes on `IS NOT NULL` (the V38 `embedded_post_author_id` precedent: embeds are a small slice of chat rows, and the FK's `= $1` implies the predicate). The EXPLAIN test pins all four.

**D6 — Order: existing sweeps, then posts, then `post_edits`, then exports.** Posts go before `post_edits` so the edit count measures only the 1-year window, not edits cascaded with a purged post. Exports go last so a slow object store cannot delay the database sweeps.

**D7 — No batching of the posts `DELETE`.** `ponytail:` one statement per run. The daily cadence bounds a run to about a day's soft-deletes once the first backlog is gone, and production has no backlog: it isn't live (Open Decision #36). Batch with `ctid IN (… LIMIT n)` if a run's lock time ever matters.

## Risks / Trade-offs

- **The edited badge and the "Versi ke-N" numbering age out with the history.** After the purge, a post whose last edit is older than a year reads as never edited, and the remaining versions renumber from 1. Both derive from `post_edits` by design (`POST_EDITED_AT_SQL`), and the policy says the history is kept a year. Accepted and pinned by a scenario.
- **Other users' replies on a purged post are hard-deleted with it.** Those replies were unreachable from the moment the parent was soft-deleted, so nothing user-visible changes. Their data-export category loses them after the purge.
- **A pending report can hold a post past 30 days indefinitely.** This is the intended evidence hold (D2). The report queue lists every pending report, so the hold ends when moderation acts.
- **Image of a purged post stays in Cloudflare Images.** Declared as an explicit requirement (negative + positive guard), so the image-upload change (#381) can MODIFY it.
- **Staging's first run after deploy deletes five-plus October export objects and marks their rows `expired`.** This is the intended effect. The rows stay, so the admin export queue now shows `expired`.

## Migration Plan

`V46__retention_purge_indexes.sql` is four plain `CREATE INDEX` statements (no `CONCURRENTLY`: Flyway runs each migration in a transaction, and staging's tables are tiny). It is additive. Rollback means pausing the Scheduler job; the indexes are harmless to keep. The deploy order is the usual one: migrate, then roll Cloud Run.

## Operator decisions (2026-12-14)

The orchestrator relayed three retention / UU PDP choices to the operator. The operator picked the recommended option each time:

- **A2, the exemption key:** "Ya, pakai A2 (Recommended)". This supersedes the earlier A ("Simpan kalau ada laporan pending (Recommended)"), which held only on pending reports. The post is held while a pending report, or a pending `moderation_queue` row other than `csam_detected`, targets the post or one of its replies. There is no age bound, and the `post_edits` sweep uses the same hold. A2 also supersedes the premise of the 2026-12-05 #548 amendment, that report-less queue rows never surface in admin: #624 closed that gap on 2026-12-13 (D2).
- **B, images:** "Tunda, catat di #381 (Recommended)". Reaping a purged post's image is deferred to the image-upload change, as the explicit requirement "The soft-deleted post purge does not reap attached images", noted on #381.
- **C, badge and history ageing:** "Oke, biarkan hilang (Recommended)". The edited badge and the version history disappear with the 1-year sweep, pinned by the scenario "A post whose edits all aged out reads as unedited" (Risks).

## Open Questions

None.
