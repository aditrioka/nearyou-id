## 0. Preflight

- [x] 0.1 Re-validate #610 against `origin/main` 43cda442: the leak is still live (`AdminActionsLogRoute.toViewMap` passes `beforeState` through for every role), and no open PR touches the viewer.
- [x] 0.2 Survey the owner/admin read gates (`chat-messages/{id}`, `appeals`) and their audit-row state. Only `admin_chat_redaction` stores restricted content (design Context table).
- [x] 0.3 Read-only staging check (Supabase MCP): 0 `admin_chat_redaction` rows; active admins are 3 `owner`; 1 deactivated `read_only`. No migration and no new grant needed.

## 1. Viewer masking

- [ ] 1.1 `AdminActionsLogRoute.kt`:
  - add `OWNER_ADMIN_STATE_ACTION_TYPES = setOf("admin_chat_redaction")` and the placeholder constant;
  - compute `canSeeRestrictedState` from `AdminPrincipal.role in AdminRoleGate.OWNER_ADMIN_ROLES`, with a missing principal counted as false;
  - make `toViewMap` mask both state values for restricted rows when the session is not owner/admin.

## 2. Tests (`AdminActionsLogRouteTest`)

- [ ] 2.1 Moderator, full page: no `<T>`, placeholder on before and after, action type and reason still rendered.
- [ ] 2.2 Moderator, HTMX fragment: no `<T>`, placeholder.
- [ ] 2.3 read_only, page and fragment: no `<T>`, placeholder.
- [ ] 2.4 Owner and admin, page and fragment: `<T>` present, no placeholder.
- [ ] 2.5 Moderator, non-restricted row (`user_suspended`): its state renders, no placeholder for it.
- [ ] 2.6 Moderator, restricted row on the older-cursor page (followed with `HX-Request: true`): no `<T>`, placeholder.

## 3. Docs

- [ ] 3.1 `docs/05-Implementation.md` § `after_state.user_id` convention guard: name the viewer's restricted set, and say that the profile history does not mask.
- [ ] 3.2 `docs/07-Operations.md` § Core Features "Chat Message Redaction": the stored original text is visible to owner/admin only in the audit-log viewer, and the reason must not quote the content.
- [ ] 3.3 `dev/mockups/nearyou-admin-mockup.html` frame 7 caption: one sentence on the masking.

## 4. Verification

- [ ] 4.1 Local gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` (Gradle turn from the orchestrator).
- [ ] 4.2 Local admin E2E: an owner redacts a synthetic chat message, then the audit log is compared as moderator vs owner on main (SEBELUM) and on the branch (SESUDAH). Annotated evidence goes in the shared notes folder and is never committed.
- [ ] 4.3 Staging branch deploy (orchestrator staging slot) + smoke: unauthenticated `GET /admin/actions-log` returns 302; the smoke owner's `GET` returns 200.
- [ ] 4.4 Operator-approved staging role smoke, if approved: a temp moderator plus one synthetic redaction through the app flow. The moderator view shows the placeholder and the owner view shows the text. Afterwards the temp moderator is deactivated (never deleted), and no `admin_actions_log` row is touched.

## 5. Archive

- [ ] 5.1 `openspec archive admin-actions-log-restricted-state-masking`, then `openspec validate --specs admin-actions-log-viewer --strict`.
