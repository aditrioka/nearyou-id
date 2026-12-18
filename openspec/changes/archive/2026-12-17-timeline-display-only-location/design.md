## Context

`TimelineRoutes.kt` maps one shared row type, `TimelineRow`, to three response types. Coordinates are read by the three timeline queries (`ST_Y` / `ST_X` on `display_location`), carried in `TimelineRow`, and sent by Nearby, Following and Global. The profile lists and the guest feed reuse parts of this code and leave the coordinates out with a `withCoordinates = false` flag or a separate type.

The app never shows coordinates. It shows a distance only on Nearby cards, through `DistanceRenderer.render`: at least 5 km, then rounded to whole kilometres.

## Goals / Non-Goals

**Goals**

- A timeline response holds the fields the app shows and the ids it needs, nothing more.
- The text on every card stays exactly the same.
- One rounding rule, used by the server and the app.
- A test that fails when a field is added without a decision.

**Non-Goals**

- Changing how posts are located, blurred, filtered or ordered.
- Any visual change.

## Cross-layer scope

| Layer | Change |
|---|---|
| Shared | `DistanceRenderer.roundMeters` |
| Backend | Three queries, `TimelineRow`, the response types |
| Mobile | Three DTOs; same source for Android and iOS |
| Admin | None. It does not use these responses |

No layer is deferred. The change uses the existing patterns in `docs/11` and adds none.

## Decisions

### D1. Remove the coordinates from the query to the response

`latitude` and `longitude` leave the three queries, `TimelineRow` and the response types. The `withCoordinates` flag and the `0.0` placeholders in the profile repository go too, because nothing needs them any more. Following and Global then do not read `display_location` at all. Nearby still uses it for the radius filter and the distance.

Alternative: pass `withCoordinates = false` everywhere. Smaller, but the values would still be read and carried one step away from the response, for no user.

### D2. The server rounds with the app's own rule

`DistanceRenderer.roundMeters` holds the rule and `render` formats its result. The backend calls it in `effectiveDistanceMeters`, the one function that already decides whether a distance is sent at all. A distance is therefore either left out or rounded.

`distanceM` stays a number in meters. Rounding an already rounded distance changes nothing, so the app can keep calling `render`, and a card shows the same text from an old or a new server.

Alternative: send the finished text ("7km"). Rejected, because it would put display text in the API and break installed builds that read a number.

### D3. The test lists what is allowed

The tests compare each post object with the full list of allowed keys instead of searching for forbidden ones. The three existing service tests already do this for a plain post by another author, on the raw JSON. They get the new list, and the same check for the viewer's own post (Nearby, Global) and for a post with the optional fields. A new field then needs a deliberate change to the list. The distance is checked below 5 km and above it.

### D4. Creating a post still returns the author's own input

`POST /api/v1/posts` answers with the `latitude` and `longitude` the author just sent. This stays:

- The response goes only to the author and repeats the request, so nobody learns anything new.
- `post-creation` pins the exact set of keys, and the app ignores both.
- It is not a read of a post. No other post response returns these values; only the author's own data export does (D5).

### D5. Other responses

Checked in the code; none needs a change.

| Response | Location fields |
|---|---|
| Guest Global feed | City name |
| Profile post list, liked list | City name |
| Post detail | City name. `distanceM` exists in the type and is always empty |
| Post edit history, replies | None |
| Search | None |
| Notifications and push | None |
| Chat and shared post card | City name |
| Admin panel | Whether an edit changed the location (yes or no) |
| Data export | The user's own exact locations. Stays: it is their own data |

### D6. Rollout

The two options are in `proposal.md`. Checked in the code:

- `NearbyPostDto` and `FollowingPostDto` in the app declare both coordinates without a default, so a response without them cannot be decoded, and the tab shows its load error.
- `GlobalPostDto` has allowed them to be missing since #629 (2026-12-09). In an older build Global fails the same way.
- The app ignores unknown keys, so a new build works with a server that still sends them.
- A forced update is planned (`force_update_min_version` in `docs/05`) but not built, so an old build cannot ask the user to update.

Merging to `main` deploys the backend to staging. With option A, the new builds should be installed right after the merge.

## Risks / Trade-offs

- **Old builds lose Nearby and Following** → option A reinstalls the test builds; option B avoids it with a second PR.
- **A future feature needs a post's position, such as a map** → it adds the field with its own decision. The key list in the test makes that visible.
- **A card could show a different number at a rounding edge** → both sides use the same function, and a test compares the text before and after rounding over the whole range.
