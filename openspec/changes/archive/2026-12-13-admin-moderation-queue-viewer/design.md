## Context

`moderation_queue` has eight trigger values; seven have live writers (every one except `admin_flag`). Two triggers already have a dedicated admin surface with its own resolution contract:

| Trigger | Admin reader today | Resolution path |
|---|---|---|
| `auto_hide_3_reports` | report queue (always has ≥3 reports) | `POST /admin/moderation-queue/{id}/resolve` |
| `perspective_api_high_score` | none unless reported | same |
| `uu_ite_keyword_match` | none unless reported | same |
| `area_spam` | none unless reported | same |
| `anomaly_detection` | none (no user can report it) | same, but `keep` rejected on `user` targets |
| `admin_flag` | no writer yet | same |
| `username_flagged` | `GET /admin/username-oversight` | `accept_flagged_username` / `reject_flagged_username` there |
| `csam_detected` | `GET /admin/csam` (archive, not the queue row) | none: the takedown is fixed-policy and already enforced |

Even a reported target can hide a queue row: the report queue's `LEFT JOIN LATERAL … ORDER BY priority, created_at DESC LIMIT 1` shows one row per target, so a post with both an `auto_hide_3_reports` and a `perspective_api_high_score` row shows only one of them.

The resolve endpoint already does everything a reviewer needs on a post/reply (`keep` restores an AutoHide, `hide` hides a FlagOnly / `area_spam` / `uu_ite` post, author actions punish), with CSRF → write-role → allowlist → in-transaction tier/cap checks and one `moderation_queue_resolved` audit row. What is missing is (1) a list that reaches every row and (2) a non-punitive close for `user` / `chat_message` targets.

## Goals / Non-Goals

**Goals:**
- Every pending `moderation_queue` row whose trigger has no dedicated surface is reachable and resolvable from the admin panel, report or no report.
- An AutoHide false positive can be found and restored in two clicks.
- An `anomaly_detection` or `uu_ite` chat row can be closed without punishing the user.
- The dashboard shows the queue depth.

**Non-Goals:**
- A second resolution endpoint or a second enforcement implementation.
- The dashboard anomaly spike-alert banner. The board draws it as a post-delivery-rate alert, a different signal, and it stays in the dashboard's deferred cluster.
- Auto-resolving a row whose target was deleted, or excluding such rows from retention (#548).
- Content preview for reply and chat targets.

## Decisions

**D1. A `moderation_queue`-driven viewer, not a widened report queue.** #624 offered both. A `UNION` into `/admin/reports` would mix two row kinds with different actions (a report decision has no meaning on a report-less row) into one card shape and one keyset over two tables. A sibling list keyed on `moderation_queue` keeps each surface's row = one table row, reuses the same card markup, and gives the representative-row blind spot a home too. The report queue is unchanged.

**D2. List every in-scope row, report or not; show the report count.** Filtering to "report-less" would re-create the representative-row blind spot above. Listing all in-scope rows with a `reports` count (served by `reports_target_idx`) lets the admin see that a row also has user reports and go to `/admin/reports` for the report bookkeeping.

**D3. Exclude `username_flagged` and `csam_detected` by trigger in the listing SQL.** Their own surfaces own them: the username rows resolve only with the two username resolutions this endpoint rejects, and the CSAM row is a record of an already-enforced takedown. Offering keep/hide/suspend on them would be wrong or meaningless. The exclusion is a fixed `NOT IN` literal, not a filter, so a `trigger=username_flagged` query returns zero rows. The dashboard count uses the same exclusion so the two numbers agree. Hiding them from the listing is not enough: the shared resolve endpoint also serves the report queue, whose representative row can be one of them, and with D4 `keep` would now close a `username_flagged` row. So `resolveQueueItem` reads the trigger under its `FOR UPDATE` lock and rejects these rows with no write (`RejectedOwnedElsewhere`), and the report queue renders no queue form for them, only a pointer to the owning page. Listing, dashboard count and guard all read one Kotlin set (`OWNED_ELSEWHERE_TRIGGERS`).

**D4. `keep` on `user` / `chat_message` = dismiss.** The two options were a new resolution value (`dismiss`, which needs a migration to widen the V9 CHECK) or giving `keep` its natural meaning on targets without a visibility flag. `keep` already means "the content stays as it is"; on a user or a chat message that is "no action". So `keep` there resolves the row, writes the audit row with `after_state = {"resolution": "keep"}` (no `is_auto_hidden`, no `user_id`: nothing was enforced on the account), and touches no target table. `hide` on those targets stays rejected, since there is nothing to hide. The report queue gets the same behaviour, which also fixes reported user targets that had no non-punitive close.

**D5. Surface-aware responses via a hidden `surface` field.** The resolve route stays one handler with one gate order. Forms on the new page carry `surface=moderation-queue` plus their filter hidden inputs. When present, every outcome (success and the in-band rejections) re-renders `moderation-queue-table.peb` for HTMX, or for no-JS 303-redirects to `/admin/moderation-queue?<filters>` on success and re-renders the full page with the message otherwise. Any other value, or none, keeps the report-queue behaviour byte-for-byte. The field selects a view only; it never changes authorization or enforcement.

**D6. Row context computed in one query.** `LEFT JOIN` the four target tables (as the report queue does) to get the offending-user id and the target's state: row missing → `gone`; `deleted_at` set (user/post/reply) → `deleted`; `redacted_at` set (chat message) → `redacted`; `is_auto_hidden` (post/reply) → `auto-hidden`; else `visible`. No N+1 lookups, no new index: the listing orders by `(created_at, id)`; at the queue's size (bounded by human review) a sort over the filtered rows is cheap, and `moderation_queue_status_idx (status, priority, created_at)` serves the `status = 'pending'` filter and the dashboard count.

**D7. Same naming and helpers as the report queue.** `ModerationQueueListRepository` (the name `ModerationQueueRepository` is already the writer interface in `id.nearyou.data.repository`), `parseModerationQueueFilters` mirroring `parseReportFilters`, `ActionLogCursor` for keyset, `AdminLayout.putShellModel` for the full page, `rcard` markup. No new pattern for any Pattern Registry concern.

## Risks / Trade-offs

- **[Risk] A moderator dismisses an anomaly that should have been actioned.** → Same trust model as `keep` on a reported post today: write-role only, audited with the acting admin, visible in the audit log; `read_only` cannot resolve.
- **[Risk] A dismissed anomaly never re-arms** (the UNIQUE `(target_type, target_id, trigger)` suppresses a second row). → Already the accepted trade-off in `auth-login-anomaly-detection` ("An already-resolved anomaly row also suppresses re-enqueue"); unchanged here.
- **[Trade-off] No content preview** for reply/chat targets; the admin judges a reply from its author link and a chat message from the redaction surface (owner/admin). Same as the report queue today.
- **[Trade-off] The listing sorts without a `(created_at, id)` index.** Acceptable while the queue is human-sized; add one with a migration if the queue ever grows past a few thousand rows.
