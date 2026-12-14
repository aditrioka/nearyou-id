## Context

`GET /admin/reports` builds one parameterized query from a list of AND-ed predicates (`ReportQueueRepository.query`) and a keyset cursor over `(created_at, id)`. `parseReportFilters` (`ReportQueueRoute.kt`) is shared by the listing and by the resolution route's re-render. Its canonical `echo` list drives the filter-form repopulation, the active-filter chips, the "Load older" URL, the in-row forms' hidden inputs and the no-JS 303 redirect. `post_edits` (V22) holds one row per edit, with `post_id` leading two indexes.

## Goals / Non-Goals

**Goals:** let a moderator narrow the queue to reports on posts that were edited, composing with every shipped filter and with pagination, and with no schema change.

**Non-Goals:** reordering the queue by edit recency, an "edited" badge on the card (the card already links to the edit-history viewer), or edit-history signals for replies (replies are not editable).

## Decisions

**D1. One flag with a strict "on" value.** `has_edit_history=true` (trimmed, case-insensitive) turns the filter on. Every other value, including `false`, `1` and garbage, means off. That matches the lenient contract: never a 4xx, and an unexpected value never silently narrows the queue. The checkbox submits `value="true"`. An unchecked box sends nothing. The echo carries the canonical `has_edit_history=true`, so every round-trip URL is stable.

**D2. A post-only `EXISTS`, not a join.** The predicate is `r.target_type = 'post' AND EXISTS (SELECT 1 FROM post_edits pe WHERE pe.post_id = r.target_id)`. A join would fan out one report row per edit. The `target_type` guard keeps a reply or user id that happens to equal some post's id from matching, since ids are UUIDs and the guard documents intent anyway. A soft-deleted post keeps its edits and still matches. A hard-deleted post's edits cascade away, so its report drops out. The predicate is a `companion` constant (`EDIT_HISTORY_PREDICATE`), so the EXPLAIN test plans the exact production text.

**D3. No migration: the existing index serves it.** `post_edits_post_id_idx (post_id, edited_at DESC)` and the unique `post_edits_temporal_idx (post_id, edited_at)` both lead with `post_id`. The test accepts either, because they tie on a near-empty table and the pick flips between local and CI (`PostEditedAtIndexTest`, PR #631). It plans the predicate alone against one synthetic outer row with `enable_seqscan = off`, never a joined query: index toggles make a joined plan unstable (PR #599).

**D4. Narrow, don't reorder.** The board draws an "only edited" toggle, and docs/07 says "filter". Keeping the keyset order means the cursor and the "Load older" link stay valid with the filter on, and the filter is one more AND-ed predicate like `trigger`.

**D5. Free round-trips through `echo`.** Adding `has_edit_history` to `ReportFilters` and its `echo` list is enough. The chips, the older link, the hidden inputs in both resolution forms and the no-JS redirect already iterate that list. No template or resolution-route change is needed beyond the checkbox.

**D6. Checkbox styled as the board's `.ctl` box.** The field sits after "To" and before the Filter button. It is a `<label class="field">` whose control is a `.ctl.check` box: 34 px tall, 0 12 px padding, 8 px radius, `--sc-lowest` fill, `--outline-variant` border, 12.5 px text, 6 px gap, matching the frame 4 annex. The board's control now draws a checkbox glyph (`check_box_outline_blank`) where it drew `history`, and the native checkbox renders it, so no `icon()` macro glyph is needed. The narrow-viewport rule that stretches filter inputs to 100 % excludes checkboxes.

## Risks / Trade-offs

- **[Trade-off] `target_type=user&has_edit_history=true` returns nothing.** That's correct (users have no edit history), and the empty state says so. No special message is added.
- **[Risk] The filter grows slow as `post_edits` grows.** → It is one index probe per candidate report, pinned by the EXPLAIN test. `reports` is human-sized.
