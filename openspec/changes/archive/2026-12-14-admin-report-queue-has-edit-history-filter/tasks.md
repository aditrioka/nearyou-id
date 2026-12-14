## 0. Preflight

- [x] 0.1 Re-validate #191 against `origin/main` b17c5807: `ReportQueueRepository.query` has no `post_edits` predicate, `parseReportFilters` drops `has_edit_history`, and specs + tests still assert the parameter is ignored. No open PR or sibling worktree touches the report queue.
- [x] 0.2 No migration and no grant: `post_edits_post_id_idx (post_id, edited_at DESC)` (V22) leads with `post_id`, and `admin_app` already has SELECT on `post_edits` (`dev/scripts/admin-app-grants.sql`).
- [x] 0.3 Mockup: board frame 4 draws a "Has edit history · only edited" field after "To" (Usulan #191). The measurement annex gives the control box at 34 px tall, 0 12 px padding, 8 px radius, 6 px gap, 12.5 px text.
- [x] 0.4 Human-required tasks: none before apply. The staging check needs the orchestrator's staging slot, a branch deploy (backend changed, no migration) and a read-only smoke-admin check. No staging write beyond the smoke login's own rows.

## 1. Filter

- [x] 1.1 `ReportQueueRepository`: `ReportQueueQuery.hasEditHistory` + `EDIT_HISTORY_PREDICATE` companion constant, appended to the AND-ed conditions when set.
- [x] 1.2 `ReportQueueRoute.kt`: `ReportFilters.hasEditHistory`, parsed as `true` only for a trimmed, case-insensitive `true`, and echoed as `has_edit_history=true`.
- [x] 1.3 `reports.peb`: "Has edit history" checkbox field after "To"; `admin.css` `.ctl.check` box + narrow-viewport checkbox exclusion.

- [x] 1.4 Found while applying: the resolution route's re-render (HTMX success and in-band outcome) dropped the "Load older" control. `ReportFilters.url(cursor)` now builds that URL for the listing and both resolution re-renders, and the no-JS 303 target too (one builder instead of two).

## 2. Tests

- [x] 2.1 `ReportQueueTestSupport.seedPostEdit`.
- [x] 2.2 `ReportQueueRouteTest` (replacing 5.14, "parameter ignored"): filter on keeps only edited posts; non-post targets excluded; absent / `false` / garbage leaves the list unfiltered; AND with `status`; the "older" link carries the filter and page 2 stays filtered with no overlap; the checkbox is checked only while the filter is on.
- [x] 2.3 `AdminReportResolutionRouteTest` (replacing 4.13, "parameter ignored"): the no-JS resolve 303 carries `has_edit_history=true`; an HTMX resolve re-renders only edited-post reports, with both in-row forms carrying the filter; both re-renders (HTMX success, in-band outcome) keep "Load older" with the active filters (1.4).
- [x] 2.4 EXPLAIN spec: `EDIT_HISTORY_PREDICATE` planned alone uses a `post_id`-leading `post_edits` index, with no seq scan.

## 3. Docs + board

- [x] 3.1 `docs/07-Operations.md` § Report Queue → SHIPPED, filter listed.
- [x] 3.2 Board frame 4: the control is shipped (no Usulan tag); frame 4 and frame 8 captions updated.

## 4. Verification

- [x] 4.1 Local gate `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` (Gradle turn from the orchestrator, `--no-daemon`): green on fresh slot-B containers, 3,097 backend tests, 0 failures.
- [x] 4.2 Local admin E2E on slot B (Ktor 8182, PG 54332, Redis 63792): seed reports on an edited and an unedited post. SEBELUM on `main`: no checkbox, and `?has_edit_history=true` is ignored. SESUDAH on the branch: the checkbox filters the list. Panels with Indonesian bullets in the shared evidence folder, never committed.
- [x] 4.3 One general review lens: 0 blocking, 6 suggestions, all applied. One lens because there is no migration and no security-invariant change. The filter is read-only, and the resolution route's only change is a view-model key (`olderUrl`) and the 303 URL builder; its auth, CSRF, role gate and enforcement code is untouched.
- [x] 4.4 Staging branch deploy + read-only smoke-admin check in the orchestrator's staging slot: `dev/scripts/smoke-admin-report-queue-edit-filter.sh`. It reads the Keychain smoke admin itself, keeping the secrets out of argv and env, and writes nothing beyond the login's own rows. Run 49190144479 deployed a8691917, `/health/ready` returned 200, and all 7 checks passed. Staging holds 0 reports, so the filter ran against an empty queue; `admin_app` SELECT on `post_edits` was confirmed read-only. No staging write.

## 5. Archive

- [x] 5.1 Sync the deltas into `openspec/specs/` and move the change under `archive/`. Update two Purpose lines by hand: `admin-report-queue` (nothing deferred), and `post-editing` (both follow-up surfaces delivered, by `mobile-post-editing` and by this change).
