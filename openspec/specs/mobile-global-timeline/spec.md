# mobile-global-timeline Specification

## Purpose

The mobile Global-timeline feed surface in `:mobile:app` — the all-Indonesia chronological feed and the onboarding entry-point surface ("*Global is the entry point*", `docs/02-Product.md` § Timeline Features). `GlobalTimelineScreen` (hosted in the Global tab of `mobile-home-tab-host`) loads `GET /api/v1/timeline/global` through a status-driven `GlobalTimelineRepository` / `GlobalTimelineFlow` seam and renders post cards (content, `city_name` under the author, `created_at`, and the interactive `liked_by_viewer` + `reply_count` action row — inline like + reply shortcut as of `mobile-inline-post-actions`) in a Material 3 pull-to-refresh `LazyColumn` under `NearYouTheme`, mapping every fetch result to exactly one of six explicit states — loading / content / empty / error / rate-limit-hard / rate-limit-soft — with no generic fallthrough. The Global feed has **no spatial filter**, so the request carries **no `lat`/`lng`/`radius_m`** and the card renders **no distance** (the response DTO has no `distanceM`). The response DTOs mirror the SHIPPED mixed-case wire (`GlobalPostDto`/`GlobalResponse` in `TimelineRoutes.kt`: `authorUserId`/`createdAt`/`nextCursor` camelCase; `city_name`/`liked_by_viewer`/`reply_count` snake) — NOT the stale snake_case spec example. PII discipline is enforced: the `author_user_id` UUID and raw `latitude`/`longitude` are never rendered or logged. The feed is for signed-in users only (a visitor without an account sees the separate guest home, `mobile-guest-browse`) and reuses the existing per-process singleton `SessionIdProvider` for the `X-Session-Id` soft-cap header. This mirrors the layering of `mobile-nearby-timeline`, reusing its proven seam.
## Requirements
### Requirement: GlobalTimelineScreen renders the Global feed surface

The mobile app SHALL ship a composable `GlobalTimelineScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/GlobalTimelineScreen.kt`) that renders the authenticated Global feed. The screen is navigation-free (it holds no back-stack reference; it is embedded by the tab host as the Global pager page). The screen SHALL be **inset-free**: it MUST NOT declare its own `Scaffold` or `TopAppBar` (the app section shell owns the single inset-owning `Scaffold` per `mobile-design-system` § "The app shell owns a single Scaffold and window insets"). The screen SHALL display: (a) a scrollable list of post cards — the shared `mobile-post-card` composable, whose action row is interactive as of `mobile-inline-post-actions`; field discipline per the § "Post card renders only API-returned display fields, no distance, no PII" requirement — wrapped in a pull-to-refresh container that **fills the available space** between the tab row and the bottom navigation; (b) the loading / empty / error / rate-limit states per the § "Screen state mapping" requirement. The screen SHALL NOT render a redundant in-screen header duplicating the selected section/tab (the `timeline_global_title` "*Seluruh Indonesia*" `TopAppBar` title is removed — the Global tab label already identifies the surface). No hardcoded UI string literals SHALL appear in the screen source. The screen SHALL render under `NearYouTheme` (light/dark).

