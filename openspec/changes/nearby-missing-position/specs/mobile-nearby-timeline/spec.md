## MODIFIED Requirements

### Requirement: Fetch outcome mapping is HTTP-status-driven with no generic fallthrough

`NearbyTimelineRepository` SHALL map each fetch result to exactly one member of a sealed `NearbyTimelineOutcome`, keyed on the HTTP **status code** and transport-failure type (NOT on a parsed `error.code`), with no generic "load failed" fallthrough:
- **No position** (no request was sent, see "Which position page 1 uses" below) → a dedicated, retryable `PositionUnavailable` outcome. It MUST NOT map to `NetworkError` or `Error`: the connection was never tried.
- **HTTP 200** → `Loaded(posts, nextCursor, upsell)`. Because the rate-limit hard cap is also a 200 (empty `posts` + `upsell.hard = true`), the hard/soft presentation is derived from the parsed `upsell` flags on the `Loaded` outcome, NOT from a distinct status.
- **HTTP 401** (terminal — survived the shipped Ktor `Auth` `refreshTokens` because the refresh failed, or because the server still rejected the refreshed token on the plugin's retry) → a dedicated `SessionExpired` outcome. It MUST NOT map to `NetworkError` or `Error` (the prior `else`/wildcard branch that produced `NetworkError` for an unenumerated 401 is removed). The shipped `Auth` plugin still owns the refresh attempt, and `SessionInvalidator` still owns the re-route to `SignInScreen`; this mapping only guarantees the brief pre-re-route render is a neutral redirect placeholder, never the connectivity copy. The repository MUST NOT reimplement 401 refresh/retry.
- **HTTP 400** (`invalid_request` / `location_out_of_bounds` / `radius_out_of_bounds` / `invalid_cursor` — not expected from the stub's always-valid params) → a retryable `Error` outcome with a diagnostic emitted to logs (NOT a silent no-op, NOT a crash).
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable). A genuine transport failure (caught `IOException` / timeout / host-unreachable) keeps mapping here — `NetworkError` remains reserved for actual connectivity faults, distinct from the terminal-401 `SessionExpired` above.
- **Any other unenumerated non-2xx status** (e.g. an unexpected 403/404) → the defined `NetworkError` fallback (retryable). Because the mapping is over an `Int` status, a defined fallback MUST remain — the "no generic fallthrough" rule bans a generic "load failed" *copy*, NOT a `when` `else`/fallback branch. The fix for the bug this change addresses is to branch `401` explicitly to `SessionExpired` ahead of this fallback, never to delete the fallback.

The one carve-out keyed on a parsed `error.code` is the server Premium gate. A `403` with `error.code = "radius_premium_only"` SHALL be surfaced as `NearbyFetchResult.PremiumGated` ahead of this mapping (`mobile-nearby-radius-slider` § "On-entry tier resolution and reactive 403 backstop"). Every other result SHALL be returned as `NearbyFetchResult.Loaded(<the member above>)`, so this mapping and its members are unchanged, including any other 403 → `NetworkError`.

**Which position page 1 uses.** `loadFirstPage` SHALL ask for a fresh position (`LocationProvider.current()`) first. Only when that fails SHALL it read the older one (`LocationProvider.lastKnown()`, `mobile-location` § "An older system position is readable apart from a fresh one"). When there is an older position, the fetch SHALL run with it and `Loaded` SHALL carry `fromLastKnownPosition = true`; with a fresh position the mark is `false`. When there is none, or reading it fails, the outcome is `PositionUnavailable`. A cancellation of either read SHALL be rethrown and is no outcome. The diagnostic for a failed read SHALL name the failure type only. `loadMore` SHALL read no position; it reuses the first-page anchor, older or fresh.

#### Scenario: No position maps to PositionUnavailable without a request
- **GIVEN** a `LocationProvider` whose `current()` throws `LocationUnavailableException` and whose `lastKnown()` returns `null` (and separately one whose `lastKnown()` throws) AND a MockEngine counting requests
- **WHEN** `loadFirstPage()` runs
- **THEN** the result is `NearbyFetchResult.Loaded(PositionUnavailable)` AND NOT `NetworkError` AND the MockEngine recorded zero requests

#### Scenario: An older position loads the feed and is marked
- **GIVEN** a `LocationProvider` whose `current()` throws `LocationUnavailableException` and whose `lastKnown()` returns a position AND a MockEngine returning 200 with posts
- **WHEN** `loadFirstPage()` runs
- **THEN** exactly one request is sent, with the older position as `lat`/`lng` AND the outcome is `Loaded` with those posts, `fromLastKnownPosition = true` and that position as the anchor

#### Scenario: A fresh position is not marked and the older one is not read
- **GIVEN** a `LocationProvider` whose `current()` returns a position, counting its `lastKnown()` calls
- **WHEN** `loadFirstPage()` runs
- **THEN** the outcome is `Loaded` with `fromLastKnownPosition = false` AND `lastKnown()` was called zero times

#### Scenario: A cancelled position read is not an outcome
- **GIVEN** a `LocationProvider` whose `current()` throws `CancellationException`, and separately one whose `current()` fails and whose `lastKnown()` throws it
- **WHEN** `loadFirstPage()` runs
- **THEN** the `CancellationException` propagates AND no request is sent

#### Scenario: 200 maps to Loaded carrying posts, cursor, and upsell
- **GIVEN** a MockEngine returning 200 with 3 posts, top-level `nextCursor = "tok"` (shipped camelCase wire key), and `upsell.soft = true`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Loaded` with 3 posts AND `nextCursor = "tok"` AND the parsed `upsell.soft = true`

#### Scenario: Hard-cap 200 (empty + upsell.hard) maps to Loaded, not Error
- **GIVEN** a MockEngine returning 200 with `{ posts: [], next_cursor: null, upsell: { hard: true } }`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Loaded` with empty posts AND `upsell.hard = true` (the screen renders the hard-limit state; this is NOT mapped to `Error`/`NetworkError`)

#### Scenario: Terminal 401 maps to SessionExpired, never NetworkError
- **GIVEN** a MockEngine that responds 401 to the Nearby fetch AND responds 401 to the subsequent `POST /api/v1/auth/refresh` (a terminal 401 surfaced by the `Auth` plugin)
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND it is NOT `NetworkError` AND NOT the retryable `Error` AND the `signin_error_network` (connectivity) copy is not the selected state

#### Scenario: A 401 on the retry after a successful refresh maps to SessionExpired
- **GIVEN** a token is stored AND a MockEngine that responds 401 to the Nearby fetch, `200` with a fresh pair to `POST /api/v1/auth/refresh`, AND 401 again to the retried Nearby fetch carrying the fresh access token
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND the shared client has invalidated the session (the token store is cleared), so `SessionExpiryEffect` re-routes instead of leaving the redirect placeholder stranded

#### Scenario: 5xx / network-IO maps to NetworkError
- **GIVEN** a MockEngine returning bare HTTP 500 (or throwing `IOException`)
- **WHEN** the repository processes the result
- **THEN** the outcome is `NetworkError` AND no crash occurs AND the outcome is NOT `SessionExpired`

#### Scenario: Unexpected 400 maps to retryable Error with a logged diagnostic
- **GIVEN** a MockEngine returning HTTP 400 `{"error":{"code":"invalid_request"}}`
- **WHEN** the repository processes the response
- **THEN** the outcome is the retryable `Error` AND a diagnostic is emitted to logs (NOT a silent no-op, NOT a crash)

#### Scenario: Every fetch result maps to exactly one outcome
- **WHEN** inspecting the repository result mapping and the `NearbyTimelineOutcome` sealed type
- **THEN** each of no position, HTTP 200, terminal 401, 400, 5xx, and network/IO failure maps to exactly one `NearbyTimelineOutcome` member (`PositionUnavailable` / `Loaded` / `SessionExpired` / `Error` / `NetworkError`); terminal 401 maps to `SessionExpired` (navigation remains delegated to the shipped `Auth` plugin) AND any other unenumerated non-2xx falls to the defined `NetworkError` fallback. There is NO branch emitting a generic "load failed" copy — but the `NetworkError` fallback itself is a DEFINED branch (required because the match is over an `Int`), not a generic-copy fallthrough

### Requirement: Screen state mapping covers loading, content, empty, error, and both rate-limit states

The screen SHALL render one of seven visual states, all copy via `stringResource`, following the canonical loading/refresh pattern (`mobile-design-system` § "Canonical list loading and refresh pattern" — never two simultaneous progress indicators):
- **Loading** (initial load, no content yet) → a skeleton placeholder list AND a node with `stringResource(Res.string.timeline_loading)`, with at most one in-content indicator; the pull-to-refresh spinner is NOT shown during the initial load.
- **Content** (`Loaded` with non-empty posts) → the post-card list. During a **refresh** of already-loaded content the screen SHALL continue rendering the `Content` state (the post list stays mounted) with the pull-to-refresh spinner shown over it — it MUST NOT revert to the `Loading` skeleton.
- **Empty** (`Loaded`, empty posts, no `upsell`) → a node with `stringResource(Res.string.timeline_empty_nearby)` AND a "lihat Global" CTA labelled `stringResource(Res.string.cta_see_global)` that invokes a hoisted `onSeeGlobal` callback (wired by the tab host to select the Global tab — `NearbyTimelineScreen` remains navigation-free).
- **Error** (`NetworkError` or retryable `Error`) → a node with `stringResource(Res.string.signin_error_network)` AND a retry control labelled `stringResource(Res.string.cta_retry)`.
- **Position unavailable** (`PositionUnavailable`) → a node with `stringResource(Res.string.position_unavailable)` ("*Lokasi kamu belum ditemukan. Pastikan lokasi di HP kamu aktif, lalu coba lagi.*") AND a retry control labelled `stringResource(Res.string.cta_retry)` that re-fetches page 1, inside a scrollable container so that pull-to-refresh works from it as well. It SHALL NOT show `signin_error_network`.
- **Rate-limit hard** (`Loaded`, empty posts, `upsell.hard = true`) → the shared `HardLimitState` list state: a node with `stringResource(Res.string.timeline_limit_hard)` (distinct from the empty-area copy) AND an "Aktifkan Premium" button (`cta_activate_premium`) that invokes the hoisted `onActivatePremium(PaywallEntry.TIMELINE_CAP)`.
- **Rate-limit soft** (`Loaded`, non-empty posts, `upsell.soft = true`) → the post list AND, as its first item, the shared non-blocking `SoftLimitBanner`: `stringResource(Res.string.timeline_limit_soft)` AND an "Aktifkan Premium" text button (`cta_activate_premium`) that invokes the hoisted `onActivatePremium(PaywallEntry.TIMELINE_CAP)`.

**Older-position line.** When the shown page was loaded with an older position (`fromLastKnownPosition = true`), the screen SHALL show one line, `stringResource(Res.string.nearby_last_position_notice)` ("*Lokasi terbaru belum ditemukan. Ini postingan di sekitar lokasi terakhir kamu.*"), between the radius control and the feed. It SHALL show in the content, soft rate-limit and empty states, and in no other state. It has no control of its own: every reload asks for a fresh position first, and when one arrives the line SHALL disappear. It SHALL carry no coordinate and no age.

Both read limits are Free-only: `timeline-read-rate-limit` skips both buckets for `premium_active` and `premium_billing_retry`. So the read-cap Premium path never reaches a server-Premium caller, and the hard and soft states both carry it. The host (`appEntryProvider`'s `HomeRoute` entry, through `AppShellScreen` → `HomeScreen`) already maps `onActivatePremium(entry)` to a `PaywallRoute(entry)` push, so `TIMELINE_CAP` needs no new host wiring. During the post-purchase webhook-lag window (`purchaseConfirmed = true`, `mobile-premium-entitlement` § "Upsell surfaces show the activating notice during the webhook-lag window"):
- the soft banner SHALL NOT render at all. The soft cap blocks no reading, so a buyer needs neither the pitch nor a notice;
- the hard state SHALL render `premium_activating_body` in place of `timeline_limit_hard`, and its button SHALL become "Coba lagi" (`cta_retry`), which re-fetches page 1 through the feed's existing reload path instead of opening the paywall.

#### Scenario: Initial loading shows the skeleton and the loading copy, no pull-to-refresh spinner

- **WHEN** the screen is in the initial-load state (no content yet)
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.timeline_loading)` AND a single in-content indicator AND the `PullToRefreshBox` `isRefreshing` argument is `false`

#### Scenario: Refresh of loaded content keeps the list and shows only the pull-to-refresh spinner

- **GIVEN** the screen in the `Content` state with loaded posts
- **WHEN** a refresh is in flight (reload triggered while content exists)
- **THEN** the post-card list remains rendered (the state stays `Content`, the skeleton is NOT shown) AND the `PullToRefreshBox` `isRefreshing` argument is `true` AND no separate in-content `CircularProgressIndicator` is rendered

#### Scenario: Empty area shows the sparse-area copy plus a lihat-Global CTA

- **WHEN** the outcome is `Loaded` with empty posts and no `upsell`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.timeline_empty_nearby)` AND a clickable node whose text matches `stringResource(Res.string.cta_see_global)` AND does NOT contain `stringResource(Res.string.timeline_limit_hard)`

#### Scenario: Error shows network copy and a retry control

- **WHEN** the outcome is `NetworkError`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.signin_error_network)` AND a clickable node whose text matches `stringResource(Res.string.cta_retry)`

#### Scenario: A missing position shows its own copy, not the network copy

- **GIVEN** a counting `FakeNearbyTimelineFlow` whose outcome is `PositionUnavailable`
- **WHEN** the screen renders AND the `cta_retry` control is activated
- **THEN** the rendered tree contained a node whose text matches `stringResource(Res.string.position_unavailable)` AND no node with `stringResource(Res.string.signin_error_network)` AND the first page is fetched a second time

#### Scenario: Pull-to-refresh works from the missing-position state

- **GIVEN** a counting `FakeNearbyTimelineFlow` whose outcome is `PositionUnavailable`
- **WHEN** the pull-to-refresh gesture is performed
- **THEN** the first page is fetched a second time

#### Scenario: A feed from an older position says so

- **WHEN** the outcome is `Loaded` with `fromLastKnownPosition = true`, once with posts, once with posts and `upsell.soft = true`, and once with empty posts and no `upsell`
- **THEN** each rendered tree contains a node whose text matches `stringResource(Res.string.nearby_last_position_notice)` next to that state's usual content

#### Scenario: A feed from a fresh position shows no line

- **WHEN** the outcome is `Loaded` with posts and `fromLastKnownPosition = false`
- **THEN** the rendered tree does NOT contain `stringResource(Res.string.nearby_last_position_notice)`

#### Scenario: Rate-limit hard shows the limit copy with no posts

- **WHEN** the outcome is `Loaded` with empty posts and `upsell.hard = true`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.timeline_limit_hard)` AND renders zero post cards AND does NOT contain `stringResource(Res.string.timeline_empty_nearby)`

