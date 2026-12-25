# mobile-follow-lists Specification

## Purpose
The `mobile-follow-lists` capability is the `:mobile:app` follower/following member-list surface — the tappable consumer of the profile screen's follower/following counts (`mobile-profile`). It ships `FollowListScreen`: a single root-stack overlay with **Pengikut** / **Mengikuti** tabs over a `HorizontalPager`, reached via `FollowListRoute(userId, initialTab)`, rendering keyset-paginated rows from `GET /api/v1/users/{id}/followers` + `/following` (`follow-system`, enriched with embedded profile summaries by `social-list-profile-summaries` and with the viewer-relative `followedByViewer` / `isSelf` by `mobile-follow-list-inline-follow`). Each row reuses the `mobile-post-card` identity treatment (letter avatar + display name + `@handle` + Premium badge) and taps through to `ProfileRoute`. Hidden members (shadow-banned / soft-deleted / viewer-blocked) are excluded server-side, so the lists render only visible rows with no `akun_dihapus` placeholder. Every non-self row carries an inline optimistic "Ikuti" / "Mengikuti" toggle that reuses the profile's follow semantics through `ProfileFlow` (one shared settlement mapping), and returning from a row's profile silently re-reads that one row (patched, or dropped when it no longer resolves).
## Requirements
### Requirement: FollowListScreen renders a tabbed Pengikut / Mengikuti surface

The mobile app SHALL ship a composable `FollowListScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/followlist/FollowListScreen.kt`) that renders, under `NearYouTheme` (light/dark), a **single screen with two tabs** — **Pengikut** (followers) and **Mengikuti** (following) — as a 48 dp tab row (text-only, the look of the feed tabs per `mobile-design-system`: an underline indicator as wide as its label; NO icon, NO dot) whose body is a **swipeable `HorizontalPager`** synced to the tab row (the shipped Home feed-tabs idiom). Each pager page hosts the paginated member list for its side (`mobile-post-card`-style identity rows, per § "FollowList rows render the embedded profile summary and tap through to ProfileRoute"). The screen is a **root-stack overlay** reached via `FollowListRoute` (per § "FollowListRoute is a serializable NavKey carrying userId and initialTab"): it owns a `NearYouTopBar` with a back arrow (`cta_back`, icon only) and it is NOT an inset-free shell section. The bar's title SHALL be the display name of the user whose lists are shown, read once through `ProfileFlow.loadProfile(userId)` when the screen opens; until that read answers, and when it fails, the bar SHALL have no title, and the lists SHALL NOT wait for it. No hardcoded UI string literal SHALL appear in the screen source.

#### Scenario: Screen renders two labelled feed tabs over a pager

- **WHEN** `FollowListScreen` is composed under `NearYouTheme` (with fakes for both lists)
- **THEN** the tree contains a tab row with exactly two selectable text-only tabs whose labels resolve from `stringResource` (Pengikut / Mengikuti) AND a `HorizontalPager` body, AND a back affordance in the overlay's own top bar

#### Scenario: Swiping the pager moves the selected tab and vice versa

- **GIVEN** `FollowListScreen` composed with the Pengikut tab selected
- **WHEN** the pager is swiped to the second page (and separately, when the Mengikuti tab is activated)
- **THEN** the selected tab and the visible page stay in sync (swiping selects Mengikuti; tapping Mengikuti scrolls the pager to its page)

#### Scenario: The bar names the owner of the lists

- **GIVEN** `loadProfile(userId)` answers a profile named "Sari Uji"
- **WHEN** the follow lists of that user are shown
- **THEN** the top bar's title is "Sari Uji"

#### Scenario: A failed name read leaves the lists alone

- **GIVEN** `loadProfile(userId)` answers `NetworkError` AND the followers read answers one row
- **WHEN** the screen is shown
- **THEN** the row is shown AND the bar has a back arrow and no title AND no message is shown

### Requirement: FollowListRoute is a serializable NavKey carrying userId and initialTab

The change SHALL introduce a `FollowListRoute` `NavKey` (in `screens/routing/NavKeys.kt`) carrying exactly `userId: String` and `initialTab` (an enum or boolean distinguishing Followers vs Following). It SHALL be `@Serializable` AND registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (so the back stack is saveable on Kotlin/Native per `mobile-app-scaffold`). `FollowListRoute` MUST NOT declare any `latitude`/`longitude` (or other raw-coordinate) property and MUST NOT carry any token. The `userId` SHALL be used only as the API path param and SHALL NOT be rendered as a UI string. `FollowListRoute` SHALL be mapped to `FollowListScreen` in `appEntryProvider` and pushed onto the **root** back stack by the `mobile-home-tab-host` mechanism (the same path `ProfileRoute` uses).

