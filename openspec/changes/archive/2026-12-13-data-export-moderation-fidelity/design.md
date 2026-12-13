## Context

`DataExportGatherRepository` assembles the user's own-data bundle for the docs/06 § Data Export Scope Matrix. Two of its reads predate later moderation work:

- `SQL_CHAT` (2026-06, `account-data-export`) predates admin chat redaction (`admin-chat-redaction`, #290). It selects `cm.content` raw.
- `SQL_MODERATION_ACTIONS` predates report-queue enforcement (`admin-report-queue-resolution-actions`) and the `after_state.user_id` convention (`admin-user-history-enforcement-rows`, #496, V41). It reads only `target_type = 'user'` rows and relies on a LIKE denylist for shadow-ban stealth.

## Goals / Non-Goals

**Goals**
- A queue suspend or ban appears in the enforced user's export, under the same label a direct action produces.
- Shadow-ban stealth holds on every path: a queue shadow ban, a direct shadow ban, and the lift of a shadow ban.
- A redacted chat message never reaches either participant's archive (#659, option (a)).
- Only enforcement actions appear as moderation actions, so a new audit type is opt-in.
- Both arms of the widened read are index-served.

**Non-Goals**
- A backfill of pre-V41 queue rows. `admin_actions_log` is append-only (V43).
- A new export category (for example appeals submitted). The scope matrix is unchanged apart from the two rows' notes.
- Any route, DTO, worker or mobile change.

## Decisions

### D1 — Queue arm keyed on `after_state.user_id`, resolution allowlist

The admin profile history (#496) reads `(target_type = 'user' AND target_id = ?) OR (after_state ->> 'user_id') = ?`. The export cannot reuse that predicate as-is, because the second arm also matches appeal decisions, deletion expedites, and queue `shadow_ban_author`. The export narrows its second arm to `action_type = 'moderation_queue_resolved' AND (after_state ->> 'resolution') IN (<allowlist>)`. The allowlist is built from `QueueResolution` wire values (`suspend_author_7d`, `ban_author`), so the SQL and the label map share one source.

An allowlist, not a denylist: a new resolution (for example a future stealth one) stays out of the export until someone decides to expose it. The `user_shadow_unbanned` leak this change fixes is exactly what a denylist lets through.

### D2 — Relabel queue enforcement to the direct-action vocabulary

`suspend_author_7d` becomes `user_suspended` and `ban_author` becomes `user_banned`.

- The user sees one label per enforcement kind, however it was applied.
- The opaque `moderation_queue_resolved` (the issue's concern) never appears.
- The raw resolution (`…_author`) would hint that the user's content was reported or flagged. "Reports received about the user" is out of scope (it affects third parties), so the export should not reveal the origin.

The mapping lives in Kotlin (`QUEUE_ENFORCEMENT_LABELS`), and the SQL `IN` list is generated from its keys. `moderation_actions.csv` keeps its two columns.

### D3 — Appeal decisions and deletion expedites stay out

These rows also carry `after_state.user_id`.
- **Appeal decisions** already reach the user as their `appeal_decided` notification, which `notifications.csv` exports.
- **A deletion expedite** is operator processing of the user's own deletion request. The matrix classifies it as "admin audit log about the user — No".

The queue arm's `action_type = 'moderation_queue_resolved'` filter keeps both out structurally.

### D4 — Shadow guard widened to `'%shadow%'`

`NOT ILIKE '%shadow_ban%'` does not match `user_shadow_unbanned`: LIKE's `_` matches exactly one character, and `shadow_unbanned` has `_unb` where the pattern needs one character followed by `ban`. `NOT ILIKE '%shadow%'` covers both shadow action types and any later one. Once the direct arm became an allowlist too (D6), the guard is belt-and-suspenders, and the `COALESCE(after_state ->> 'resolution', '') <> 'shadow_ban_author'` clause is dropped: the queue arm's allowlist already excludes that resolution.

### D5 — Index-served via BitmapOr (no migration)

- The direct arm `(target_type, target_id)` is served by V16 `admin_actions_target_idx`.
- The queue arm `(after_state ->> 'user_id') = ?` is a strict-operator clause, so the planner proves it implies the V41 partial predicate `IS NOT NULL`. It is served by `admin_actions_after_user_idx`. The `action_type` / `resolution` conjuncts are rechecks on the bitmap heap scan.

The test plans `DATA_EXPORT_MODERATION_ACTIONS_PREDICATE`, the exact production text, with `enable_seqscan` and `enable_indexscan` off (the `UserProfileHistoryTest` technique). Because both arms also filter `action_type`, V16's `admin_actions_type_idx` competes as a bitmap source and can tie on a near-empty table, so the test drops it inside its rolled-back transaction (the #631 precedent). It expects `BitmapOr`, both index names, and no `Seq Scan on admin_actions_log`.

### D6 — Direct arm is an allowlist too (operator decision 2026-12-13, option A)

The direct arm was a denylist over every audit row with `target_type = 'user'`. Besides enforcement, that covers admin bookkeeping (`subscription_grace_expedite`, `referral_manual_grant`, `privacy_flip_resolved`, `username_flag_resolved`) and `csam_takedown`. Two worker-written types sit there too: `system_unban_applied` (a suspension ending on its own) and `system_privacy_flip_applied` (a lapsed premium profile flipped to public).
- **Bookkeeping** is not "moderation applied to the user", and its effects already have their own categories (subscription history, username history).
- **`csam_takedown`** matters because a request pending at takedown time is still processed and emailed. The row would tell the uploader that a CSAM detection fired, which conflicts with the legal-preservation posture of the CSAM path.

The operator chose an allowlist: `user_warned`, `user_suspended`, `user_banned`, `user_unbanned`. Review found the first list had missed the two worker types, so the operator decided them separately. `system_unban_applied` joins the allowlist under the `user_unbanned` label: without it, a user whose suspension simply runs out sees the suspension but never its lift. `system_privacy_flip_applied` stays out as a billing consequence, not a sanction. The label map `DIRECT_ENFORCEMENT_LABELS` is the single source for the `IN` list and the exported label, so a future audit type must be added there deliberately. With both arms allowlisted, the trailing `NOT ILIKE '%shadow%'` guard is belt-and-suspenders.

The rejected option B kept the denylist and fixed only the shadow-unban leak.

### D7 — Redacted chat masked for both participants (#659, operator decision 2026-12-13, option (a))

`CASE WHEN cm.redacted_at IS NULL THEN cm.content END AS content` plus `cm.redacted_at IS NOT NULL AS redacted`, in the gather SQL:
- The mask is applied in the database, so the redacted text never enters the JVM on the export path. No later serializer change can leak it.
- It matches the chat data plane's render rule (`chatMessageJson`: `content = null` + `redacted_at`).
- The redaction reason is admin-only on the data plane and is not selected.

`chat_messages.csv` gains a trailing boolean `redacted` column. It is appended, not inserted, so the existing columns keep their positions, and a boolean mirrors `notifications.csv`'s `read`. The README tells the user what an empty content with `redacted = true` means.

Rejected options:
- (b) The sender keeps their own redacted text. It is arguably their personal data, but redaction exists for third-party PII and doxxing, and the sender re-obtaining it defeats the takedown.
- (c) Document the leak.

### D8 — Chat export applies the data plane's shadow-ban visibility rule (found while reviewing)

`ChatRepository.listMessages` filters `cm.sender_id = :viewer OR NOT EXISTS (users u WHERE u.id = cm.sender_id AND u.is_shadow_banned)`. A recipient never sees a shadow-banned sender's messages, and the sender always sees their own. The export read had no such filter. A recipient's `chat_messages.csv` therefore held "received" rows the app never showed, which is an exact oracle for that peer's shadow ban (docs/06 § Shadow Ban: invisible to others).

`SQL_CHAT` now carries the same predicate, bound to the requester. It is current state, like the data plane, so a lifted shadow ban releases the messages in both places at once. It reads raw `users`, not `visible_users`, because `visible_users` would also drop a tombstoned sender's messages, which stay visible in-app ("Akun Dihapus").

It is the same query this change already edits, in the same file, with no migration, so it is fixed in this PR under "Also fixed".

## Risks / Trade-offs

- **Pre-V41 queue rows are invisible.** Accepted: the data is pre-launch synthetic and the log is immutable.
- **An appeal decision older than the notification retention window drops out of `notifications.csv`.** Accepted. The matrix never listed appeal decisions as a category, and the export reflects what the user's notification feed holds.
- **A weaker shadow-ban hint remains in `follows.csv`.** The in-app follow lists filter through `visible_users`, but the export lists every follow edge (hashed ids and timestamps). A count or timestamp mismatch hints that some follower is shadow-banned, though not who. This is pre-existing, outside the chat and moderation reads this change edits, and needs a product call on whether own-relationship categories mirror in-app visibility. It is filed as a follow-up.
