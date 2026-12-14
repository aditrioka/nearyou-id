## 0. Preflight

- [x] 0.1 Re-validate #548 against `origin/main` 05bc6f71. `RetentionCleanupRepository` sweeps neither `posts` nor `post_edits`. `R2ObjectStore.delete` is never called on the export path. `docs/06` still marks both rows "no sweep implemented yet". No open PR or sibling worktree touches retention or data export.
- [x] 0.2 Live state, read-only:
  - Staging R2 export storage is live: 7 `ready` rows with `exports/…` keys, 5 past the deadline.
  - Scheduler job `nearyou-retention-cleanup-staging` is ENABLED and ran 2026-12-13.
  - Staging has no soft-deleted post older than 30 d and no `post_edits` row older than 1 y.
- [x] 0.3 Operator decisions (2026-12-14, relayed by the orchestrator; design.md § Operator decisions):
  - A2, "Ya, pakai A2 (Recommended)", superseding A ("Simpan kalau ada laporan pending"): hold while a pending report or a pending non-`csam_detected` queue row targets the post or one of its replies; no age bound; same hold for `post_edits`. Supersedes the 2026-12-05 amendment's premise (#624 closed 2026-12-13).
  - B, "Tunda, catat di #381 (Recommended)": images are deferred to #381.
  - C, "Oke, biarkan hilang (Recommended)": badge and history ageing out is accepted.
  - Migration version V46 assigned by the orchestrator.
- [x] 0.4 Human-required tasks: none before apply. No new scheduler, secret or bucket. The staging check needs the orchestrator's staging slot: a branch deploy (migration V46) and one OIDC `POST /internal/cleanup`.

## 1. Migration

- [x] 1.1 `V46__retention_purge_indexes.sql`: `posts_deleted_at_idx ON posts (deleted_at) WHERE deleted_at IS NOT NULL`, plus the FK cascade indexes `post_replies_post_id_idx (post_id)`, `chat_messages_embedded_post_idx` and `chat_messages_embedded_post_edit_idx` (partial on `IS NOT NULL`).

## 2. Sweeps

- [x] 2.1 `RetentionCleanupRepository`: `deleteOldSoftDeletedPosts` (30 d) and `deleteOldPostEdits` (1 y), both held while the post is under moderation (a `pending` report, or a `pending` queue row other than `csam_detected`, on the post or one of its replies); `findExpiredExportArchives`; `markExportArchiveExpired` (guarded on `status = 'ready'` + same key).
- [x] 2.2 `RetentionCleanupWorker`: takes the `ObjectStore`. Order is the 7 existing sweeps → posts → post_edits → exports. Per-row delete-then-mark, fail-soft WARN without the key. Skipped entirely when the store is unconfigured. 10 counts in the result and the single log line.
- [x] 2.3 `RetentionCleanupRoutes`: `posts_deleted`, `post_edits_deleted`, `export_archives_deleted` in the response.
- [x] 2.4 `Application.kt`: pass the shared `objectStore` to the worker.
- [x] 2.5 `DataExportService.status`: presign TTL `min(24 h, download_expires_at − now)`, no URL under 1 s.
- [x] 2.6 `R2ObjectStore.delete` KDoc: the retention worker is now the caller (no lifecycle rule).
- [x] 2.7 Found while: `DataExportWorker` deletes the archive key when the request then fails (the upload, the presign or the `ready` update throws), best effort; a failed delete logs WARN without the key.
- [x] 2.8 Review lens 4: each R2 delete has a 10 s timeout and the export step a 30 s budget (Cloud Run's 60 s request timeout); the log line gains `export_archive_delete_failures` and `export_store_configured`; `docs/11` §3.1 records the retention-repository exception; the `docs/07` rollback note covers V46 and what a pause cannot undo.

## 3. Tests

- [x] 3.1 Repository spec, posts purge (seeds 1 h either side of the window): >30 d purged with likes/replies/edits and its notification kept; inside 30 d survives; live 2 y survives; pending post report holds; pending report on a deleted reply holds that post only (a sibling is purged); resolved reports don't hold and are kept; a pending queue row on the post or on a reply holds; a pending `csam_detected` row (post or reply) and a resolved row don't hold and are kept; the held post's report still resolves its action user; chat share keeps its snapshot with `embedded_post_id` NULL; image ledger row left `attached`.
- [x] 3.2 Repository spec, edits purge: 367 d purged and 363 d kept; purged from a soft-deleted post that stays; pending report holds; a pending reply report or queue row holds; `csam_detected` and resolved rows don't hold; all-aged-out post has NULL `MAX(edited_at)`; chat `embedded_post_edit_id` NULL with snapshot kept.
- [x] 3.3 Worker spec with a fake `ObjectStore`: expired archive deleted + row `expired`/key NULL; unexpired, and `failed`/`processing`/`expired` rows past the deadline with a key, untouched; the expire mark needs `ready` + the same key; a hung delete times out and leaves its row while a sibling is removed; a spent step budget starts no delete; failed delete leaves the row while a sibling succeeds; unconfigured store touches nothing.
- [x] 3.4 EXPLAIN spec: the posts `deleted_at` predicate is planned through `posts_deleted_at_idx`, and each FK cascade lookup through its V46 index.
- [x] 3.5 Routes spec: 10 counts in the body; the idempotent re-run returns all zeros; a failed object delete still responds 200, leaves its row and logs WARN without the key; the call order is the nine database sweeps, then find → delete → mark; the log line carries the failure count and the store flag; the log line carries all ten counts.
- [x] 3.6 `DataExportService` spec: ready with 2 h left → TTL ≤ 2 h; 30 h left → TTL 24 h; under 1 s left → no URL; persisted `expired` + NULL key → no presign, no URL.
- [x] 3.7 `DataExportWorker` spec: upload OK then the presign or the `ready` update throws → `failed` and the stored archive deleted; a delete that throws too still leaves `failed` and a key-free WARN; a failed put still deletes the key.
- [x] 3.8 CSAM service spec: a post the purge already removed resolves no affected post; the uploader is still banned with the CSAM origin and the match archived.

## 4. Docs

- [x] 4.1 `docs/06` § Retention Policy: the soft-deleted post, post edit history and export archive rows describe the shipped sweeps.
- [x] 4.2 `docs/05` § Post Edit History retention line, the author-self-delete paragraph, and the data-export delivery line.
- [x] 4.3 `docs/07` § retention cleanup: the sweep list.

## 5. Verification

- [x] 5.1 Local gate `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` with `--no-daemon`, on the orchestrator's go.
- [ ] 5.2 Local E2E slot B (Ktor 8182, PG 54332, Redis 63792): seed old soft-deleted posts, old edits and expired exports. Run `/internal/cleanup` on main and on the branch, and render the SEBELUM/SESUDAH DB-count panels.
- [ ] 5.3 Staging: branch deploy (V46) and one OIDC `POST /internal/cleanup`. Expect the expired export rows `expired` with no key and their R2 objects gone. Read-only checks after.
- [ ] 5.4 Four review lenses (migration + UU PDP retention path), at most one sub-agent at a time.
