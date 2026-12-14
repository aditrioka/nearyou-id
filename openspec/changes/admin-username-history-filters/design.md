## Context

`GET /admin/username-oversight` (`admin-premium-username-oversight`, admin mockup frame 22) renders three sections in one HTMX-swappable fragment (`#username-oversight`): the flagged-candidate queue, the read-only `username_history` viewer, and the 30-day-hold list. The history viewer is keyset-paginated over `(changed_at DESC, id DESC)` with a page size of 50 and an opaque `history_cursor`. Its only filter is `q`, a case-insensitive old/new handle substring. `docs/07-Operations.md` § Premium Username Change Oversight specifies "filter by user, date range; search by old/new username". The user filter and date range were never built.

Relevant schema (V3, `docs/05` § `username_history`):

- `username_history(id, user_id → users ON DELETE CASCADE, old_username, new_username, changed_at, released_at)`
- `username_history_user_idx ON (user_id, changed_at DESC)`
- `username_history_old_lower_idx ON (LOWER(old_username))`
- `username_history_released_idx ON (released_at)`
- `users_username_lower_idx ON users (LOWER(username))` (V2)

## Goals / Non-Goals

**Goals:**
- Add `user` and `from` / `to` filters to the history viewer, composed with `q` by AND, parsed leniently.
- Keep keyset pagination intact. Every "Load older" link and the pushed URL carry the active filters.
- Reuse the existing admin filter conventions verbatim (param names, UTC date semantics, single-user lookup, filter bar, disclosure toggle, chips). Add no new pattern.

**Non-Goals:**
- Filtering the flagged-candidate queue or the holds list. `docs/07` scopes the filters to the history viewer only.
- Carrying filters across a write re-render. A resolve or release re-renders with no query string, which is the existing documented behaviour shared with `adminReservedUsernames`.
- Matching a user by a **past** handle. `q` already does handle-substring search over `old_username` / `new_username`.
- Any migration.

## Decisions

**D1. Parameter names and date semantics follow `admin-actions-log-viewer`.** The params are `from` / `to` (`YYYY-MM-DD`, parsed with `LocalDate.parse`, UTC). `from` maps to `changed_at >= from 00:00Z` and `to` maps to `changed_at < (to + 1 day) 00:00Z`. Four admin routes already do this: actions-log, rejected-identifiers, csam-log and the report queue. The alternative was `date_from` / `date_to`, used only by referral-grants. That is the minority spelling, and the majority convention wins.

**D2. `user` is the single-user lookup used by the deletion / data-export / privacy-flip queues.** A UUID-shaped value binds `h.user_id = ?`. Any other value binds `h.user_id IN (SELECT id FROM users WHERE LOWER(username) = LOWER(?))`, an exact case-insensitive match on the account's **current** handle. The raw value is length-capped at 100, above the 60-char column, never truncated into the matchable range. So an over-long value matches nothing rather than a prefix. A blank value is ignored, never bound as `= ''`.

- The param is named `user`, not `q`, because `q` is already the handle-substring search on this page.
- The `IN (subquery)` form is chosen over a predicate on the existing `LEFT JOIN users u` (`LOWER(u.username) = LOWER(?)`). The subquery resolves through `users_username_lower_idx`, then lets `username_history_user_idx (user_id, changed_at DESC)` serve both the filter and the keyset `ORDER BY`. A predicate on the outer-joined alias would also work, but it leaves the planner free to drive from `username_history`. `IN` rather than `=` also tolerates the theoretical case-variant duplicate: `users.username` is `UNIQUE`, which is case-sensitive.

**D3. No index for the date-only range.** `from` / `to` without `user` is a `changed_at` range predicate on the same scan plus top-N sort the unfiltered list already runs. No `changed_at` index exists, and none was added for the unfiltered list either. The cardinality is low: at most one successful change per premium user per 30 days (`premium-username-customization`). `ponytail:` the ceiling is a full scan per page once `username_history` reaches the hundreds of thousands of rows. The upgrade path is a `(changed_at DESC, id DESC)` index, the V17 actions-log precedent, which also serves the unfiltered list. Adding it now would cost a Flyway version for no measured need.

**D4. Lenient parsing; inverted range is empty, not an error.** An unparseable `from` / `to` is ignored, and the remaining filters still apply. This matches every admin viewer's "malformed input" requirement. `from` later than `to` is not rejected. The SQL bounds simply select no row, so the page renders the history empty state with HTTP 200. Returning 400 would break the no-JS form, because a typo in a native date field would yield an error page. It would also diverge from the actions-log / rejected-identifiers behaviour.

**D5. One filter object, passed to the repository.** `listHistory(q, cursor)` becomes `listHistory(HistoryQuery)`. `HistoryQuery` is a data class carrying `q`, `userId`, `username`, `fromInclusive`, `toExclusive` and `cursor`, the same shape as `ActionLogQuery` / `RejectedIdentifiersQuery` / `PrivacyFlipsQuery`. The route does all parsing and passes `Instant`s down, mirroring those routes, so the repository never sees raw strings. The SQL stays `buildString` + positional `PreparedStatement` binds, never interpolation.

**D6. Filters live in the fragment's existing history filter bar.** The page's single filter form already sits inside `#username-oversight`, in the history card, and the whole fragment is swapped. The new **User**, **From** and **To** fields join the **Search** field in that same `form.filters`. It is still `hx-get` + `hx-push-url="true"` + `method="GET"`, so the no-JS path is the same form. The bar gains the frame-4b disclosure: the `filters-toggle` checkbox, the "Filters" label, and `filters-chips` echoing the canonical post-parse values. This is the markup `rejected-identifiers.peb` / `actions-log.peb` use. Without the toggle the four-field bar would stay expanded on narrow screens. That is still usable, but it diverges from the frame-4b contract every other multi-field bar follows. Field values echo the **canonical** values (`LocalDate.toString()`, the UUID string, or the raw trimmed username), so an ignored malformed date shows as an empty field rather than the garbage the operator typed.

**D7. Both "Load older" links carry the history filters.** The existing code already threads `q` into the flags-older link ("paging one list never resets the other"). That list becomes `q`, `user`, `from`, `to`, built once and reused by both links.

### Standards conformance (`docs/11`)

- **Backend layering (§3.1):** route → repository for the read, the same as the shipped GET. No new layer.
- **Admin UI (§3.6):** Pebble + HTMX fragment swap with the no-JS `method=GET` fallback. Vendored CSS classes only (`filterbar`, `filters-toggle`, `filters-label`, `filters-chips`, `field`, `pill`). No inline style, no inline script, and no new CSS rule. The frame-4b responsive contract is honoured.
- **Pattern Registry:** no new pattern. The query-object + lenient-parse + UTC-day convention is the existing admin read-viewer pattern. No `docs/11` amendment.

### Cross-layer scope (`docs/12`)

Admin-only. The capability is an operator HTML read surface with no JSON wire contract, so there is no mobile or client layer to thread and no deferred layer. Backend (repository + route) and admin (template) ship together in this change.

## Risks / Trade-offs

- [Date-only range scans the table] → Acceptable at current cardinality (D3). The `ponytail:` comment names the index that fixes it.
- [`user` matches the current handle only] → An operator holding an old handle uses `q`. A UUID always works, and the user deep-link on every row shows the current handle.
- [UTC-day boundaries differ from WIB wall-clock] → Same convention as every admin date filter. The column headers already say "(UTC)".
- [Write re-render drops filters] → Existing, documented behaviour; out of scope (Non-Goals).

## Migration Plan

None. No schema change, no feature flag. Rollback is a revert of the code.

## Open Questions

None.