#### Scenario: Screen renders inset-free with no redundant header

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/GlobalTimelineScreen.kt`
- **THEN** the screen declares no `Scaffold` and no `TopAppBar` AND renders no node whose text matches `stringResource(Res.string.timeline_global_title)` (the redundant "Seluruh Indonesia" header is removed)

#### Scenario: The post list fills the available space

- **GIVEN** `GlobalTimelineScreen` composed under `NearYouTheme` with a fake emitting a loaded list, inside the shell's padded body
- **THEN** the pull-to-refresh list occupies the full height between the tab row and the bottom navigation (the list is `fillMaxSize` under the shell-provided padding, with no extra header band or unfilled gap)

#### Scenario: No hardcoded UI strings in GlobalTimelineScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/GlobalTimelineScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / similar UI-string-bearing call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

### Requirement: Global fetch targets the canonical endpoint with no spatial params and a session header

`GlobalTimelineApiClient` SHALL issue `GET /api/v1/timeline/global` (the canonical endpoint per `openspec/specs/global-timeline/spec.md`) with NO `lat`/`lng`/`radius_m` query parameters (Global has no spatial filter). The first-page request SHALL omit the `cursor` parameter. The request SHALL carry the `X-Session-Id` header from the existing singleton `SessionIdProvider` (reused, not a new instance; value matching `^[A-Za-z0-9-]{1,64}$`) so the backend's per-session soft-cap accounting engages. The Bearer `Authorization` header is attached by the shipped `HttpClient` `Auth` plugin (this capability MUST NOT reimplement token attachment).

#### Scenario: First-page request shape

- **GIVEN** a Ktor MockEngine capturing outbound requests
- **WHEN** `GlobalTimelineApiClient.fetchGlobal(...)` runs for the first page
- **THEN** the captured request is `GET` with path `/api/v1/timeline/global` AND carries NO `lat`, `lng`, `radius_m`, or `cursor` query parameter

#### Scenario: X-Session-Id header reuses the shared provider

- **GIVEN** a Ktor MockEngine capturing outbound requests AND the same singleton `SessionIdProvider` used by the Nearby feed
- **WHEN** the Global fetch runs
- **THEN** the captured request carries an `X-Session-Id` header whose value matches `^[A-Za-z0-9-]{1,64}$` AND equals the id the shared `SessionIdProvider` yields (a new provider instance is NOT constructed for Global)

### Requirement: Response DTOs mirror the SHIPPED Global wire and carry no distance

`GlobalTimelineApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/timeline/TimelineRoutes.kt` (`GlobalPostDto` / `GlobalResponse`) and `Upsell` — which is **mixed-case, NOT uniformly snake_case**, and which has **NO `distanceM`** (Global has no spatial filter). The mobile DTOs MUST be generated from that shipped source, NOT from any spec's snake_case JSON example. Specifically:
- Per-post bare (camelCase) wire names, no `@SerialName`: `id`, `authorUserId`, `authorUsername` (String), `authorDisplayName` (String), `content`, `createdAt` (String). There SHALL be NO `distanceM` field.
- Per-post `@SerialName` snake_case: `@SerialName("city_name") cityName` (String), `@SerialName("liked_by_viewer") likedByViewer` (Boolean), `@SerialName("reply_count") replyCount` (Int).
- Top-level: `posts: List<…>`, bare `nextCursor: String? = null` (camelCase on the wire), `upsell: UpsellDto? = null` (bare `soft: Boolean = false`, `hard: Boolean = false`).

The `authorUsername` / `authorDisplayName` fields (added by `mobile-timeline-card-redesign`) are required non-null `String`s — the backend sends them on every post (NOT NULL since V2) and mobile + backend land in the same squash-merge. The optional `upsell` object and `nextCursor` MUST tolerate absence/null (the shared `Json` already sets `ignoreUnknownKeys` + `explicitNulls = false`; the backend uses `@EncodeDefault(NEVER)`). Since Global has no distance, the card renders no distance string and `:shared:distance` `DistanceRenderer` is NOT invoked on this surface.

The DTO SHALL declare no coordinate field. The server sends none; a body from an older server that still carries `latitude` / `longitude` parses too, because unknown keys are ignored. The profile post lists (`profile-post-lists`) reuse this element type and have the same shape.

#### Scenario: Full Global post shape parses against the shipped mixed-case, distance-less wire

- **GIVEN** a MockEngine returning a 200 body whose post object uses the SHIPPED Global wire keys (`authorUserId`, `authorUsername`, `authorDisplayName`, `createdAt` camelCase; `city_name`, `liked_by_viewer`, `reply_count` snake; NO `distanceM`) plus top-level `nextCursor` and no `upsell`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed post exposes `content`, `cityName`, `createdAt`, `likedByViewer`, `replyCount`, `authorUsername`, and `authorDisplayName` AND `nextCursor` is present AND `upsell` is null (absent tolerated)

#### Scenario: snake_case-only body would fail — guards against the stale-spec assumption

- **GIVEN** a MockEngine returning a post object using snake_case `author_user_id` / `author_username` / `author_display_name` / `created_at` / top-level `next_cursor` (a stale-spec JSON shape, NOT the shipped wire)
- **WHEN** the client decodes it
- **THEN** those fields do NOT populate the mobile DTO (they are absent under the shipped wire names) — a test fixture MUST use the shipped mixed-case keys so this regression cannot slip in

#### Scenario: No distance field is defined or rendered

- **WHEN** inspecting the `GlobalPostDto` definition and `GlobalTimelineScreen` card
- **THEN** `GlobalPostDto` declares no `distanceM` field AND the card invokes no `DistanceRenderer` and renders no distance string

#### Scenario: A body that still carries coordinate keys parses

- **GIVEN** a post object in the shipped wire plus the extra keys `latitude` and `longitude` (an older server)
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the DTO exposes no coordinate

### Requirement: Post card renders only API-returned display fields, no distance, no PII

`GlobalTimelineScreen` and its cards (the shared `mobile-post-card` composable as of `mobile-timeline-card-redesign`) SHALL render only display fields returned by the API: the author **display identity** (`authorDisplayName`, the Premium badge when `authorIsPremium` is `true`, the `authorUsername` handle — per `docs/02-Product.md` § Global Timeline, the city name shows under the author), `content`, `city_name`, the `created_at` value, and the `liked_by_viewer` + `reply_count` engagement state (interactive as of `mobile-inline-post-actions` — the like affordance and reply shortcut per § "Inline like on Global cards reuses the shared controller and like seam"; previously read-only). No distance is rendered (Global has no spatial filter — the shared card receives `distanceM = null` on this surface). The `author_user_id` (a UUID) MUST NOT be rendered in any UI node, and no post coordinate can be rendered, because the response and the DTO carry none. Tokens, raw coordinates, and response bodies MUST NOT be logged (the shipped `HttpClientFactory` `LogLevel.HEADERS` + `Authorization` sanitization already exclude bodies; this capability MUST NOT widen logging — the inline-like path inherits the same discipline: no post field, coordinate, or token is logged on any like outcome). An empty `city_name = ""` (the backend's never-null empty-string convention) SHALL render without the city label (no crash, no literal `""`).

#### Scenario: author_user_id and raw coordinates are not in the rendered tree while display identity is

- **GIVEN** a loaded post with `author_user_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "dewi.kuliner"`, `authorDisplayName = "Dewi Lestari"`
- **WHEN** the card is rendered
- **THEN** the rendered tree contains NO node whose text contains `"11111111-1111-1111-1111-111111111111"` AND the post DTO declares no `latitude` / `longitude` AND NO distance string AND contains the "Dewi Lestari" display-name node and the "@dewi.kuliner" handle node

#### Scenario: Empty city_name tolerated

- **WHEN** a post has `city_name = ""`
- **THEN** parsing succeeds AND the card renders without the city label (no crash, no literal `""`)

### Requirement: Fetch outcome mapping is HTTP-status-driven with no generic fallthrough

`GlobalTimelineRepository` SHALL map each fetch result to exactly one member of a sealed `GlobalTimelineOutcome`, keyed on the HTTP **status code** and transport-failure type (NOT on a parsed `error.code`), with no generic "load failed" fallthrough:
- **HTTP 200** → `Loaded(posts, nextCursor, upsell)`. Because the rate-limit hard cap is also a 200 (empty `posts` + `upsell.hard = true`), the hard/soft presentation is derived from the parsed `upsell` flags, NOT from a distinct status.
- **HTTP 401** (terminal — survived the shipped Ktor `Auth` `refreshTokens` because the refresh failed, or because the server still rejected the refreshed token on the plugin's retry) → a dedicated `SessionExpired` outcome. It MUST NOT map to `NetworkError` or `Error` (the prior `else`/wildcard branch that produced `NetworkError` for an unenumerated 401 is removed). The shipped `Auth` plugin still owns the refresh attempt, and `SessionInvalidator` still owns the re-route to `SignInScreen`; this mapping only guarantees the brief pre-re-route render is a neutral redirect placeholder, never the connectivity copy. The repository MUST NOT reimplement 401 refresh/retry.
- **HTTP 400** (`invalid_cursor` — not expected on the always-valid first page) → a retryable `Error` outcome with a diagnostic emitted to logs (NOT a silent no-op, NOT a crash).
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable). A genuine transport failure (caught `IOException` / timeout / host-unreachable) keeps mapping here — `NetworkError` remains reserved for actual connectivity faults, distinct from the terminal-401 `SessionExpired` above.
- **Any other unenumerated non-2xx status** (e.g. an unexpected 403/404) → the defined `NetworkError` fallback (retryable). Because the mapping is over an `Int` status, a defined fallback MUST remain — the "no generic fallthrough" rule bans a generic "load failed" *copy*, NOT a `when` `else`/fallback branch. The fix for the bug this change addresses is to branch `401` explicitly to `SessionExpired` ahead of this fallback, never to delete the fallback.

#### Scenario: 200 maps to Loaded carrying posts, cursor, and upsell

- **GIVEN** a MockEngine returning 200 with 3 posts, top-level `nextCursor = "tok"`, and `upsell.soft = true`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Loaded` with 3 posts AND `nextCursor = "tok"` AND the parsed `upsell.soft = true`

