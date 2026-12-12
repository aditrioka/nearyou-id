## Context

`admin_actions_log` is the one shared audit trail, and `GET /admin/actions-log` shows it to all four admin roles. Most writers store state that every role may see: ban flags, statuses, IDs and counts. One writer does not. `admin_chat_redaction` stores the redacted message's original text in `before_state.content`, while the surface that produced it (`admin-chat-message-redaction`) discloses that text to `owner`/`admin` only.

The owner/admin read gate exists on two admin surfaces, and only one of them puts restricted content into an audit row:

| Read-gated surface | Audit `before_state` / `after_state` | Restricted content in the row? |
|---|---|---|
| `GET /admin/chat-messages/{id}` (`admin_chat_redaction`) | `{content, had_embed}` / `{redacted: true}` | **Yes**: private chat text |
| `GET /admin/appeals` (`appeal_approved` / `appeal_rejected`) | `{status}` / `{status, lifted_ban?, user_id}` | No (no appeal text) |

Every other owner/admin gate guards a write, not a read, so its audit rows carry nothing a moderator may not already see on an all-roles page.

Every admin-role read path for `admin_actions_log` state or chat text was checked:
- The viewer's per-row detail disclosure, the HTMX fragment and the older-cursor pages all come from the one `GET /admin/actions-log` handler, so they are all masked.
- The viewer has no export, and no filter or search on state.
- The profile history (`UserProfileRepository`) never selects redaction rows. Its predicate needs `target_type = 'user'` or `after_state.user_id`; the test in `ChatRedactionRepositoryTest` pins this.
- The user data export's audit section selects only `action_type` and `created_at`. Its chat section is a separate, user-facing gap: it exports redacted message text to the participants. That is out of scope here and filed as #659, because it needs a product decision.
- The dashboard reads a count and the last action type.
- The report queue joins `chat_messages` for `sender_id` only.

## Goals / Non-Goals

**Goals:**
- A `moderator` or `read_only` session cannot obtain an `admin_chat_redaction` row's stored state from `GET /admin/actions-log`. This holds on the full page, the HTMX fragment and every "Load older" page.
- `owner`/`admin` keep the full moderation record.
- Every other row renders as before for every role.

**Non-Goals:**
- Changing what the redaction writes (option (b) of #610). The log is immutable, and the record is what owner/admin need.
- Masking the admin per-user profile history. `admin_chat_redaction` rows never reach it, because they carry `target_type = 'chat_message'` and no `after_state.user_id`. The `docs/05` guard keeps a future writer from changing that silently (D5).
- Restricting the viewer page itself. Its all-roles access is deliberate (`admin-actions-log-viewer`).

## Decisions

**D1. Mask in the viewer (option a), not hash at write (b) or accept (c).**
- (c) contradicts the redaction capability's own disclosure contract: the GET page returns 403 to the same roles.
- (b) would remove the original text from the moderation record that owner/admin need for escalations (legal/abuse review of what exactly was redacted). It would also have to be done again on every future restricted writer.
- (a) fixes the read path that leaks and keeps the record intact.

**D2. Withhold the whole state value, both columns, behind a fixed placeholder.** For a restricted row viewed by a non-owner/admin, the route replaces each state string with `hidden (owner/admin only)` before the template sees it.
- Replacing the whole value instead of deleting the `content` key needs no JSON parsing, and it fails closed: a key added later to the redaction's state is hidden too.
- `after_state` (`{redacted: true}`) carries nothing a moderator needs, and masking both columns keeps the rule one sentence long.
- The placeholder renders whether or not the stored value is NULL, so it reveals nothing about whether the message had text.

**D3. Role check in the route, through the existing owner/admin role set.**
- The check is `call.principal<AdminPrincipal>()?.role in AdminRoleGate.OWNER_ADMIN_ROLES`. It is the same read-side check `AdminRejectedIdentifiersRoute` (`canClear`) and `AdminPrivacyFlipsRoute` (`canResolve`) already make, so the Pattern Registry gains no new pattern.
- A missing principal counts as not owner/admin, so the mask fails closed.
- The principal's role is loaded from `admin_users` on each request (`AdminAuthPlugin`), so a demoted admin is masked from their next request on.
- The mask runs in the route's existing `toViewMap` (view shaping). Neither the repository nor the SQL changes, so the rendered HTML is the only place the decision has to hold. The tests assert on that HTML.

**D4. The restricted set is one constant: `OWNER_ADMIN_STATE_ACTION_TYPES = setOf(AdminAuditLogger.ACTION_CHAT_REDACTION)` (= `admin_chat_redaction`).** The writer and the mask share `ACTION_CHAT_REDACTION`, so a rename cannot split them. It sits beside the route, where the `docs/05` guard points. A future writer that stores role-restricted state adds its `action_type` there.

**D5. The `reason` column stays visible to every role.**
- It is the acting owner/admin's own justification, written for the audit trail. The redaction form asks for a reason, not a quote.
- Every other action type shows its reason to all roles, and moderators need to see why a message was redacted.
- Residual risk: an admin who pastes the chat text into the reason exposes it. This is an operator-practice matter, noted in `docs/07`, not something the viewer can detect.

**D6. Filtering cannot recover the text.** The viewer's filters are `action_type`, `admin_id`, `target_type`, `target_id` and dates. None of them matches on state content, so a moderator cannot probe for the text by filtering.

## Risks / Trade-offs

- **[Risk] A new restricted writer is added without updating the set.** → The `docs/05` guard (amended) names the constant. The test suite pins the redaction case.
- **[Trade-off] Moderators lose the `after_state` of redaction rows.** → Accepted. It only says `redacted: true`, which the action type already implies.
- **[Risk] A future export or API reads `admin_actions_log` state for all roles.** → No such path exists today: the viewer has no export and the profile history excludes redaction rows. The amended `docs/05` guard covers new readers.
