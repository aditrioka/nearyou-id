## 0. Preflight

- [ ] 0.1 Re-check against `origin/main`:
  - nothing writes `trigger = 'admin_flag'` (`grep -rn "admin_flag" backend/ktor/src/main`);
  - `admin_app` has INSERT/UPDATE on `moderation_queue` and INSERT on `admin_actions_log` (`dev/scripts/admin-app-grants.sql`);
  - `admin_actions_log.action_type` has no CHECK (V16).
- [ ] 0.2 Confirm the orchestrator's answer on the four defaults (role tier D2, reopen D4, 30/hour cap D6, four entry points D1/D8). Amend the proposal before code if any is overridden.
- [ ] 0.3 Human-required tasks: none before apply. The staging read-only smoke needs the orchestrator's staging slot. A staging flag write on a synthetic target needs operator approval via the orchestrator.

## 1. Backend

- [ ] 1.1 Extract the per-target offending-user lookup into one shared function in `admin/moderationqueue/`. It maps post → `author_id`, reply → `author_id`, user → `id` and chat_message → `sender_id`, and returns null when there is no row. Switch `ReportResolutionRepository` to it with no behaviour change.
- [ ] 1.2 Add `admin/ratelimit/ModerationQueueFlagRateLimiter.kt`, an audit-ledger COUNT on `moderation_queue_flagged` with a cap of 30 per trailing hour (sibling of `PrivacyFlipResolveRateLimiter`).
- [ ] 1.3 Add `AdminAuditLogger.logModerationQueueFlagged(conn, adminId, queueId, note, beforeState, afterState, ip, userAgent)`.
- [ ] 1.4 Add `admin/moderationqueue/ModerationQueueFlagRepository.kt` with `flag(...)`, which returns `Flagged`, `Reopened`, `AlreadyPending`, `TargetNotFound` or `RateLimited`. It runs one transaction: cap check, target lookup, `SELECT … FOR UPDATE` on the existing `admin_flag` row, then reopen, insert (`ON CONFLICT DO NOTHING RETURNING id`) or no-op, then the audit row. Add `FlagTargetType` as the allowlist enum.
- [ ] 1.5 Add `admin/routes/AdminModerationQueueFlagRoute.kt` for `POST /moderation-queue/flag`. Gate order: CSRF, then write role, then a single body read, then `target_type`/`target_id`/`note` validation (400s; `visibleText` for an invisible-only note; 500-character cap), then the chat owner/admin tier, then the repository. On success, 303 to the filtered queue. In-band outcomes re-render the queue page with a message, reusing the `AdminModerationQueueRoute` renderer.
- [ ] 1.6 Wire the repository, limiter and route in `AdminModule.kt`.
- [ ] 1.7 Chat redaction fragment model: pass the session CSRF token on the HTMX fragment render too (D8).

## 2. Templates

- [ ] 2.1 `moderation-queue.peb`: add a "Flag for review" cardlet under the filter bar (a select over the four target types, a `target_id` input, a required `note` with `maxlength=500`, `_csrf`, and the chat-tier hint). Keep it out of `moderation-queue-table.peb`.
- [ ] 2.2 `user-profile.peb`: add a "Flag for review" `action-tile` (hidden `target_type=user` and `target_id`, required note, `_csrf`).
- [ ] 2.3 `post-edits.peb`: add a flag form under the banner when `found` (hidden `target_type=post` and `target_id`), and update the banner wording.
- [ ] 2.4 `chat-redaction-panel.peb`: add a "Flag for review" cardlet (hidden `target_type=chat_message` and `target_id`, a note hint not to quote the message), rendered whether or not the message is redacted.
- [ ] 2.5 Check `AdminTemplateStyleTest` rules: no inline styles or scripts, and no literal `/admin/static/` URLs.

## 3. Tests

