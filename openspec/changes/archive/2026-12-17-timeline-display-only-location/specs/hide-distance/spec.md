## MODIFIED Requirements

### Requirement: Hide-distance symmetrically suppresses the Nearby distance number

On the Nearby feed (`GET /api/v1/timeline/nearby`), the per-post distance number SHALL be suppressed for a (post-author, viewer) pair if and only if the **author's** preference is effective OR the **viewer's** preference is effective (the rule is symmetric: an author who hides loses distance display to all viewers; a viewer who hides loses distance display on every post they see). Suppression affects the distance **number only** — the `city_name` field, the global 5km distance floor, the radius filter, and the `(created_at DESC, id DESC)` time ordering are all unaffected (so suppression leaks no ordering signal). This rule applies identically on both Nearby query arms (the visible arm and the self arm per `shadow-ban-feed-self-visibility`); on the self arm author == viewer, so the two terms coincide.

#### Scenario: Author-on hides distance for every viewer
- **WHEN** post author A has an effective hide-distance preference AND viewer V (no preference) sees A's post in their Nearby feed
- **THEN** the distance number for A's post is suppressed for V AND the post's `city_name` is still present

#### Scenario: Viewer-on hides distance on every post the viewer sees
- **WHEN** viewer V has an effective hide-distance preference AND sees posts by authors who have NO preference
- **THEN** the distance number is suppressed on every post in V's Nearby feed

#### Scenario: Both off — distance is shown
- **WHEN** neither the author nor the viewer has an effective hide-distance preference
- **THEN** the post's distance number is present (the shown distance in meters, per `nearby-timeline`)

#### Scenario: Ordering and radius filter are unaffected by suppression
- **WHEN** a viewer with an effective hide-distance preference loads Nearby AND the same viewer loads Nearby with the preference off
- **THEN** the set of posts and their `(created_at DESC, id DESC)` order are identical across both loads (only the presence of the distance number differs)

#### Scenario: The 5km floor still applies to a shown distance
- **WHEN** a distance number is NOT suppressed AND the fuzzed distance is below 5km
- **THEN** the response carries `distanceM = 5000.0` AND the app renders "5km" (the `distance-rendering` floor, applied before the number is sent)

### Requirement: Suppression omits the distance from the wire server-side; the shared renderer stays pure

When the symmetric rule suppresses a Nearby post's distance, the backend SHALL omit the `distanceM` field from that post's response object (the number MUST NOT be sent and hidden only on the client). The shared `:shared:distance` `DistanceRenderer.render(Double): String` SHALL remain a pure formatter — it is NOT given a "hidden" mode; the suppression is a field-omission decision upstream of rendering. The same backend function that decides the omission SHALL round the number it lets through (`DistanceRenderer.roundMeters`), so no unrounded distance can reach the response.

#### Scenario: Suppressed distance is absent on the wire
- **WHEN** a Nearby post's distance is suppressed for the requesting viewer
- **THEN** that post's response object contains no `distanceM` key (omitted via the app-wide `explicitNulls = false`) — neither a number nor `null`

#### Scenario: DistanceRenderer.render signature is unchanged
- **WHEN** `DistanceRenderer.render` is referenced from `:shared:distance`
- **THEN** its signature remains `(Double) -> String` with no hidden/visibility parameter