#### Scenario: Hard-cap 200 (empty + upsell.hard) maps to Loaded, not Error

- **GIVEN** a MockEngine returning 200 with `{ posts: [], nextCursor: null, upsell: { hard: true } }`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Loaded` with empty posts AND `upsell.hard = true` (the screen renders the hard-limit state; this is NOT mapped to `Error`/`NetworkError`)

#### Scenario: Terminal 401 maps to SessionExpired, never NetworkError

- **GIVEN** a MockEngine that responds 401 to the Global fetch AND responds 401 to the subsequent `POST /api/v1/auth/refresh` (a terminal 401 surfaced by the `Auth` plugin)
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND it is NOT `NetworkError` AND NOT the retryable `Error` AND the `signin_error_network` (connectivity) copy is not the selected state

#### Scenario: A 401 on the retry after a successful refresh maps to SessionExpired

- **GIVEN** a token is stored AND a MockEngine that responds 401 to the Global fetch, `200` with a fresh pair to `POST /api/v1/auth/refresh`, AND 401 again to the retried Global fetch carrying the fresh access token
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND the shared client has invalidated the session (the token store is cleared), so `SessionExpiryEffect` re-routes instead of leaving the redirect placeholder stranded

#### Scenario: 5xx / network-IO maps to NetworkError

- **GIVEN** a MockEngine returning bare HTTP 500 (or throwing `IOException`)
- **WHEN** the repository processes the result
- **THEN** the outcome is `NetworkError` AND no crash occurs AND the outcome is NOT `SessionExpired`

#### Scenario: Every fetch result maps to exactly one outcome

- **WHEN** inspecting the repository result mapping and the `GlobalTimelineOutcome` sealed type
- **THEN** each of HTTP 200, terminal 401, 400, 5xx, and network/IO failure maps to exactly one `GlobalTimelineOutcome` member (`Loaded` / `SessionExpired` / `Error` / `NetworkError`); terminal 401 maps to `SessionExpired` (navigation remains delegated to the shipped `Auth` plugin) AND any other unenumerated non-2xx falls to the defined `NetworkError` fallback. There is NO branch emitting a generic "load failed" copy — but the `NetworkError` fallback itself is a DEFINED branch (required because the match is over an `Int`), not a generic-copy fallthrough

### Requirement: Screen state mapping covers loading, content, empty, error, and both rate-limit states

The screen SHALL render one of six visual states, all copy via `stringResource`, following the canonical loading/refresh pattern (`mobile-design-system` § "Canonical list loading and refresh pattern" — never two simultaneous progress indicators):
- **Loading** (initial load, no content yet) → a skeleton placeholder list AND a node with `stringResource(Res.string.timeline_loading)`, with at most one in-content indicator; the pull-to-refresh spinner is NOT shown during the initial load.
- **Content** (`Loaded` with non-empty posts) → the post-card list. During a **refresh** of already-loaded content the screen SHALL continue rendering the `Content` state (the post list stays mounted) with the pull-to-refresh spinner shown over it — it MUST NOT revert to the `Loading` skeleton.
- **Empty** (`Loaded`, empty posts, no `upsell`) → the loading-skeleton presentation reusing `stringResource(Res.string.timeline_loading)` ("*Sedang memuat postingan…*"). The existing `timeline_loading` key already holds the exact copy `docs/03-UX-Design.md` § Empty State prescribes for the Global-empty edge case (which it frames as a loading skeleton because Global is effectively never empty), so NO new `timeline_empty_global` key is added. The Empty `GlobalTimelineUiState` member remains distinct from Loading at the projection level even though both render the same skeleton + copy.
- **Error** (`NetworkError` or retryable `Error`) → a node with `stringResource(Res.string.signin_error_network)` AND a retry control labelled `stringResource(Res.string.cta_retry)`.
- **Rate-limit hard** (`Loaded`, empty posts, `upsell.hard = true`) → the shared `HardLimitState` list state: a node with `stringResource(Res.string.timeline_limit_hard)` (distinct from the empty copy) AND an "Aktifkan Premium" button (`cta_activate_premium`) that invokes the hoisted `onActivatePremium(PaywallEntry.TIMELINE_CAP)`.
- **Rate-limit soft** (`Loaded`, non-empty posts, `upsell.soft = true`) → the post list AND, as its first item, the shared non-blocking `SoftLimitBanner`: `stringResource(Res.string.timeline_limit_soft)` AND an "Aktifkan Premium" text button (`cta_activate_premium`) that invokes the hoisted `onActivatePremium(PaywallEntry.TIMELINE_CAP)`.

Both read limits are Free-only: `timeline-read-rate-limit` skips both buckets for `premium_active` and `premium_billing_retry`. So the read-cap Premium path never reaches a server-Premium caller, and the hard and soft states both carry it. The host (`appEntryProvider`'s `HomeRoute` entry, through `AppShellScreen` → `HomeScreen`) already maps `onActivatePremium(entry)` to a `PaywallRoute(entry)` push, so `TIMELINE_CAP` needs no new host wiring. During the post-purchase webhook-lag window (`purchaseConfirmed = true`, `mobile-premium-entitlement` § "Upsell surfaces show the activating notice during the webhook-lag window"):
- the soft banner SHALL NOT render at all. The soft cap blocks no reading, so a buyer needs neither the pitch nor a notice;
- the hard state SHALL render `premium_activating_body` in place of `timeline_limit_hard`, and its button SHALL become "Coba lagi" (`cta_retry`), which re-fetches page 1 through the feed's existing reload path instead of opening the paywall.

The screen state SHALL be modeled as a Compose-free `GlobalTimelineUiState` data class (or sealed type) plus a pure projection (`globalTimelineUiState(outcome: GlobalTimelineOutcome?, isInitialLoad: Boolean, deletedPostIds: Set<String> = emptySet()): GlobalTimelineUiState`) — mirroring `mobile-nearby-timeline`'s `NearbyTimelineUiState` — so the outcome→state mapping is deterministically unit-testable in commonTest without composing the UI. The projection SHALL map `isInitialLoad = true` to `Loading`, and otherwise map the `outcome` to its state — so that during a refresh (`isInitialLoad = false`, a previous `Loaded` retained) it returns `Content`, NOT `Loading`. The pull-to-refresh `isRefreshing` value is carried separately (passed to `PullToRefreshBox`), NOT folded into this projection. The projection MUST carry no PII (no `author_user_id`, no coordinates). The projection SHALL drop every post whose id is in `deletedPostIds` (the app-wide session-deleted set, `mobile-post-deletion`) without a re-fetch, and SHALL decide the hard-limit state from the RAW page: a page emptied only by session deletions projects to `Empty`, never `HardLimit`.

#### Scenario: Projection maps each outcome to its state with the initial-vs-refresh distinction

- **WHEN** the projection is invoked for `isInitialLoad = true` (any outcome), for `Loaded(non-empty, no upsell)` with `isInitialLoad = false`, for `Loaded(empty, no upsell)`, for `Loaded(empty, upsell.hard)`, for `Loaded(non-empty, upsell.soft)`, and for `NetworkError`
- **THEN** the `isInitialLoad = true` call returns `Loading`; each non-initial call returns the corresponding content / empty / hard-limit / soft-limit / error state respectively, deterministically (no wall-clock or platform dependency)

#### Scenario: Refresh of loaded content keeps the list and shows only the pull-to-refresh spinner

- **GIVEN** the screen in the `Content` state with loaded posts
- **WHEN** a refresh is in flight (reload triggered while content exists)
- **THEN** the post-card list remains rendered (the state stays `Content`, the skeleton is NOT shown) AND the `PullToRefreshBox` `isRefreshing` argument is `true` AND no separate in-content `CircularProgressIndicator` is rendered

#### Scenario: Error shows network copy and a retry control

- **WHEN** the outcome is `NetworkError`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.signin_error_network)` AND a clickable node whose text matches `stringResource(Res.string.cta_retry)`

