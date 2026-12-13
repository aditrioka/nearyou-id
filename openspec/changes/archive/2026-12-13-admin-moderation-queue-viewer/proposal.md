## Why

No admin screen shows a `moderation_queue` row unless a user also reported the same target. The report queue (`GET /admin/reports`) starts from `reports` and attaches `moderation_queue` only as one representative `LEFT JOIN LATERAL` row, and the dashboard counts `reports` only. So the rows that system writers produce on their own are evidence in the database that no admin ever sees:

| Trigger | Writer | What happens to the target |
|---|---|---|
| `perspective_api_high_score` (Layer 3 AutoHide) | `JdbcLayer3ModerationWriter` | post/reply **hidden** from everyone but its author |
| `perspective_api_high_score` (Layer 3 FlagOnly) | same | stays visible, flagged |
| `uu_ite_keyword_match` (Layer 2) | `JdbcModerationQueueRepository` | post/reply/chat message stays visible, flagged |
| `area_spam` (Layer 4) | `JdbcModerationQueueRepository` | post stays visible, flagged |
| `anomaly_detection` (login-source spread) | `LoginAnomalyRepository` | user flagged |

Several specs promise a human review that has no surface: `post-area-density-cap` ("routed to the `moderation_queue` for human review"), `docs/06` Layer 3 ("hidden from timeline until reviewed"), and `auth-login-anomaly-detection`, which explicitly deferred its admin review surface to this change. The worst case is an AutoHide false positive: the post stays hidden and no admin path finds it to restore it. Even a target-reported row can be invisible, because the report queue shows only one representative queue row per target.

Closes #624 (all report-less rows) and #438 (the anomaly-review surface). The operator's 2026-09-26 triage on #438 vetted the shape: a generic moderation-queue viewer, not a one-off anomaly page.

## What Changes