#### Scenario: FollowListRoute declares only userId and initialTab, no coordinates or token

- **WHEN** inspecting the `FollowListRoute` declaration
- **THEN** it declares `userId` and `initialTab` AND declares NO `latitude`/`longitude` (or any raw-coordinate) property AND no token property

#### Scenario: FollowListRoute round-trips through the polymorphic serializer

- **GIVEN** a `FollowListRoute("11111111-1111-1111-1111-111111111111", initialTab = Followers)`
- **WHEN** it is serialized + deserialized via the `navSavedStateConfiguration` polymorphic `SerializersModule` (the iOS saved-state path)
- **THEN** decoding succeeds and yields an equal `FollowListRoute`, with no `SerializationException`

#### Scenario: initialTab selects the opening tab

- **GIVEN** the screen opened via `FollowListRoute(userId, initialTab = Following)`, and separately via `initialTab = Followers`
- **THEN** the first opens with the Mengikuti tab/page selected AND the second opens with the Pengikut tab/page selected

### Requirement: FollowListApiClient parses the SHIPPED camelCase list wire

`FollowListApiClient` (in `mobile/app/src/commonMain/kotlin/id/nearyou/app/followlist/`) SHALL issue `GET /api/v1/users/{user_id}/followers?cursor=` and `GET /api/v1/users/{user_id}/following?cursor=` and parse a `@Serializable` page DTO whose field names match the SHIPPED backend serialization in `follow-system` (`FollowRoutes.kt`), NOT a stale snake_case spec example. The page DTO SHALL be `{ users: List<FollowListUser>, nextCursor: String? }` and each `FollowListUser` SHALL be **bare camelCase**: `userId: String`, `username: String`, `displayName: String`, `isPremium: Boolean`, `followedByViewer: Boolean`, `isSelf: Boolean`, `createdAt: String`. `followedByViewer` / `isSelf` are the calling viewer's relation to the row user (`follow-system`) and are REQUIRED on the wire (no client default — a missing field is a contract failure, not "not followed"). `nextCursor` MUST be nullable-with-default (`null` on the last page; the app-wide `Json { explicitNulls = false }` omits it when null, so an absent key MUST decode to `null`, not throw). The Bearer `Authorization` header is attached by the shipped `HttpClient` `Auth` plugin (this capability MUST NOT reimplement token attachment); NO `X-Session-Id` header (these reads are not per-session soft-capped). `CancellationException` MUST be rethrown, never mapped to a failure.

#### Scenario: Parses the shipped camelCase page wire

- **GIVEN** a MockEngine returning `200` with `{ "users": [ { "userId": "...", "username": "raka.jkt", "displayName": "Raka Pratama", "isPremium": false, "followedByViewer": true, "isSelf": false, "createdAt": "2026-06-01T00:00:00Z" } ], "nextCursor": "eyJjIjoi..." }`
- **WHEN** the body is parsed
- **THEN** parsing succeeds AND the row has `username = "raka.jkt"`, `displayName = "Raka Pratama"`, `isPremium = false`, `followedByViewer = true`, `isSelf = false` AND `nextCursor` is the non-null cursor string

#### Scenario: A row missing the viewer-relative fields is a contract failure

- **GIVEN** a `200` body whose row omits `followedByViewer` / `isSelf` (a pre-change backend)
- **WHEN** the list is loaded through the repository
- **THEN** the outcome is the retryable `FollowListOutcome.NetworkError` (never a silent `followedByViewer = false` that would render a wrong "Ikuti")

#### Scenario: Omitted nextCursor decodes to null (last page)

- **GIVEN** a `200` body with a `users` array and no `nextCursor` key
- **WHEN** the body is parsed
- **THEN** parsing succeeds with `nextCursor = null` (no `SerializationException`)

#### Scenario: snake_case body does not bind (negative guard)