#### Scenario: Empty Global renders the loading-skeleton copy

- **WHEN** the outcome is `Loaded` with empty posts and no `upsell` (`isInitialLoad = false`) — the `Empty` `GlobalTimelineUiState` member
- **THEN** the rendered tree renders the loading-skeleton presentation with a node whose text matches `stringResource(Res.string.timeline_loading)` (reusing the existing key per the Empty-state note) AND renders zero post cards AND no new `timeline_empty_global` key is referenced

#### Scenario: The hard read-cap state offers the Premium path as TIMELINE_CAP

- **GIVEN** the Global screen composed with a recording `onActivatePremium` over an outcome `Loaded` with empty posts and `upsell.hard = true`
- **WHEN** the "Aktifkan Premium" control of the hard-limit state is activated
- **THEN** the rendered tree contains `stringResource(Res.string.timeline_limit_hard)` AND `onActivatePremium` fires exactly once with `PaywallEntry.TIMELINE_CAP`

#### Scenario: The soft read-cap banner offers the Premium path as TIMELINE_CAP

- **GIVEN** the Global screen composed with a recording `onActivatePremium` over an outcome `Loaded` with posts and `upsell.soft = true`
- **WHEN** the banner's "Aktifkan Premium" control is activated
- **THEN** the post cards AND the `timeline_limit_soft` banner are rendered AND `onActivatePremium` fires exactly once with `PaywallEntry.TIMELINE_CAP`

#### Scenario: After a confirmed purchase the hard state shows the activating notice and a reload

- **GIVEN** the Global screen whose Koin graph binds a `PremiumEntitlementSession` on which `onPurchaseConfirmed()` has run, over an outcome `Loaded` with empty posts and `upsell.hard = true`
- **WHEN** the state renders and its "Coba lagi" control is activated
- **THEN** the tree shows `premium_activating_body` AND neither `timeline_limit_hard` nor an "Aktifkan Premium" control AND the first page is fetched a second time

#### Scenario: After a confirmed purchase the soft banner is not rendered

- **GIVEN** the same confirmed session over an outcome `Loaded` with posts and `upsell.soft = true`
- **WHEN** the feed renders
- **THEN** the post cards are rendered AND neither `timeline_limit_soft`, `premium_activating_body` nor an "Aktifkan Premium" control is in the tree

#### Scenario: Session-deleted posts are filtered without turning the page into the hard-limit state

- **WHEN** the projection is invoked with `isInitialLoad = false`, an outcome `Loaded` whose posts include id `D`, and `deletedPostIds = {D}`; and separately with a `Loaded` page whose only post is `D` and no `upsell`
- **THEN** the first call's state omits `D` and keeps the other posts in order AND the second call returns `Empty` (not `HardLimit`, which is decided from the raw page) — backed by `GlobalTimelineViewModelTest.deletingTheLastPost_projectsEmpty` and `capCopy_isDecidedFromTheRawPage_soAPageEmptiedByDeletionIsEmpty_notHardLimit`

### Requirement: Repository, ApiClient wired as Koin singletons behind a testable seam, reusing SessionIdProvider

