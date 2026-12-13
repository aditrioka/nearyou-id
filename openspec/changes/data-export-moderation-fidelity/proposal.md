## Why

The user data export (`account-data-export`, the UU PDP right of access/portability) misrepresents moderation in two ways.

- **Redacted chat text comes back (#659).** An admin redacts a chat message for severe violations such as doxxing or third-party PII (`docs/06` § chat tombstone rationale). The chat data plane masks redacted content to `null`, but the export's chat read selects `cm.content` without checking `cm.redacted_at`. Either participant can call `POST /api/v1/account/export` and get the redacted text back in `chat_messages.csv`, including the person whose PII was doxxed.
- **Report-queue enforcement is missing (#604).** The moderation-actions category reads only `admin_actions_log` rows with `target_type = 'user' AND target_id = {id}`. A suspension or ban applied through the report queue is logged as `moderation_queue_resolved`, keyed to the queue row. So it never reaches the user's export, even though it is the most common enforcement path. This is the user-facing twin of #496, which fixed the admin profile history by introducing the `after_state.user_id` convention and the V41 partial expression index.

A third defect turned up while reading the moderation-actions query. The stealth guard `action_type NOT ILIKE '%shadow_ban%'` does not match `user_shadow_unbanned`: in LIKE, `_` matches exactly one character, and `shadow_unbanned` has `_unb` where the pattern needs one character followed by `ban`. That row is logged with `target_type = 'user'`, so a user whose shadow ban was lifted finds `user_shadow_unbanned` in their export. That reveals the past shadow ban and breaks the shadow-ban stealth invariant.

## What Changes

- **Moderation actions: report-queue enforcement (#604).** The read gains a second arm: `action_type = 'moderation_queue_resolved' AND (after_state ->> 'user_id') = {id} AND (after_state ->> 'resolution') IN ('suspend_author_7d', 'ban_author')`.
  - The resolution filter is an **allowlist**, so `shadow_ban_author` (stealth) and any resolution added later stay out by default.
  - Each allowed resolution is exported under the label a direct admin action uses: `suspend_author_7d` → `user_suspended`, `ban_author` → `user_banned`. The user sees one vocabulary, and the export never reveals that a report or the moderation queue triggered the enforcement ("reports received about the user" stays out of scope).
  - The `admin_actions_after_user_idx` index (V41) serves the new arm, and the V16 `admin_actions_target_idx` serves the direct arm, so the `OR` plans as a BitmapOr with no sequential scan of the append-only log. An EXPLAIN test pins this.
  - Appeal decisions (`appeal_approved` / `appeal_rejected`) and `deletion_request_expedited` also carry `after_state.user_id`, but they are NOT exported as moderation actions. Appeal decisions already reach the user as their own `appeal_decided` notification in `notifications.csv`. A deletion expedite is operator processing of the user's own request, covered by the matrix row "Admin audit log about the user — No".
  - `moderation_actions.csv` keeps its two columns, `action_type` and `created_at`.
- **Moderation actions: direct-arm allowlist (operator decision 2026-12-13).** The direct arm `target_type = 'user' AND target_id = {id}` was a denylist over every audit row logged against the user. It becomes an allowlist: `user_warned`, `user_suspended`, `user_banned`, `user_unbanned`, plus the suspension worker's auto-expiry `system_unban_applied`, exported as `user_unbanned` (the same lift an admin unban gives; operator decision 2026-12-13). Five other things logged against the user drop out:
  - admin bookkeeping (`subscription_grace_expedite`, `referral_manual_grant`, `privacy_flip_resolved`, `username_flag_resolved`), which also has its own categories (subscription history, username history);
  - `system_privacy_flip_applied` (a lapsed premium profile flipped to public), a billing consequence rather than a sanction;
  - `csam_takedown`. A request pending at takedown time is still processed and emailed, so the row could reach the user, and the CSAM path is legal preservation;
  - the shadow rows;
  - any audit type added later, which becomes opt-in.
- **Moderation actions: shadow-unban leak (found while reading).** The allowlist makes `user_shadow_unbanned` unreachable. The trailing guard also widens to `action_type NOT ILIKE '%shadow%'` as belt-and-suspenders, and a regression test asserts the lift is absent.
- **Redacted chat (#659, operator decision 2026-12-13: option (a)).** The chat read masks a redacted message in SQL (`CASE WHEN cm.redacted_at IS NULL THEN cm.content END`) and adds `cm.redacted_at IS NOT NULL AS redacted`. Both participants' archives carry empty content and `redacted = true` for it, matching the chat data plane, and the redacted text never leaves the database on the export path. `chat_messages.csv` gains a trailing `redacted` column (`true`/`false`, like `notifications.csv`'s `read`), and the README explains it. The operator rejected the alternatives: (b) keeping the sender's own text, and (c) documenting the leak.
- **Chat: a shadow-banned peer's messages (found by the security-lens review).** The chat data plane (`ChatRepository.listMessages`) shows a shadow-banned sender's messages only to that sender. The export read had no such rule, so the recipient's archive contained messages that never appeared in their app, revealing that this peer is shadow-banned. `SQL_CHAT` now applies the same rule: `cm.sender_id = {id} OR NOT EXISTS (shadow-banned sender)`. It uses current state, like the data plane, and reads raw `users` so a tombstoned sender's messages stay.
- **Docs.** `docs/06-Security-Privacy.md` § Data Export Scope Matrix: the "Moderation actions applied to the user" row names the queue enforcement, the label mapping and the exclusions. The "Chat messages" row names the redaction handling.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `account-data-export`, MODIFIED: the scope-matrix requirement now names the chat `redacted` marker, the moderation allowlist, and the shadow-ban lift.
- `account-data-export`, ADDED: "Moderation actions are an enforcement allowlist that includes report-queue enforcement" (index-served, relabelled, stealth on every path) and "Chat export applies the chat data plane redaction and shadow-ban rules" (redaction mask + a shadow-banned peer's messages withheld from the recipient).

## Impact

- **Backend code**: `account/DataExportGatherRepository.kt` (the moderation-actions allowlists and label mapping, the chat mask) and `account/DataExportArchiveService.kt` (the `redacted` CSV column and README line). No route, DTO, worker or DI change.
- **User-facing archive contract**:
  - `chat_messages.csv` gains a trailing `redacted` column;
  - `moderation_actions.csv` keeps its columns but now lists only enforcement actions (bookkeeping and `csam_takedown` rows leave it, and queue enforcement joins it).
  
  The archive's `schema_version` stays 1: the change is additive for chat and a scope correction for moderation actions, and no consumer parses these files programmatically.
- **Schema**: none. The read reuses V41 `admin_actions_after_user_idx` and V16 `admin_actions_target_idx`.
- **Wire / mobile / admin**: none. The export is a ZIP produced by the worker. The mobile "Unduh Data Saya" entry only enqueues and reads status (docs/12: no mobile or admin layer is affected).
- **Pre-#496 queue rows**: queue resolutions logged before V41 carry no `after_state.user_id`, so they don't appear. They are not backfilled because `admin_actions_log` is append-only (V43). All existing data is pre-launch synthetic.
- **Tests**: new `DataExportModerationFidelityTest` (DB). It drives queue enforcement through the real `ReportResolutionRepository` and chat redaction through the real `ChatRedactionRepository`. It also covers the negative guards, the EXPLAIN index-served assertion and the CSV shape. `DataExportWorkerTest` 8.8 now seeds the real queue shape and the direct shadow-ban rows, and its benign row uses the real `user_warned` type.
- Closes #604. Closes #659.