- **GIVEN** a `200` body using snake_case `user_id` / `display_name` / `is_premium` / `next_cursor` (a stale-spec JSON shape, NOT the shipped wire)
- **WHEN** the body is parsed into the page DTO
- **THEN** the camelCase fields are NOT populated from the snake_case keys (the casing-drift trap is guarded, per the PR #128 / `mobile-timeline-card-redesign` precedent)

### Requirement: The list read maps to a sealed FollowListOutcome with a constant not-found

`FollowListRepository` (behind a `FollowListFlow` seam) SHALL map each list read to a sealed `FollowListOutcome`: `Loaded(users, nextCursor)` (200), `NotFound` (404 `user_not_found`), and `NetworkError` (5xx / transport / parse failure, AND the unreachable-from-UI `400 invalid_cursor`). The `404 user_not_found` body is **constant and byte-identical** across unknown / shadow-banned / soft-deleted / blocked-either-direction targets (`follow-system` § profile-target resolution) — the repository MUST map all of them to the SINGLE `NotFound` member and MUST NOT attempt to distinguish the cause. The mapping SHALL have no generic `else`/wildcard branch; `401` is delegated to the `Auth` plugin; `CancellationException` is rethrown. A `400 invalid_cursor` is unreachable from the UI (the screen only replays a `nextCursor` it received from the wire) but, if returned, maps to `NetworkError` (a non-actionable failure), NOT a separate state.

#### Scenario: 404 maps to the single NotFound outcome regardless of cause

- **GIVEN** a MockEngine returning `404` with `{ "error": { "code": "user_not_found" } }`
- **WHEN** `loadFollowers(userId)` (and `loadFollowing(userId)`) run
- **THEN** the outcome is `FollowListOutcome.NotFound` (the same member for every 404 cause — no direction hint, no per-cause branch)

#### Scenario: 5xx, transport, and invalid_cursor map to NetworkError; cancellation rethrows

- **WHEN** the read returns `503`, again when the transport throws an `IOException`, and again when it returns `400 invalid_cursor`
- **THEN** all three map to `FollowListOutcome.NetworkError` AND a thrown `CancellationException` is rethrown, NOT mapped to `NetworkError`

#### Scenario: Both tabs map to NotFound when the shared target is gone

- **GIVEN** the profile target became unresolvable (blocked / soft-deleted / shadow-banned) after the screen opened, so both endpoints answer the constant `404 user_not_found`
- **WHEN** the initial tab loads and then the other tab is revealed
- **THEN** both tabs map to the single `NotFound` state (the constant 404 is target-consistent across tabs; no per-tab and no per-cause divergence)

### Requirement: Each tab paginates by keyset cursor with load-more on scroll-to-end

Each tab SHALL request its first page on first display (no `cursor`), then append subsequent pages by passing the prior page's `nextCursor` as the `cursor` query param when the list is scrolled near its end, stopping when `nextCursor` is `null` (the last page). The per-page cap is the backend's 30; the client MUST NOT assume a different size. A load-more request MUST NOT be issued while one is already in flight for that tab, and MUST NOT be re-issued once `nextCursor` is `null`. Each tab fetches independently (the initial tab fetches immediately; the other tab fetches on first reveal) and retains its own loaded pages across tab switches / pager swipes for the lifetime of the screen.

#### Scenario: Load-more appends the next page and stops at the end

- **GIVEN** a tab whose first page returns 30 rows and a non-null `nextCursor`, and whose second page returns 10 rows and a `null` `nextCursor`
- **WHEN** the list is scrolled to its end twice
- **THEN** after the first scroll the second page is requested with `cursor = <first nextCursor>` and its rows are appended (40 total) AND after reaching the null `nextCursor` no further page request is issued

#### Scenario: No duplicate in-flight load-more

- **GIVEN** a tab with a load-more request in flight
- **WHEN** another scroll-to-end occurs before it resolves
- **THEN** no second concurrent request for the same cursor is issued

#### Scenario: Single-page list offers no load-more

- **GIVEN** a tab whose first page returns fewer than 30 rows and a `null` `nextCursor`
- **WHEN** the list is scrolled to its end
- **THEN** the load-more affordance is never offered AND no second page request is issued

### Requirement: A pure Compose-free FollowListUiState projection

The mobile app SHALL model each tab's state as a Compose-free `FollowListUiState` (a `data class` or sealed type) produced by a **pure** projection function mapping the `FollowListOutcome` (+ an `isInitialLoad` flag, an `isRefreshing` flag, the accumulated rows, and the current `nextCursor`) to the rendered state — mirroring `NearbyTimelineUiState` / `ProfileUiState` — so the mapping is deterministically unit-testable in commonTest without composing UI. Initial-load vs refresh SHALL be **separate fields** (per `mobile-design-system`): `isInitialLoad = true` with no rows maps to a loading/skeleton state; a `Loaded` with zero rows maps to an empty state; a `Loaded` with rows maps to a content state carrying the rows + a load-more affordance gated on a non-null `nextCursor`; a `NotFound` maps to a not-found state; a `NetworkError` **with no prior rows** maps to a full-screen error state with a retry control; a `NetworkError` that occurs **during load-more (prior rows already present)** MUST retain the content state with its loaded rows and surface a **non-blocking, retryable load-more-failed affordance** (e.g. a footer), and MUST NOT discard the loaded rows to a full-screen error. The projection MUST carry no PII beyond the display fields rendered (no raw coordinates; the row `userId` is carried only as the navigation key, never as rendered text).

#### Scenario: Initial load maps to loading; empty Loaded maps to empty; NotFound maps to not-found

- **WHEN** the projection runs with `isInitialLoad = true` and no rows, then with a `Loaded` of zero rows, then with a `NotFound` outcome
- **THEN** the first yields a loading state, the second yields an empty state, and the third yields a not-found state (a single not-found state, no per-cause variation)

#### Scenario: Loaded with rows carries the rows and a cursor-gated load-more

- **WHEN** the projection runs with a `Loaded` of 30 rows and a non-null `nextCursor`, and again with a `null` `nextCursor`
- **THEN** both yield a content state listing the rows AND the load-more affordance is enabled only when `nextCursor` is non-null

#### Scenario: Load-more failure retains the already-loaded rows

- **GIVEN** a tab showing a loaded page of rows (prior rows present)
- **WHEN** the load-more request for the next page fails with a `NetworkError`
- **THEN** the projection yields a content state still listing the already-loaded rows AND a non-blocking, retryable load-more-failed affordance — NOT a full-screen error that discards the loaded rows

### Requirement: FollowList tabs honor the canonical list loading and refresh pattern

Each tab SHALL follow the canonical list loading/refresh contract (`mobile-design-system` / `docs/03-UX-Design.md` § "Canonical list loading and refresh pattern"): on **initial load** (no rows yet) a skeleton/placeholder with at most one in-content indicator and NO pull-to-refresh spinner; on **refresh** of existing content a `PullToRefreshBox` indicator over the **retained** row list (the scrollable stays mounted, the in-content initial-load indicator is NOT shown); the **empty / not-found / error** states are each drawn by the shared list-state kit (`mobile-design-system` § "List states share one centered look"), centered, inside a scrollable container (a single-item `LazyColumn`) so the pull-to-refresh gesture is recognized from them too, and a refresh from a non-content state does not flip back to the initial-load skeleton. The empty states SHALL show the "add person" icon in its circle and SHALL use distinct copy: an empty followers tab renders the "no followers yet" message and an empty following tab renders the "not following anyone yet" message (both `stringResource`).

#### Scenario: Initial load shows a skeleton, not the pull-to-refresh spinner

- **GIVEN** a tab in its initial load with no rows yet
- **THEN** a skeleton/placeholder with a single in-content indicator is shown AND the `PullToRefreshBox` spinner is NOT shown

#### Scenario: Refresh shows the spinner over retained rows

- **GIVEN** a tab already showing a loaded row list
- **WHEN** a pull-to-refresh is triggered
- **THEN** the `PullToRefreshBox` indicator shows over the retained rows (the list stays mounted) AND no second in-content initial-load indicator appears

#### Scenario: Distinct empty copy per tab

- **WHEN** the followers tab loads zero rows, and the following tab loads zero rows
- **THEN** the followers empty state renders the "no followers yet" copy AND the following empty state renders the "not following anyone yet" copy (each via `stringResource`)

#### Scenario: Refresh from a non-content state does not flip to the skeleton

- **GIVEN** a tab in its empty state (and separately, in its error state)
- **WHEN** a pull-to-refresh is triggered from that state
- **THEN** the state's scrollable container stays mounted and the initial-load skeleton is NOT shown (the refresh drives `isRefreshing`, never `isInitialLoad`), and the state is retained until the refresh resolves

### Requirement: FollowList rows render the embedded profile summary and tap through to ProfileRoute

Each list row SHALL render the embedded profile summary using the identity treatment **reused** from `mobile-post-card` / `mobile-profile` (so it cannot drift): the **letter avatar + deterministic-color mapping**, the **display name**, the **`@username` handle** via the shared `stringResource` handle format, and an actively-**Premium badge** when `isPremium = true` (an M3 icon carrying a `stringResource` **content description** — the badge is conveyed by the icon shape + its accessible label, never by color alone; a compact list row omits the visible "Premium" text label the larger profile header shows). Tapping a row SHALL push `ProfileRoute(rowUserId)` onto the **root** back stack (the established other-user-profile entry). The row's `userId` (a UUID) MUST NOT be rendered in any UI node — it is carried only as the navigation key.

#### Scenario: Row renders identity and Premium badge

- **GIVEN** a row with `username = "sari.bdg"`, `displayName = "Sari Lestari"`, `isPremium = true`
- **WHEN** the row is rendered
- **THEN** the tree contains the letter avatar, "Sari Lestari", the handle format applied to "sari.bdg" (rendering "@sari.bdg"), and the Premium badge — an M3 icon whose `stringResource` content description is present (carried by more than color alone)

#### Scenario: Tapping a row navigates to that user's profile

- **GIVEN** a loaded list with a row for `userId = "22222222-2222-2222-2222-222222222222"`
- **WHEN** the row is activated
- **THEN** navigation to `ProfileRoute("22222222-2222-2222-2222-222222222222")` is emitted onto the root stack

#### Scenario: The row userId UUID is never rendered

- **GIVEN** a row reached for `userId = "22222222-2222-2222-2222-222222222222"` with `username = "sari.bdg"`
- **WHEN** the row is rendered
- **THEN** no UI node contains the UUID string (only the display identity is shown)

### Requirement: Hidden members are excluded by the backend, never placeheld in the list

The follower/following lists SHALL render **only the rows the endpoints return**. Because `/followers` and `/following` source rows via INNER JOIN `visible_users` (`follow-system` / the archived `social-list-profile-summaries`, now folded into `follow-system`), shadow-banned / soft-deleted members and viewer-blocked members (either direction) are excluded server-side and never reach the client. The list rendering therefore SHALL NOT implement any `akun_dihapus` / "Akun Dihapus" placeholder or COALESCE-style masking for these lists (that masking is a `GET /blocks`-only behavior, not present on these endpoints), and SHALL NOT special-case null `username` / `displayName` (both are NOT NULL on the wire). A row's identity fields are rendered verbatim from the embedded summary.

The rendered row count is **independent of** the profile's `followerCount` / `followingCount` (which are raw public aggregates per `user-profile-read` § "Follower and following counts are raw totals" — NOT viewer-block-filtered and NOT visibility-filtered). A profile showing e.g. `followerCount = 12` MAY legitimately render fewer than 12 rows when some followers are viewer-hidden; the client MUST NOT pad the list to the count, reconcile the count to the list length, or recompute either (per design D3 — the asymmetry is deliberate and prevents block-state leakage via count deltas; the count lives on `ProfileScreen` and is unaffected by this surface).

#### Scenario: No placeholder row logic is present

- **WHEN** inspecting the `screens/followlist/` row composable and the `followlist/` DTO/projection sources
- **THEN** no `akun_dihapus` / "Akun Dihapus" placeholder string, COALESCE-style masking, or null-`username`/`displayName` fallback is implemented for the follower/following rows (the lists render exactly the rows the endpoint returns)

#### Scenario: Rows render the embedded fields verbatim

- **GIVEN** a `200` page whose rows carry non-null `username` and `displayName`
- **WHEN** the list is rendered
- **THEN** each row shows its own `displayName` and `@username` exactly as received (no substitution)

#### Scenario: Rendered row count is independent of the profile count

- **GIVEN** a profile whose `followerCount` is 12 but whose `/followers` page returns 10 visible rows (2 followers are viewer-hidden server-side)
- **WHEN** the followers tab is rendered
- **THEN** the tab renders exactly the 10 returned rows AND the client neither pads to 12 nor reconciles/recomputes the count (the count is unaffected — it lives on `ProfileScreen`)

### Requirement: All follow-list copy is sourced via shared resources

Every user-facing string on the follow-list surface (the two tab labels Pengikut / Mengikuti, the two empty-state messages, the loading / error / retry copy, the row handle format reuse, any count/section labels) SHALL be sourced via `:shared:resources` `stringResource(Res.string.<name>)` in single-language Bahasa Indonesia. The top bar's title is data (the owner's display name), not copy. No hardcoded UI string literal SHALL appear in the follow-list source. Each new key SHALL be covered by `SharedStringsCatalogTest`, which parses the declared keys from `strings.xml` and asserts they match the generated `Res.allStringResources` key set 1:1 (no per-change list or count edit).

