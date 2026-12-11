## 1. Schema (V42)

- [x] 1.1 Re-verify V42 is the next free Flyway version against `origin/main` and every open PR, then add `backend/ktor/src/main/resources/db/migration/V42__moderation_action_start_and_appeal_supersede.sql`. It holds four statements:
  - `users.banned_at` + `users.ban_origin` (CHECK `'admin'`/`'csam'`);
  - the in-place `appeals_status_check` swap adding `'superseded'`;
  - the CSAM `ban_origin` backfill from `csam_takedown` audit rows (also escalating a still-suspended uploader to permanent);
  - the one-time supersede of legacy type-mismatched pending appeals.
- [x] 1.2 Amend the canonical docs:
  - `docs/05-Implementation.md` § Users Schema: the two columns, plus a notes bullet on their write paths and their NULL semantics.
  - `docs/06-Security-Privacy.md` § Suspension vs Ban: the suspend and ban statements gain `banned_at`/`ban_origin`, plus one sentence on the appeal supersede and the CSAM owner-only lift.
- [x] 1.3 Migration test: the columns and CHECKs exist, `'superseded'` is accepted, an unknown status is rejected, the CSAM origin is backfilled (a still-suspended uploader escalated), and legacy stale pending appeals are superseded.

## 2. Ban paths stamp the action and supersede the pending appeal

- [x] 2.1 `BanPrimitives`:
  - `applyPermanentBan` sets `banned_at = NOW()`, `ban_origin = 'admin'`;
  - add `supersedePendingAppeals(conn, userId)`;
  - `applyPermanentBan` calls it.
- [x] 2.2 `UserModerationRepository.applySuspendUserUpdate` sets `banned_at = NOW()`, `ban_origin = 'admin'` and calls `supersedePendingAppeals`.
- [x] 2.3 `CsamRepository.banUploaderPermanently`:
  - add a locked prior-state read (`@AllowMissingBlockJoin`);
  - apply unless the uploader is already a CSAM-origin permanent ban: escalate a suspension, re-stamp an admin-origin ban;
  - set `banned_at`, `ban_origin = 'csam'`, `token_version + 1`;
  - call `supersedePendingAppeals`;
  - return the prior state.

  `CsamDetectionService` writes the true prior `is_banned`/`suspended_until` into the `csam_takedown` `before_state`.
- [x] 2.4 Tests:
  - admin suspend, admin ban, report-queue `suspend_author_7d` and `ban_author` each stamp both columns and supersede a pending appeal;
  - a no-op ban stamps nothing and supersedes nothing;
  - CSAM: the end-to-end takedown asserts `ban_origin = 'csam'` + a non-NULL `banned_at`; new ban, escalating a suspended uploader (+ before_state + supersede), re-stamping an admin-origin ban, and an idempotent re-trigger (unchanged `token_version`/`banned_at`).

## 3. Admin appeal review

- [x] 3.1 `AppealReviewRepository.approve`:
  - lock the user row, then the appeal row;
  - if banned with a non-matching live action (type differs, or `banned_at` is after `created_at`), supersede and return `Superseded`;
  - if CSAM-origin and the role is not `owner`, return `ForbiddenCsamOrigin` (roll back);
  - otherwise the existing approve.
- [x] 3.2 `listPending` projects `csamOrigin` (join `users`). `AdminAppealReviewRoute` passes the role to approve and maps `ForbiddenCsamOrigin` to 403. `appeals.peb` renders the CSAM chip and replaces the approve form with the owner-approval hint for non-owners.
- [x] 3.3 Admin mockup frame 23 gains a CSAM-origin example card (chip + owner hint).
- [x] 3.4 Tests:
  - a suspension appeal on a now permanently banned user → superseded, the ban stays, no audit row or notification;
  - an appeal filed before `banned_at` → superseded;
  - CSAM-origin approve: `admin` → 403 with nothing written; `owner` → approved;
  - an admin can reject a CSAM-origin appeal;
  - the queue renders the CSAM chip, and the hint instead of the approve form for an `admin` but not for an `owner`;
  - the existing approve, idempotency and unban-worker scenarios stay green.

## 4. Admin manual unban of CSAM-origin bans

- [x] 4.1 `UserModerationRepository.unban` returns `ForbiddenCsamOrigin` for `ban_origin = 'csam'` when the role is not `owner`. The route maps it to 403 with a message. Both unban templates' hints name the owner rule.
- [x] 4.2 Tests: `admin` unbanning a CSAM-origin ban → 403, nothing written; `owner` → unbanned; `admin` unbanning an admin-origin permanent ban → still allowed.

## 5. Own-status read

- [x] 5.1 `UserRow.bannedAt` (default null), selected by `JdbcUserRepository`.
- [x] 5.2 `AppealService.latestStatus`:
  - `superseded` → null;
  - while banned, a decided appeal is stale if approved, if the type differs, or if `banned_at` is after `created_at`;
  - replace the D5 `ponytail:` comment.

  Add a `ponytail:` comment on `submit` for the submit-vs-ban race ceiling.
- [x] 5.3 Tests:
  - a superseded appeal is never returned, banned or unbanned;
  - a same-type rejection before `banned_at` is hidden (re-suspension, and a permanent re-ban);
  - a same-type rejection after `banned_at` is returned;
  - a NULL `banned_at` keeps a same-type rejection;
  - route-level: suspend → appeal → escalate → `GET` returns `has_appeal = false` → `POST` returns 201 `permanent_ban`.

## 6. Sign-in

- [x] 6.1 `AuthRoutes` sign-in: a `deletedAt != null` check right after the lookup and before the ban branch → 404 `user_not_found`.
- [x] 6.2 Tests: a soft-deleted banned user → 404 with no `appeal_token` and no `refresh_tokens` row; a soft-deleted non-banned user → 404 with no token pair, no `refresh_tokens` row and no `login_events` row.

## 7. Verify, review, ship

- [x] 7.1 Gate green: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`.
- [x] 7.2 Four-lens review (general / security-and-invariant / OpenSpec / test-coverage, at most 2 sub-agents in flight). Apply findings; record `Review findings applied` in the PR body.
- [x] 7.3 Local E2E with before/after evidence. Admin: the CSAM chip, an admin 403 / owner approve, an escalation superseding the queue row. App: a suspended user appeals, gets escalated, and sees the form again.
- [x] 7.4 Staging branch deploy + smoke (operator go-ahead; restore `@smoketest_adi` after any ban test).
- [ ] 7.5 CI green (`ios-test` is a manual workflow since #638 and this change has no mobile diff); PR title and body current; archive.

## 8. Found-while

- [x] 8.1 Tick `4.5 CI green including ios-test` in `openspec/changes/archive/2026-12-06-mobile-permanent-ban-appeal/tasks.md`, because CI went green on #630 before its squash-merge (9/9 checks, `ios-test` included).
- [x] 8.2 `docs/02-Product.md` § Suspension vs Ban says a 7-day suspension "increments `token_version`". No suspend path does that: docs/06 and `applySuspendUserUpdate` both say only the CSAM handler bumps it. Drop the clause. The same wrong claim sits in the `core/data` `UserProfileReader` KDoc (suspension "bumps `token_version`"); correct it there too.