#### Scenario: Rate-limit soft shows posts plus a non-blocking banner

- **WHEN** the outcome is `Loaded` with 5 posts and `upsell.soft = true`
- **THEN** the rendered tree renders the 5 post cards AND contains a banner node whose text matches `stringResource(Res.string.timeline_limit_soft)`

#### Scenario: Empty-state CTA switches to the Global tab

- **GIVEN** the tab host is composed with the Nearby tab selected and the Nearby feed in the empty state
- **WHEN** the `cta_see_global` control is activated
- **THEN** the hoisted `onSeeGlobal` callback fires AND the tab host selects the Global tab (the body renders the Global feed surface — asserted via the Global feed list test tag / Global-only content, NOT the removed `timeline_global_title` header)

#### Scenario: The hard read-cap state offers the Premium path as TIMELINE_CAP

- **GIVEN** the Nearby screen composed with a recording `onActivatePremium` over an outcome `Loaded` with empty posts and `upsell.hard = true`
- **WHEN** the "Aktifkan Premium" control of the hard-limit state is activated
- **THEN** the rendered tree contains `stringResource(Res.string.timeline_limit_hard)` AND `onActivatePremium` fires exactly once with `PaywallEntry.TIMELINE_CAP`

#### Scenario: The soft read-cap banner offers the Premium path as TIMELINE_CAP