#### Scenario: No hardcoded UI strings on the follow-list surface

- **WHEN** the `screens/followlist/` + `followlist/` sources are inspected
- **THEN** no hardcoded UI string literal appears AND every user-facing string resolves from a `Res.string` accessor AND `SharedStringsCatalogTest` passes (each new key is declared in `strings.xml` with a generated `Res.string` accessor)

### Requirement: Follow-list rendering carries no PII and does not widen logging

`FollowListScreen` and its data layer SHALL render only display fields (display name, `@handle`, the Premium badge). The row `userId` (a UUID) and the profile `userId` MUST NOT be rendered in any UI node. No raw coordinates exist on this surface. Tokens and response bodies MUST NOT be logged (`HttpClientFactory` stays at `LogLevel.HEADERS` with `Authorization` sanitization; this capability MUST NOT widen logging).

#### Scenario: No UUID in the rendered tree and logging not widened

- **GIVEN** a follow-list opened via `FollowListRoute("11111111-1111-1111-1111-111111111111", …)` with a row for a user `"sari.bdg"`
- **WHEN** the screen is rendered
- **THEN** no UI node contains either UUID (only display identities are shown) AND `HttpClientFactory` remains at `LogLevel.HEADERS` (bodies not logged)

### Requirement: Follow-list Koin wiring reuses the shared client

