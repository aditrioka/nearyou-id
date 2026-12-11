## 1. Mobile — entry gate + copy

- [x] 1.1 `SignInViewModel.toUiState()`: `showAppealEntry = outcome is SignInOutcome.Banned` (both sub-states); refresh the KDoc/comments that say a permanent ban has no entry
- [x] 1.2 `SignInUiState.kt` (`SignInErrorBanner.BANNED` KDoc), `AuthRepository.kt` (`Banned` + safe-degrade KDoc), `SignInScreen.kt` (entry comment): drop the "support copy, no entry" wording
- [x] 1.3 `strings.xml`: re-word `signin_error_banned` to "Akun kamu telah dinonaktifkan secara permanen. Kamu bisa mengajukan banding jika menurutmu ini keliru."; delete the orphaned `appeal_contact_support`

## 2. Mobile — tests

- [x] 2.1 `SignInViewModelTest`: the permanent-ban test asserts the entry IS shown (BANNED banner, CTA disabled, no navigation); the absent-`suspended_until` safe-degrade path (`Banned(null)`) is the same VM input
- [x] 2.2 `SignInScreenTest`: update the `ERR_BANNED` literal; the permanent-ban screen test asserts the permanent copy + the "Ajukan banding" entry, and that tapping it invokes `onOpenAppeal` (scenario "Permanent ban surfaces the appeal entry")
- [x] 2.3 `SignInViewModelTest`: a permanent ban with no appeal token held, entry tapped → the banned outcome is consumed (scenario "Permanent-ban entry with no appeal token routes to re-sign-in", VM half)
- [x] 2.4 `AppealViewModelTest` / `AppealScreenTest`: the existing submit → pending, pending-on-entry and no-token/no-session redirect tests cover the action-agnostic appeal surface. Confirm each scenario in the "Permanent-ban appellants use the in-app appeal form" requirement maps to a named test; add any missing one (a `Pending(actionType = "permanent_ban")` status read renders the pending surface)
- [x] 2.5 `AuthRepositoryTest`: refresh the comments on the permanent / absent / unparseable `suspended_until` tests (behavior unchanged: they still map to `Banned(null)`)

## 3. Docs

- [x] 3.1 `docs/03-UX-Design.md` § Suspension UX: a permanent ban shows the re-worded `signin_error_banned` copy AND the in-app "Ajukan banding" entry

## 3a. Backend — own-status read scoped to the live action

- [x] 3a.1 `AppealService.latestStatus`: for a caller still `is_banned`, skip an `approved` latest appeal or a `rejected` one whose `action_type` differs from the live one (D5); `actionTypeOf` shared with `submit`
- [x] 3a.2 `AppealEndpointsTest`: re-banned after an approval → `has_appeal=false` and a new appeal is accepted; rejected suspension then escalated to permanent → `has_appeal=false`; rejected permanent-ban appeal under the same live ban → still returned
- [x] 3a.3 Deltas: `content-moderation-appeal` "Own-appeal-status read" and `auth-signin` "Banned user blocked at sign-in" (support-path wording)

## 4. Verification

- [x] 4.1 Gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` with fresh throwaway DB containers
- [x] 4.2 Mobile gate: `:mobile:app:ktlintCheck :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`
- [x] 4.3 Local E2E (verify-loop, Android, E2E slot from the parent session): permanently ban a test user via the local admin (`POST /admin/users/{id}/ban`) → the app's sign-in shows the permanent copy + "Ajukan banding" → submit → pending; re-open → pending on entry; `/admin/appeals` lists the appeal with `action_type = permanent_ban`. SEBELUM/SESUDAH evidence kept out of the repo
- [x] 4.4 Review per CLAUDE.md lens rules (moderation/auth path → four lenses in two waves of two)
- [x] 4.5 CI green including `ios-test`
- [x] 4.6 Staging smoke moved to post-merge (operator decision 2026-12-05: staging smokes run on the automatic `main` deploy so branch deploys do not clobber each other). The local E2E (4.3) exercised backend, admin and mobile together, including the D5 re-ban path.

## 5. Archive

- [x] 5.1 Hand-edit the `mobile-appeal` Purpose (permanent-ban appellants use the in-app form, no longer routed to support); grep `openspec/specs` for "TBD - created by archiving"