- **GIVEN** the Nearby screen composed with a recording `onActivatePremium` over an outcome `Loaded` with posts and `upsell.soft = true`
- **WHEN** the banner's "Aktifkan Premium" control is activated
- **THEN** the post cards AND the `timeline_limit_soft` banner are rendered AND `onActivatePremium` fires exactly once with `PaywallEntry.TIMELINE_CAP`

#### Scenario: After a confirmed purchase the hard state shows the activating notice and a reload

- **GIVEN** the Nearby screen whose Koin graph binds a `PremiumEntitlementSession` on which `onPurchaseConfirmed()` has run, over an outcome `Loaded` with empty posts and `upsell.hard = true`
- **WHEN** the state renders and its "Coba lagi" control is activated
- **THEN** the tree shows `premium_activating_body` AND neither `timeline_limit_hard` nor an "Aktifkan Premium" control AND the first page is fetched a second time

#### Scenario: After a confirmed purchase the soft banner is not rendered

- **GIVEN** the same confirmed session over an outcome `Loaded` with posts and `upsell.soft = true`
- **WHEN** the feed renders
- **THEN** the post cards are rendered AND neither `timeline_limit_soft`, `premium_activating_body` nor an "Aktifkan Premium" control is in the tree

#### Scenario: The read-cap CTA opens the paywall as TIMELINE_CAP under the real host

