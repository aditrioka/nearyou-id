## 1. Before code

- [x] 1.1 Operator chose the rollout: option A, 2026-12-17 (proposal.md)
- [x] 1.2 Capture the current responses and screens of Nearby, Following and Global from a local backend (synthetic data)
- [x] 1.3 Tests first: the updated cases of group 4 fail on the unchanged backend for all three timelines

## 2. Shared

- [x] 2.1 `DistanceRenderer.roundMeters`; `render` formats its result (D2)
- [x] 2.2 Tests: the rounded values, and the same text with and without rounding first over 0 to 100 km. They live in `shared/distance/src/commonTest` (`kotlin.test`), so they run on JVM, Android and iOS

## 3. Backend

- [x] 3.1 Remove the coordinates from the three timeline queries and from `TimelineRow`; drop the placeholders in `JdbcProfilePostsRepository` (D1)
- [x] 3.2 Remove them from the three response types; drop `withCoordinates` (D1)
- [x] 3.3 `effectiveDistanceMeters` rounds the distance it lets through (D2)

## 4. Backend tests

- [x] 4.1 `NearbyTimelineServiceTest`, `FollowingTimelineServiceTest`, `GlobalTimelineServiceTest`: the exact key list loses the coordinates, and is also checked on the viewer's own post (Nearby, Global) and on an edited post; `ImageUrlSurfacingTest` checks it on a post with an image (D3)
- [x] 4.2 `EffectiveDistanceMetersTest`: shown distances are rounded; hidden ones stay empty
- [x] 4.3 `NearbyTimelineServiceTest`: posts about 1.2, 7.4 and 7.6 km away return exactly `5000.0`, `7000.0` and `8000.0`
- [x] 4.4 Hide distance: rewrite the two cases that expected raw meters ("both sides off", "a sub-5km post") to expect exactly `5000.0`; the other cases stay as they are

## 5. Mobile

- [x] 5.1 Remove the coordinates from `NearbyPostDto`, `FollowingPostDto` and `GlobalPostDto`; update the comments that describe them
- [x] 5.2 Client tests: each DTO parses the new shape, parses a body that still carries coordinates, and declares no coordinate field
- [x] 5.3 Update the remaining fixtures. Remove the "no latitude in the projection" checks whose input no longer exists (the four UI-state tests and the three screen tests); their author-id checks stay

## 6. Docs

- [x] 6.1 `docs/05`: the three timeline queries, § Query Rules (the 5 km floor is applied before sending) and § Distance Floor + Rounding; `docs/01`: distance rendering
- [x] 6.2 Correct comments in code and scripts that still describe the removed fields
- [ ] 6.3 At archive, correct the Purpose paragraphs that describe the old fields (`mobile-following-timeline`, `single-post-read`, `profile-post-lists`, `post-creation`, `distance-rendering`, and any other the search finds); requirement deltas do not change them

## 7. Verify and ship

- [ ] 7.1 Local gate on fresh containers (docs/13 §5), including the three Android variants, the iOS tests and framework link, and `:shared:distance:iosSimulatorArm64Test`
- [ ] 7.2 Four-lens review and one regression scan; the review line is in the PR body
- [ ] 7.3 Local end-to-end check on Android and iOS: the three tabs and a post opened from each look the same as before; responses captured before and after
- [ ] 7.4 Archive on the same PR; the hub merges after green CI