- [ ] 3.1 Repository (`ModerationQueueFlagRepositoryTest`, `database` tag):
  - a first flag inserts a pending row with `priority` 5 and NULL resolution fields;
  - a repeat flag on a pending row is a no-op (notes and `created_at` unchanged, no audit row);
  - a flag on a resolved row reopens the same id (`before_state` names the prior resolution, `created_at` advances);
  - concurrent first flags leave one row, with exactly one `Flagged` and neither erroring;
  - a flag coexists with a `uu_ite_keyword_match` row on the same target;
  - a target not found writes nothing, for each type;
  - `after_state.user_id` is the post author, the reply author, the user itself and the chat sender;
  - at 30 flags in the window the result is `RateLimited` (no row, no audit); out-of-window rows don't count; a destructive-cap admin can still flag;
  - the flag leaves the target, the author's `users` row and `notifications` unchanged.
- [ ] 3.2 Route (`AdminModerationQueueFlagRouteTest`):
  - a moderator flagging a post gets 303 to `/admin/moderation-queue?status=pending&trigger=admin_flag`;
  - an owner can flag each of the four types;
  - an unauthenticated request redirects 302 to login;
  - a missing CSRF token gets 403 plus `admin_csrf_violation` and no queue row;
  - `read_only` gets 403 with no write;
  - a moderator flagging `chat_message` gets 403 with no write, and an admin's chat flag gets 303;
  - each 400 writes nothing: bad `target_type`, malformed `target_id`, blank note, a zero-width-only note, a 501-character note;
  - not found, already pending and quota each render the queue page with their message and no audit row;
  - following the redirect lists the row with an escaped `<script>` note;
  - the flagged row resolves via `/{id}/resolve` with `keep`;
  - the bare `POST /admin/moderation-queue` stays 404/405.
- [ ] 3.3 Entry-point renders:
  - the moderation-queue full page has the flag form; the HTMX fragment does not;
  - the user profile has the flag tile, and an unknown user shows none;
  - post edits show the form for an existing post and none for a missing post;
  - the chat redaction page has the form with a non-empty `_csrf`, and the post-redaction HTMX fragment keeps the form with a non-empty `_csrf`.
- [ ] 3.4 History and export:
  - a flag appears as `moderation_queue_flagged` in `GET /admin/users/<author>` history;
  - `DataExportGatherRepository` moderation actions exclude the flag (pin it next to the existing moderation fidelity test).

## 4. Docs + board

- [ ] 4.1 `docs/07-Operations.md` § Core Features:
  - the Moderation Queue entry describes the flag action (route, gates, reopen, cap, audit);
  - the User Management, Post Edit History and Chat Message Redaction entries name their flag control.
- [ ] 4.2 `docs/05-Implementation.md` § Moderation Queue Schema: add a one-line writer note for `admin_flag`. This is an inline note and changes no § number.
- [ ] 4.3 `dev/mockups/nearyou-admin-mockup.html` and `dev/mockups/README.md`:
  - the flag card on frame 4c, the flag tile on frame 6, and the flag form on frames 8 and 9;
  - correct the frame-8 caption's "tanpa kontrol aksi apa pun";
  - render and measure frames 4c/6/8/9 (`dev/scripts/mockup-measure.sh`) before building the templates.

## 5. Verification

- [ ] 5.1 Local gate after the orchestrator's go, with `--no-daemon`: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test -Dkotest.tags='!network'`.
- [ ] 5.2 Local admin E2E on slot D (Ktor 8184, PG 54334, Redis 63794, `stg28-*` containers; removed afterwards):
  - SEBELUM: `main` has no flag control and `POST /admin/moderation-queue/flag` is unrouted.
  - SESUDAH: the branch flags a synthetic post, reply, user and chat message; the rows appear in the queue; one is resolved.
  - Make SEBELUM/SESUDAH panels with Indonesian bullets in the shared evidence folder. Never commit them.
- [ ] 5.3 Four-lens review (general / security-and-invariant / OpenSpec-and-code-correctness / test-coverage), one sub-agent at a time.
- [ ] 5.4 Staging branch deploy and read-only smoke in the orchestrator's staging slot: an unauthenticated `POST /admin/moderation-queue/flag` gets 302; the smoke owner's `GET /admin/moderation-queue` shows the flag card. A synthetic flag write only with operator approval.

## 6. Archive

- [ ] 6.1 `openspec archive admin-flag-for-review`. Validate the touched specs with `--strict` and check that no spec has a `TBD - created by archiving` Purpose.