- **New read surface `GET /admin/moderation-queue`** (new capability `admin-moderation-queue`): lists `moderation_queue` rows newest-first, keyset-paged over `(created_at, id)` with the existing `ActionLogCursor` codec, with parameterized `status` / `trigger` / `target_type` filters, HTMX fragment swap plus a plain-`GET` fallback, any authenticated admin role. Each row shows the trigger, priority, status (and resolution once resolved), the target and its current visibility (`auto-hidden` / `visible` / `deleted` / `redacted` / `gone`), the escaped `notes`, how many `reports` exist for the target, and the same deep-links the report queue uses (offending user, post edit history, chat redaction).
- **Scope of the listing:** every trigger except the two that have their own surface and their own resolution contract: `username_flagged` (Username oversight, `accept_flagged_username` / `reject_flagged_username`) and `csam_detected` (fixed-policy automated takedown, CSAM detection log).
- **In-row actions reuse `POST /admin/moderation-queue/{id}/resolve`** with its gates, allowlist, atomicity, destructive-action cap and `moderation_queue_resolved` audit row; its enforcement changes only as the next two bullets say. A hidden `surface=moderation-queue` field makes the success and outcome responses re-render (HTMX) or 303-redirect (no-JS) to this page with its filters preserved, instead of to `/admin/reports`.
- **`keep` on a `user` / `chat_message` target now dismisses** (resolves the row with no enforcement) instead of being rejected. Without it, an `anomaly_detection` user row or a `uu_ite_keyword_match` chat row could only be closed by punishing the user, so a false positive stayed pending forever. `hide` on those targets stays rejected. `keep` on a post/reply keeps restoring visibility (the AutoHide false-positive path).
- **The shared resolve endpoint rejects `username_flagged` and `csam_detected` rows** with no write, reading the trigger under its row lock. Hiding them from the new listing is not enough: the report queue's representative row can be one of them, and with the `keep` dismiss a username flag could otherwise be closed from there. The report queue renders no queue form for such a row, only a pointer to the owning page.
- **Dashboard:** a fourth quick-link card, "Moderation queue", with the pending count over the listed triggers and the age of the oldest pending row, linking to `/admin/moderation-queue?status=pending`.
- **Sidebar:** a "Moderation queue" nav item next to "Reports".
- **Mockup board:** new frame 4c (Moderation Queue, built from frame 4's card pattern, tagged "Sudah ada") plus the fourth quick-link card and the sidebar item on frame 2. Frame-count references move from 24 to 25.
- **No Flyway migration, no new `admin_app` grant** (`admin_app` already has SELECT/UPDATE on `moderation_queue`, `reports`, `posts`, `post_replies`, `chat_messages`, `users`).

## Capabilities

### New Capabilities
- `admin-moderation-queue`: the moderation-queue viewer: listing, scope, filters, keyset paging, row context, escaping, read-only GET, HTMX/no-JS dual mode, in-row controls that return to this surface.

### Modified Capabilities
- `admin-report-queue`: "Content resolutions perform the visibility change" — `keep` on a `user`/`chat_message` target resolves with no enforcement; `hide` there stays rejected. "Authenticated moderation-queue resolution endpoint performs the named enforcement" — wording for the dismiss (still no `user_id`). ADDED "Queue rows owned by another surface are not resolved here".
- `auth-login-anomaly-detection`: "The admin anomaly-review surface is explicitly deferred" is RENAMED and MODIFIED: anomaly rows are reviewed in `admin-moderation-queue`.
- `moderation-queue`: "moderation_queue is read only by authenticated admin-panel surfaces" names the new reader.
- `admin-operational-dashboard`: ADDED "Moderation-queue quick-link card"; "`GET /admin/` renders the read-only Operational Dashboard" counts the fourth card.
- `admin-panel-scaffold`: "Shared base layout template exists and is extended by admin pages" — the sidebar gains the Moderation queue item (sixteen → seventeen nav items). "Scaffold landing renders greeting and live stat cards" places the Moderation queue card in the first row.

## Impact

- **Code:** new `backend/ktor/.../admin/moderationqueue/ModerationQueueListRepository.kt` (query + row model + the owned-elsewhere trigger set) and `admin/routes/AdminModerationQueueRoute.kt` (route, filters, view shaping); `AdminReportResolutionRoute.kt` (surface-aware response, owned-elsewhere message); `ReportResolutionRepository.kt` (`keep` on user/chat, owned-elsewhere guard); `ReportQueueView.kt` (`queueResolvable`); `AdminIndexStatsRepository.kt` + `AdminIndexRoute.kt` (card); `AdminModule.kt` (wiring).
- **Templates:** new `moderation-queue.peb` + `moderation-queue-table.peb`; `index.peb` (card); `layout.peb` (nav); `reports-table.peb` (`keep` label, no queue form for an owned-elsewhere row); `reports.peb` + `moderation-queue.peb` filter forms carry an explicit `action` (found while reviewing).
- **Schema / migrations / grants:** none. **CSS / vendored assets:** none (reuses the frame-4 `rcard` classes; no SHA256SUMS re-pin).
- **Docs:** `docs/07-Operations.md` § Core Features; `dev/mockups/` board + README; `docs/11` § 3.6, `CLAUDE.md`, `openspec/project.md` frame counts.
- **Invariants:** admin-module raw reads (exempt from the `visible_*` / block-exclusion lint by package); CSRF + write-role + `ban_author` tier gates unchanged on the reused POST; Pebble autoescape on every value including `notes`; reads write no audit row; `notes` carries no PII by its writers' contracts (anomaly notes are counts; `username_flagged`, the only writer with user text, is excluded).
- **Out of scope:** the anomaly spike-alert banner on the dashboard (a delivery-rate signal, still in the deferred widget cluster); auto-resolving the queue row when its target is deleted, and the retention-sweep interaction (#548); a content preview for reply/chat targets (the report queue has the same gap; post targets get the edit-history deep-link).