- **GIVEN** the Home tab host composed under the real `appEntryProvider` over a test root back stack, with the Nearby feed (the start tab) in the hard-limit state
- **WHEN** the hard-limit state's "Aktifkan Premium" control is activated
- **THEN** the root back stack's top entry is `PaywallRoute(entry = PaywallEntry.TIMELINE_CAP)`

### Requirement: Pure NearbyTimelineUiState plus a unit-testable projection

The mobile app SHALL model the screen state as a Compose-free `NearbyTimelineUiState` data class (or sealed type) and a pure projection function `nearbyTimelineUiState(outcome: NearbyTimelineOutcome?, isInitialLoad: Boolean, deletedPostIds: Set<String> = emptySet()): NearbyTimelineUiState` — mirroring `mobile-age-gate`'s `AgeGateUiState` — so the outcome→state mapping is deterministically unit-testable in commonTest without composing the UI. The projection SHALL map `isInitialLoad = true` (no content yet) to `Loading`, and otherwise map the `outcome` to its state — so that during a refresh (`isInitialLoad = false`, a previous `Loaded` outcome retained) it returns `Content`, NOT `Loading`. The pull-to-refresh indicator state (`isRefreshing`) is carried separately and passed to `PullToRefreshBox`, NOT folded into this projection. The projection MUST NOT carry any PII (no `author_user_id`, no coordinates) beyond the display fields the cards render. The `Content`, `SoftLimit` and `Empty` states SHALL carry the outcome's `fromLastKnownPosition` mark (a Boolean, never the position), and `PositionUnavailable` SHALL project to its own state, never to `Error`. The projection SHALL drop every post whose id is in `deletedPostIds` (the app-wide session-deleted set, `mobile-post-deletion`) without a re-fetch, and SHALL decide the hard-limit state from the RAW page: a page emptied only by session deletions projects to `Empty`, never `HardLimit`.

