## 0. Preflight

- [x] 0.1 Re-validate against `origin/main` (05bc6f71 or newer): `UsernameOversightRepository.listHistory` takes only `q` + cursor, and the route parses no `user` / `from` / `to`. No open PR or sibling worktree touches `admin/usernameoversight/`, `AdminUsernameOversightRoute.kt`, or `username-oversight*.peb`.
- [x] 0.2 No migration and no grant. `username_history_user_idx (user_id, changed_at DESC)` (V3) and `users_username_lower_idx` (V2) serve the `user` filter. `admin_app` already reads `username_history` + `users` (the shipped viewer).
- [x] 0.3 Mockup: render frame 22 and take the measurement annex (`dev/scripts/mockup-measure.sh dev/mockups/nearyou-admin-mockup.html 22`, never committed). Take the From / To field idiom from a frame that already draws it (the audit-log / rejected-identifiers frames).
- [x] 0.4 Human-required tasks: none before apply. The staging check needs the orchestrator's staging slot, a branch deploy (backend changed, no migration) and a read-only smoke-admin check. No staging write beyond the smoke login's own rows.

## 1. Filter

- [x] 1.1 `UsernameOversightRepository`: add the `HistoryQuery(q, userId, username, fromInclusive, toExclusive, cursor)` data class. `listHistory(query)` appends parameterized AND conditions: `h.user_id = ?`, or `LOWER(u.username) = LOWER(?)` on the joined alias, plus `h.changed_at >= ?` and `h.changed_at < ?`. Keep the keyset order and page size. Add the `ponytail:` note on the date-only scan ceiling (design D3).
- [x] 1.2 `AdminUsernameOversightRoute.kt`: parse `user` (blank → ignored; UUID → id; else username capped at 100). Parse `from` / `to` with the shared `parseAdminDay` (UTC; `to` + 1 day exclusive; unparseable or year outside 1..9999 → ignored). Build the canonical active-filter list once. Use it for both "older" URLs and the `filters` model echo.
- [x] 1.3 `username-oversight-table.peb`: add the history filter bar with the frame-4b `filters-toggle` + "Filters" label + `filters-chips`, and the **User**, **From** and **To** fields (native `type="date"`) beside **Search**. Values come from the canonical echo. The empty state reads "No username history matches the current filters."
- [x] 1.4 Board frame 22 ("Sudah ada"): draw the User / From / To fields in the history card's filter row and update the caption (`dev/mockups/README.md` § Updating the boards).
- [x] 1.5 Found while reviewing: `LocalDate.parse` accepts ISO extended years, which give a 500 on every admin date filter. Add `parseAdminDay` (`AdminDisplayTime.kt`, year 1..9999) and use it in all six date-filter routes: actions-log, report queue, rejected-identifiers, CSAM log, referral grants, username oversight. Report it in the PR body under `## Also fixed`.

## 2. Tests

- [x] 2.1 `AdminUsernameOversightRouteTest`, filtering: username user filter (case-insensitive), UUID user filter, exact-not-substring, no-match empty state, whole-UTC-day range bounds (4 boundary rows), single-sided range (both sides), composition with `q`, flagged queue + holds unaffected, keyset pagination under a user filter (page-size cap, no overlap), and a filtered GET that writes no audit row and mutates nothing (the MODIFIED never-mutates requirement).
- [x] 2.2 `AdminUsernameOversightRouteTest`, lenient parsing: unparseable bounds ignored while `user` applies, out-of-range year (`%2B300000-01-01`) ignored with 200, inverted range → empty state 200, blank `user` ignored, over-long + SQL-metacharacter `user` → empty state 200 with no table change.
- [x] 2.3 `AdminUsernameOversightRouteTest`, carry-over: form repopulated with canonical values (malformed date → empty field), history older link carries `user`/`from`/`to`, flagged older link carries `q`/`user`/`from`, chips + toggle render, HTMX filtered request returns the fragment with the filter applied.
- [x] 2.4 Update the existing empty-state assertion for the new copy.
- [x] 2.5 `AdminDateFilterParseTest` (fast, no DB): plain day, blank/malformed/impossible dates, extended and out-of-range years, and the 0001 / 9999 edges surviving `plusDays(1)`.

## 3. Docs

- [x] 3.1 `docs/07-Operations.md` § Premium Username Change Oversight: the viewer bullet already reads "filter by user, date range"; mark the filters shipped and name the params.

## 4. Verification

- [x] 4.1 Local gate `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test -Dkotest.tags='!network' --no-daemon`, run only on the orchestrator's "go", on fresh slot-C containers (PG 54333, Redis 63793).
- [ ] 4.2 Local admin E2E on slot C (Ktor 8183): bootstrap admin + TOTP per `verify-loop`; seed history rows for two users over several days. SEBELUM on `main`: no user/date fields, and `?user=` / `?from=` are ignored. SESUDAH on the branch: each filter narrows the list, and "Load older" keeps them. Add a narrow-screen panel (disclosure + chips). Indonesian panels with change bullets in the shared evidence folder, never committed.
- [ ] 4.3 One general review lens. There is no migration and no security-invariant or auth path change: this is a read-only GET filter inside the existing session gate. `respondOversight` is also the flag-resolve / hold-release re-render, but a POST carries no query string, so its filters are always empty. Its CSRF, role gate, rate limit and enforcement code is untouched. Record `Review findings applied` in the PR body.
- [ ] 4.4 Staging branch deploy + read-only smoke-admin check in the orchestrator's staging slot: create `dev/scripts/smoke-admin-username-history-filters.sh`. It reads the Keychain smoke admin itself, keeping secrets out of argv, env and disk, and writes nothing beyond the login's own rows.

## 5. Archive

- [ ] 5.1 Sync the delta into `openspec/specs/admin-premium-username-oversight/spec.md` and move the change under `archive/`. Grep for a "TBD - created by archiving" Purpose.
