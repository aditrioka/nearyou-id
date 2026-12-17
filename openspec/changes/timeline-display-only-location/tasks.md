## 1. Before code

- [ ] 1.1 Operator chooses the rollout (proposal.md, options A and B)
- [ ] 1.2 Capture the current responses and screens of Nearby, Following and Global from a local backend (synthetic data)
- [ ] 1.3 Tests first: `TimelineWireShapeTest` fails on the unchanged backend for all three timelines

## 2. Shared

- [ ] 2.1 `DistanceRenderer.roundMeters`; `render` formats its result (D2)
- [ ] 2.2 Tests: the rounded values, and the same text with and without rounding first over 0 to 100 km. They run on JVM, Android and iOS

## 3. Backend

- [ ] 3.1 Remove the coordinates from the three timeline queries and from `TimelineRow`; drop the placeholders in `JdbcProfilePostsRepository` (D1)
- [ ] 3.2 Remove them from the three response types; drop `withCoordinates` (D1)
- [ ] 3.3 `effectiveDistanceMeters` rounds the distance it lets through (D2)

## 4. Backend tests

- [ ] 4.1 `TimelineWireShapeTest` (database): exact key list for Nearby, Following and Global, for another author's post and the viewer's own (Nearby, Global), with and without the optional fields; `distanceM` below and above 5 km (D3)
- [ ] 4.2 `EffectiveDistanceMetersTest`: shown distances are rounded; hidden ones stay empty
- [ ] 4.3 `NearbyTimelineServiceTest`, `FollowingTimelineServiceTest`, `GlobalTimelineServiceTest`: replace the cases that expected coordinates or an exact distance
- [ ] 4.4 Hide distance: the existing author, viewer and ordering cases still pass, and a shown distance is rounded

## 5. Mobile

- [ ] 5.1 Remove the coordinates from `NearbyPostDto`, `FollowingPostDto` and `GlobalPostDto`; update the comments that describe them
- [ ] 5.2 Client tests: each DTO parses the new shape, parses a body that still carries coordinates, and declares no coordinate field
- [ ] 5.3 Update the remaining fixtures and the three card tests

## 6. Docs

- [ ] 6.1 `docs/05`: the three timeline queries and § Distance Floor + Rounding; `docs/01`: distance rendering
- [ ] 6.2 Correct comments in code and scripts that still describe the removed fields

## 7. Verify and ship

- [ ] 7.1 Local gate on fresh containers (docs/13 §5), including the three Android variants and the iOS tests and framework link
- [ ] 7.2 Four-lens review and one regression scan; the review line is in the PR body
- [ ] 7.3 Local end-to-end check on Android and iOS: the three tabs and a post opened from each look the same as before; responses captured before and after
- [ ] 7.4 Archive on the same PR; the hub merges after green CI