#### Scenario: Projection maps each outcome to its state with the initial-vs-refresh distinction

- **WHEN** the projection is invoked for `isInitialLoad = true` (any outcome), for `Loaded(non-empty, no upsell)` with `isInitialLoad = false`, for `Loaded(empty, no upsell)`, for `Loaded(empty, upsell.hard)`, for `Loaded(non-empty, upsell.soft)`, and for `NetworkError`
- **THEN** the `isInitialLoad = true` call returns `Loading`; each non-initial call returns the corresponding content / empty / hard-limit / soft-limit / error state respectively, deterministically (no wall-clock or platform dependency)

#### Scenario: A missing position and the older-position mark are projected

- **WHEN** the projection is invoked with `isInitialLoad = false` for `PositionUnavailable`, and for `Loaded` with `fromLastKnownPosition = true` once with posts, once with posts and `upsell.soft`, and once empty
- **THEN** the first call returns the position-unavailable state (NOT `Error`) AND the others return `Content`, `SoftLimit` and `Empty` with the mark set AND a `Loaded` without the mark returns the same states with it unset

#### Scenario: A retained Loaded outcome during refresh projects to Content, not Loading

- **WHEN** the projection is invoked with a previous `Loaded(non-empty)` outcome AND `isInitialLoad = false`
- **THEN** it returns `Content` (the list stays); the refresh indicator is conveyed via the separate `isRefreshing` value, not by flipping the state to `Loading`

#### Scenario: Session-deleted posts are filtered without turning the page into the hard-limit state

- **WHEN** the projection is invoked with `isInitialLoad = false`, an outcome `Loaded` whose posts include id `D`, and `deletedPostIds = {D}`; and separately with a `Loaded` page whose only post is `D` and no `upsell`
- **THEN** the first call's state omits `D` and keeps the other posts in order AND the second call returns `Empty` (not `HardLimit`, which is decided from the raw page) — backed by `NearbyTimelineViewModelTest.deletingTheLastPost_projectsEmpty` and `capCopy_isDecidedFromTheRawPage_soAPageEmptiedByDeletionIsEmpty_notHardLimit`