`FollowListApiClient` and `FollowListRepository` SHALL be registered as Koin singletons in `di/MobileModule.kt`, with `single<FollowListFlow> { get<FollowListRepository>() }`, reusing the shared `HttpClient` (no new client, no `X-Session-Id`). `FollowListViewModel` SHALL be obtained via androidx `viewModel { }` scoped to the Nav3 entry (resolving `FollowListFlow` and `ProfileFlow` through `koinInject`, the shipped screen pattern — `ProfileScreen` / the timeline screens) and SHALL talk only to those two repository seams — `FollowListFlow` for the list reads, the already-bound `ProfileFlow` (`ProfileRepository`) for the inline follow toggle, the return-from-profile re-read and the owner's name in the top bar — never to an ApiClient directly (the `UI → ViewModel → Repository → ApiClient` dependency direction). No second client or repository for the follow `POST`/`DELETE` SHALL be introduced.

#### Scenario: ViewModel depends on the repository seams, not the ApiClients

- **WHEN** inspecting `FollowListViewModel` and `di/MobileModule.kt`
- **THEN** `FollowListViewModel` depends on `FollowListFlow` (bound to `FollowListRepository`) and `ProfileFlow` (bound to `ProfileRepository`) and holds no `FollowListApiClient` / `ProfileApiClient` reference AND the repositories + clients are Koin singletons reusing the shared `HttpClient`

