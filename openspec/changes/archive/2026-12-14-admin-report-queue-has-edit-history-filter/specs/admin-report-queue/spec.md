## RENAMED Requirements

- FROM: `### Requirement: The post-edit-history prioritization filter is deferred`
- TO: `### Requirement: Reports can be filtered to posts with edit history`

## MODIFIED Requirements

### Requirement: Reports can be filtered to posts with edit history

The system SHALL accept an optional `has_edit_history` query parameter on `GET /admin/reports`. When its value is `true` (surrounding whitespace ignored, case-insensitive), the listing SHALL include only reports whose `target_type` is `post` AND whose `target_id` has at least one `post_edits` row. This SHALL be an `EXISTS` predicate over `post_edits` keyed on `post_id`, not a join, so a report never repeats once per edit. Reports on `reply`, `user` and `chat_message` targets SHALL be excluded while the filter is on. Any other value, or the parameter's absence, SHALL apply no edit-history filtering and SHALL respond 200, never an error. The filter SHALL compose with `status`, `target_type`, `reason_category`, `trigger` and `from`–`to` by logical AND. It SHALL NOT change the `created_at DESC, id DESC` keyset order. While it is on, the "older" pagination control, the in-row resolution forms' hidden filter inputs and the no-JS post-resolution redirect SHALL all carry `has_edit_history=true`. The filter form SHALL render a "Has edit history" checkbox (`name="has_edit_history"`, `value="true"`), checked while the filter is active. The predicate SHALL be served by a `post_id`-leading `post_edits` index, never a sequential scan of `post_edits`.

#### Scenario: The filter keeps only reports on edited posts
- **GIVEN** an authenticated session AND a report on a post that has a `post_edits` row AND a report on a post that has none
- **WHEN** `GET /admin/reports?has_edit_history=true` is served
- **THEN** the response status SHALL be 200 AND only the report on the edited post SHALL be rendered

#### Scenario: Non-post targets are excluded while the filter is on
- **GIVEN** an authenticated session AND reports on a `reply`, a `user` and a `chat_message` target, alongside a report on an edited post
- **WHEN** `GET /admin/reports?has_edit_history=true` is served
- **THEN** only the report on the edited post SHALL be rendered

#### Scenario: The filter is off when the parameter is absent or not true
- **GIVEN** an authenticated session AND a report on an edited post AND a report on an unedited post
- **WHEN** `GET /admin/reports` is served, or `GET /admin/reports?has_edit_history=<value>` with a value other than `true`
- **THEN** the response status SHALL be 200 AND both reports SHALL be rendered

#### Scenario: The filter composes with another filter by AND
- **GIVEN** an authenticated session AND a `pending` and a `dismissed` report on edited posts, AND a `pending` report on an unedited post
- **WHEN** `GET /admin/reports?status=pending&has_edit_history=true` is served
- **THEN** only the `pending` report on the edited post SHALL be rendered

#### Scenario: The filter survives keyset pagination
- **GIVEN** an authenticated session AND more than one page of reports on edited posts, plus reports on unedited posts in the same date range
- **WHEN** the client loads `GET /admin/reports?has_edit_history=true` and follows the "older" control
- **THEN** the "older" URL SHALL carry `has_edit_history=true` AND every second-page row SHALL be a report on an edited post, strictly older than the first page's last row, with no first-page row repeated

#### Scenario: The filter survives a resolution round-trip
- **GIVEN** a write-role admin viewing the queue with `has_edit_history=true`
- **WHEN** they resolve a report without JavaScript
- **THEN** the 303 `Location` SHALL carry `has_edit_history=true`
- **AND WHEN** they resolve a report through HTMX with `has_edit_history=true` in the form body
- **THEN** the re-rendered fragment SHALL list only reports on edited posts

#### Scenario: The checkbox reflects the active filter
- **WHEN** `GET /admin/reports?has_edit_history=true` is served as a full page
- **THEN** the filter form SHALL contain the `has_edit_history` checkbox in its checked state
- **AND WHEN** `GET /admin/reports` is served with no such parameter
- **THEN** the checkbox SHALL be rendered unchecked

#### Scenario: The predicate is index-served
- **WHEN** the edit-history predicate is planned alone against one outer report row with sequential scans disabled
- **THEN** the plan SHALL use a `post_id`-leading `post_edits` index AND SHALL NOT contain a sequential scan on `post_edits`