### Requirement: Test coverage for the screen, projection, and networking

The change SHALL ship: (1) a Robolectric `NearbyTimelineScreenTest` (`mobile/app/src/androidUnitTest/...`) covering the initial render plus each of the seven visual states via a `FakeNearbyTimelineFlow`, added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the established `*ScreenTest` convention); (2) a commonTest `NearbyTimelineUiStateTest` for the pure outcome→state projection; (3) MockEngine-backed `NearbyTimelineApiClient` / `NearbyTimelineRepository` tests verifying the endpoint path, mixed-case wire parsing (per § "Response DTOs mirror the SHIPPED wire casing" — fixtures use the shipped camelCase/`@SerialName` keys, plus the snake_case-only negative regression guard), the `X-Session-Id` header, `upsell` parsing, the status→outcome mapping, and the three position cases (fresh, older, none).

#### Scenario: Test classes exist and are discoverable
- **WHEN** running `./gradlew :mobile:app:testDebugUnitTest`
- **THEN** `NearbyTimelineScreenTest`, `NearbyTimelineUiStateTest`, and the `NearbyTimelineApiClient`/`Repository` MockEngine tests are discovered AND each documented state / mapping corresponds to at least one `@Test`

#### Scenario: Screen test is excluded from the Release variant
- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the `tasks.withType<Test>()` Release-variant exclude block lists `**/NearbyTimelineScreenTest*` alongside the existing `*ScreenTest` exclusions (the `ui-test-manifest` host activity is debug-only)

### Requirement: Nearby feed is gated on location permission with a denial fallback

The Nearby surface SHALL consult the `mobile-location` `LocationPermissionController` BEFORE fetching: when permission is granted it SHALL proceed to the existing `NearbyTimelineFlow.loadFirstPage()` fetch path; when permission is denied or unavailable it SHALL render a **pre-fetch** location-permission-denied state and SHALL NOT invoke the fetch. The denial state SHALL show `stringResource(Res.string.<nearby location denied>)` ("*Aktifkan lokasi untuk lihat postingan sekitar*") plus a "*Buka Pengaturan*" CTA that invokes `LocationPermissionController.openAppSettings()`. This denial state is a pre-fetch gate state, distinct from the fetch-outcome states in the § "Screen state mapping covers loading, content, empty, error, and both rate-limit states" requirement. When permission is GRANTED but a device coordinate cannot be acquired (GPS off / timeout / null fix), the feed SHALL load with the older position when there is one, and otherwise the surface SHALL render the position-unavailable state (§ "Screen state mapping …"). It SHALL render neither the network copy nor the denial state: the connection and the permission are both fine.

#### Scenario: Denied permission renders the fallback and issues no fetch
- **GIVEN** a fake `LocationPermissionController` reporting `DENIED` AND a `FakeNearbyTimelineFlow` counting fetch invocations
- **WHEN** the Nearby surface is composed
- **THEN** the rendered tree contains a node whose text matches `stringResource` of the "Aktifkan lokasi…" denial copy AND a clickable "Buka Pengaturan" node AND the fetch invocation count is `0`

#### Scenario: Granted permission drives the existing fetch path
- **GIVEN** a fake `LocationPermissionController` reporting `GRANTED` AND a `FakeNearbyTimelineFlow`
- **WHEN** the Nearby surface is composed
- **THEN** `NearbyTimelineFlow.loadFirstPage()` is invoked (the existing fetch path runs) AND no denial copy is rendered

#### Scenario: Granted but no coordinate obtainable maps to the position-unavailable state
- **GIVEN** permission is `GRANTED` AND the location acquisition fails to yield a coordinate (GPS off / timeout / null fix) AND there is no older position
- **WHEN** the Nearby surface attempts to load
- **THEN** the rendered tree shows `stringResource(Res.string.position_unavailable)` and a `cta_retry` control AND shows neither `stringResource(Res.string.signin_error_network)` nor `stringResource(Res.string.nearby_location_denied)`

