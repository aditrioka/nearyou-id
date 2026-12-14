## Context

The `moderation_queue` table is described in `docs/05` § Moderation Queue Schema and was created by V9 and extended by V36.

- **Columns:** `(target_type, target_id, trigger, status, resolution, priority, created_at, resolved_at, resolved_by, notes)`.
- **Constraint:** `UNIQUE (target_type, target_id, trigger)`.
- **Triggers:** eight values. Seven have writers; `admin_flag` has none.
- **Readers:**
  - The Moderation Queue viewer (`GET /admin/moderation-queue`, `admin-moderation-queue`) lists `admin_flag` rows, filters on them and shows `notes`.
  - The shared resolve endpoint (`POST /admin/moderation-queue/{id}/resolve`, `admin-report-queue`) resolves them like any other non-owned-elsewhere trigger. `keep` and `hide` apply to post/reply; `keep` dismisses a user/chat row; the author actions are gated by the destructive cap and the ban tier.

So the only missing piece is the writer and the controls that call it.

**Existing patterns this change builds on (docs/11 Pattern Registry, § 3.1, § 3.6):**
- **Admin write route shape.** The route parses, gates and responds. A repository owns the single JDBC transaction: precondition reads, the mutation and the `admin_actions_log` row commit or roll back together. This is the shape `ChatRedactionRepository`, `ReportResolutionRepository` and `AdminPrivacyFlipsRepository` already use, so it is not a second pattern.
- **Gate order.** `AdminCsrfGate.validateCsrf` runs first (a miss is a 403 plus an audited `admin_csrf_violation`). Then the `AdminRoleGate` tier, then input validation, then the repository.
- **Per-surface rate cap.** An audit-ledger COUNT soft cap, one class per counter, checked on the write's connection. Siblings: `PrivacyFlipResolveRateLimiter`, `DeletionQueueExpediteRateLimiter` and others.
- **Pebble + plain no-JS forms with `_csrf` hidden fields.** This is the pattern of the user-profile Actions card. All JS stays in the vendored `admin.js`.

## Goals / Non-Goals

**Goals:**
- An admin can put any post, reply, user or chat message into the moderation queue for review, with a note explaining why.
- The flag is idempotent per target: repeating it never floods the queue. A later flag on a target whose earlier flag was resolved is not silently lost.
- The flag is audited, attributable to the acting admin, and visible in the flagged user's admin history.
- The flag is invisible to the flagged user: no notification, no data-export entry, no content or account change.

**Non-Goals:**
- Any enforcement at flag time. Enforcement stays with the resolve endpoint.
- Flag priority tiers. The row keeps the default `priority = 5`; V9 lets later changes tier priorities.
- Bulk or CSV flagging, and flagging from the Report Queue card (a reported target already has a queue row).
- A content preview for reply targets in the queue (an existing gap of the viewer).

## Decisions

### D1. One route, `POST /admin/moderation-queue/flag`, shared by four entry points

Every entry point posts the same three fields to one route: `target_type`, `target_id` and `note`. The four entry points are the Moderation Queue card (all types), the user profile tile, the post edit-history form and the chat redaction form.

- *Why one route:* one gate stack, one allowlist and one audit shape. The contextual forms only pre-fill `target_type` and `target_id` as hidden fields. A per-surface route (`/admin/users/{id}/flag`, …) would repeat the gates four times.
- *Why under `/admin/moderation-queue`:* the row it writes belongs to that surface, and the success response lands there.
- *Routing:* the bare collection `/admin/moderation-queue` stays GET-only, as `admin-moderation-queue` requires. `/flag` is a distinct static segment and does not shadow `/{id}/resolve` (different segment count).
- *Alternative considered:* contextual controls only. Rejected because `reply` has no admin page, so a reply could never be flagged, and support tickets arrive with bare ids.

### D2. Role tier: write roles, plus owner/admin for `chat_message`