### Requirement: Follow-list test trio

The change SHALL ship: (1) **commonTest** covering the `FollowListUiState` projection (initial-load/loading, loaded-with-rows + load-more gating, empty per tab, not-found, full-screen error, the load-more-failure-retains-rows case, the refresh-from-non-content no-skeleton case, and the mid-refresh `isRefreshing = true` transition via a suspend-from-call fake mirroring the `mobile-profile` precedent), the keyset pagination (cursor advance, append next page, stop on null `nextCursor`, single-page-no-load-more, no duplicate in-flight), the row → `ProfileRoute` navigation intent, the rendered-row-count-independent-of-profile-count guard (design D3), the page-DTO parse against the shipped camelCase wire (incl. omitted-`nextCursor`) + the snake_case negative guard, the constant-404 → single `NotFound` mapping with no generic fallthrough (incl. both-tabs-`NotFound` consistency), the `400 invalid_cursor` → `NetworkError`, the `CancellationException`-rethrow, the `FollowListRoute` polymorphic serialized round-trip, and the `initialTab` deep-link tab selection — via a `FakeFollowListFlow` + MockEngine + `runTest`; AND the inline toggle (`mobile-follow-list-inline-follow`): the `followedByViewer` / `isSelf` wire parse + the missing-field contract failure, the optimistic flip + settle for follow and unfollow, the revert on `NetworkError` / `RateLimited` (with the rate-limit message) / `TargetGone` (with the user-unavailable message), the both-tabs patch for a user present in both, the duplicate-tap no-op while in flight, a page load landing mid-toggle keeping the optimistic value, the self row exposing no toggle, the toggle write completing after the ViewModel is cleared mid-flight (`NonCancellable`), the shared settlement mapping (`FollowToggleOutcome.settle`), and the return-from-profile re-read (patch on `Loaded`, removal from both tabs on `NotFound`, no change on `NetworkError`, no read when no row was opened) — via `FakeFollowListFlow` + `FakeProfileFlow`; (2) a **Robolectric** `FollowListScreenTest` (`mobile/app/src/androidUnitTest/...`, added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list per the `*ScreenTest` convention) covering both tabs present, tab switch / pager sync, a row tap firing navigation, the two empty states, the no-UUID-in-tree assertion, the "Ikuti" / "Mengikuti" toggle labels + a toggle tap flipping the label without navigating, the self row rendering no toggle, and a 429 surfacing the rate-limit snackbar; (3) an **iosTest** flow test (`mobile/app/src/iosTest/...`, mirroring `NearbyTimelineFlowIosTest`, Kotlin/Native-legal function names) exercising the follow-list surface on the simulator, including the toggle flip.

