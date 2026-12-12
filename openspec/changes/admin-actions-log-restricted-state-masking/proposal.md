## Why

The audit-log viewer leaks private 1:1 chat text to admins who are not allowed to read it (issue #610).

- `ChatRedactionRepository` writes the redacted message's original text into the audit row: `before_state.content` of `admin_chat_redaction`.
- The chat-redaction surface is owner/admin-only end to end (`admin-chat-message-redaction`). `AdminRoleGate.requireOwnerOrAdmin` returns 403 to `moderator` and `read_only` on both the GET page and the POST, because the page discloses private chat content.
- The audit-log viewer is open to every admin role, and it renders each row's `before_state` / `after_state` on both the full page and the HTMX fragment. So a `moderator` or `read_only` session can read the redacted text at `GET /admin/actions-log`, which bypasses the owner/admin restriction.

The viewer spec currently says "No role-based redaction of rows or columns SHALL be applied in this capability", so closing the leak is a behavior change to the spec.

## What Changes

- **Viewer masking (option (a) of #610).** `GET /admin/actions-log` withholds the `before_state` and `after_state` of owner/admin-restricted rows from any session whose role is not `owner` or `admin`. Each state cell then shows a fixed placeholder, `hidden (owner/admin only)`.
  - The restricted set is exactly `admin_chat_redaction` and lives in one constant beside the route.
  - The rest of the row still renders for every role: time, admin, action, target, reason, IP and user agent.
  - The masking covers the full page, the HTMX fragment and the "Load older" pages, because they are one handler.
  - Owner/admin sessions see the stored state unchanged.
  - Every other action type renders its state unchanged for every role.
- **Unchanged:**
  - The audit row still stores the original text. Options (b) "hash it" and (c) "accept and document" from #610 are rejected in `design.md` D1.
  - The viewer stays readable by all four roles.
  - No migration, no new grant, no new route, no wire change.
- **Docs:**
  - `docs/05` § the `after_state.user_id` guard names the viewer's restricted set and notes that the profile history does not mask.
  - `docs/07` § Chat Message Redaction states who can see the stored text.
  - The admin mockup board's frame 7 caption records the masking.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `admin-actions-log-viewer`:
  - The all-roles access requirement keeps all-roles read access, but drops its "no role-based redaction" clause in favor of one stated exception.
  - A new requirement masks the state of owner/admin-restricted action types for `moderator` and `read_only`.

## Impact

- **Backend:** `admin/routes/AdminActionsLogRoute.kt` (the role check, the restricted-type constant and the mask in `toViewMap`). There is no template change, because the placeholder renders through the existing `{{ row.beforeState }}` / `{{ row.afterState }}` cells.
- **Tests:** `AdminActionsLogRouteTest` gains per-role cases (owner, admin, moderator, read_only) on the full page and the HTMX fragment. It also proves no over-masking: a moderator still sees a non-restricted row's state.
- **Schema / grants:** none. The viewer already SELECTs `admin_actions_log` as `admin_app`.
- **Mobile:** none.
- **Staging smoke:** to observe the mask on staging you need an `admin_chat_redaction` row (staging has 0) and a moderator or read_only session (staging has no active one). Both are staging writes that need operator approval through the orchestrator (tasks 4.3–4.4).

Closes #610.