`GlobalTimelineApiClient` and `GlobalTimelineRepository` SHALL be registered in the commonMain Koin `mobileModule`. `GlobalTimelineRepository` SHALL be bound behind a `GlobalTimelineFlow` interface (`single<GlobalTimelineFlow> { get<GlobalTimelineRepository>() }`) so a `FakeGlobalTimelineFlow` can drive the screen tests, mirroring the Nearby seam. The Global graph SHALL reuse the existing `SessionIdProvider` singleton (no new session-id provider is registered).

#### Scenario: Koin registers the Global graph behind the flow interface and reuses SessionIdProvider

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt`
- **THEN** `mobileModule` declares singletons for `GlobalTimelineApiClient` and `GlobalTimelineRepository` AND binds `single<GlobalTimelineFlow> { get<GlobalTimelineRepository>() }` AND the Global client resolves the **existing** `SessionIdProvider` single (no second `SessionIdProvider` registration is added)

### Requirement: Global feed load state is scoped to the HomeRoute NavEntry and survives tab switch and the composer round-trip

The Global feed's first-page load state (the fetched outcome + the **initial-load flag** + the **refreshing flag** + the reload trigger) SHALL be held in a `HomeRoute`-scoped `GlobalTimelineViewModel` (resolved via `viewModel { … }` under the root `NavDisplay`'s `rememberViewModelStoreNavEntryDecorator()` for `HomeRoute` — `mobile-app-scaffold` § "NavDisplay scopes per-entry saveable state and ViewModels via entry decorators"), NOT in composition-scoped `remember` and NOT in a per-tab NavEntry store. The first page SHALL load exactly once on the ViewModel's construction (the first time the Global tab/page is shown). The ViewModel SHALL expose exactly ONE `uiState: StateFlow<GlobalTimelineUiState>` produced via `combine(_outcome, _isInitialLoad, postDeleteRepository.deletedPostIds) { … }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GlobalTimelineUiState.Loading)`, whose projection delegates to the pure `globalTimelineUiState(outcome, isInitialLoad, deletedPostIds)` function (reused, not reimplemented) — so the outcome→state mapping is owned by the ViewModel and is NOT recomputed in the composable. The initial-load flag SHALL be an INTERNAL (private) `MutableStateFlow` reflected only through `uiState` (which projects to `Loading` until the first outcome arrives); it SHALL NOT be a separate public flow. The raw fetched `GlobalTimelineOutcome` SHALL remain exposed as the ViewModel's domain-state seam (it carries cursor paging state and is read by the inline-like / load-more controllers and the white-box ViewModel tests; it is NOT a screen-rendered `XxxUiState`). The pull-to-refresh indicator SHALL be a SEPARATE `isRefreshing` flag, NOT folded into `uiState` (per docs/11 §2.2, "data class when fields vary independently"). On `reload()` it SHALL keep the existing outcome and set `isRefreshing = true` (so `uiState` keeps projecting `Content`), then swap the outcome and clear `isRefreshing` on completion. Pull-to-refresh and the error-retry control SHALL re-fetch page 1 via the ViewModel. Because the ViewModel is scoped to `HomeRoute` (which survives both feed swipes/tab switches and the composer being pushed above it), switching/swiping away from the Global feed and back, or opening the composer and returning without posting, SHALL NOT re-fetch the Global feed. The one exception is a successful post: the HomeRoute feed reload key changes (`mobile-post-creation` § "Successful post returns to Home and refreshes the Nearby and Global feeds"), and the ViewModel SHALL re-fetch page 1 once through `reload()`. That happens on return if the Global page is on screen, otherwise the next time it is shown. The ViewModel records the first key it observes without fetching.

#### Scenario: ViewModel loads once on construction and reloads on pull-to-refresh / retry

- **GIVEN** a commonTest `GlobalTimelineViewModel` over a `FakeGlobalTimelineFlow`
- **WHEN** the ViewModel is constructed
- **THEN** `loadFirstPage()` is invoked exactly once and the outcome is exposed; AND a subsequent `reload()` invokes `loadFirstPage()` a second time

#### Scenario: VM exposes one uiState StateFlow via stateIn delegating to the pure projection

- **WHEN** inspecting `GlobalTimelineViewModel`
- **THEN** it exposes a single `uiState: StateFlow<GlobalTimelineUiState>` produced via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GlobalTimelineUiState.Loading)` AND for the held `(outcome, isInitialLoad)` and the shared repository's current `deletedPostIds` its value equals `globalTimelineUiState(outcome, isInitialLoad, deletedPostIds)` (the pure function is reused, not reimplemented) AND the initial-load flag is NOT exposed as a separate public flow

#### Scenario: reload keeps the prior outcome and toggles isRefreshing, with uiState staying Content

- **GIVEN** a `GlobalTimelineViewModel` that has loaded a `Loaded` outcome (so `uiState.value` is `Content`) AND a `backgroundScope` collector on `uiState`
- **WHEN** `reload()` is invoked and is in flight
- **THEN** `isRefreshing` is `true` AND `uiState.value` stays `Content` (it does NOT revert to `Loading`) AND the previously exposed `Loaded` outcome is retained (not nulled); on completion `isRefreshing` returns to `false` and the outcome is swapped

#### Scenario: uiState retains the resolved state across a fresh collector (configuration-change proxy)

- **GIVEN** a `GlobalTimelineViewModel` whose load resolved to a `Loaded` outcome so `uiState.value` is `Content`
- **WHEN** the screen composition is recreated (the configuration-change case) and a fresh `backgroundScope` collector re-collects the same entry-scoped ViewModel's `uiState`
- **THEN** the re-collected `uiState.value` is still `Content` (the outcome was retained by the entry-scoped ViewModel, not reset to `Loading`)

#### Scenario: GlobalFeed observes the entry-scoped ViewModel's single uiState, not a composition-local projection