#### Scenario: The three test layers exist and pass

- **WHEN** the test suite is run
- **THEN** the commonTest projection/parse/pagination/nav/serialization/toggle/re-read tests, the Robolectric `FollowListScreenTest`, and the iosTest flow test all exist and pass, AND `FollowListScreenTest` is in the Release-variant exclude block so `:mobile:app:testDevReleaseUnitTest` passes

### Requirement: Rows carry an inline optimistic follow/unfollow toggle

Every follower/following row whose user is NOT the calling viewer (`isSelf = false`) SHALL render an inline follow toggle at the row's trailing edge; a self row (`isSelf = true`) SHALL render no toggle. The toggle label is `profile_follow` ("Ikuti") when `followedByViewer = false` and `profile_unfollow` ("Mengikuti") when `true` — the SHIPPED profile-toggle copy (no new string key). It SHALL be the shared `PillButton` (`ui/components/PillButton.kt`): filled in `primary` for "Ikuti" and outlined for "Mengikuti", 36 dp high with a 48 dp minimum touch target. Activating the toggle SHALL NOT navigate (the rest of the row remains the `ProfileRoute` tap target).

The toggle SHALL reuse the shipped `mobile-profile` follow semantics through the `ProfileFlow` seam (`follow` → `POST /api/v1/follows/{id}`, `unfollow` → `DELETE`), with the outcome settled by ONE shared mapping (`FollowToggleOutcome.settle`) that `ProfileViewModel` also uses, so the two surfaces cannot drift:
- The action and its revert value come from the TAPPED row (the tab the user activated): a row showing "Ikuti" always issues `follow`, a row showing "Mengikuti" always `unfollow`, even if the other tab still holds a stale value for that user.
- Optimistic: on tap, `followedByViewer` flips immediately for EVERY loaded row of that user in BOTH tabs (the same user can appear in Pengikut and Mengikuti) and that user's toggles are disabled while the write is in flight; a second tap for the same user while in flight is a no-op.
- `Followed` / `Unfollowed` → the rows settle to `true` / `false`.
- `RateLimited` (429) → revert + the follow-churn message (`profile_follow_rate_limited`); `TargetGone` (the follow-`POST` constant 404) → revert + the neutral user-unavailable message (`profile_action_user_unavailable`); `NetworkError` → silent revert. Messages surface as a snackbar from a nullable UiState field cleared via `onMessageShown()` (no event bus).
- A list page load or refresh that lands while a toggle is in flight SHALL keep the in-flight optimistic value on that user's incoming rows (no flicker back).
- The write's network leg SHALL run under `withContext(NonCancellable)` with the in-flight claim taken before the launch (docs/11 § 2.2), so popping the screen mid-request does not abort a write the server may already have applied.
- The profile `followerCount` / `followingCount` are NOT mutated by the list (raw read snapshots; the parent `ProfileScreen` re-reads on resume).

#### Scenario: Non-self row shows the label matching followedByViewer

- **GIVEN** a loaded tab with row A (`followedByViewer = false`, `isSelf = false`) and row B (`followedByViewer = true`, `isSelf = false`)
- **WHEN** the rows render
- **THEN** row A shows "Ikuti" AND row B shows "Mengikuti"

#### Scenario: Self row exposes no toggle

- **GIVEN** a row with `isSelf = true`
- **WHEN** the row renders
- **THEN** it shows no follow toggle (only the identity and the row tap)

#### Scenario: Optimistic follow settles on success without navigating

- **GIVEN** row A showing "Ikuti" and a `ProfileFlow` whose `follow` returns `Followed`
- **WHEN** row A's toggle is activated
- **THEN** row A shows "Mengikuti" immediately AND `follow(A)` is called once AND no `ProfileRoute` navigation is emitted AND after the write resolves row A stays "Mengikuti" with its toggle re-enabled

#### Scenario: Unfollow from the own following list keeps the row

- **GIVEN** the viewer's own Mengikuti tab with row A (`followedByViewer = true`) and `unfollow` returning `Unfollowed`
- **WHEN** row A's toggle is activated
- **THEN** row A stays in the list AND shows "Ikuti"

#### Scenario: Failures revert, with the profile's messages

- **WHEN** a follow resolves `RateLimited`, then separately `TargetGone`, then separately `NetworkError`
- **THEN** each reverts the row to its pre-tap label AND the first surfaces the follow-churn message, the second the user-unavailable message, the third no message

