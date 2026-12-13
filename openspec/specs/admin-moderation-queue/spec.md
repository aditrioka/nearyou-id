# admin-moderation-queue Specification

## Purpose

The admin Moderation Queue viewer (`GET /admin/moderation-queue`) is the review surface for every `moderation_queue` row, whether or not a user reported the target. The Report Queue starts from `reports`, so rows written by automated flags with no report behind them (Layer-3 OpenAI moderation under the historical trigger name `perspective_api_high_score`, Layer-2 `uu_ite_keyword_match`, `area_spam`, login-source-spread `anomaly_detection`, `admin_flag`) were never shown anywhere; this surface closes that gap (#624, #438). It renders a session-gated (any admin role), keyset-paginated, newest-first card list over `moderation_queue` with parameterized `status` / `trigger` / `target_type` filters, the target's current state, the escaped `notes`, the report count and the report queue's deep-links, using HTMX partial swaps with a plain-`GET` fallback; the listing itself writes nothing. The two triggers that own a dedicated surface and resolution contract, `username_flagged` (Username oversight) and `csam_detected` (CSAM detection log), are excluded. In-row actions reuse `POST /admin/moderation-queue/{id}/resolve` (capability `admin-report-queue`) and return to this page with its filters kept.
## Requirements
### Requirement: Authenticated GET /admin/moderation-queue lists moderation_queue rows

The system SHALL serve `GET /admin/moderation-queue` as an authenticated route wired INSIDE the `authenticate(ADMIN_AUTH_NAME)` block. Any authenticated admin role (`owner`, `admin`, `moderator`, `read_only`) SHALL be able to view it; an unauthenticated (or expired, revoked, or idle-timed-out) request SHALL redirect 302 to `/admin/login` and disclose no `moderation_queue` content. The page SHALL list `moderation_queue` rows, one card per row, whether or not any `reports` row exists for the same target, newest first (`ORDER BY created_at DESC, id DESC`). The listing SHALL extend the shared admin layout and render the "Moderation queue" sidebar item as active.

#### Scenario: A report-less queue row is listed
- **GIVEN** an authenticated admin session AND a `pending` `moderation_queue` row (`trigger = 'perspective_api_high_score'`, `target_type = 'post'`) with no `reports` row for that post
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** the response status SHALL be 200 AND the page SHALL contain a card for that queue row showing its trigger, target type, target id, and status

#### Scenario: Every admin role can view the listing
- **GIVEN** an authenticated session for each of the roles `owner`, `admin`, `moderator`, `read_only`
- **WHEN** each requests `GET /admin/moderation-queue`
- **THEN** each response status SHALL be 200

#### Scenario: Unauthenticated request redirects to login
- **WHEN** `GET /admin/moderation-queue` is requested without a valid admin session
- **THEN** the response status SHALL be 302 with `Location: /admin/login` AND the body SHALL contain no queue row

#### Scenario: An anomaly user row is listed with its notes
- **GIVEN** an authenticated admin session AND a `pending` row with `target_type = 'user'`, `trigger = 'anomaly_detection'`, and a non-PII `notes` summary
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** that row's card SHALL render the `notes` text AND a deep-link to `/admin/users?q=<target_id>`

### Requirement: Triggers with a dedicated surface are excluded from the listing

The listing SHALL exclude rows whose `trigger` is `username_flagged` (owned by `admin-premium-username-oversight`, resolved there with `accept_flagged_username` / `reject_flagged_username`) or `csam_detected` (an already-enforced fixed-policy takedown, owned by the CSAM surfaces). The exclusion SHALL be part of the query itself, not a default filter, so no filter combination can list those rows. Every other trigger value SHALL be listed.

#### Scenario: Excluded triggers never appear
- **GIVEN** an authenticated admin session AND `pending` rows with `trigger = 'username_flagged'` and `trigger = 'csam_detected'`
- **WHEN** `GET /admin/moderation-queue` is served, with no filter and with `trigger=username_flagged`
- **THEN** neither row's card SHALL be rendered in either response

#### Scenario: Every other trigger is listed
- **GIVEN** an authenticated admin session AND one `pending` row each for `auto_hide_3_reports`, `perspective_api_high_score`, `uu_ite_keyword_match`, `area_spam`, `anomaly_detection`, and `admin_flag`
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** all six rows SHALL be rendered

### Requirement: Keyset pagination over (created_at, id) with a fixed page size

The listing SHALL page with a keyset over `(created_at, id)` DESC, reusing the `admin-actions-log-viewer` cursor codec (`ActionLogCursor`), with a fixed page size of 50. It SHALL fetch `pageSize + 1` rows to decide whether an older page exists and SHALL NOT use `OFFSET` or a total-count query. When an older page exists the page SHALL render a "Load older" link carrying the active filters and the cursor. A malformed or absent cursor SHALL fall back to the first page.

#### Scenario: The older page continues without overlap
- **GIVEN** an authenticated admin session AND 51 in-scope queue rows
- **WHEN** the first page is served and its "Load older" link is followed
- **THEN** the first page SHALL render 50 rows AND the second page SHALL render the remaining 1 row AND no row SHALL appear on both pages

#### Scenario: A malformed cursor falls back to the first page
- **WHEN** an authenticated admin requests `GET /admin/moderation-queue?cursor=not-a-cursor`
- **THEN** the response status SHALL be 200 AND the first page SHALL render

### Requirement: Composable, parameterized filtering that never errors

The listing SHALL accept the optional filters `status`, `trigger`, and `target_type`, composed with `AND`. Every filter value SHALL be bound as a JDBC parameter, never interpolated into SQL. Each value SHALL be trimmed, a blank value SHALL be ignored, and each value SHALL be truncated to its column width (`status` 16, `trigger` 32, `target_type` 16). An out-of-enum value SHALL be bound as a literal that matches no row; it SHALL NOT produce a 4xx or 5xx. The active filters SHALL be echoed back into the filter form, the "Load older" link, and the in-row resolution forms.

#### Scenario: Filters compose
- **GIVEN** an authenticated admin session AND in-scope rows of mixed status, trigger, and target type
- **WHEN** `GET /admin/moderation-queue?status=pending&trigger=area_spam&target_type=post` is served
- **THEN** only `pending` `area_spam` rows with `target_type = 'post'` SHALL be rendered

#### Scenario: An injection-shaped filter value is inert
- **WHEN** an authenticated admin requests `GET /admin/moderation-queue?trigger=x'%20OR%20'1'='1`
- **THEN** the response status SHALL be 200 AND zero rows SHALL be rendered AND the `moderation_queue` row count SHALL be unchanged

### Requirement: Each row shows its target's state and its report count

Each card SHALL render, from one query (no per-row lookups):
- the queue row's `trigger`, `priority`, `status`, `created_at` (UTC), and, when resolved, its `resolution`;
- the target type and id, with the offending user resolved per `target_type` (`post` → author, `reply` → author, `user` → itself, `chat_message` → sender, by `LEFT JOIN`) as a deep-link to `/admin/users?q=<user_id>`, or the bare target id when the target row no longer exists;
- the target's state: `gone` when the target row no longer exists; otherwise `deleted` when a user/post/reply has `deleted_at` set; otherwise `redacted` when a chat message has `redacted_at` set; otherwise `auto-hidden` when a post/reply has `is_auto_hidden = TRUE`; otherwise `visible`;
- the `notes` text when present;
- the number of `reports` rows for the same `(target_type, target_id)`;
- for a `post` target, a link to `/admin/posts/<target_id>/edits`; for a `chat_message` target, a link to `/admin/chat-messages/<target_id>`.

#### Scenario: An AutoHide post shows as auto-hidden
- **GIVEN** an authenticated admin session AND a post with `is_auto_hidden = TRUE` and a `pending` `perspective_api_high_score` queue row for it
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** that row's card SHALL show the state `auto-hidden` AND a link to `/admin/posts/<post_id>/edits`

#### Scenario: A deleted target shows as deleted
- **GIVEN** an authenticated admin session AND a queue row whose post has `deleted_at` set
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** that row's card SHALL show the state `deleted`

#### Scenario: The report count is shown
- **GIVEN** an authenticated admin session AND a queue row whose target has 2 `reports` rows
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** that row's card SHALL show a report count of 2

### Requirement: All rendered values are HTML-escaped

Every dynamic value rendered by the listing (including `notes`, the echoed filter values, and every hidden input) SHALL be HTML-escaped by Pebble autoescape; no `raw` filter SHALL be applied to any value.

#### Scenario: A script in notes is escaped
- **GIVEN** an authenticated admin session AND a queue row whose `notes` is `<script>alert(1)</script>`
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** the response SHALL contain `&lt;script&gt;` AND SHALL NOT contain the literal `<script>alert(1)</script>`

### Requirement: The GET listing never mutates state

Serving `GET /admin/moderation-queue` (full page or fragment) SHALL perform no write: no `moderation_queue`, target, or `users` mutation and no `admin_actions_log` row. Only GET SHALL be wired on the bare collection path.

#### Scenario: Viewing writes nothing
- **GIVEN** an authenticated admin session AND snapshots of the `admin_actions_log` and `moderation_queue` row states
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** both snapshots SHALL be unchanged

#### Scenario: POST on the bare collection is not routed
- **WHEN** an authenticated admin sends `POST /admin/moderation-queue`
- **THEN** the response SHALL be a 404 or 405 AND nothing SHALL be written

### Requirement: HTMX partial-swap with a plain-GET fallback

A request carrying `HX-Request: true` SHALL receive only the swappable `#moderation-queue-table` fragment (no layout shell); any other request SHALL receive the full page, which includes the same fragment and carries the CSRF token for the no-JS forms. The filter form SHALL work as a plain `GET` navigation without JavaScript.

#### Scenario: HTMX request receives only the fragment
- **WHEN** an authenticated admin requests `GET /admin/moderation-queue` with `HX-Request: true`
- **THEN** the response SHALL contain the `moderation-queue-table` fragment AND SHALL NOT contain the layout's `<html` shell

#### Scenario: Plain request receives the full page
- **WHEN** an authenticated admin requests `GET /admin/moderation-queue` without `HX-Request`
- **THEN** the response SHALL contain the full layout AND the fragment

### Requirement: In-row resolution controls reuse the queue resolution endpoint and return to this surface

Each card of a `pending` row SHALL render a resolution form posting to `POST /admin/moderation-queue/{id}/resolve` (the `admin-report-queue` endpoint, unchanged in its session → CSRF → write-role gate order, resolution allowlist, enforcement, `ban_author` owner/admin tier, destructive-action cap, atomicity, idempotency, and `moderation_queue_resolved` audit row). The form SHALL carry the session CSRF token (as a hidden `_csrf` field on the full-page render), the active filters as hidden inputs, and a hidden `surface=moderation-queue` field, and SHALL make the immediate, destructive nature of the author resolutions clear (explicit labels and an `hx-confirm` step). The form SHALL offer `hide` only for `post` / `reply` targets, and SHALL label `keep` as "dismiss, no action" on `user` / `chat_message` targets. A resolved row SHALL show its `resolution` and no form. When the endpoint receives `surface=moderation-queue`, every outcome SHALL return to this surface: a successful resolution SHALL re-render the re-queried `#moderation-queue-table` fragment for an HTMX request, or 303-redirect to `/admin/moderation-queue` with the submitted filters preserved for the no-JS path; a no-op or in-band rejection SHALL re-render the fragment (HTMX) or the full page (no-JS) with its outcome message. Without that field the endpoint SHALL keep returning to `/admin/reports` as before. The `surface` field SHALL select the response view only; it SHALL NOT change authorization or enforcement.

#### Scenario: Keep restores an auto-hidden post from this surface
- **GIVEN** an authenticated `moderator` with a valid CSRF token AND a `pending` `perspective_api_high_score` row for a post with `is_auto_hidden = TRUE` and no reports
- **WHEN** the client posts `resolution=keep` and `surface=moderation-queue` to `POST /admin/moderation-queue/{id}/resolve` without `HX-Request`
- **THEN** the response SHALL be 303 with a `Location` starting `/admin/moderation-queue` AND the post's `is_auto_hidden` SHALL be `FALSE` AND the queue row SHALL be `resolved` with `resolution = keep` AND exactly one `moderation_queue_resolved` audit row SHALL be written with `resolved_by` / `admin_id` = the acting admin

#### Scenario: HTMX resolution re-renders this surface's fragment
- **GIVEN** an authenticated write-role admin with a valid CSRF token AND a `pending` `area_spam` row for a visible post
- **WHEN** the client posts `resolution=hide` and `surface=moderation-queue` with `HX-Request: true`
- **THEN** the response status SHALL be 200 AND the body SHALL be the `moderation-queue-table` fragment AND the post's `is_auto_hidden` SHALL be `TRUE`

#### Scenario: The filters survive the no-JS redirect
- **GIVEN** an authenticated write-role admin resolving a row from `/admin/moderation-queue?status=pending&trigger=area_spam`
- **WHEN** the no-JS resolution succeeds
- **THEN** the 303 `Location` SHALL carry `status=pending` and `trigger=area_spam`

#### Scenario: An in-band rejection stays on this surface
- **GIVEN** an authenticated `moderator` with a valid CSRF token AND a `pending` in-scope row
- **WHEN** the client posts `resolution=ban_author` and `surface=moderation-queue` with `HX-Request: true`
- **THEN** the response SHALL be the `moderation-queue-table` fragment carrying the ban-tier message AND the row SHALL stay `pending` AND no audit row SHALL be written

#### Scenario: A row owned by another surface is rejected from this surface
- **GIVEN** an authenticated write-role admin with a valid CSRF token AND a `pending` `username_flagged` row (not listed here, reached by a crafted POST)
- **WHEN** the client posts `resolution=keep` and `surface=moderation-queue` with `HX-Request: true`
- **THEN** the response SHALL be the `moderation-queue-table` fragment carrying the owned-elsewhere message AND the row SHALL stay `pending` AND no audit row SHALL be written

#### Scenario: A read_only admin sees the form but cannot resolve
- **GIVEN** an authenticated `read_only` admin with a valid CSRF token AND a `pending` in-scope row
- **WHEN** the client posts `resolution=keep` and `surface=moderation-queue`
- **THEN** the request SHALL be rejected by the write-role gate AND the row SHALL stay `pending` AND no audit row SHALL be written

#### Scenario: Only pending rows carry a form, and hide only on content targets
- **GIVEN** an authenticated admin session AND a `pending` `anomaly_detection` user row, a `pending` `area_spam` post row, and a `resolved` row
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** the post row's form SHALL offer `hide` AND the user row's form SHALL NOT offer `hide` AND SHALL label `keep` as a dismissal AND the resolved row SHALL render its resolution and no resolution form

#### Scenario: Without the surface field the report-queue behaviour is unchanged
- **GIVEN** an authenticated write-role admin with a valid CSRF token AND a `pending` row
- **WHEN** the client resolves it without a `surface` field and without `HX-Request`
- **THEN** the response SHALL be 303 with a `Location` starting `/admin/reports`