- **WHEN** inspecting the Global feed composable in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/GlobalTimelineScreen.kt`
- **THEN** the feed collects the ViewModel's single `uiState` (plus the separate `isRefreshing` flag) via `collectAsStateWithLifecycle()` AND does NOT recompute `globalTimelineUiState(...)` in the composable over separately-collected `outcome` / `isInitialLoad` flows

#### Scenario: A load failure maps to the existing retryable error

- **GIVEN** a `FakeGlobalTimelineFlow` whose `loadFirstPage()` throws
- **WHEN** the `GlobalTimelineViewModel` loads
- **THEN** its exposed outcome is `GlobalTimelineOutcome.NetworkError` (the retryable state — no special outcome member for this) AND its `uiState.value` projects to `Error`

#### Scenario: A changed feed reload key re-fetches page 1 once

- **GIVEN** a `GlobalTimelineViewModel` whose initial load completed (fetch count 1) and which has observed feed reload key `k`
- **WHEN** it observes key `k + 1`
- **THEN** `loadFirstPage()` is invoked a second time (count 2) through `reload()` AND observing `k + 1` again does not fetch

### Requirement: Test coverage for the screen, projection, and networking

The change SHALL ship: (1) a Robolectric `GlobalTimelineScreenTest` (`mobile/app/src/androidUnitTest/...`) covering the initial render plus each of the six visual states via a `FakeGlobalTimelineFlow`, added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the `*ScreenTest` convention); (2) a commonTest `GlobalTimelineUiStateTest` for the pure outcome→state projection; (3) MockEngine-backed `GlobalTimelineApiClient` / `GlobalTimelineRepository` tests verifying the endpoint path (no spatial params), mixed-case + distance-less wire parsing (fixtures use the shipped keys, plus the snake_case-only negative regression guard and a "no distanceM" assertion), the reused `X-Session-Id` header, `upsell` parsing, and the status→outcome mapping.

#### Scenario: Test classes exist and are discoverable

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest`
- **THEN** `GlobalTimelineScreenTest`, `GlobalTimelineUiStateTest`, and the `GlobalTimelineApiClient`/`Repository` MockEngine tests are discovered AND each documented state / mapping corresponds to at least one `@Test`

#### Scenario: Screen test is excluded from the Release variant

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the Release-variant exclude block lists `**/GlobalTimelineScreenTest*` alongside the existing `*ScreenTest` exclusions AND `:mobile:app:testDevReleaseUnitTest` passes

### Requirement: Global post card opens post detail via a hoisted onOpenPost lambda

The Global post card (the shared `mobile-post-card` composable as of `mobile-timeline-card-redesign`) SHALL be tappable: it SHALL invoke a hoisted `onOpenPost(...)` lambda carrying the card's **non-PII display fields** (`postId`, `content`, `cityName`, `createdAtIso`, `likedByViewer`, `replyCount`, `authorUsername`, `authorDisplayName`, and `distanceM = null` since Global has no spatial filter) — and explicitly NOT `latitude`/`longitude` and NOT the author UUID. The lambda is a host-level callback (wired by `mobile-home-tab-host` to push `PostDetailRoute` onto the root back stack), NOT a back-stack reference, so `GlobalTimelineScreen` SHALL remain navigation-free. As of `mobile-inline-post-actions` the card's action row is wired on this surface: the like affordance routes to the shared inline-like path (§ "Inline like on Global cards reuses the shared controller and like seam") and the reply affordance invokes a hoisted `onOpenPostReply(...)` lambda carrying the SAME non-PII display fields with `distanceM = null` (wired by `mobile-home-tab-host` to push `PostDetailRoute` with `focusReplyComposer = true`); the whole-card `onOpenPost` keeps pushing with the default `focusReplyComposer = false`. NO distance is rendered or passed (Global has no distance), consistent with `mobile-global-timeline` § "Post card renders only API-returned display fields, no distance, no PII". As of `mobile-profile-screen` the card's **identity header** is a separate tap target (per `mobile-post-card` § "Whole-card tap opens the detail; the identity header opens the author's profile"): `GlobalTimelineScreen` SHALL hoist an `onOpenProfile(authorUserId: String)` lambda and bind each card's parameterless `onOpenProfile` to `{ onOpenProfile(post.authorUserId) }`, supplying the `authorUserId` it already parses from the Global DTO (`author_user_id`, never rendered, never serialized into the card or `PostDetailRoute` payload). The screen-level `onOpenProfile` is a host-level callback (wired by `mobile-home-tab-host` to push `ProfileRoute(authorUserId)` onto the root back stack), NOT a back-stack reference, so `GlobalTimelineScreen` stays navigation-free.

#### Scenario: Tapping a Global card invokes onOpenPost with no distance and no coordinates

- **GIVEN** the Global feed composed with a loaded post and a recording `onOpenPost` callback
- **WHEN** the post card is tapped (outside the action row and the identity header)
- **THEN** `onOpenPost` fires exactly once carrying the card's `postId`/`content`/`cityName`/`createdAtIso`/`likedByViewer`/`replyCount`/`authorUsername`/`authorDisplayName` with `distanceM = null` AND the payload contains no `latitude`/`longitude` and no author UUID

#### Scenario: Tapping the reply affordance invokes the reply-shortcut callback, not the whole-card open

- **GIVEN** the Global feed composed with a loaded post and recording `onOpenPost` + `onOpenPostReply` callbacks
- **WHEN** the card's reply affordance is tapped
- **THEN** `onOpenPostReply` fires exactly once carrying the same non-PII display fields with `distanceM = null` AND `onOpenPost` does NOT fire

#### Scenario: Tapping a Global card's identity header invokes onOpenProfile with the author id

- **GIVEN** the Global feed composed with a loaded post whose `author_user_id = "11111111-1111-1111-1111-111111111111"` and a recording screen-level `onOpenProfile` callback
- **WHEN** the card's identity header (avatar/name/handle) is tapped
- **THEN** the screen-level `onOpenProfile` fires exactly once carrying `authorUserId = "11111111-1111-1111-1111-111111111111"` AND `onOpenPost` does NOT fire AND the UUID is not rendered in the card tree