#### Scenario: A user present in both tabs flips in both

- **GIVEN** user A appears in the loaded Pengikut AND Mengikuti tabs
- **WHEN** A's toggle is activated in either tab
- **THEN** A's row in both tabs reflects the optimistic value AND, after settle, the settled value

#### Scenario: The request matches the tapped row's label when the tabs disagree

- **GIVEN** user A shows "Ikuti" in the Pengikut tab (a stale value) AND "Mengikuti" in the Mengikuti tab
- **WHEN** A's toggle is activated in the Mengikuti tab
- **THEN** `unfollow(A)` is called (never `follow`) AND, on `Unfollowed`, A shows "Ikuti" in both tabs

#### Scenario: Duplicate tap while in flight is a no-op

- **GIVEN** a follow write for A is in flight
- **WHEN** A's toggle is activated again
- **THEN** no second `follow`/`unfollow` call is issued

#### Scenario: The write completes when the screen is popped mid-flight

- **GIVEN** a follow write for A is in flight
- **WHEN** the ViewModel is cleared (the entry is popped) before the write resolves
- **THEN** the `ProfileFlow.follow(A)` call still runs to completion (it is not cancelled)

### Requirement: Returning from a row's profile re-reads that row

The profile reached by a row tap can change the row's displayed follow state (the user follows / unfollows there) or remove the row's user from the list's visible set (the viewer blocks them). The follow-list SHALL therefore re-read the opened user when the screen resumes — the docs/11 § 2.3 silent `ON_RESUME` re-read for "data the overlay itself edited": the row tap records the opened `userId` in the ViewModel before navigating; on the next `ON_RESUME` the ViewModel issues ONE `ProfileFlow.loadProfile(userId)` (only when a non-self row was opened and that user has no toggle in flight) and clears the marker. A toggle of that user while the read is pending cancels the read, so a read served before the toggle's write committed cannot overwrite the settled value. On `Loaded` it patches `followedByViewer` on every loaded row of that user in both tabs; on `NotFound` (the constant 404 — blocked either direction / hidden / gone) it removes that user's rows from both tabs (what a refresh would return: the lists INNER JOIN `visible_users` and block-filter), and a tab left with no rows renders its empty state; on `NetworkError` it changes nothing. No other page is re-fetched (pagination and scroll position are preserved), and no read is issued on a resume with no opened row (e.g. the first composition).

#### Scenario: Resume after following on the profile patches the row

- **GIVEN** row A showing "Ikuti" was tapped (opening A's profile) AND `loadProfile(A)` now returns `followedByViewer = true`
- **WHEN** the list resumes
- **THEN** `loadProfile(A)` is called exactly once AND row A shows "Mengikuti" in every tab it appears in

#### Scenario: Resume after blocking on the profile removes the row

- **GIVEN** row A was tapped AND `loadProfile(A)` now returns `NotFound`
- **WHEN** the list resumes
- **THEN** A's rows are removed from both tabs AND the other rows are unchanged

#### Scenario: Re-read failure changes nothing

- **GIVEN** row A was tapped AND `loadProfile(A)` returns `NetworkError`
- **WHEN** the list resumes
- **THEN** the rows are unchanged

#### Scenario: No re-read without an opened row

- **WHEN** the list resumes without any row having been tapped since the last re-read (including the first composition)
- **THEN** no `loadProfile` call is issued

#### Scenario: A toggle during the pending re-read wins

- **GIVEN** row A (not followed) was tapped AND the list resumed AND `loadProfile(A)` has not answered yet
- **WHEN** the viewer toggles row A, the follow settles as `Followed`, AND `loadProfile(A)` then answers `followedByViewer = false`
- **THEN** row A still shows "Mengikuti" (the pending read was cancelled by the toggle)

#### Scenario: A self row tap issues no re-read

- **GIVEN** the viewer's own row (`isSelf = true`) was tapped
- **WHEN** the list resumes
- **THEN** no `loadProfile` call is issued

### Requirement: The follow toggle shows its whole label at every text size

The shared follow toggle (the member rows, the profile header and the post-detail header) SHALL grow in height with the system text size, so that "Ikuti" and "Mengikuti" are never cut. At normal text size and below it SHALL be 36 dp high.

#### Scenario: The label is not cut at the largest text size

- **WHEN** the toggle is shown at the largest system text size
- **THEN** the height of the button is at least the height of its label

#### Scenario: The height at normal text size

- **WHEN** the toggle is shown at font scale 1.0
- **THEN** the button is 36 dp tall