#### Scenario: Buka Pengaturan CTA deep-links to settings
- **GIVEN** the denial state is rendered
- **WHEN** the "Buka Pengaturan" CTA is activated
- **THEN** `LocationPermissionController.openAppSettings()` is invoked

### Requirement: Default LocationProvider binding is the real device provider; repository mapping unchanged

The default **production** `LocationProvider` Koin binding SHALL be the real platform device-location provider (per the `mobile-location` capability), NOT `StubLocationProvider`; `StubLocationProvider` SHALL be retained as the test double. The signature and the freshness rule of `LocationProvider.current(): LatLng` SHALL remain unchanged; the interface gains only the separate `lastKnown(): LatLng?` (`mobile-location`). `NearbyTimelineRepository`'s HTTP-status-driven `NearbyTimelineOutcome` mapping (HTTP 200→`Loaded`, 400→retryable `Error`, 5xx/IO→`NetworkError`, 401 delegated to the shipped `Auth` plugin) SHALL remain unchanged — `PositionUnavailable` is decided before any request, and location-permission denial is handled by the screen's pre-fetch gate, not by a new repository outcome.

#### Scenario: Real provider is the default production binding
- **WHEN** inspecting the production Koin modules and `commonTest`
- **THEN** the production `LocationProvider` is the real platform provider (not `StubLocationProvider`) AND `StubLocationProvider` returning `LatLng(-6.2, 106.8)` remains the test double

#### Scenario: The HTTP-status mapping is unchanged and denial adds no outcome
- **WHEN** comparing `NearbyTimelineRepository`'s status→`NearbyTimelineOutcome` mapping before and after this change
- **THEN** the mapping is unchanged (`PositionUnavailable` has no HTTP status) AND no `NearbyTimelineOutcome` member exists for location denial (the gate lives in the screen layer)

### Requirement: Nearby feed load state is scoped to the Home NavEntry and survives the composer round-trip

The Nearby feed's first-page load state (the fetched outcome + the **initial-load flag** + the **refreshing flag** + the reload trigger) SHALL be held in a `HomeRoute`-scoped ViewModel (`NearbyTimelineViewModel`, resolved via `viewModel { … }` under the root `NavDisplay`'s `rememberViewModelStoreNavEntryDecorator()` — see `mobile-app-scaffold` § "NavDisplay scopes per-entry saveable state and ViewModels via entry decorators"), NOT in composition-scoped `remember` and NOT in a per-tab NavEntry store. The first page SHALL load exactly once on the ViewModel's construction. The ViewModel SHALL expose exactly ONE `uiState: StateFlow<NearbyTimelineUiState>` produced via `combine(_outcome, _isInitialLoad, postDeleteRepository.deletedPostIds) { … }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NearbyTimelineUiState.Loading)`, whose projection delegates to the pure `nearbyTimelineUiState(outcome, isInitialLoad, deletedPostIds)` function (reused, not reimplemented) — so the outcome→state mapping is owned by the ViewModel and is NOT recomputed in the composable. The initial-load flag SHALL be an INTERNAL (private) `MutableStateFlow` reflected only through `uiState` (which projects to `Loading` until the first outcome arrives); it SHALL NOT be a separate public flow. The raw fetched `NearbyTimelineOutcome` SHALL remain exposed as the ViewModel's domain-state seam — it carries cursor/anchor paging state (a coordinate-bearing anchor that the PII-free `NearbyTimelineUiState` deliberately strips) and is read by the inline-like / load-more controllers and the white-box ViewModel tests; it is NOT a screen-rendered `XxxUiState`. The pull-to-refresh indicator SHALL be a SEPARATE `isRefreshing` flag, NOT folded into `uiState` (per docs/11 §2.2, "data class when fields vary independently"). On `reload()` the ViewModel SHALL keep the existing outcome and set `isRefreshing = true` (so `uiState` keeps projecting `Content`), then swap the outcome and clear `isRefreshing` on completion. Pull-to-refresh and the error-retry control SHALL re-fetch page 1 via the ViewModel. Because the ViewModel is scoped to `HomeRoute` — which survives both the post composer being on top AND switching/swiping between the Nearby/Following/Global feeds (and bottom-nav sections) — opening the composer and returning without posting, or swiping away and back to Nearby, SHALL NOT re-fetch the Nearby feed; the already-loaded posts are shown immediately. The one exception is a successful post: the HomeRoute feed reload key changes (`mobile-post-creation` § "Successful post returns to Home and refreshes the Nearby and Global feeds"), and the ViewModel SHALL re-fetch page 1 once through `reload()`, with the same retained-outcome / `isRefreshing` discipline as pull-to-refresh. The ViewModel records the first key it observes without fetching. The ViewModel is cleared only when `HomeRoute` is popped. A coordinate-acquisition failure arrives from the repository as an outcome (§ "Fetch outcome mapping …"), never as an exception. The older-position mark SHALL stay with the loaded page when a page is appended or a card is removed, and SHALL be replaced with the page on a reload.

