## Why

PR #630 put the appeal form in front of permanently banned users, which made four appeal-eligibility edge cases reachable. The four-lens review of #630 found them and filed them as issue #632 (STG-41). The operator decided items 1 and 2 on 2026-12-06 (comment on #632); items 3 and 4 needed no product decision.

1. **Escalation.** A pending suspension appeal survives an escalation to a permanent ban. Approving it runs the unconditional unban, so it lifts the permanent ban under a `suspension` label.
2. **CSAM origin.** A CSAM-origin ban is appealable, but the reviewer cannot see where the ban came from, and any owner/admin may approve the appeal.
3. **Soft-deleted account.** A soft-deleted banned user is minted a `scope=appeal` token at sign-in. The appeal realm then refuses that token with a 401.
4. **Same-type re-ban.** The own-status read cannot tell an old same-type rejection from a decision on the live action. A re-suspended user, or a permanently banned user whose earlier ban was lifted and re-imposed, gets a stale read-only decision instead of the form.

## What Changes

- **Migration V42.**
  - Adds `users.banned_at` (when the live moderation action started).
  - Adds `users.ban_origin` (`'admin'` | `'csam'`).
  - Widens `appeals.status` with `'superseded'`.
  - One-time data fixes: stamps `ban_origin = 'csam'` on banned users that have a `csam_takedown` audit row, and supersedes any legacy pending appeal whose `action_type` no longer matches the user's live action.
- **Every ban/suspend path stamps the new columns.** The paths are admin suspend, report-queue `suspend_author_7d`, admin permanent ban, report-queue `ban_author`, and the CSAM takedown. Each one sets `banned_at = NOW()` and `ban_origin`, and in the same transaction supersedes the user's pending appeal (`status = 'superseded'`). The user can then appeal the live action, and the existing mobile appeal screen shows the form again.
- **The CSAM takedown now escalates a suspended uploader to a permanent ban.** Its idempotency guard was `is_banned = FALSE`, so a suspended uploader stayed suspended and the 7-day unban worker lifted the ban. It also stamps `ban_origin = 'csam'` on an uploader that is already permanently banned by an admin. A re-trigger on an already CSAM-banned uploader stays a no-op.
- **Approving an appeal never lifts an action it was not filed against.** Approve locks the user row first, then the appeal. If the user is banned and the live action does not match the appeal (`action_type` differs, or the action started after the appeal was filed), the appeal is superseded and nothing is lifted.
- **CSAM-origin appeals.** `/admin/appeals` labels a row "CSAM" when the appellant's live ban has `ban_origin = 'csam'`. Only the `owner` role may approve such an appeal: the server returns 403 to `admin`, and the template hides the approve control for non-owners. `admin` may still reject. Direct unban of a CSAM-origin ban on `/admin/users` gets the same owner-only rule, so the gate cannot be bypassed.
- **Own-status read.** While the caller is banned, `GET /api/v1/appeals` treats a decided appeal filed before `banned_at` as belonging to an earlier action. It also never returns a `superseded` appeal.
- **Sign-in.** A soft-deleted account (`deleted_at IS NOT NULL`) is checked before the ban branch and answered like an unknown identity (404 `user_not_found`). No appeal token is minted, and no token pair either.
- **Found-while.** Ticks `4.5 CI green` in the archived `2026-12-06-mobile-permanent-ban-appeal/tasks.md` (CI went green on #630 before merge).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `content-moderation-appeal`: the appeals ledger gains the `superseded` status. New requirements: the live action's start and origin are recorded on `users`, and a new action supersedes the pending appeal. The own-status read scopes decided appeals by `banned_at` and never returns a superseded one.
- `admin-appeal-review`: the queue shows the CSAM origin. Approve refuses to lift a non-matching action and supersedes that appeal instead. Approving a CSAM-origin appeal is owner-only.
- `admin-user-moderation`: lifting a CSAM-origin permanent ban by manual unban is owner-only.
- `csam-detection`: the takedown escalates a suspended uploader to a permanent ban and stamps the CSAM origin.
- `auth-signin`: a soft-deleted account is treated as no account at sign-in.

## Impact

- **Schema:** `V42__moderation_action_start_and_appeal_supersede.sql` (users +2 columns, appeals status CHECK swap, two data fixes). `docs/05-Implementation.md` § Users Schema is amended to match.
- **Backend:**
  - `admin/moderation/UserModerationRepository.kt` (suspend stamp; unban CSAM gate)
  - `admin/moderation/BanPrimitives.kt` (ban stamp; shared supersede helper)
  - `admin/appealreview/AppealReviewRepository.kt` (lock order, live-action guard, CSAM owner gate, queue origin)
  - `admin/routes/AdminAppealReviewRoute.kt` + `templates/admin/appeals.peb`
  - `admin/routes/AdminUserModerationRoute.kt` + user template (CSAM unban gate)
  - `moderation/csam/CsamRepository.kt` + `CsamDetectionService.kt`
  - `appeal/AppealService.kt`
  - `auth/routes/AuthRoutes.kt`
  - `infra/supabase/.../UserRepository.kt` + `JdbcUserRepository.kt` (`UserRow.bannedAt`)
- **Mobile:** no code change. The existing `has_appeal = false` → form path is reused and verified by local E2E.
- **Wire:** no new route, field or error code. The CSAM-origin approve refusal is a 403 on an existing admin POST.
