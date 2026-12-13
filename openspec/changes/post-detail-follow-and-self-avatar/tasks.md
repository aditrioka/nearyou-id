## Preflight

**Human-required tasks** (routed through the orchestrator session, not the operator directly):

- [ ] P.1 Staging slot: a `deploy-staging.yml --ref post-detail-follow-and-self-avatar` branch deploy (runtime-impacting backend change, docs/11 § 5 DoD #4), then the stagingDebug check on the phone RRGL20CTDBM. Follow and unfollow are normal app-flow writes; the original follow state is restored afterwards.
- [ ] P.2 Phone unlock for the local E2E and the staging check (never entered by the agent).

**Cross-layer cohesion (docs/12)**: backend wire (`single-post-read`) + mobile (`mobile-post-detail`) ship together in this PR. Admin: not applicable (no admin surface reads a viewer-relative follow flag).

**Test mapping**: every ADDED/MODIFIED scenario maps to a task in § 2, § 4 or § 6.

## 1. Backend wire — `followedByViewer` (design D1)

- [ ] 1.1 `infra/supabase/.../SinglePostRepository.kt`: `SinglePostRow.followedByViewer: Boolean = false` + KDoc
- [ ] 1.2 `JdbcSinglePostRepository.findById`: `LEFT JOIN follows f ON f.follower_id = ? AND f.followee_id = p.author_id`, project `(f.follower_id IS NOT NULL) AS followed_by_viewer`, bind the viewer, map the column; comment block updated
- [ ] 1.3 `SinglePostRoutes.kt`: `SinglePostResponse.followedByViewer: Boolean = false` (bare camelCase); `PostReadService` maps it
- [ ] 1.4 `docs/05-Implementation.md` (the single-post-read block-target note) names the new field

## 2. Backend tests

- [ ] 2.1 `JdbcSinglePostRepositoryTest`: follower → true; non-follower → false; own post → false
- [ ] 2.2 `SinglePostRoutesTest`: the body carries `followedByViewer` true for a follower and false for a non-follower; the reply-parent read carries it too
- [ ] 2.3 `SinglePostResponseSerializationTest`: the camelCase `followedByViewer` key, no `followed_by_viewer`

## 3. Mobile data layer (design D7)

- [ ] 3.1 `post/SinglePostApiClient.kt`: `SinglePostDto.followedByViewer: Boolean? = null`; `PostEditFlow.kt` `PostRefreshOutcome.Loaded.followedByViewer: Boolean? = null`; `PostEditRepository` maps it
- [ ] 3.2 New `data/profile/SelfProfileCache.kt` (`SelfIdentity` + keyed `identityFor` + self-only `remember`)
- [ ] 3.3 `profile/ProfileRepository.kt`: write-through on a loaded self profile; `di/MobileModule.kt` binds the cache single and passes it
- [ ] 3.4 Tests: DTO decode (key present / absent), cache keyed read + self-only write, repository write-through

## 4. PostDetailViewModel (design D2–D5, D7)

- [ ] 4.1 Constructor gains `profileFlow: ProfileFlow` + `selfProfileCache: SelfProfileCache`; `PostDetailScreen` injects them
- [ ] 4.2 State: `followedByViewer: Boolean?`, `followInFlight`, `followVersion`, `followMessage: ProfileMessage?`, `selfIdentity: SelfIdentity?`; `PostDetailUiState` exposes `followToggle` (visible state) + `followMessage` + `selfIdentity`
- [ ] 4.3 `onToggleFollow()` (gates, synchronous claim + flip, `NonCancellable` write, `settle`), `onFollowMessageShown()`
- [ ] 4.4 `refreshPost()` applies `followedByViewer` only when no toggle is in flight and the version is unchanged; re-reads the self identity from the cache
- [ ] 4.5 Init: self identity from the cache, else one `loadProfile(selfId)`
- [ ] 4.6 `PostDetailViewModelTest` + `PostDetailUiStateTest` per the test requirement item 1

## 5. UI (design D6, D8)

- [ ] 5.1 Consult frame 7 render + annex (`dev/scripts/mockup-measure.sh dev/mockups/nearyou-screens-mockup.html 7`) and the `mobile-ui-foundation` checklist
- [ ] 5.2 Move `FollowToggle` to `ui/components/FollowToggle.kt`; `FollowListScreen` uses it (no behavior change)
- [ ] 5.3 `PostDetailHeader`: outer row = identity (weight 1f, profile tap target) + 12 dp + `FollowToggle` (test tag) when visible
- [ ] 5.4 `PostDetailComposer`: leading 32 dp decorative `LetterAvatar` (test tag) when the identity is known
- [ ] 5.5 `PostDetailScreen`: follow message snackbar via `ProfileMessage.resource()`
- [ ] 5.6 Spec scenario cleanup: the old "No follow button in the post header" / "The composer has no self-avatar" tests are replaced by the new ones

## 6. Screen + iOS tests

- [ ] 6.1 `PostDetailScreenTest` per the test requirement item 4 (Koin harness gains `ProfileFlow` + `SelfProfileCache`)
- [ ] 6.2 `PostDetailSourceGuardTest` still green (no literals, no composition launches)
- [ ] 6.3 `PostDetailFlowIosTest` harness gains the new bindings; stays green

## 7. Gates + verification

- [ ] 7.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest` green (orchestrator Gradle turn, `--no-daemon`)
- [ ] 7.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` green locally
- [ ] 7.3 Local E2E on the phone (dev flavor → local Ktor :8181): SEBELUM/SESUDAH evidence, never committed
- [ ] 7.4 Review: one general sub-agent lens; findings applied
- [ ] 7.5 Staging branch deploy + stagingDebug check (P.1); follow state restored
- [ ] 7.6 Archive: `openspec archive`, specs synced, PR body current