#### Scenario: GlobalTimelineScreen remains navigation-free

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/GlobalTimelineScreen.kt`
- **THEN** the card-tap, reply-shortcut, and identity-tap are delivered via the hoisted `onOpenPost` / `onOpenPostReply` / `onOpenProfile` lambdas only; the screen holds no back-stack reference and performs no back-stack push of its own

### Requirement: Terminal 401 renders a neutral session-expired redirect state, not the connectivity error

When the fetch outcome is `SessionExpired` (terminal 401), `GlobalTimelineScreen` SHALL render a neutral redirect placeholder — a short notice via `stringResource` (e.g. `timeline_session_redirect` "Mengalihkan ke halaman masuk…") with **no** retry control — and SHALL NOT render `stringResource(Res.string.signin_error_network)` nor any "Coba lagi" retry. The connectivity-error state (`signin_error_network` + `cta_retry`) remains reserved exclusively for the `NetworkError` outcome (genuine transport failure). This is the in-screen complement to the reliable `SignInScreen` re-route (`mobile-auth-signin`).

#### Scenario: SessionExpired renders the redirect placeholder, not the connectivity error

- **WHEN** the outcome is `SessionExpired`
- **THEN** the rendered tree contains the neutral redirect notice AND does NOT contain `stringResource(Res.string.signin_error_network)` AND does NOT contain a `stringResource(Res.string.cta_retry)` control

#### Scenario: NetworkError still shows the connectivity copy and retry

- **WHEN** the outcome is `NetworkError`
- **THEN** the rendered tree contains `stringResource(Res.string.signin_error_network)` AND a retry control labelled `stringResource(Res.string.cta_retry)` (unchanged from the prior behavior)

### Requirement: Inline like on Global cards reuses the shared controller and like seam

Activating a Global card's like affordance SHALL run the SAME inline-like lifecycle as Nearby — the shared, Compose-free commonMain inline-like controller (target-shape `ui/timeline/`, per `mobile-nearby-timeline` § "Inline like on Nearby cards is optimistic, status-driven, and reuses the shipped like seam") driving the `LikeFlow` Koin singleton (the existing `PostDetailRepository`). `GlobalTimelineViewModel` SHALL delegate to that controller; this surface MUST NOT introduce its own copy of the optimistic/revert/in-flight/cap lifecycle, a second like ApiClient/repository, or a duplicate status→`LikeOutcome` mapping. Behavior on this surface is identical: optimistic flip of the tapped post's `likedByViewer` inside the retained `Loaded` outcome; per-post in-flight guard (re-taps ignored while in flight); `Liked`/`Unliked` → state stands; `RateLimited(retryAfterSeconds)` → revert + set the one-shot cap-dialog state (nullable state cleared via an `onLikeCapDialogDismissed()`-style callback per docs/11 § 2.2 — no `Channel`/`SharedFlow`); `PostGone` → revert + trigger the existing `reload()`; `NetworkError` → revert with NO error surface in v1 (the same spec-recorded deferral as Nearby).

#### Scenario: Global like tap optimistically flips through the shared seam

- **GIVEN** the Global feed in the `Content` state with a post whose `likedByViewer = false` AND a fake `LikeFlow` returning `LikeOutcome.Liked`
- **WHEN** the post's like affordance is activated
- **THEN** the card reflects the liked treatment immediately AND `toggleLike` was invoked exactly once with (that post's id, `currentlyLiked = false`)

#### Scenario: RateLimited on Global reverts and raises the same one-shot cap state

- **GIVEN** a fake `LikeFlow` returning `LikeOutcome.RateLimited(retryAfterSeconds = 1140)`
- **WHEN** a not-liked Global post's like affordance is activated
- **THEN** the flip is reverted AND the Global surface's cap-dialog state carries `1140` AND the dismiss callback clears it to null

#### Scenario: PostGone and NetworkError mirror the Nearby handling

- **WHEN** the toggle outcome is `PostGone`, and separately `NetworkError`, on a Global post
- **THEN** the `PostGone` case reverts the flip AND re-invokes the Global `loadFirstPage()` (reload), AND the `NetworkError` case reverts the flip with no error node, dialog, or banner added (the declared v1 posture)

#### Scenario: Global delegates to the shared controller — no per-feed duplicate

- **WHEN** inspecting `GlobalTimelineViewModel` and the inline-like controller
- **THEN** `GlobalTimelineViewModel` delegates the like lifecycle to the SAME shared controller class `NearbyTimelineViewModel` uses AND no Global-specific copy of the optimistic/revert/in-flight/cap logic and no second like client/repository exists

### Requirement: A rate-limited inline like opens the Free like-cap dialog on the Global surface

While the Global inline-like cap state is set, the Global surface SHALL render the shared `mobile-cap-upsell-dialog` component with the like body copy — `stringResource(Res.string.post_detail_likes_cap_upsell)` (the verbatim `docs/03-UX-Design.md:187` modal body) formatted with the live countdown derived from the carried `retryAfterSeconds`. Dismissing (the "Tutup" button, the scrim, or back) SHALL clear the one-shot state; the dialog SHALL NOT re-show until a new `RateLimited` like sets it again.

#### Scenario: A 429 like on Global shows the dialog with the verbatim body copy

- **GIVEN** the Global cap-dialog state is set with a `retryAfterSeconds` value
- **WHEN** the Global surface renders
- **THEN** the cap-upsell dialog is visible AND contains a node whose text matches `stringResource(Res.string.post_detail_likes_cap_upsell)` formatted with the countdown string

#### Scenario: Dismiss clears the Global one-shot state

- **WHEN** the "Tutup" control is activated
- **THEN** the dialog is gone AND the Global cap state is null AND recomposition does not re-show it

### Requirement: Pull-to-refresh re-fetches the first page; cursor load-more is wired

The screen SHALL provide pull-to-refresh (Material 3 `PullToRefreshBox` or equivalent) that re-invokes the first-page fetch via the ViewModel's `reload()`. During a refresh the already-loaded content SHALL remain mounted (the scrollable is never torn down); the `PullToRefreshBox` `isRefreshing` argument SHALL reflect the **refresh-of-existing-content** state only, NOT the initial load (per `mobile-design-system` § "Canonical list loading and refresh pattern"). `next_cursor` SHALL be parsed and retained on the `Loaded` outcome AND SHALL drive cursor-based load-more per the § "Global feed wires cursor load-more" requirement (which follows `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern"). A pull-to-refresh (or retry) reload re-fetches the first page and SHALL reset paging state — any appended later pages are dropped and the end-reached flag is cleared.

