## MODIFIED Requirements

### Requirement: The viewer is accessible to every authenticated admin role

The system SHALL grant read access to `GET /admin/actions-log` to any admin with a valid session, regardless of `admin_users.role` (`owner`, `admin`, `moderator`, `read_only`). The viewer SHALL NOT reject a `read_only` admin. Every role SHALL see every row, and every column of it. The one exception is the state disclosure of owner/admin-restricted action types, which is withheld from `moderator` and `read_only` (Requirement "State of owner/admin-restricted rows is withheld from moderator and read_only"). No other role-based redaction of rows or columns SHALL be applied in this capability.

#### Scenario: read_only admin can view the audit log

- **GIVEN** an authenticated session for an admin whose `role = 'read_only'`
- **WHEN** the client sends `GET /admin/actions-log`
- **THEN** the response status SHALL be 200
- **AND** the audit-log table SHALL be rendered (no role-based rejection)

## ADDED Requirements

### Requirement: State of owner/admin-restricted rows is withheld from moderator and read_only

The system SHALL treat an `admin_actions_log` row as **owner/admin-restricted** when its `action_type` is in the restricted set. The restricted set is exactly `admin_chat_redaction`, whose `before_state.content` is the private 1:1 chat text that `admin-chat-message-redaction` discloses only to `owner`/`admin`.

For a restricted row served to a session whose `AdminPrincipal.role` is not `owner` or `admin`, the system SHALL NOT include the stored `before_state` or `after_state`, or any part of them, anywhere in the response body: no cell, attribute, hidden element or comment. It SHALL instead render the fixed placeholder `hidden (owner/admin only)` in place of each of the two state values, whether or not the stored value is NULL. For these rows the placeholder takes precedence over the em-dash that a NULL state otherwise renders. A missing principal SHALL be treated as not owner/admin.

The rest of a restricted row SHALL still render for every role: time, admin, action, target, reason, IP and user agent.

This SHALL hold for the full-page response, for the `HX-Request` fragment response, and for every page reached through the older-cursor link. An `owner` or `admin` session SHALL see a restricted row's stored state unchanged. Rows whose `action_type` is not in the restricted set SHALL render their stored state unchanged for every role.

#### Scenario: Moderator full page withholds the redacted chat text

- **GIVEN** an `admin_chat_redaction` row whose `before_state` is `{"content": "<T>", "had_embed": false}` AND an authenticated session with role `moderator`
- **WHEN** the client sends `GET /admin/actions-log`
- **THEN** the response status SHALL be 200
- **AND** the body SHALL NOT contain `<T>`
- **AND** the row's before and after state cells SHALL render `hidden (owner/admin only)`
- **AND** the row's action type `admin_chat_redaction` and its reason SHALL still render

#### Scenario: Moderator HTMX fragment withholds the redacted chat text

- **GIVEN** the same `admin_chat_redaction` row AND an authenticated session with role `moderator`
- **WHEN** the client sends `GET /admin/actions-log` with header `HX-Request: true`
- **THEN** the fragment body SHALL NOT contain `<T>`
- **AND** the row's state cells SHALL render `hidden (owner/admin only)`

#### Scenario: read_only withholds the redacted chat text on page and fragment

- **GIVEN** the same `admin_chat_redaction` row AND an authenticated session with role `read_only`
- **WHEN** the client sends `GET /admin/actions-log` without and with `HX-Request: true`
- **THEN** neither body SHALL contain `<T>`
- **AND** both SHALL render `hidden (owner/admin only)` for the row's state

#### Scenario: A NULL state on a restricted row still renders the placeholder

- **GIVEN** an `admin_chat_redaction` row whose `before_state` is NULL AND an authenticated session with role `moderator`
- **WHEN** the client sends `GET /admin/actions-log`
- **THEN** the row's before state cell SHALL render `hidden (owner/admin only)`
- **AND** SHALL NOT render the em-dash placeholder

#### Scenario: Owner and admin see the stored state

- **GIVEN** the same `admin_chat_redaction` row
- **WHEN** a session with role `owner`, and separately one with role `admin`, sends `GET /admin/actions-log`, on the full page and on the `HX-Request` fragment
- **THEN** each body SHALL contain `<T>` (HTML-escaped)
- **AND** SHALL NOT contain `hidden (owner/admin only)`

#### Scenario: Non-restricted rows are not masked for moderator

- **GIVEN** a row with `action_type = 'user_suspended'` and `before_state = {"is_banned": false}` AND an authenticated session with role `moderator`
- **WHEN** the client sends `GET /admin/actions-log`
- **THEN** the body SHALL contain that row's stored `before_state` (HTML-escaped)
- **AND** SHALL NOT render the placeholder for that row

#### Scenario: Older-cursor page withholds the text for moderator

- **GIVEN** an `admin_chat_redaction` row that falls on the second page (older than the 50 newest rows) AND an authenticated session with role `moderator`
- **WHEN** the client follows the rendered older-cursor link with `HX-Request: true`
- **THEN** the second-page body SHALL contain the row's action type
- **AND** SHALL NOT contain `<T>`
- **AND** SHALL render `hidden (owner/admin only)` for its state