- `AdminRoleGate.requireWriteRole` (`owner`, `admin`, `moderator`) applies to every flag. `read_only` gets the gate's 403 with no write.
- A `chat_message` target additionally passes `AdminRoleGate.requireOwnerOrAdmin`. The only panel surface that shows chat content (`/admin/chat-messages/{id}`) is owner/admin because it discloses private 1:1 content, so a moderator could only flag a chat message blind.
- The extra check runs after the target type is parsed, so a moderator flagging a post is unaffected.
- A flag is non-punitive, which is why the base tier is the write roles and not owner/admin.
- *Asymmetry with `/resolve`, intended:* a moderator can already resolve a `chat_message` queue row (including suspending its sender) without seeing the message. That acts on a row someone else raised, with its trigger as context. The flag is different: the moderator would supply an arbitrary chat message id, and the in-band "no such target" outcome would turn the route into an existence check for chat message ids. The owner/admin check runs before the repository, so it closes both.

### D3. Validation happens before the transaction and never reaches a DB CHECK

The route validates the form fields as follows. Each failure returns 400 with a short message and writes nothing.

- **`target_type`:** mapped onto a server-side allowlist enum (`post`, `reply`, `user`, `chat_message`). An out-of-allowlist value returns 400.
- **`target_id`:** must parse as a UUID; a malformed value returns 400.
- **`note`:** trimmed. It must be non-blank, at most 500 characters, and free of invisible-only content. A blank or missing note returns 400; a note over 500 characters returns 400, not a silent truncation. 500 is the redaction-reason convention.
- **No interpolation:** no value is interpolated into SQL.

The note is admin-authored free text. It is stored in `moderation_queue.notes` and as the audit row's `reason`, and every surface that shows it renders it through Pebble autoescape. The form hint asks the admin to state the concern and not to paste private chat text or PII, which mirrors the redaction-reason hint.

### D4. Idempotent upsert that reopens a resolved flag (one transaction)

`ModerationQueueFlagRepository.flag(targetType, targetId, note, actingAdminId, ip, userAgent)` opens one transaction and does the following:

1. **Rate cap.** `ModerationQueueFlagRateLimiter.isAtOrOverCap(conn, admin)` returns `RateLimited`: no write, no audit row.
2. **Target lookup.** Resolve the offending user: `posts.author_id`, `post_replies.author_id`, `users.id` or `chat_messages.sender_id`. This is the same per-type lookup the resolve endpoint uses, extracted into one shared function in `admin/moderationqueue` so the two cannot drift. No row means `TargetNotFound`: no write. A soft-deleted target still exists and may be flagged; the queue shows its state as `deleted`.
3. **Existing row.** `SELECT id, status, resolution FROM moderation_queue WHERE target_type = ? AND target_id = ? AND trigger = 'admin_flag' FOR UPDATE`.
   - If it is `pending`, return `AlreadyPending`: no write, no audit row. The first flag's note stands.
   - If it is `resolved`, run `UPDATE … SET status = 'pending', resolution = NULL, resolved_by = NULL, resolved_at = NULL, notes = ?, created_at = NOW() WHERE id = ? AND status = 'resolved'` and return `Reopened`.
     - *Why:* an explicit second flag after a `keep` is a new concern; dropping it silently would lose the admin's intent.
     - *Precedent:* the `username_flagged` upsert (`premium-username-customization`) reopens the same way.
     - *History:* the prior resolution is not lost. It lives in the earlier `moderation_queue_resolved` audit row and in this flag's `before_state`.
     - *Ordering:* `created_at = NOW()` puts the reopened row at the head of the newest-first listing.
   - If there is no row, `INSERT INTO moderation_queue (target_type, target_id, trigger, notes) VALUES (?, ?, 'admin_flag', ?) ON CONFLICT (target_type, target_id, trigger) DO NOTHING RETURNING id`. One returned row means `Flagged`. No returned row means a concurrent flag won the insert, so the result is `AlreadyPending`.
4. **Audit row (D5)**, written only for `Flagged` and `Reopened`.

Concurrency:
- Two reopens serialize on the `FOR UPDATE`; the loser sees `pending` and gets `AlreadyPending`.
- Two first flags race on the UNIQUE index; `ON CONFLICT DO NOTHING` makes the loser `AlreadyPending`, and neither transaction errors.
- A flag racing a resolve on the same row serializes on the row lock.

### D5. Audit row `moderation_queue_flagged`, keyed to the queue row

`AdminAuditLogger.logModerationQueueFlagged` writes the row with these fields:

| Field | Value |
|---|---|
| `admin_id` | the acting admin |
| `action_type` | `moderation_queue_flagged` |
| `target_type` | `moderation_queue` |
| `target_id` | the queue row id |
| `reason` | the note |
| `before_state` | `NULL` on insert; `{"status":"resolved","resolution":"<prior>"}` on reopen |
| `after_state` | `{"status":"pending","trigger":"admin_flag","target_type":"<type>","target_id":"<id>","user_id":"<offending user>"}` |
| `ip`, `user_agent` | from the request |

- Keying the row to the queue row matches `moderation_queue_resolved`, so the audit-log viewer's target filter shows the flag and its resolution side by side.
- `after_state.user_id` follows the #496 convention: the merged profile history (`admin-user-management`) already selects `after_state ->> 'user_id' = {id}` through the `admin_actions_after_user_idx` index, so the flag appears in the flagged user's history with no reader change. It renders with the neutral `info` chip.
- *Convention amendment:* docs/05 defines the key as "the account it affected", and a flag affects no account. This change widens the wording to "the account it affected or, for a flag, the account the flagged target belongs to", adds the flag to the docs/05 writer list, and MODIFIES the `admin-user-management` history requirement's arm list (task 4.2).
- *Role review (docs/05 requires one before a writer adopts the key):* the flag's `before_state` / `after_state` hold only ids, statuses and the trigger, with no chat text or other role-restricted content. The profile history renders state to every admin role, and that is safe here. No `OWNER_ADMIN_STATE_ACTION_TYPES` entry is needed. The note is the row's `reason`, unmasked like the `admin_chat_redaction` reason; the chat form's hint asks admins not to quote the message.
- *A content flag's outcome does not reach the history, intended:* a post or reply flag shows in the author's history, but its later `keep` / `hide` resolution carries no `user_id` and does not. The entry still tells an operator reading the profile that the account's content was flagged and why. The outcome lives on the queue row and in the audit-log viewer, whose target filter shows the flag and its resolution together. An author resolution (`suspend_author_7d`, `ban_author`, `shadow_ban_author`) does name the user, so enforcement that follows a flag still reaches the history.
- The user's data export (`account-data-export`, `DATA_EXPORT_MODERATION_ACTIONS_PREDICATE`) allowlists action types, so `moderation_queue_flagged` stays out by default. A test pins that.
- The flag is admin bookkeeping and has not yet been acted on; the export must not reveal that a review is pending.
- The ledger is append-only (V43 triggers + the `admin_app` REVOKE). This change only INSERTs.

### D6. A separate 30/hour soft cap

`ModerationQueueFlagRateLimiter` is another instantiation of the audit-ledger COUNT pattern. It counts the acting admin's `moderation_queue_flagged` rows with `created_at > NOW() - INTERVAL '1 hour'`, checked on the write's connection, and accepts a ±1 tolerance under concurrency like every sibling.

- *Why a cap at all:* every admin write surface has one. A compromised moderator account could otherwise flood the queue with one row per target id it can see.
- *Why 30:* flags are cheap and non-punitive, so the cap sits above the 10/hour of the corrective writes and matches the CSAM filing/decrypt caps.
- *Budget:* a no-op does not write an audit row, so it does not consume the budget. The cap neither consumes nor is blocked by the 20/hour destructive budget.

### D7. Response: land on the queue

- **Success** (`Flagged` / `Reopened`): `303 Location: /admin/moderation-queue?status=pending&trigger=admin_flag`, always, even if a request carries `HX-Request` (the forms never send it). The admin sees the row they just created, with its note, and can resolve it in place or leave it for another reviewer.
- **In-band outcomes** (`AlreadyPending`, `TargetNotFound`, `RateLimited`): re-render the full Moderation Queue page with those filters and an outcome message (200), also under `HX-Request`: the forms sit on four pages, so a table fragment would land nowhere. A no-op is not an error, matching the resolve endpoint's in-band messages.
- **Plain forms:** the forms use no `hx-post`. The flag has no destructive consequence that needs `hx-confirm`, and three of the four forms live on pages whose fragments do not include the queue table, so a fragment swap would need per-surface response views for no gain. This matches the user-profile Actions card, whose forms are plain POSTs that navigate away.
- **400 / 403 bodies:** these stay short plain text, as on the redaction and resolve routes.

### D8. Templates