#### Scenario: Pull-to-refresh re-invokes the fetch and keeps content visible

- **GIVEN** a `FakeGlobalTimelineFlow` counting fetch invocations, the screen in the `Content` state
- **WHEN** the pull-to-refresh gesture is triggered after the initial load
- **THEN** the fetch is invoked again (invocation count increases) for the first page AND the existing post-card list remains rendered during the refresh (the list is not replaced by the loading skeleton)

#### Scenario: Initial load does not show the pull-to-refresh spinner

- **WHEN** the screen is in its initial-load state
- **THEN** the `PullToRefreshBox` `isRefreshing` argument is `false` (only the skeleton/initial indicator shows) — exactly one progress indicator total

#### Scenario: Pull-to-refresh works from the empty / error state

- **GIVEN** the screen in the empty or error state (a non-`Content` post-load state) with a counting `FakeGlobalTimelineFlow`
- **WHEN** the pull-to-refresh gesture is performed
- **THEN** the reload fetch is invoked (the empty/error state is rendered inside a scrollable so the gesture is recognized, per `mobile-design-system` § "Canonical list loading and refresh pattern") AND the state remains that same non-`Content` state during the refresh

#### Scenario: Refresh resets paging to the first page

- **GIVEN** the Global feed with a first page plus at least one appended load-more page
- **WHEN** a pull-to-refresh reload completes
- **THEN** the list shows a fresh first page (the previously appended later pages are dropped) AND the end-reached flag is cleared so load-more can run again

### Requirement: Global feed wires cursor load-more

`GlobalTimelineViewModel` SHALL append subsequent Global pages via the shared load-more controller following `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern": scrolling near the end issues a follow-up `GET /api/v1/timeline/global` carrying the retained `cursor` (the Global feed carries NO `lat`/`lng`/`radius_m` — cursor only), appends the page's posts below the existing list, advances the cursor, stops at a null cursor (end-reached), and shows the load-more footer / non-destructive retry-on-error per the canonical pattern. Load-more pages SHALL NOT re-evaluate `upsell` (the soft/hard rate-limit state is a first-page concern); a load-more page returning empty posts is treated as end-reached. The `HomeRoute`-scoped ViewModel scoping, the inline-like seam, and the PII discipline are unchanged.

#### Scenario: Scrolling near the end issues a cursor-bearing follow-up

- **GIVEN** the Global feed loaded with a first page whose `Loaded.nextCursor = "c1"` AND a MockEngine/fake capturing requests
- **WHEN** the user scrolls near the end of the list
- **THEN** exactly one follow-up `GET /api/v1/timeline/global` is issued carrying `cursor=c1` AND it carries NO `lat`/`lng`/`radius_m` parameter

#### Scenario: The second page appends below the first and advances the cursor

- **GIVEN** a fake returning a second page of posts with `nextCursor = "c2"` for `cursor = "c1"`
- **WHEN** load-more completes
- **THEN** the second page's posts are appended below the first page (page-1 posts retained) AND the feed's current cursor is `"c2"` AND the inline-like / open-detail affordances work on appended cards exactly as on first-page cards

#### Scenario: A null cursor stops further load-more

- **GIVEN** the Global feed whose latest page returned `nextCursor = null`
- **WHEN** the user scrolls to the end again
- **THEN** no further `GET /api/v1/timeline/global` request is issued AND no load-more footer spinner is shown (end-reached)

#### Scenario: A load-more failure keeps the loaded posts and offers retry

- **GIVEN** the Global feed with a loaded first page AND a load-more fetch that fails (network/5xx)
- **THEN** the first-page posts remain rendered AND a non-destructive load-more error footer with a retry control is shown AND retry re-issues the `cursor`-bearing follow-up for the same cursor

### Requirement: Global cards show the Diedit label from the decoded editedAt

`GlobalTimelineApiClient`'s `GlobalPostDto` SHALL decode the optional bare camelCase `editedAt` key (`val editedAt: String? = null`; an absent key decodes to `null`, not a failure) of the shipped `GET /api/v1/timeline/global` wire. The display projection `GlobalTimelinePost` SHALL carry it (`editedAt: String?`, the ISO timestamp only: no PII, no coordinate), and the `GlobalTimelineScreen` card mapper (`toCardModel()`) SHALL pass it to `PostCardModel.editedAt`. The shared card then renders or omits the "Diedit {relative time}" label per `mobile-post-card` § "The card shows the \"Diedit\" label for an edited post". No other Global field, state or request changes.

#### Scenario: An edited Global post decodes editedAt and shows the label

- **GIVEN** a Global 200 body whose post object carries `"editedAt": "<ISO timestamp>"` in the shipped mixed-case wire
- **WHEN** the feed renders that post
- **THEN** the DTO's `editedAt` equals the timestamp AND the post's card shows the "Diedit" label

#### Scenario: An unedited Global post shows no label

- **GIVEN** a Global 200 body whose post object has no `editedAt` key
- **WHEN** the feed renders that post
- **THEN** the DTO's `editedAt` is `null` AND the post's card shows no "Diedit" label

### Requirement: Global cards show the Premium badge from the decoded flag

`GlobalTimelineApiClient`'s `GlobalPostDto` SHALL decode the bare camelCase `authorIsPremium` key of the shipped `GET /api/v1/timeline/global` wire as `val authorIsPremium: Boolean = false`, so a body from an older backend still decodes. The display projection `GlobalTimelinePost` SHALL carry it, and the `GlobalTimelineScreen` card mapper (`toCardModel()`) SHALL pass it to `PostCardModel.authorIsPremium`. The shared card then shows or omits the badge per `mobile-post-card` § "The card shows the Premium badge next to a Premium author's name". No other Global field, state or request changes.

#### Scenario: A Premium author's Global post shows the badge

- **GIVEN** a Global 200 body with one post carrying `"authorIsPremium": true` and one carrying `"authorIsPremium": false`
- **WHEN** the feed renders them
- **THEN** only the first post's card shows the badge

#### Scenario: An older backend's Global body shows no badge

- **GIVEN** a Global 200 body whose post object has no `authorIsPremium` key
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the DTO's `authorIsPremium` is `false`

