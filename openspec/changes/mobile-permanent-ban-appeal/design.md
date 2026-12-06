## Context

The appeal loop shipped in four slices:

- `content-moderation-appeal`: the backend ban-exempt realm, the `appeals` ledger and `POST`/`GET /api/v1/appeals`.
- `mobile-appeal`: the sign-in entry and the appeal screen.
- `admin-appeal-review`: the `/admin/appeals` queue with approve/reject.
- `appeal-sign-in-ban-distinction`: the 403's `suspended_until` field and the suspension-vs-permanent copy split.

The last slice deliberately hid the appeal entry for a permanent ban, because #491 (the queue was not role-gated, so a moderator could approve a permanent-ban appeal and lift a ban that only owner/admin may lift) was still open. PR #513 closed #491: the whole `/admin/appeals` surface now requires `owner`/`admin`.

What exists today, verified against `origin/main` 25659b61:

| Layer | Permanent-ban appeal support | Where |
|---|---|---|
| Backend sign-in | Mints a `scope=appeal` token (current `token_version`, ≤1h) for every `is_banned` user, permanent included | `auth/routes/AuthRoutes.kt` ~:173-193 |
| Backend appeal realm | `AUTH_PROVIDER_APPEAL`: signature + `token_version` + soft-delete checks, ban gate relaxed; mounted **only** on `/api/v1/appeals` | `auth/AuthPlugin.kt`, `appeal/AppealRoutes.kt` |
| Scope confinement | The user realm rejects a `scope=appeal` token (`token_revoked`), so the appeal token reaches nothing else | `AuthPlugin.kt` ~:162-168 |
| Submission guards | Server-derived `action_type`; one pending per user (app check + partial-unique index); 5/day cap via `{scope:rate_appeal_day}:{user:…}`; 1000-code-point guard before DB + V34 CHECK backstop; shadow-ban no-leak envelope | `appeal/AppealService.kt`, `AppealRateLimiter.kt`, `ContentLengthGuard` |
| Backend test | `"permanently-banned user submits → 201, action_type='permanent_ban'"` | `AppealEndpointsTest.kt` ~:223 |
| Admin | Queue + approve/reject behind `AdminRoleGate.requireOwnerOrAdmin`; approve reuses the unban statement; the admin permanent-ban action is `POST /admin/users/{id}/ban` | `admin/routes/AdminAppealReviewRoute.kt` |
| Mobile | `SignInViewModel.toUiState()` gates `showAppealEntry` on `suspendedUntil != null`, which is the only blocker | `screens/auth/SignInViewModel.kt` ~:98 |

## Goals / Non-Goals

**Goals:**

- A permanently-banned user can open the in-app appeal form from the ban rejection (sign-in) screen and submit.
- The appeal lands in `/admin/appeals` and owner/admin can decide it.
- The permanent-ban copy stops promising a support path and points at the in-app appeal instead.

**Non-Goals:**

- No new endpoint, realm or carve-out: the existing ban-exempt appeal realm is the narrowest one possible. Adding a second path would widen the surface for no gain.
- No action-type-specific appeal screen copy. The screen is already action-agnostic, and the server owns `action_type`.
- No change to the appeal token TTL, the daily cap or the one-pending rule.
- No iOS-simulator verification. The staging push is Android-first, and CI `ios-test` is the iOS gate.

## Decisions

### D1: Show the entry for every banned sub-state, keep the banner copy split

`showAppealEntry` becomes `outcome is SignInOutcome.Banned`. `SignInErrorBanner.BANNED` / `SUSPENDED` stay distinct. A suspension and a permanent ban are different facts for the user: one has an end date, the other has none. The copy keeps saying which one applies, and only the recourse is now the same.

*Alternative considered:* a single merged "akun kamu dibatasi" banner. Rejected because it loses the end-date signal and needlessly churns the shipped suspension copy and its tests.

### D2: No backend carve-out change: the existing realm is already the narrowest safe one

The task asked whether the appeal endpoint sits behind the banned-user 403. It does not. `/api/v1/appeals` is mounted under `AUTH_PROVIDER_APPEAL`, which relaxes only the `is_banned` gate. Security review of reusing it for permanent bans:

- **Reach:** the appeal token is `scope=appeal`, which the user realm rejects. It opens exactly `POST`/`GET /api/v1/appeals` and nothing else. It also carries the current `token_version`, so a later revocation, such as the CSAM handler's bump, kills it.
- **Rate limit:** 5 submissions per user per day; `429` + `Retry-After`; canonical hash-tag key; `computeTTLToNextReset`.
- **One open appeal per ban:** at most one `pending` appeal per user. An application pre-check plus the `appeals_one_pending_per_user` partial-unique index catch the race and map it to `409`. After a rejection a new appeal is allowed, subject to the daily cap. That is the shipped `content-moderation-appeal` contract, identical for suspensions.
- **Content length:** the `ContentLengthGuard` caps text at 1000 code points before any DB work, and the V34 CHECK is the backstop. The client also caps input at 1000.
- **Spoofing:** `action_type` is derived server-side; a client value is ignored.
- **Decision authority:** approving a permanent-ban appeal lifts the ban, so it needs `owner`/`admin` (#491, PR #513). That matches the `admin-user-moderation` permanent-unban tier.

Nothing here changes. The mobile change only stops hiding an entry the backend already serves.

### D5: The own-status read scopes to the live action

Opening the entry first reads `GET /api/v1/appeals`, and a decided appeal renders a read-only outcome screen with no form. Before this change the read returned the user's most-recent appeal whatever ban it belonged to. A user whose earlier suspension appeal was approved, or rejected and then escalated, and who is now permanently banned, would land on that stale decision and could not appeal the live ban. The new entry would be a dead end for exactly the users it is meant for.

`AppealService.latestStatus` now skips, for a caller who is still `is_banned`, a decided appeal that provably belongs to an earlier action: an `approved` one (an approval lifts the ban, so a live ban is newer) or a `rejected` one whose `action_type` differs from the live one. The client then shows the form. A `pending` appeal is always returned, and a caller who is not banned still reads the decision (the post-approval `appeal_decided` path). This is one service function, no migration and no wire change, so it ships in this PR.

A same-type rejection stays ambiguous: a suspension that was appealed, rejected, lapsed, and then followed by a new suspension. A rejected permanent ban that was later lifted and re-imposed has the same problem. Telling those apart needs a ban-start timestamp, which is a migration. It is tracked in #632 (item 4) and not attempted here. Inferring the start time from `suspended_until` minus the hard-coded 7 days was rejected, because it breaks as soon as suspension lengths vary.

### D3: Safe-degrade still lands on the permanent sub-state, now with the entry

An absent or unparseable `suspended_until` (an older backend) still maps to `Banned(null)`, and that state now shows the entry. Showing it is safe: the server re-derives eligibility on submit, and a caller who is no longer banned gets `409 no_actionable_moderation`, which renders `AppealFormError.NotEligible` inline. No path can misroute an appeal into the wrong action type. On a backend older than the `suspended_until` field, a suspended user lands here too: they read the permanent copy, but unlike before they still reach the form, and the server files the appeal as a `suspension`.

### D4: Re-word `signin_error_banned` in place, remove the orphaned `appeal_contact_support`

`signin_error_banned` keeps its key (one call site: `SignInScreen.kt`). Its value changes from "…Hubungi support jika ini keliru." to "Akun kamu telah dinonaktifkan secara permanen. Kamu bisa mengajukan banding jika menurutmu ini keliru."

`appeal_contact_support` was the deferred-path copy, and no code reads it. With the deferral gone it would mislead a future reader, so it is deleted rather than left as dead copy.

## Standards conformance (docs/11)

- **§2.2 State management:** builds on the existing `SignInViewModel` (androidx `ViewModel` in commonMain, one `StateFlow<SignInScreenUiState>` via `stateIn(WhileSubscribed)`). The change is one derived-field expression and adds no new state holder.
- **§2.3 Navigation 3:** reuses the existing `SignInRoute` → `AppealRoute` `onOpenAppeal` callback in `AppEntryProvider`. No new NavKey.
- **§2.6 Data layer:** reuses `AppealRepository` / `AppealFlow` / `AppealSession` unchanged.
- **Copy:** `:shared:resources` CMP Resources only (critical invariant).
- **§2.7 Mobile testing:** `kotlin.test` VM tests in `commonTest` plus the Robolectric Compose screen test in `androidUnitTest`.
- **§3 Backend:** one service-layer change (D5) inside the existing `AppealService`, with no new route, repository or layer. **§3.6 Admin:** no code change; the admin frame 23 (Appeal Review) is already shipped and is verified by E2E.
- No deviation from the Pattern Registry, so no docs/11 amendment.

## Cross-layer scope (docs/12)

| Layer | State |
|---|---|
| Backend | Ships today: wire contract and `permanent_ban` acceptance (D2). Changed: the own-status read scopes to the live action (D5). |
| Admin | Ships today: `/admin/appeals` lists `action_type`; owner/admin approve/reject. No change; verified by local E2E. |
| Mobile | This change: the entry gate, the copy, and the tests. |

No layer is deferred.

## Risks / Trade-offs

- **Appeal volume from permanent bans, mostly bad-faith.** Bounded by one pending appeal per user and 5 per day, and reviewed only by owner/admin. A rejected appeal leaves the ban in place, and the user can see the rejection reason.
- **A CSAM-handler ban bumps `token_version`.** The appeal token is minted at sign-in with the *current* `token_version`, so a CSAM-banned user can still appeal. That is policy-neutral: the decision stays human (owner/admin), and docs/06 sets no "no appeal for CSAM" rule. A product decision to exclude CSAM bans would be a backend eligibility change and belongs in its own change. Tracked in #632 (item 2).
- **A pending suspension appeal survives an escalation to a permanent ban.** Approving it runs the unconditional unban, so it lifts the permanent ban under a `suspension` label. This predates this change; the fix needs a product decision on the stale appeal and an `admin-appeal-review` contract change, so it is tracked in #632 (item 1). D5 keeps returning the pending appeal, so the user sees its status rather than a form that would only 409.
- **Copy change on a shipped string.** One call site, covered by `SignInScreenTest`'s literal assertion, which is updated in the same PR.

## Migration Plan

No schema or wire change, so nothing to migrate. Rollback = revert the PR. The backend accepts permanent-ban appeals either way; reverting D5 only brings back the stale-decision read for a re-banned user.

## Open Questions

None.