- **`moderation-queue.peb`:** a "Flag for review" `cardlet` under the filter bar with a `target_type` select (four values for owner/admin; the `chat_message` option is omitted for other roles, as `user-profile.peb` omits the ban tile, so a moderator never lands on the bare-text 403), a `target_id` text input, a `note` text input (required, `maxlength=500`), the `_csrf` hidden field, and a hint naming the chat tier.
- **`user-profile.peb`:** a seventh `action-tile` in the Actions card. It carries hidden `target_type=user` and `target_id=<profile.id>` and a required note. It is rendered for every role, like the other tiles; the gate enforces the tier.
- **`post-edits.peb`:** a compact form under the info banner (hidden `target_type=post`, `target_id=<postId>`, a note), shown only when the post exists (`found`). The `READ-ONLY` chip stays: the edit-history route is still GET-only and writes nothing; the form posts to the moderation-queue route. The banner wording changes from "content actions stay in the Report Queue" to "content actions stay in the Report Queue and the Moderation Queue; Flag for review puts this post in the queue".
- **`chat-redaction.peb`:** a "Flag for review" cardlet after the included panel, outside the swappable `#redaction-panel` (hidden `target_type=chat_message`, `target_id=<messageId>`, a note hint not to quote the message). It renders whether or not the message is redacted: a redacted message can still deserve review of its sender. Because it is outside the panel, an HTMX redaction swap leaves it, and its full-page `_csrf` value, in place. No route change is needed.

### D9. Mockup board

The board has no flag control. This change adds it as shipped ("Sudah ada" after archive) to:
- frame 4c (the flag card),
- frame 6 (the seventh tile),
- frame 8 (the form under the banner; the frame-8 caption "tanpa kontrol aksi apa pun" is corrected),
- frame 9 (the flag cardlet).

This follows the `admin-moderation-queue-viewer` precedent of updating the board in the same PR. Look and layout reuse the existing frame idioms (`cardlet`, `action-tile`, `field`, `btn tonal sm`).

### D10. The Report Queue's representative row skips `admin_flag` rows

`GET /admin/reports` attaches one representative `moderation_queue` row per report (`ORDER BY priority ASC, created_at DESC LIMIT 1`), and the report row's resolve form targets that row. Every row has priority 5, so a flag, written after report time (or reopened with `created_at = NOW()`), would win the tie-break. The report row would then resolve the flag while the report-driven `auto_hide_3_reports` row stayed pending. Once the flag was resolved, the form would point at a resolved row and answer "already resolved". No other writer acts after report time, so this could not happen before.

The lateral join therefore adds `AND mqj.trigger <> 'admin_flag'` (a MODIFIED `admin-report-queue` requirement). The flag is triaged on the Moderation Queue, which lists it. The report queue's `trigger` filter is a separate `EXISTS` and is unchanged on purpose: it answers "reports whose target has a queue row with this trigger", so `trigger=admin_flag` still finds reported targets an admin also flagged, even though their card shows the report-driven row.

## Risks / Trade-offs

- **Reopen overwrites the row's previous `notes` and resolution.** Mitigation: both remain in the audit ledger: the previous flag's `reason`, and the `moderation_queue_resolved` row's state plus this flag's `before_state`.
- **A pending flag's note cannot be amended by re-flagging.** It stays a no-op. Accepted: the second admin can resolve or wait, and amending a note is a separate concern.
- **A flag on a target that is later hard-deleted** leaves a row with state `gone`, the same as every other trigger. Auto-resolving queue rows on target deletion is tracked in #548.
- **Rendering flag controls to `read_only`** shows a form they cannot use. Accepted for consistency with the existing Actions card and the queue's resolve form; the gate returns 403 with no write.

## Migration Plan

No schema change. Deploy is a code-only rollout; rollback is a revert. Any `admin_flag` rows written stay valid for the existing viewer and resolver.

## Open Questions

None. The orchestrator accepted the four recommended defaults as hub decisions on 2026-12-14; the operator can still overturn them at merge:
1. **Role tier (D2):** write roles for every flag, plus owner/admin for `chat_message`.
2. **Surfaces (D1/D8):** one endpoint, entry points on the Moderation Queue card and on the user profile, post edit-history and chat redaction pages. The edit-history page keeps no in-place mutation; its single control POSTs to the flag endpoint.
3. **Re-flag (D4):** a pending flag is a no-op; a resolved flag reopens in place.
4. **Cap (D6):** a separate 30 flags per admin per hour.
