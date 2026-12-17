## Why

The signed-in timelines send more location data than the app shows. Nearby, Following and Global return each post's `latitude` and `longitude`, which no screen uses, and Nearby returns an exact distance that the app rounds to whole kilometres before showing it. The guest feed, the profile post lists, post detail and the chat card already send only what they show.

## What Changes

- **BREAKING:** Nearby, Following and Global no longer send `latitude` and `longitude`. The queries stop reading them, so there is nothing left to send by accident.
- **Nearby sends the distance the app shows.** `distanceM` keeps its name, type and unit, but now holds whole kilometres in meters, never below `5000.0`. The rule is the one in `:shared:distance`; the app keeps using it, and the text on screen does not change.
- **Hide distance** still leaves `distanceM` out.
- **Mobile:** the three timeline DTOs no longer declare the coordinates, on Android and iOS.
- **Tests:** every timeline response is checked against the exact list of allowed keys, and the distance against the rounding rule. An extra key or an unrounded distance fails the build.

No migration, no new route, no new string, no visual change.

### Rollout: option A (operator decision, 2026-12-17)

App builds installed before this change require both coordinates in Nearby and Following. Without them those two tabs show the load error until the app is updated. Global keeps working in builds from 2026-12-09 or later (#629); older builds lose it too. The profile lists and everything else keep working. The app has no forced-update prompt yet. It is pre-launch, and staging has only test users.

- **A. Stop sending the fields at once and reinstall the test builds (chosen).** One PR, done.
- **B. Two steps.** Ship the mobile half first, replace the test builds, then remove the fields in a second PR. No build breaks, but the fields stay until the second PR.

Both options end in the same state. A new app build works with the old and the new server.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `nearby-timeline`: no coordinates; `distanceM` is the shown distance; the query does not select coordinates.
- `following-timeline`, `global-timeline`: no coordinates; the queries do not read the post's location at all.
- `distance-rendering`: the rounding rule gets its own function, `DistanceRenderer.roundMeters`, which `render` uses.
- `hide-distance`: a distance that is shown is rounded before it is sent.
- `coordinate-jitter`: read paths return no coordinates; the sentences that described the old fields are corrected.
- `observability-otel-foundation`: one reason that referred to the old fields is corrected; the rule is unchanged.
- `profile-post-lists`: the wording follows the new shared element shape; behaviour unchanged.
- `mobile-nearby-timeline`, `mobile-following-timeline`, `mobile-global-timeline`, `mobile-profile-post-tabs`: the DTOs declare no coordinates.

## Impact

- **Shared:** `DistanceRenderer` gains `roundMeters`.
- **Backend:** `TimelineRoutes`, `NearbyTimelineService`, `ProfilePostsRoutes`, `TimelineRow` and its four repositories. Mostly deletions.
- **Mobile:** three DTOs and their test fixtures. No screen changes.
- **Admin:** none. It does not use these responses.
- **Docs:** `docs/05` (the three timeline queries, § Query Rules, § Distance Floor), `docs/01` (distance rendering), one line each in `docs/02` and `docs/08`.
- **Unchanged:** `POST /api/v1/posts` still returns the author's own input (`design.md` D4), and the data export still contains the user's own locations.
