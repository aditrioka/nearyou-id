## 1. Moderation actions: report-queue enforcement (#604; design D1–D5)

- [x] 1.1 `DataExportGatherRepository`: add `QUEUE_ENFORCEMENT_LABELS` (`QueueResolution.SUSPEND_AUTHOR_7D.wire` → `user_suspended`, `BAN_AUTHOR.wire` → `user_banned`) and the predicate (now the file-level `DATA_EXPORT_MODERATION_ACTIONS_PREDICATE`). The predicate's first arm is the direct `target_type = 'user' AND target_id = ?`, narrowed to an allowlist by 1.4. Its second arm is `(after_state ->> 'user_id') = ? AND action_type = 'moderation_queue_resolved' AND (after_state ->> 'resolution') IN (<label keys>)`. `SQL_MODERATION_ACTIONS` selects `action_type`, `after_state ->> 'resolution'` and `created_at`, and `gatherModerationActions` maps a queue row to its label. The allowlists live at file level, `private` except the `internal` predicate, so the EXPLAIN test can plan the exact predicate while the companion stays `private`.
- [x] 1.2 Shadow guard: `action_type NOT ILIKE '%shadow%'` replaces `'%shadow_ban%'`, so `user_shadow_unbanned` is excluded too (found while reading; design D4).
- [x] 1.3 Class KDoc: describe the exclusion set (both arms are allowlists; `NOT ILIKE '%shadow%'` stays as a backstop).
- [x] 1.4 Direct arm per the operator decision (option A, design D6): `DIRECT_ENFORCEMENT_LABELS` allowlist (`user_warned`, `user_suspended`, `user_banned`, `user_unbanned`, plus `system_unban_applied` → `user_unbanned` per the follow-up operator decision) in the first predicate arm. Drop the now-redundant `shadow_ban_author` resolution guard and keep `NOT ILIKE '%shadow%'` as belt-and-suspenders. `DataExportWorkerTest`'s benign row moves from the fictional `warn_user` to the real `user_warned`.

## 2. Redacted chat (#659; design D7)

- [x] 2.1 Option (a) (design D7):
  - `SQL_CHAT` selects `CASE WHEN cm.redacted_at IS NULL THEN cm.content END AS content` and `cm.redacted_at IS NOT NULL AS redacted`;
  - `ChatMessageExportRow.redacted`;
  - `chat_messages.csv` gets a trailing `redacted` column;
  - the README explains it.

- [x] 2.2 (found while reviewing, design D8) `SQL_CHAT`: apply the data plane's shadow-ban visibility rule, `WHERE cm.sender_id = ? OR NOT EXISTS (… u.is_shadow_banned = TRUE)`, as a third bind. README: the moderation line lists the four labels and points to `notifications.csv` for appeal outcomes.

## 3. Docs

- [x] 3.1 `docs/06-Security-Privacy.md` § Data Export Scope Matrix: the "Moderation actions applied to the user" row names the queue enforcement, the label mapping and the exclusions (shadow-ban incl. its lift, appeal decisions, deletion expedites). The "Chat messages" row names the redaction handling. The chat tombstone rationale notes that the export masks redactions too.

## 4. Tests (one per spec'd scenario)

- [x] 4.1 New `account/DataExportModerationFidelityTest` (DB). Queue enforcement runs through the real `ReportResolutionRepository`. Scenarios:
  - queue `suspend_author_7d` → `user_suspended`;
  - queue `ban_author` → `user_banned`;
  - queue `shadow_ban_author` → absent;
  - direct `user_shadow_banned` + `user_shadow_unbanned` → absent;
  - queue `hide` → absent, and so are synthetic `hide`/`keep` rows that name the user (the allowlist, not the missing `user_id`, keeps them out);
  - another user's queue ban + warn → absent from A, present in B (positive control);
  - direct + queue rows merge oldest-first, each row once;
  - `appeal_approved`, `appeal_rejected` and `deletion_request_expedited` naming the user → absent;
  - `moderation_actions.csv` header is exactly `action_type,created_at` and carries the label, never `moderation_queue` or the raw resolution;
  - direct allowlist: `user_warned`, `user_suspended`, `user_banned`, `user_unbanned` appear; `csam_takedown` + the four bookkeeping types do not;
  - an elapsed suspension lifted by the real `SuspensionUnbanWorker` → `user_suspended`, `user_unbanned`; a `system_privacy_flip_applied` row → absent.
- [x] 4.2 Index-served (DB, same spec): with `enable_seqscan` + `enable_indexscan` off (`SET LOCAL` + rollback), EXPLAIN `SELECT 1 FROM admin_actions_log WHERE <DATA_EXPORT_MODERATION_ACTIONS_PREDICATE>`. Drop the competing `admin_actions_type_idx` inside the rolled-back transaction (the #631 precedent). Expect `BitmapOr`, `admin_actions_after_user_idx` and `admin_actions_target_idx`, and no `Seq Scan on admin_actions_log`.
- [x] 4.3 Redacted chat (same spec, real `ChatRedactionRepository.redact`). In both the sender's and the recipient's export:
  - the redacted row has NULL content and `redacted = true`;
  - the other two messages are intact with `redacted = false`;
  - neither the redacted text nor the redaction reason appears in any archive file, and the README explains `redacted = true`;
  - the `chat_messages.csv` header is exact and the redacted row's content field is empty.
- [x] 4.4 Shadow-banned sender (same spec): the recipient's export holds only their own message, and the hidden text appears in no file of their archive. The shadow-banned sender's export holds both messages. `DataExportWorkerTest` 8.8 seeds the real queue shape (`moderation_queue_resolved` / `moderation_queue` / `after_state {resolution: shadow_ban_author, user_id}`) in place of the fictional `resolve_report` row. It also adds direct `user_shadow_banned` + `user_shadow_unbanned` rows and asserts `moderation_actions.csv` has no shadow entry.

## 5. Verification

- [x] 5.1 Local gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test --no-daemon` against a fresh slot-B Postgres + Redis. Green: backend 3064/3064, detekt-rules 364/364.
- [x] 5.2 Local E2E on slot B (Ktor 8182): export before and after the change, showing `chat_messages.csv` + `moderation_actions.csv`. SEBELUM/SESUDAH evidence goes to the session notes folder and is never committed.
- [x] 5.3 Staging: deploy the branch, request an export for a smoke account, and inspect the archive. Done 2026-12-13 for two smoke accounts: one showed the moderation allowlist (labels only, appeal rows absent), the other a redacted message (empty content + `redacted=true`, all other rows intact).
- [x] 5.4 `openspec validate data-export-moderation-fidelity --strict`.
