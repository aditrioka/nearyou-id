## Why

`docs/06` § Retention Policy promises three windows that nothing enforces:

- A post its author soft-deleted is hard-deleted after 30 days.
- Post edit history is kept 1 year.
- A data-export ZIP (the user's full personal data) is gone after its 24-hour download window.

The `/internal/cleanup` worker sweeps seven tables but neither `posts` nor `post_edits`. The export archive's removal is spec'd as an object-storage lifecycle rule that nothing provisions; staging holds `ready` export rows whose objects are months past their deadline. And the status read re-presigns a fresh 24-hour URL for any unexpired request, so a URL taken an hour before the deadline stays usable for a day after it. The written policy is not what runs, which is a UU PDP minimisation gap. The `post-self-delete` dialog also tells authors their copy is kept only temporarily, and that is only true once this sweep runs.

Closes #548 (architecture review BARU-B5).

## What Changes

- **Soft-deleted post purge.** `/internal/cleanup` hard-deletes `posts` rows with `deleted_at < NOW() - INTERVAL '30 days'`. A post stays while it is under moderation: a `pending` report, or a `pending` moderation-queue row other than `csam_detected`, targets it or one of its replies. That way moderation can still act on it. It is purged on the first run after the last such item is resolved. The existing FKs do the rest:
  - `post_likes`, `post_replies` and `post_edits` cascade.
  - Chat's `embedded_post_id` / `embedded_post_edit_id` go NULL, and the share snapshot is kept.
  - `reports`, `moderation_queue` and `notifications` rows keep their polymorphic `target_id` and their own retention windows.
- **Post-edit-history purge.** `/internal/cleanup` deletes `post_edits` rows with `edited_at < NOW() - INTERVAL '1 year'`, with the same under-moderation hold as the posts purge. A post whose edits have all aged out no longer shows an edited badge or an edit history, because both derive from `post_edits`.
- **Expired export-archive removal.** When the object store is configured, `/internal/cleanup` handles every `ready` request past `download_expires_at` that still has a key. It deletes the stored object, then sets the row to `status = 'expired'` and `r2_object_key = NULL`. A failed delete leaves the row for the next run. With storage unconfigured, no row is touched, so a key is never dropped while its object may still exist. This replaces the unprovisioned lifecycle rule.
- **Presign clamp.** The export status read presigns its fresh URL for `min(24 h, time left until download_expires_at)`, so no URL outlives the download window.
- **Response + log.** `POST /internal/cleanup` returns, and logs, three more counts: `posts_deleted`, `post_edits_deleted` and `export_archives_deleted`.
- **Migration V46.** `posts_deleted_at_idx ON posts (deleted_at) WHERE deleted_at IS NOT NULL` keeps the daily sweep proportional to soft-deleted rows instead of scanning the whole `posts` heap. Three more indexes serve the per-row FK cascades the purges fire, which would otherwise scan `post_replies` or `chat_messages` once per purged row: `post_replies (post_id)`, and `chat_messages (embedded_post_id)` / `(embedded_post_edit_id)` partial on `IS NOT NULL`. No `NOW()` appears in any index predicate.
- **Images stay out (declared deferral).** A purged post's Cloudflare image is not reaped. Image upload is in the 2026-12-03 scope cut (#381), which owns that cleanup.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `scheduled-retention-cleanup`: ADDED "Scheduled soft-deleted post purge", "Scheduled post-edit-history purge", "Scheduled expired export-archive removal" and "The soft-deleted post purge does not reap attached images". MODIFIED the count, idempotency and log-line requirements for the three new counts.
- `account-data-export`: MODIFIED "The download link is time-limited and the request expires". Object removal moves from a lifecycle rule to the retention worker, the status read's URL TTL is clamped to the window, the row's `expired` status is persisted once the object is gone, and the export worker deletes an archive it stored for a request it then marks `failed`.
- `csam-detection`: MODIFIED "`POST /internal/csam-webhook` executes the fixed-policy takedown". Step 2's promise that an author-deleted post still resolves as the affected post now holds only until the purge removes it; after that no affected post resolves, and the uploader still does.
- `post-deletion`: MODIFIED "Moderation evidence survives a self-delete". It now names the shipped purge and its under-moderation hold instead of the issue that tracked it.

## Impact

- Code: `admin/retention/RetentionCleanupRepository.kt` (3 sweeps + the export-row reads/updates), `RetentionCleanupWorker.kt` (gains the `ObjectStore`), `RetentionCleanupRoutes.kt` (3 response fields), `Application.kt` (wiring), `account/DataExportService.kt` (TTL clamp), `account/DataExportWorker.kt` (orphaned-archive delete), the `R2ObjectStore.delete` KDoc.
- Migration: `V46__retention_purge_indexes.sql`.
- Tests: the retention repository/routes specs, a fake `ObjectStore`, an EXPLAIN spec for the four V46 indexes, the export status-read TTL cases, the `DataExportWorker` orphan cases, and a CSAM purged-post case.
- Docs: the `docs/06` § Retention rows (posts, edit history, export archive), `docs/05` § Post Edit History + § data export delivery, `docs/07` § retention cleanup.
- Layers (docs/12): backend-only. The worker has no client surface. The export status read keeps its wire shape (only the URL lifetime changes). Admin's export queue already renders `expired`.
- Runtime: the nightly staging job (`nearyou-retention-cleanup-staging`) starts removing expired export objects. Staging's R2 export bucket is live, and seven `ready` rows are past their deadline (2026-12-14).
