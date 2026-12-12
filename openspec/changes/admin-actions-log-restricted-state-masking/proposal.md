## Why

The audit-log viewer leaks private 1:1 chat text to admins who are not allowed to read it (issue #610).

- `ChatRedactionRepository` writes the redacted message's original text into the audit row: `before_state.content` of `admin_chat_redaction`.
- The chat-redaction surface is owner/admin-only end to end (`admin-chat-message-redaction`). `AdminRoleGate.requireOwnerOrAdmin` returns 403 to `moderator` and `read_only` on both the GET page and the POST, because the page discloses private chat content.
- The audit-log viewer is open to every admin role, and it renders each row's `before_state` / `after_state` on both the full page and the HTMX fragment. So a `moderator` or `read_only` session can read the redacted text at `GET /admin/actions-log`, which bypasses the owner/admin restriction.

The viewer spec currently says "No role-based redaction of rows or columns SHALL be applied in this capability", so closing the leak is a behavior change to the spec.

## Decision

#610 needed an operator decision between three options:
- (a) mask `before_state.content` in the viewer for non-owner/admin roles;
- (b) stop storing the plaintext in the audit row;
- (c) accept the current behavior and document it.

The operator chose **(a)** on 2026-12-12, answering through the STG orchestrator: "(a) Samarkan untuk moderator/read_only (Recommended)". `design.md` D1 records why (b) and (c) were rejected.

## What Changes

- **Viewer masking (option (a) of #610, the operator's choice).** `GET /admin/actions-log` withholds the `before_state` and `after_state` of owner/admin-restricted rows from any session whose role is not `owner` or `admin`. Each state cell then shows a fixed placeholder, `hidden (owner/admin only)`.
  - The restricted set is exactly `admin_chat_redaction` and lives in one constant beside the route.
  - The rest of the row still renders for every role: time, admin, action, target, reason, IP and user agent.
  - The masking covers the full page, the HTMX fragment and the "Load older" pages, because they are one handler.
  - Owner/admin sessions see the stored state unchanged.
  - Every other action type renders its state unchanged for every role.
- **Unchanged:**
  - The audit row still stores the original text. Options (b) "hash it" and (c) "accept and document" from #610 are rejected in `design.md` D1.
  - The viewer stays readable by all four roles.
  - No migration, no new grant, no new route, no wire change.
- **Reason-field hint (found while working, design D5).** The redaction form's reason input gains a hint: name the violation, never quote the message, because every role can read the reason.
- **Profile-history pin.** A repository test proves that an applied redaction never appears in the sender's or recipient's admin profile history, which renders state to every role.
- **Docs:**
  - `docs/07` § Moderation Actions Log notes the owner/admin-only state.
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

- **Backend:** `admin/routes/AdminActionsLogRoute.kt` (the role check, the restricted-type constant and the mask in `toViewMap`). The viewer template is unchanged, because the placeholder renders through the existing `{{ row.beforeState }}` / `{{ row.afterState }}` cells. `chat-redaction-panel.peb` gains the reason hint.
- **Tests:**
  - `AdminActionsLogRouteTest` gains per-role cases (owner, admin, moderator, read_only) on the full page and the HTMX fragment, the older-cursor page and a NULL-state restricted row. It also proves no over-masking: a moderator still sees a non-restricted row's state.
  - `ChatRedactionRepositoryTest` pins that the profile history excludes redaction rows.
- **Schema / grants:** none. The viewer already SELECTs `admin_actions_log` as `admin_app`.
- **Mobile:** none.
- **Staging smoke:** to observe the mask on staging you need an `admin_chat_redaction` row (staging has 0) and a moderator or read_only session (staging has no active one). The operator approved both writes on 2026-12-12: a temp `SmokeMod610` moderator, deactivated afterwards, and one synthetic redaction through the app flow (task 4.4).

Closes #610.
