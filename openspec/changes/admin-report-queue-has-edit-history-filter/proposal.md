## Why

A reported post can be posted clean and then edited into a violation within the 30-minute Premium edit window, which is a known evasion pattern. `docs/07-Operations.md` § Report Queue has always listed a "post has edit history" filter for that triage, and `admin-report-queue` defers it in its own requirement: today `GET /admin/reports?has_edit_history=true` is ignored. The per-card "Lihat riwayat edit" link helps once a moderator has found the report, but nothing narrows the queue to the reports that need that check first. The board draws the control as a "Usulan #191" element of frame 4.

Closes #191.

## What Changes

- **`has_edit_history` filter on `GET /admin/reports`.** `has_edit_history=true` keeps only reports whose target is a `post` with at least one `post_edits` row: `r.target_type = 'post' AND EXISTS (SELECT 1 FROM post_edits pe WHERE pe.post_id = r.target_id)`. Reports on `reply`, `user` and `chat_message` targets drop out. Any other value, or no value, applies no filter and is never an error.
- **Composes like the shipped filters.** The filter ANDs with `status` / `target_type` / `reason_category` / `trigger` / `from`–`to`, keeps the `created_at DESC, id DESC` keyset order, and rides the existing canonical `echo` list. The "Load older" link, the active-filter chips, the in-row resolution forms' hidden filter inputs and the no-JS post-resolution 303 all carry it with no new code path.
- **Filter form:** a "Has edit history" checkbox field ("only edited") after the To date, per board frame 4, checked while the filter is active. `admin.css` gains the `.ctl.check` box style. At narrow widths the checkbox is not stretched like the text inputs.
- **No Flyway migration, no grant.** `post_edits_post_id_idx (post_id, edited_at DESC)` serves the `EXISTS`. An EXPLAIN test plans the predicate alone and pins it as index-served. `admin_app` already has SELECT on `post_edits`.
- **Docs + board:** `docs/07` § Report Queue moves to SHIPPED. Board frame 4 flips the control from "Usulan #191" to shipped, and the frame 4 and frame 8 captions drop "usulan".

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `admin-report-queue`: "The post-edit-history prioritization filter is deferred" is RENAMED to "Reports can be filtered to posts with edit history" and MODIFIED. It covers the filter's semantics, composition, pagination and resolution round-trip, the checkbox, and the index-served predicate.
- `post-editing`: "This change delivers no mobile or admin client surface" is MODIFIED. Its "Follow-up surfaces are tracked" scenario is replaced by "Follow-up surfaces are delivered by their own changes", which records both deferred surfaces as delivered: the mobile edit/history UI shipped in `mobile-post-editing`, and the admin filter ships here.

## Impact

- Code: `admin/reportqueue/ReportQueueRepository.kt` (query flag + predicate), `admin/routes/ReportQueueRoute.kt` (parse + echo), `templates/admin/reports.peb` (checkbox), `admin/static/admin.css` (`.ctl.check`).
- Tests: `ReportQueueRouteTest`, `AdminReportResolutionRouteTest`, a new EXPLAIN spec, and a `post_edits` seed helper in `ReportQueueTestSupport`.
- Layers (docs/12): admin-only capability. The backend query and the Pebble/HTMX admin surface ship together. No mobile surface: moderators are the only audience.
- Runtime: one extra optional predicate on an admin read. No schema change, no new secret, no new route.
