## 0. Preflight

- [x] 0.1 Re-validate #624 and #438 against `origin/main` 67dbd25e: the report queue still starts `FROM reports r` (`ReportQueueRepository.kt`), the dashboard counts `reports` only, and no open PR or sibling worktree touches the admin queue surfaces.
- [x] 0.2 Confirm no migration and no grant: `admin_app` already has SELECT/UPDATE on `moderation_queue`, `reports`, `users`, `posts`, `post_replies`, `chat_messages` (`dev/scripts/admin-app-grants.sql`); the `keep` resolution value and the `anomaly_detection` / `area_spam` triggers already pass the V9 / V36 CHECKs.
- [x] 0.3 Mockup: the board has no frame for this surface; build from frame 4 (Report Queue card pattern) and frame 2 (dashboard quick links), and add frame 4c in this PR.
- [x] 0.4 Human-required tasks: none before apply. Staging smoke runs in the orchestrator's staging slot; any staging write beyond viewing (seeding a queue row, resolving one) needs operator approval via the orchestrator first.

## 1. Listing

- [x] 1.1 `admin/moderationqueue/ModerationQueueListRepository.kt`: one parameterized query over `moderation_queue` with the fixed `trigger NOT IN ('username_flagged', 'csam_detected')`, the optional `status` / `trigger` / `target_type` filters, the `(created_at, id)` keyset, `LEFT JOIN`s to the four target tables (offending user + target state), and a `reports` count subquery; `pageSize + 1` fetch.
- [x] 1.2 `ModerationQueueFilters` + `parseModerationQueueFilters` (trim, blank-drop, width cap, echo list) and the row → view-map shaping.
- [x] 1.3 `routes/AdminModerationQueueRoute.kt`: `GET /admin/moderation-queue`, HTMX fragment vs full page, "Load older" URL with filters.
- [x] 1.4 Templates `moderation-queue.peb` + `moderation-queue-table.peb` (frame-4 `rcard` markup, filter bar with selects, in-row resolve form with `_csrf`, filters, `surface=moderation-queue`, `hx-confirm`); sidebar item in `layout.peb`.
- [x] 1.5 Wire repository + route in `AdminModule.kt`.

## 2. Resolution

- [x] 2.1 `AdminReportResolutionRoute.kt`: when the body carries `surface=moderation-queue`, every outcome re-renders `moderation-queue-table.peb` (HTMX) / 303-redirects to `/admin/moderation-queue?<filters>` on success / re-renders the full page with the message (no-JS); otherwise unchanged.
- [x] 2.2 `ReportResolutionRepository.kt`: `keep` on `user` / `chat_message` resolves with no enforcement and `after_state = {"resolution":"keep"}`; `hide` there stays `RejectedContentNotApplicable` (message updated to name `hide`).
- [x] 2.3 `reports-table.peb`: `keep` option label covers both meanings.
- [x] 2.4 Owned-elsewhere guard (review finding): `resolveQueueItem` rejects `username_flagged` / `csam_detected` rows with no write; `reports-table.peb` renders no queue form for such a representative row, only a pointer; one `OWNED_ELSEWHERE_TRIGGERS` set feeds listing, dashboard count and guard.

## 3. Dashboard

- [x] 3.1 `AdminIndexStatsRepository`: pending in-scope queue count + oldest `created_at` (same trigger exclusion as 1.1).
- [x] 3.2 `AdminIndexRoute` + `index.peb`: fourth quick-link card linking to `/admin/moderation-queue?status=pending`.

## 4. Tests

- [x] 4.1 Repository: excluded triggers never listed (also under `trigger=username_flagged`); all six other triggers listed; report-less row listed; filters compose; injection-shaped value inert; keyset 51 rows → 50 + 1 with no overlap; target state `auto-hidden` / `visible` / `deleted` / `gone`; report count; offending-user resolution per target type.
- [x] 4.2 Route GET: 200 for owner / admin / moderator / read_only; unauthenticated 302; HTMX fragment has no layout shell; full page has the CSRF hidden field; malformed cursor → first page; `notes` script escaped; filter echo; listing writes no audit row and mutates nothing; bare `POST /admin/moderation-queue` → 404/405.
- [x] 4.3 Route resolve from this surface: `keep` on an AutoHide post (no-JS 303 to `/admin/moderation-queue`, filters preserved, post visible, one audit row by the acting admin); `hide` on an `area_spam` post (HTMX → this fragment); `keep` on an `anomaly_detection` user (resolved, user unchanged, no notification, audit `after_state` = `{"resolution":"keep"}`); `keep` on a `uu_ite_keyword_match` chat message; `suspend_author_7d` and `shadow_ban_author` from this surface; moderator `ban_author` → in-band tier message on this fragment, row pending, no audit; owner `ban_author` applies; read_only → write-role 403, no write; missing CSRF → 403 + `admin_csrf_violation`; no `surface` field → 303 to `/admin/reports` (unchanged).
- [x] 4.4 Repository: `keep` on user / chat_message dismiss; each audited with `after_state = {"resolution": "keep"}` and no account, message or notification side effect; `hide` on user and on chat_message still rejected with no write (replaces the old "content resolution on a user target is rejected" test).
- [x] 4.5 Dashboard: the card counts pending in-scope rows only (excludes resolved, `username_flagged`, `csam_detected`) and links to `?status=pending`; zero-state.
- [x] 4.6 Owned-elsewhere guard: repository rejects `keep` on `username_flagged` and `suspend_author_7d` on `csam_detected` with no write; route rejection rendered on this surface; report queue renders no queue form for a `username_flagged` representative row. Route-level "Load older" keeps filters + cursor with no overlap; the no-JS filter form targets the listing.

## 5. Docs + board

- [x] 5.1 `docs/07-Operations.md` § Core Features: Moderation Queue entry; Report Queue entry notes `keep` = dismiss on user/chat.
- [x] 5.2 `dev/mockups/nearyou-admin-mockup.html`: new frame 4c (Moderation Queue, "Sudah ada"), fourth quick-link card + sidebar item on frame 2 (the frame that draws the nav and the quick links; frame 3 caption count updated); `dev/mockups/README.md` inventory.
- [x] 5.3 Frame-count references 24 → 25 (`docs/11` § 3.6, `CLAUDE.md`, `openspec/project.md`, README).

## 6. Verification

- [x] 6.1 Local gate `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` (Gradle turn from the orchestrator, `--no-daemon`).
- [x] 6.2 Local admin E2E on slot B (Ktor 8182, PG 54332, Redis 63792, `stg20-*` containers): seed synthetic report-less rows (AutoHide post, `area_spam` post, `anomaly_detection` user), show them invisible on `main` (SEBELUM) and listed + resolvable on the branch (SESUDAH); SEBELUM/SESUDAH panels with Indonesian bullets in the shared evidence folder, never committed.
- [x] 6.3 Four-lens review (general / security-and-invariant / OpenSpec-and-code-correctness / test-coverage), two sub-agents at a time.
- [x] 6.4 Staging branch deploy + smoke in the orchestrator's staging slot: unauthenticated `GET /admin/moderation-queue` → 302; smoke owner `GET` → 200 (`dev/scripts/smoke-admin-moderation-queue-viewer.sh`: also the HTMX fragment + trigger filter, the dashboard card, logout; read-only apart from the login's own rows).

## 7. Archive

- [x] 7.1 `openspec archive admin-moderation-queue-viewer`; validate the touched specs `--strict`; check no `TBD - created by archiving` Purpose.
