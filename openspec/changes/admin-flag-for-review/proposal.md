## Why

`moderation_queue.trigger` has reserved `admin_flag` since V9 (`docs/05` § Moderation Queue Schema), and the Moderation Queue viewer (`admin-moderation-queue`) already lists, filters and resolves `admin_flag` rows. Nothing writes them. When an admin notices something on a user profile, a post's edit history, a chat message or a support ticket and wants it in the queue for a second look, there is no way to put it there. The only alternative is to punish the account right away or leave no trace. The 2026-09-25 admin review flagged this gap (`dev/audits/2026-09-25-mobile-admin-review/findings/A1-admin-moderation.md`: "enum reserved … no writer, no control"), and it is item STG-28 of the staging feature-complete list.

## What Changes

- **New write route `POST /admin/moderation-queue/flag`.** Its form fields are `target_type` (`post` | `reply` | `user` | `chat_message`), `target_id` (UUID) and a required `note` of up to 500 characters. It enqueues `(target_type, target_id, 'admin_flag')` with the note in `notes`. The gates run in the order the other panel writes use: CSRF first, then the write role (`owner` / `admin` / `moderator`), then input validation. A `chat_message` target additionally requires `owner` / `admin`, the tier of the only surface that shows chat content.
- **Idempotent upsert keyed by the V9 `UNIQUE (target_type, target_id, trigger)`.**
  - If the target already has a pending `admin_flag` row, the request is a no-op and shows an in-band message.
  - If the row was resolved, it reopens: back to `pending`, with the resolution cleared, the new note, and `created_at = NOW()`. This follows the `username_flagged` reopen precedent (`premium-username-customization`).
  - A target that does not exist is rejected and nothing is written.
- **One immutable audit row**, `moderation_queue_flagged`, is written in the same transaction. It is keyed to the queue row. Its `after_state` names the target and the offending user (`user_id`: the author, the user itself, or the sender), so the flag appears in that user's admin profile history. The flag sends no notification, mutates no target and stays out of the user's data export, the same as a report.
- **A separate soft cap of 30 flags per admin per trailing hour.** It is counted from the audit ledger like the other per-surface limiters and does not count against the 20/hour destructive budget.
- **Four entry points, all posting to the one route:**
  - a "Flag for review" card on the Moderation Queue page with target type, id and note. This covers all four target types; `reply` has no other admin page, and support-ticket ids land here too.
  - a "Flag for review" tile on the user profile Actions card (`user`).
  - a "Flag for review" form on the post edit-history page (`post`).
  - a "Flag for review" form on the chat-message redaction page (`chat_message`).
- **Response.** On success the route redirects 303 to `/admin/moderation-queue?status=pending&trigger=admin_flag`, where the new row is listed and can be resolved through the existing `POST /admin/moderation-queue/{id}/resolve`. A no-op or rejection re-renders the Moderation Queue page with its message. The forms are plain POST forms: a flag is not destructive, so there is no `hx-confirm` step and no fragment swap.
- **Mockup board:** the four controls are added to frames 4c, 6, 8 and 9 (tagged as shipped in this PR).
- **No Flyway migration and no new grant.** `admin_flag` already passes the V9/V36 CHECK, `admin_actions_log.action_type` has no CHECK, and `admin_app` already has SELECT/INSERT/UPDATE on `moderation_queue` (`dev/scripts/admin-app-grants.sql`).

## Capabilities

### New Capabilities
<!-- none -->

### Modified Capabilities
- `moderation-queue`: ADDED "admin_flag rows are written only by the admin flag action, as an idempotent upsert that reopens a resolved flag". MODIFIED "moderation_queue is read only by authenticated admin-panel surfaces": the reader list names the flag route's row lock.
- `admin-moderation-queue`: ADDED requirements for the flag route (gates and validation), its audit row and side-effect boundary, its rate cap, its response, and the flag card on the listing page.
- `admin-user-management`: ADDED "The profile page renders a flag-for-review control". MODIFIED "The action-history view merges admin_actions_log and username_history, newest-first": the `after_state` arm's list gains `moderation_queue_flagged`.
- `admin-post-edit-history`: ADDED "The edit-history page renders a flag-for-review form that posts elsewhere"; the edit-history path itself stays read-only.
- `admin-chat-message-redaction`: ADDED "The redaction page renders a flag-for-review form", outside the swapped redaction panel.
- `admin-report-queue`: MODIFIED "moderation_queue context attached as a single representative row": the representative row is never an `admin_flag` row, so a flag cannot take the report row's resolve form away from the report-driven row (design D10).

## Impact

- **Code:**
  - New `admin/moderationqueue/ModerationQueueFlagRepository.kt` (target lookup, upsert/reopen and audit in one transaction) and `QueueTargetUser.kt` (the per-type offending-user lookup, now shared with `ReportResolutionRepository`).
  - New `admin/ratelimit/ModerationQueueFlagRateLimiter.kt`.
  - `AdminAuditLogger.logModerationQueueFlagged`.
  - `ReportQueueRepository.kt` (the representative-row join skips `admin_flag` rows).
  - `AdminModerationQueueRoute.kt` (the flag route, next to the viewer whose renderer it reuses).
  - `AdminModule.kt` (wiring).
- **Templates:** `moderation-queue.peb` (flag card), `user-profile.peb` (flag tile), `post-edits.peb` (flag form, banner wording), `chat-redaction.peb` (flag form, outside the swapped panel).
- **Schema / migrations / grants:** none. **CSS:** reuses the existing `cardlet` / `action-tile` / `field` / `btn` classes; no vendored-asset re-pin expected.
- **Docs:**
  - `docs/07-Operations.md` § Core Features (Moderation Queue entry, plus User Management, Post Edit History and Chat Message Redaction mentions).
  - `docs/05-Implementation.md` § Moderation Queue Schema (writer note) and § Admin Actions Log (the `after_state.user_id` convention wording and writer list).
  - `dev/mockups/nearyou-admin-mockup.html` frames 4c, 6, 8 and 9, and `dev/mockups/README.md`.
- **Invariants touched:** admin CSRF + role gates (unchanged mechanism); the `admin_actions_log` append-only ledger (INSERT only); admin-module raw table reads (exempt package); Pebble autoescape on the note wherever it is rendered; no user-facing reader of `moderation_queue`.
- **Out of scope:** flag priority tiers (the row keeps the default priority 5), bulk flagging, and a flag control on the Report Queue card (a report is already triage input; a reported target below the auto-hide threshold, which has no queue row, can be flagged from the Moderation Queue card by id or from its post, profile or chat page).
