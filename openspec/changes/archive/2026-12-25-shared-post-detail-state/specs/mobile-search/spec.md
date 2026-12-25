## MODIFIED Requirements

### Requirement: A result tap opens PostDetailRoute hydrated from the by-id post read

A search result card SHALL be tappable. The tap SHALL go to the `SearchViewModel` (`onResultTap(hit)`), which resolves the post through the full `single-post-read` projection (`GET /api/v1/posts/{post_id}`) via `SearchFlow.resolvePostTarget(postId)` — the SAME by-id resolution the notification deep-link uses (the shared `PostTargetResolution` + `toPostDetailTarget()` mapping; no second resolver). While the read is in flight the tapped card SHALL show a small progress indicator (test tag `searchResultResolving`) — an action affordance on the tapped card (the `NotificationsScreen` row-resolving precedent), NOT a list load/refresh indicator, so it is outside the `mobile-design-system` "never two progress indicators" list-loading rule. A newer tap on a different card SHALL cancel and supersede an in-flight one (latest tap wins); a repeated tap on the card already resolving SHALL be ignored (the in-flight read is kept, not restarted). An in-flight resolution SHALL also be cancelled — and its card indicator cleared — when the query changes (an edit, a submit, a clear, or a retry starts a new search) and when the `SearchScreen` leaves composition (e.g. covered by the pushed detail, or another section opens), so a resolution never navigates to a post that is no longer on screen or opens a second detail after the viewer returns. While a resolved target is pending, further taps SHALL be ignored. A non-cancellation exception from the read SHALL be treated like `Unavailable` (the fallback below), never escape the ViewModel scope.

The resolved destination SHALL be exposed as a nullable, consumed-once `pendingNavTarget: PostDetailTarget?` on the ViewModel's `uiState` (docs/11 §2.2 one-shot-as-state; NO `Channel`/`SharedFlow`; the `NotificationsViewModel` naming — `pendingNavTarget` / `onNavConsumed()` / a resolving id). `SearchScreen` SHALL invoke the hoisted `onOpenPost(target)` with it and then clear it via `onNavConsumed()`, so recomposition or a configuration change never navigates twice. `SearchScreen` SHALL remain navigation-free; the host (the `appEntryProvider` call site) pushes `PostDetailRoute` onto the root back stack through the SAME `PostDetailTarget` → `PostDetailRoute` mapping the Home feed card tap uses.

- **Resolved** → the target carries the read's `postId`, `content`, `createdAtIso`, `authorUsername`, `authorDisplayName`, `cityName`, `likedByViewer`, `likeCount`, `replyCount`, and `imageUrl`, with `distanceM = null` (search has no spatial origin and the by-id projection carries no coordinates).
- **Unavailable** (any non-`200` incl. `404 post_not_found`, a transport failure, or a thrown read) → the target falls back to the hit's own fields (`postId`, `content`, `createdAtIso` = the hit's `createdAt`, `authorUsername`, `authorDisplayName`) with the documented defaults `cityName = ""`, `distanceM = null`, `likedByViewer = false`, `likeCount = null` (not known, so no number is shown), `replyCount = 0`, `imageUrl = null`, so a tap is never stranded by a transient failure. In this fallback the like toggle's initial state and the header reply count MAY be stale until the detail screen's own freshness read answers (`mobile-post-detail` § "The freshness read brings the like state, the counts and the image"), which also brings the image; the like endpoints are idempotent, so a stale-`false` initial state cannot corrupt server state.

The payload SHALL never carry `latitude`/`longitude` or the `author_id` UUID. This resolves GitHub issue [#255](https://github.com/aditrioka/nearyou-id/issues/255).

#### Scenario: Tapping a result pushes PostDetailRoute hydrated from the by-id read

- **GIVEN** the search surface with a loaded hit `p1` AND a `SearchFlow` whose `resolvePostTarget("p1")` returns `Resolved` with `cityName = "Jakarta Selatan"`, `likedByViewer = true`, `replyCount = 4`, `imageUrl = "https://img.example/p1.jpg"`
- **WHEN** the result card is tapped
- **THEN** exactly one `PostDetailRoute` is pushed (or one target delivered to the recording `onOpenPost`) carrying `postId = "p1"` AND `cityName = "Jakarta Selatan"`, `likedByViewer = true`, `replyCount = 4`, `imageUrl = "https://img.example/p1.jpg"`, `distanceM = null` AND no `latitude`/`longitude` and no author UUID

#### Scenario: An unavailable by-id read falls back to the hit payload with documented defaults

- **GIVEN** a loaded hit (`postId`, `content`, `createdAt`, `authorUsername`, `authorDisplayName`) AND `resolvePostTarget` returning `Unavailable`
- **WHEN** the result card is tapped
- **THEN** the delivered target carries the hit's `postId`/`content`/`createdAtIso`/`authorUsername`/`authorDisplayName` AND `cityName = ""`, `distanceM = null`, `likedByViewer = false`, `replyCount = 0`, `imageUrl = null`

#### Scenario: The tapped card shows a spinner while its read is in flight

- **GIVEN** a `resolvePostTarget` that has not returned yet
- **WHEN** a result card is tapped
- **THEN** that card renders the `searchResultResolving` progress indicator AND no navigation has happened yet

#### Scenario: A newer tap supersedes an in-flight resolution

- **GIVEN** a `resolvePostTarget` for `p1` still in flight
- **WHEN** the viewer taps `p2`, then `p1`'s read is released before `p2`'s completes
- **THEN** `p1`'s result is discarded AND exactly one target is ever delivered, and it is `p2`

#### Scenario: A double-tap on the resolving card keeps the in-flight read

- **GIVEN** a `resolvePostTarget` for `p1` still in flight after a tap
- **WHEN** the same `p1` card is tapped again
- **THEN** no second read is issued for `p1` AND the `p1` card still shows the resolving indicator

#### Scenario: A query change cancels an in-flight resolution

- **GIVEN** a `resolvePostTarget` for `p1` still in flight after a tap
- **WHEN** the viewer edits or clears the query, then the read completes
- **THEN** no target is delivered AND the resolving indicator is cleared

#### Scenario: A thrown by-id read falls back instead of crashing

- **GIVEN** a `resolvePostTarget` that throws a non-cancellation exception
- **WHEN** a result card is tapped
- **THEN** the fallback target (hit fields + documented defaults) is delivered AND no exception escapes the ViewModel

#### Scenario: The resolved target is consumed once

- **GIVEN** a resolved target delivered to `onOpenPost`
- **WHEN** the screen recomposes (or the ViewModel's `uiState` is re-collected)
- **THEN** `onOpenPost` was invoked exactly once (the pending target was cleared via `onNavConsumed()`)