#### Scenario: ViewModel loads once on construction and reloads on pull-to-refresh / retry

- **GIVEN** a `commonTest` `NearbyTimelineViewModel` over a `FakeNearbyTimelineFlow`
- **WHEN** the ViewModel is constructed
- **THEN** `loadFirstPage()` is invoked exactly once and the outcome is exposed; AND a subsequent `reload()` invokes `loadFirstPage()` a second time

#### Scenario: VM exposes one uiState StateFlow via stateIn delegating to the pure projection

- **WHEN** inspecting `NearbyTimelineViewModel`
- **THEN** it exposes a single `uiState: StateFlow<NearbyTimelineUiState>` produced via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NearbyTimelineUiState.Loading)` AND for the held `(outcome, isInitialLoad)` and the shared repository's current `deletedPostIds` its value equals `nearbyTimelineUiState(outcome, isInitialLoad, deletedPostIds)` (the pure function is reused, not reimplemented) AND the initial-load flag is NOT exposed as a separate public flow

#### Scenario: reload keeps the prior outcome and toggles isRefreshing, with uiState staying Content

- **GIVEN** a `NearbyTimelineViewModel` that has loaded a `Loaded` outcome (so `uiState.value` is `Content`) AND a `backgroundScope` collector on `uiState`
- **WHEN** `reload()` is invoked and is in flight
- **THEN** `isRefreshing` is `true` AND `uiState.value` stays `Content` (it does NOT revert to `Loading`) AND the previously exposed `Loaded` outcome is retained (not nulled); on completion `isRefreshing` returns to `false` and the outcome is swapped

#### Scenario: uiState retains the resolved state across a fresh collector (configuration-change proxy)

- **GIVEN** a `NearbyTimelineViewModel` whose load resolved to a `Loaded` outcome so `uiState.value` is `Content`
- **WHEN** the screen composition is recreated (the configuration-change case) and a fresh `backgroundScope` collector re-collects the same entry-scoped ViewModel's `uiState`
- **THEN** the re-collected `uiState.value` is still `Content` (the outcome was retained by the entry-scoped ViewModel, not reset to `Loading`)

#### Scenario: NearbyFeed observes the entry-scoped ViewModel's single uiState, not a composition-local projection

- **WHEN** inspecting `NearbyFeed` in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/NearbyTimelineScreen.kt`
- **THEN** the feed collects the ViewModel's single `uiState` (plus the separate `isRefreshing` flag) via `collectAsStateWithLifecycle()` AND does NOT recompute `nearbyTimelineUiState(...)` in the composable over separately-collected `outcome` / `isInitialLoad` flows

#### Scenario: Swiping away and returning to Nearby does not re-fetch

- **GIVEN** a `FakeNearbyTimelineFlow` counting fetch invocations, the tab host composed with Nearby selected (one Nearby fetch having occurred)
- **WHEN** the test swipes to the Global tab and then back to the Nearby tab
- **THEN** the Nearby fetch invocation count remains 1 (the `HomeRoute`-scoped ViewModel survived the swipe — no re-fetch)

#### Scenario: A changed feed reload key re-fetches page 1 once

- **GIVEN** a `NearbyTimelineViewModel` whose initial load completed (fetch count 1) and which has observed feed reload key `k`
- **WHEN** it observes key `k + 1`
- **THEN** `loadFirstPage()` is invoked a second time (count 2) through `reload()` AND observing `k + 1` again does not fetch

#### Scenario: The older-position mark follows the loaded page

- **GIVEN** a `NearbyTimelineViewModel` whose first page is `Loaded` with `fromLastKnownPosition = true` and a non-null `nextCursor`
- **WHEN** a second page is appended, and then `reload()` completes with a `Loaded` whose mark is `false`
- **THEN** `uiState` carries the mark after the append AND no longer carries it after the reload
