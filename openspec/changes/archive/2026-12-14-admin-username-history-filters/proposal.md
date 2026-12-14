## Why

`docs/07-Operations.md` § Premium Username Change Oversight specifies the read-only `username_history` viewer as "filter by user, date range; search by old/new username", but the shipped viewer on `GET /admin/username-oversight` (`admin-premium-username-oversight`) only has the old/new substring search. An operator answering an impersonation complaint ("what has this account been called, and when?") or reviewing a burst of renames in a window has to page through the global, newest-first list by hand. This is staging-list item STG-29, part of the feature-complete-on-staging gate.

## What Changes

- The `username_history` viewer accepts three more query parameters, composed with the existing `q` search by logical AND:
  - `user`: one account. A UUID-shaped value matches `username_history.user_id`. Any other value matches the account whose **current** `users.username` equals it, case-insensitively. This is the single-user lookup convention already used by the deletion, data-export and privacy-flip queues.
  - `from` / `to`: a `changed_at` range as `YYYY-MM-DD` UTC days. `from` is inclusive from the start of that day. `to` covers the whole named day through an exclusive `< to + 1 day` bound. This matches the `admin-actions-log-viewer` / `admin-rejected-identifiers-viewer` convention.
- Lenient parsing, as on every other admin viewer. An unparseable date is ignored. A blank value is ignored. An over-long `user` value is length-capped above the 60-char username column, so it matches no account. Nothing returns 4xx or 5xx. An inverted range (`from` after `to`) renders the empty state with HTTP 200.
- The history card's filter form gains a **User** field and **From** / **To** date fields next to the search. It also gains the frame-4b "Filters" disclosure toggle and active-filter chips used by the other multi-field admin filter bars. The fields are repopulated from the canonical, post-parse values.
- Both "Load older" links (history and flagged queue) carry the active `q` / `user` / `from` / `to`, so paging one list never drops the history filters. A plain `GET` of a filtered URL reproduces the view (HTMX `hx-push-url` plus the no-JS form `method=GET`).
- The history empty-state copy becomes "No username history matches the current filters."
- The admin mockup board frame 22 ("Sudah ada") is updated to show the new fields, per `dev/mockups/README.md` § Updating the boards.
- No migration. `username_history_user_idx (user_id, changed_at DESC)` (V3) serves the `user` filter together with the keyset order, and `users_username_lower_idx` (V2) resolves the username. The date range alone scans the table the same way the unfiltered list already does (see design D3).

## Capabilities

### New Capabilities
- None.

### Modified Capabilities
- `admin-premium-username-oversight`: the `username_history` viewer gains `user` and `from`/`to` filters with lenient parsing. Active filters are kept across both "Load older" links and in the shareable URL.

## Impact

- **Code:** `backend/ktor/src/main/kotlin/id/nearyou/app/admin/usernameoversight/UsernameOversightRepository.kt` (`listHistory` takes a filter object) and `backend/ktor/src/main/kotlin/id/nearyou/app/admin/routes/AdminUsernameOversightRoute.kt` (parse, echo, carry filters on the older links). `backend/ktor/src/main/resources/templates/admin/username-oversight-table.peb` gets the filter form, toggle and chips.
- **Tests:** `AdminUsernameOversightRouteTest` gets new DB-backed scenarios for each filter, lenient parsing, composition, carry-over and no-write. The existing empty-state assertion is updated for the new copy.
- **Found-while:** `backend/ktor/src/main/kotlin/id/nearyou/app/admin/AdminDisplayTime.kt` (`parseAdminDay`) and the five sibling date-filter routes (actions-log, report queue, rejected-identifiers, CSAM log, referral grants), with `AdminDateFilterParseTest` and one referral-grants route test.
- **Smoke:** `dev/scripts/smoke-admin-username-history-filters.sh` (read-only staging check).
- **Mockup:** `dev/mockups/nearyou-admin-mockup.html` frame 22.
- **APIs / schema / mobile:** none. This is an admin-only HTML read surface: no JSON wire contract, no migration, no mobile layer.
- **Security:** read-only GET inside the existing `authenticate(ADMIN_AUTH_NAME)` block. No new write path, no audit row. All values are bound as JDBC parameters.
