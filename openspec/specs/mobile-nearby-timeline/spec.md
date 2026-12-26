# mobile-nearby-timeline Specification

## Purpose
The mobile Nearby-timeline surface — the first authenticated product screen in `:mobile:app`. `NearbyTimelineScreen` (hosted by the repurposed `HomeScreen`) loads `GET /api/v1/timeline/nearby` through a status-driven `NearbyTimelineRepository` / `NearbyTimelineFlow` seam and renders post cards (content, `city_name`, the shared `DistanceRenderer` distance, `created_at`, and the interactive `liked_by_viewer` + `reply_count` action row — inline like + reply shortcut as of `mobile-inline-post-actions`) in a Material 3 pull-to-refresh `LazyColumn` under `NearYouTheme`, mapping every fetch result to exactly one of eight explicit states — loading / content / empty / error / missing position / outside Indonesia / rate-limit-hard / rate-limit-soft — with no generic fallthrough. PII discipline is enforced: the `author_user_id` UUID and raw `latitude`/`longitude` are never rendered or logged, and the response DTOs mirror the SHIPPED mixed-case wire (`authorUserId`/`distanceM`/`createdAt`/`nextCursor` camelCase; `city_name`/`liked_by_viewer`/`reply_count` snake), not the spec's stale snake_case example. Device location is stubbed behind a `LocationProvider` seam (fixed Jakarta coordinate at the Free-tier 20 km radius — real GPS/permission is a tracked follow-up), and a per-process `SessionIdProvider` supplies the `X-Session-Id` header so the backend's per-session soft-cap accounting engages. This establishes the post-card + list visual pattern that later product screens inherit.
## Requirements
### Requirement: NearbyTimelineScreen renders the Nearby feed surface

The mobile app SHALL ship a composable `NearbyTimelineScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/NearbyTimelineScreen.kt`) that renders the authenticated Nearby feed. The screen is navigation-free (it holds no back-stack reference and is embedded directly by `HomeScreen` as the Nearby pager page). The screen SHALL be **inset-free**: it MUST NOT declare its own `Scaffold` or `TopAppBar` (the app section shell owns the single inset-owning `Scaffold` per `mobile-design-system` § "The app shell owns a single Scaffold and window insets"). The screen SHALL display: (a) a scrollable list of post cards — the shared `mobile-post-card` composable, whose action row is interactive as of `mobile-inline-post-actions`; field discipline per the § "No author identifier or coordinate is rendered or logged" requirement — wrapped in a pull-to-refresh container that **fills the available space** between the tab row and the bottom navigation; (b) the loading / empty / error / rate-limit states per the § "Screen state mapping" requirement. The screen SHALL NOT render a redundant in-screen header duplicating the selected section/tab (the `timeline_nearby_title` "*Post dari lokasi ini*" `TopAppBar` title is removed — see the `shared-resources` retention note and the docs amendment; the location disambiguation it previously carried moves to the one-time onboarding hint per `docs/03-UX-Design.md`). No hardcoded UI string literals SHALL appear in the screen source. The screen SHALL render under `NearYouTheme` (light/dark).

#### Scenario: Screen renders inset-free with no redundant header

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/NearbyTimelineScreen.kt`
- **THEN** the screen declares no `Scaffold` and no `TopAppBar` AND renders no node whose text matches `stringResource(Res.string.timeline_nearby_title)` (the redundant "Post dari lokasi ini" header is removed)

#### Scenario: The post list fills the available space

- **GIVEN** `NearbyTimelineScreen` composed under `NearYouTheme` with a fake emitting a loaded list, inside the shell's padded body
- **THEN** the pull-to-refresh list occupies the full height between the tab row and the bottom navigation (the list is `fillMaxSize` under the shell-provided padding, with no extra header band or unfilled gap)

#### Scenario: No hardcoded UI strings in NearbyTimelineScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/NearbyTimelineScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / similar UI-string-bearing call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

### Requirement: HomeScreen hosts NearbyTimelineScreen and routing is unchanged

`HomeScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt`, mapped from the `HomeRoute` `NavKey` by the `entryProvider`) SHALL be the Nearby/Following/Global **tab host** (per the `mobile-home-tab-host` capability) rather than a direct single-feed host. `NearbyTimelineScreen` SHALL be rendered as the **Nearby tab's** content within that host (Nearby is the default authenticated tab). `RootRouterScreen` SHALL continue to route the authenticated path to `HomeRoute` — the authenticated routing **target** (Home) is unchanged; only `HomeScreen`'s internal body changes. `HomeScreen` SHALL NOT render `home_placeholder_title` or `home_placeholder_version` (those strings are retained in the catalog but unreferenced by `HomeScreen`).

#### Scenario: HomeScreen's Nearby tab renders the Nearby timeline content

- **WHEN** a test composes the `HomeScreen` composable under `NearYouTheme` with the timeline fake emitting a loaded list (the Nearby tab is selected by default)
- **THEN** the rendered tree renders the Nearby feed surface (the `NearbyTimelineScreen` post list / its loading skeleton — asserted via the Nearby feed list test tag / Nearby-only content, NOT the removed `timeline_nearby_title` header) AND contains NO node whose text matches `stringResource(Res.string.home_placeholder_title)`

#### Scenario: RootRouterScreen still routes to HomeRoute

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/RootRouterScreen.kt`
- **THEN** the authenticated branch routes to `HomeRoute` (the `HomeScreen` tab-host composable) — the routing **target** is unchanged (Home); this change introduces no edit to `RootRouterScreen`'s routing targets

### Requirement: SessionIdProvider yields a stable per-process session id

`SessionIdProvider` SHALL compute its session id EXACTLY ONCE — captured at construction into a `val`/field (e.g., `val id = Uuid.random().toString()`), NOT recomputed per access — so every read within a process returns the same id. Registering it as a Koin `single` makes the *provider* a singleton, but the value MUST be field-captured (a fresh `Uuid.random()` per call would open a new per-session Redis bucket on every request, so the backend's 50-posts/session soft cap would never engage). The id MUST match `^[A-Za-z0-9-]{1,64}$`.

#### Scenario: Two reads return the same session id
- **GIVEN** a single `SessionIdProvider` instance
- **WHEN** its session id is read twice (e.g., on two consecutive Nearby fetches in the same process)
- **THEN** both reads return the identical string (the id is captured once at construction, not regenerated per call)

### Requirement: Response DTOs mirror the SHIPPED wire casing and render distance via DistanceRenderer

`NearbyTimelineApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/timeline/TimelineRoutes.kt` (`NearbyPostDto` / `NearbyResponse`) and `Upsell.kt` — which is **mixed-case, NOT uniformly snake_case**. The mobile DTOs MUST be generated from that shipped source, NOT from any stale snake_case JSON example. Specifically:
- Per-post bare (camelCase) wire names, no `@SerialName`: `id`, `authorUserId`, `authorUsername` (String), `authorDisplayName` (String), `content`, `distanceM` (**nullable `Double? = null`** — see below), `createdAt` (String).
- Per-post `@SerialName` snake_case: `@SerialName("city_name") cityName` (String), `@SerialName("liked_by_viewer") likedByViewer` (Boolean), `@SerialName("reply_count") replyCount` (Int).
- Top-level: `posts: List<…>`, bare `nextCursor: String? = null` (camelCase on the wire), `upsell: UpsellDto? = null`.
- `UpsellDto`: bare `soft: Boolean = false`, `hard: Boolean = false`.

`distanceM` MUST be declared **nullable with a default (`Double? = null`)** so that an OMITTED `distanceM` parses successfully. As of the `hide-distance` capability the backend conditionally omits `distanceM` when the symmetric hide-distance rule applies (the prior shipped wire always sent it); a non-null declaration would now throw `MissingFieldException` for an effectively-hidden viewer/author. A present `distanceM` is the shown distance in meters, already rounded by the server (`nearby-timeline`); an absent one means "distance hidden" and the card renders city-only.

The `authorUsername` / `authorDisplayName` fields (added by `mobile-timeline-card-redesign`) are required non-null `String`s — the backend sends them on every post (NOT NULL since V2) and mobile + backend land in the same squash-merge. The optional `upsell` object, `nextCursor`, and (as of `hide-distance`) `distanceM` MUST tolerate absence/null (the shared `Json` already sets `ignoreUnknownKeys` + `explicitNulls = false`; the backend uses `@EncodeDefault(NEVER)` so absent → default). The user-facing distance string SHALL be produced by `DistanceRenderer.render(distanceM)` from `:shared:distance` (NOT reimplemented locally) **only when `distanceM` is non-null**. The DTO SHALL declare no coordinate field. The server sends none; a body from an older server that still carries `latitude` / `longitude` parses too, because unknown keys are ignored. The already-null-tolerant `mobile-post-card` (which omits the location distance segment when `distanceM` is null) requires no change to consume an omitted distance.

#### Scenario: Full post shape parses against the shipped mixed-case wire

- **GIVEN** a MockEngine returning a 200 body whose post object uses the SHIPPED wire keys (`authorUserId`, `authorUsername`, `authorDisplayName`, `distanceM`, `createdAt` camelCase; `city_name`, `liked_by_viewer`, `reply_count` snake) plus top-level `nextCursor` and no `upsell`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed post exposes `content`, `cityName`, `distanceM`, `createdAt`, `likedByViewer`, `replyCount`, `authorUsername`, and `authorDisplayName` AND `nextCursor` is present AND `upsell` is null (absent tolerated)

#### Scenario: A body that still carries coordinate keys parses

- **GIVEN** a post object in the shipped wire plus the extra keys `latitude` and `longitude` (an older server)
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the DTO exposes no coordinate

#### Scenario: A post with an omitted distanceM parses (hide-distance) and renders city-only

- **GIVEN** a MockEngine returning a 200 body whose post object uses the shipped wire keys but OMITS `distanceM` entirely (the backend suppressed it under the hide-distance rule)
- **WHEN** the response is parsed AND the post card is rendered
- **THEN** parsing succeeds with `distanceM = null` (no `MissingFieldException`) AND the rendered card shows the `city_name` and NO distance string

#### Scenario: snake_case-only body would fail — guards against the stale-spec assumption

- **GIVEN** a MockEngine returning a post object using snake_case `author_user_id` / `author_username` / `author_display_name` / `distance_m` / `created_at` / top-level `next_cursor` (a stale-spec JSON shape, NOT the shipped wire)
- **THEN** those fields do NOT populate the mobile DTO (they are absent under the shipped wire names) — a test fixture MUST use the shipped mixed-case keys so this regression cannot slip in

#### Scenario: Distance is rendered through the shared renderer at the card level

- **WHEN** a post card with `distanceM = 1234.5` is rendered AND a post card with `distanceM = 7600.0` is rendered
- **THEN** the rendered card tree contains a node whose text is `DistanceRenderer.render(1234.5)` = "5km" AND a node whose text is `DistanceRenderer.render(7600.0)` = "8km" respectively (asserted at the rendered-card level, NOT only via the `:shared:distance` module's own unit test — confirming the card consumes the shared renderer rather than a locally-reimplemented format)

#### Scenario: Empty city_name tolerated

- **WHEN** a post has `city_name = ""` (the backend's never-null empty-string convention)
- **THEN** parsing succeeds AND the card renders without the city label (no crash, no literal `""`)

### Requirement: Fetch outcome mapping is HTTP-status-driven with no generic fallthrough

`NearbyTimelineRepository` SHALL map each fetch result to exactly one member of a sealed `NearbyTimelineOutcome`, keyed on the HTTP **status code** and transport-failure type (NOT on a parsed `error.code`, with the two exceptions named below), with no generic "load failed" fallthrough:
- **No position** (no request was sent, see "Which position page 1 uses" below) → a dedicated, retryable `PositionUnavailable` outcome. It MUST NOT map to `NetworkError` or `Error`: the connection was never tried.
- **HTTP 200** → `Loaded(posts, nextCursor, upsell)`. Because the rate-limit hard cap is also a 200 (empty `posts` + `upsell.hard = true`), the hard/soft presentation is derived from the parsed `upsell` flags on the `Loaded` outcome, NOT from a distinct status.
- **HTTP 401** (terminal — survived the shipped Ktor `Auth` `refreshTokens` because the refresh failed, or because the server still rejected the refreshed token on the plugin's retry) → a dedicated `SessionExpired` outcome. It MUST NOT map to `NetworkError` or `Error` (the prior `else`/wildcard branch that produced `NetworkError` for an unenumerated 401 is removed). The shipped `Auth` plugin still owns the refresh attempt, and `SessionInvalidator` still owns the re-route to `SignInScreen`; this mapping only guarantees the brief pre-re-route render is a neutral redirect placeholder, never the connectivity copy. The repository MUST NOT reimplement 401 refresh/retry.
- **HTTP 400 with `error.code = "location_out_of_bounds"`** (the position is outside the Indonesia envelope) → a dedicated `OutsideRegion` outcome. It MUST NOT map to `Error` or `NetworkError`: the connection works and a retry from the same place cannot help.
- **Any other HTTP 400** (`invalid_request` / `radius_out_of_bounds` / `invalid_cursor`, or a body without a readable code — not expected from always-valid params) → a retryable `Error` outcome with a diagnostic emitted to logs (NOT a silent no-op, NOT a crash).
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable). A genuine transport failure (caught `IOException` / timeout / host-unreachable) keeps mapping here — `NetworkError` remains reserved for actual connectivity faults, distinct from the terminal-401 `SessionExpired` above.
- **Any other unenumerated non-2xx status** (e.g. an unexpected 403/404) → the defined `NetworkError` fallback (retryable). Because the mapping is over an `Int` status, a defined fallback MUST remain — the "no generic fallthrough" rule bans a generic "load failed" *copy*, NOT a `when` `else`/fallback branch. The fix for the bug this change addresses is to branch `401` explicitly to `SessionExpired` ahead of this fallback, never to delete the fallback.

Two results are keyed on a parsed `error.code`: `OutsideRegion` above and the server Premium gate. A `403` with `error.code = "radius_premium_only"` SHALL be surfaced as `NearbyFetchResult.PremiumGated` ahead of this mapping (`mobile-nearby-radius-slider` § "On-entry tier resolution and reactive 403 backstop"). Every other result SHALL be returned as `NearbyFetchResult.Loaded(<the member above>)`, so this mapping and its members are unchanged, including any other 403 → `NetworkError`.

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
- **THEN** each of no position, HTTP 200, terminal 401, a position outside Indonesia, any other 400, 5xx, and network/IO failure maps to exactly one `NearbyTimelineOutcome` member (`PositionUnavailable` / `Loaded` / `SessionExpired` / `OutsideRegion` / `Error` / `NetworkError`); terminal 401 maps to `SessionExpired` (navigation remains delegated to the shipped `Auth` plugin) AND any other unenumerated non-2xx falls to the defined `NetworkError` fallback. There is NO branch emitting a generic "load failed" copy — but the `NetworkError` fallback itself is a DEFINED branch (required because the match is over an `Int`), not a generic-copy fallthrough

#### Scenario: A position outside Indonesia has its own outcome
- **GIVEN** a MockEngine returning 400 with `error.code = "location_out_of_bounds"`, and separately 400 with `error.code = "invalid_request"` and 400 with an empty body
- **WHEN** the repository processes each response
- **THEN** the first outcome is `OutsideRegion` AND the other two are `Error`

### Requirement: Screen state mapping covers loading, content, empty, error, and both rate-limit states

The screen SHALL render one of the visual states below, all copy via `stringResource`, drawn per `mobile-design-system` § "List states share one centered look", following the canonical loading/refresh pattern (`mobile-design-system` § "Canonical list loading and refresh pattern" — never two simultaneous progress indicators):
- **Loading** (initial load, no content yet) → a skeleton placeholder list whose one node for accessibility services has the text `stringResource(Res.string.timeline_loading)`; no spinner and no visible loading text; the pull-to-refresh spinner is NOT shown during the initial load.
- **Content** (`Loaded` with non-empty posts) → the post-card list. During a **refresh** of already-loaded content the screen SHALL continue rendering the `Content` state (the post list stays mounted) with the pull-to-refresh spinner shown over it — it MUST NOT revert to the `Loading` skeleton.
- **Empty** (`Loaded`, empty posts, no `upsell`) → a node with `stringResource(Res.string.timeline_empty_nearby)` AND a "lihat Global" CTA labelled `stringResource(Res.string.cta_see_global)` that invokes a hoisted `onSeeGlobal` callback (wired by the tab host to select the Global tab — `NearbyTimelineScreen` remains navigation-free).
- **Error** (`NetworkError` or retryable `Error`) → a node with `stringResource(Res.string.signin_error_network)` AND a retry control labelled `stringResource(Res.string.cta_retry)`.
- **Position unavailable** (`PositionUnavailable`) → a node with `stringResource(Res.string.position_unavailable)` ("*Lokasi kamu belum ditemukan. Pastikan lokasi di HP kamu aktif, lalu coba lagi.*") AND a retry control labelled `stringResource(Res.string.cta_retry)` that re-fetches page 1, inside a scrollable container so that pull-to-refresh works from it as well. It SHALL NOT show `signin_error_network`.
- **Outside Indonesia** (`OutsideRegion`) → a node with `stringResource(Res.string.nearby_outside_region)` ("*Sekitar baru ada di Indonesia. Lokasi kamu sekarang di luar Indonesia. Sementara ini, lihat dulu postingan dari seluruh Indonesia.*") AND the "lihat Global" CTA (`cta_see_global`) that invokes `onSeeGlobal`. It SHALL NOT show `signin_error_network`. Pull-to-refresh works from it as from every state, so a viewer who comes back to Indonesia can reload.
- **Rate-limit hard** (`Loaded`, empty posts, `upsell.hard = true`) → the shared `HardLimitState` list state: a node with `stringResource(Res.string.timeline_limit_hard)` (distinct from the empty-area copy) AND an "Aktifkan Premium" button (`cta_activate_premium`) that invokes the hoisted `onActivatePremium(PaywallEntry.TIMELINE_CAP)`.
- **Rate-limit soft** (`Loaded`, non-empty posts, `upsell.soft = true`) → the post list AND, as its first item, the shared non-blocking `SoftLimitBanner`: `stringResource(Res.string.timeline_limit_soft)` AND an "Aktifkan Premium" text button (`cta_activate_premium`) that invokes the hoisted `onActivatePremium(PaywallEntry.TIMELINE_CAP)`.

**Older-position line.** When the shown page was loaded with an older position (`fromLastKnownPosition = true`), the screen SHALL show one line, `stringResource(Res.string.nearby_last_position_notice)` ("*Lokasi terbaru belum ditemukan. Ini postingan di sekitar lokasi terakhir kamu.*"), between the feed tabs and the feed. It SHALL show in the content, soft rate-limit and empty states, and in no other state. It has no control of its own: every reload asks for a fresh position first, and when one arrives the line SHALL disappear. It SHALL carry no coordinate and no age.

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

#### Scenario: Outside Indonesia the feed says so and offers Global

- **GIVEN** a counting `FakeNearbyTimelineFlow` whose outcome is `OutsideRegion`
- **WHEN** the screen renders, the `cta_see_global` control is activated, and the pull-to-refresh gesture is performed
- **THEN** the rendered tree contained a node whose text matches `stringResource(Res.string.nearby_outside_region)` AND no node with `stringResource(Res.string.signin_error_network)` AND `onSeeGlobal` was invoked once AND the first page is fetched a second time

### Requirement: Pure NearbyTimelineUiState plus a unit-testable projection

The mobile app SHALL model the screen state as a Compose-free `NearbyTimelineUiState` data class (or sealed type) and a pure projection function `nearbyTimelineUiState(outcome: NearbyTimelineOutcome?, isInitialLoad: Boolean, deletedPostIds: Set<String> = emptySet()): NearbyTimelineUiState` — mirroring `mobile-age-gate`'s `AgeGateUiState` — so the outcome→state mapping is deterministically unit-testable in commonTest without composing the UI. The projection SHALL map `isInitialLoad = true` (no content yet) to `Loading`, and otherwise map the `outcome` to its state — so that during a refresh (`isInitialLoad = false`, a previous `Loaded` outcome retained) it returns `Content`, NOT `Loading`. The pull-to-refresh indicator state (`isRefreshing`) is carried separately and passed to `PullToRefreshBox`, NOT folded into this projection. The projection MUST NOT carry any PII (no `author_user_id`, no coordinates) beyond the display fields the cards render. The `Content`, `SoftLimit` and `Empty` states SHALL carry the outcome's `fromLastKnownPosition` mark (a Boolean, never the position), and `PositionUnavailable` and `OutsideRegion` SHALL each project to their own state, never to `Error`. The projection SHALL drop every post whose id is in `deletedPostIds` (the app-wide session-deleted set, `mobile-post-deletion`) without a re-fetch, and SHALL decide the hard-limit state from the RAW page: a page emptied only by session deletions projects to `Empty`, never `HardLimit`.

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

#### Scenario: A position outside Indonesia is projected to its own state

- **WHEN** the projection is invoked with `isInitialLoad = false` for `OutsideRegion`
- **THEN** it returns the outside-region state AND not `Error`

### Requirement: Repository, ApiClient, providers wired as Koin singletons behind a testable seam

`NearbyTimelineApiClient`, `NearbyTimelineRepository`, and `SessionIdProvider` SHALL be registered in the commonMain Koin `mobileModule`. The `LocationProvider` SHALL be bound to the real platform device-location provider in each `platformModule` (Android/iOS) in production — NOT to `StubLocationProvider` in `mobileModule`; `StubLocationProvider` is retained in `commonMain` as the test double (per the `mobile-location` capability). `NearbyTimelineRepository` SHALL be bound behind a `NearbyTimelineFlow` interface (`single<NearbyTimelineFlow> { get<NearbyTimelineRepository>() }`) so a `FakeNearbyTimelineFlow` can drive the screen tests, mirroring `mobile-auth-signin`'s `AuthFlow` seam.

#### Scenario: Koin registers the timeline graph behind the flow interface
- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt` and each `platformModule`
- **THEN** `mobileModule` declares singletons for `NearbyTimelineApiClient`, `NearbyTimelineRepository`, and `SessionIdProvider` AND binds `single<NearbyTimelineFlow> { get<NearbyTimelineRepository>() }` AND the `LocationProvider` binding is provided by each `platformModule` (the real provider), NOT hardcoded to `StubLocationProvider` in `mobileModule`

### Requirement: No author identifier or coordinate is rendered or logged

`NearbyTimelineScreen` and its cards SHALL render only display fields returned by the API: the author **display identity** (`authorDisplayName`, the Premium badge when `authorIsPremium` is `true`, the `authorUsername` handle — rendered via the shared `mobile-post-card` component as of `mobile-timeline-card-redesign`, per the canonical mockup frames 1/19 (docs/11 § 2.8); `docs/02-Product.md:159` specifies the username treatment on the Global card and the shared card keeps Nearby/Global identical), `content`, `city_name`, the `DistanceRenderer` string, the `created_at` treatment, and the `liked_by_viewer` + `reply_count` engagement state (interactive as of `mobile-inline-post-actions` — the like affordance and reply shortcut per § "Inline like on Nearby cards is optimistic, status-driven, and reuses the shipped like seam"; previously read-only). The `author_user_id` (a UUID) MUST NOT be rendered in any UI node, and no post coordinate can be rendered, because the response and the DTO carry none. Tokens, raw coordinates, and response bodies MUST NOT be logged (the shipped `HttpClientFactory` `LogLevel.HEADERS` + `Authorization` sanitization already exclude bodies; this capability MUST NOT widen logging — the inline-like path inherits the same discipline: no post field, coordinate, or token is logged on any like outcome).

#### Scenario: author_user_id and raw coordinates are not in the rendered tree while display identity is

- **GIVEN** a loaded post with `author_user_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "raka.jkt"`, `authorDisplayName = "Raka Pratama"`
- **WHEN** the card is rendered
- **THEN** the rendered tree contains NO node whose text contains the substring `"11111111-1111-1111-1111-111111111111"` AND the post DTO declares no `latitude` / `longitude` AND contains the "Raka Pratama" display-name node and the "@raka.jkt" handle node (only the `DistanceRenderer` string + `city_name` represent location)

### Requirement: Test coverage for the screen, projection, and networking

The change SHALL ship: (1) a Robolectric `NearbyTimelineScreenTest` (`mobile/app/src/androidUnitTest/...`) covering the initial render plus each of the eight visual states via a `FakeNearbyTimelineFlow`, added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the established `*ScreenTest` convention); (2) a commonTest `NearbyTimelineUiStateTest` for the pure outcome→state projection; (3) MockEngine-backed `NearbyTimelineApiClient` / `NearbyTimelineRepository` tests verifying the endpoint path, mixed-case wire parsing (per § "Response DTOs mirror the SHIPPED wire casing" — fixtures use the shipped camelCase/`@SerialName` keys, plus the snake_case-only negative regression guard), the `X-Session-Id` header, `upsell` parsing, the status→outcome mapping, and the three position cases (fresh, older, none).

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

### Requirement: Nearby post card opens post detail via a hoisted onOpenPost lambda

The Nearby post card (the shared `mobile-post-card` composable as of `mobile-timeline-card-redesign`) SHALL be tappable: it SHALL invoke a hoisted `onOpenPost(...)` lambda carrying the card's **non-PII display fields** (`postId`, `content`, `cityName`, `distanceM`, `createdAtIso`, `likedByViewer`, `replyCount`, `authorUsername`, `authorDisplayName`) — and explicitly NOT `latitude`/`longitude` and NOT the author UUID. The lambda is a host-level callback (wired by `mobile-home-tab-host` to push `PostDetailRoute` onto the root back stack), NOT a back-stack reference, so `NearbyTimelineScreen` SHALL remain navigation-free exactly as the existing hoisted `onSeeGlobal` callback already permits. As of `mobile-inline-post-actions` the card's action row is wired on this surface: the like affordance routes to the inline-like path (§ "Inline like on Nearby cards is optimistic, status-driven, and reuses the shipped like seam") and the reply affordance invokes a hoisted `onOpenPostReply(...)` lambda carrying the SAME non-PII display fields (wired by `mobile-home-tab-host` to push `PostDetailRoute` with `focusReplyComposer = true`); the whole-card `onOpenPost` keeps pushing with the default `focusReplyComposer = false`. As of `mobile-profile-screen` the card's **identity header** is a separate tap target (per `mobile-post-card` § "Whole-card tap opens the detail; the identity header opens the author's profile"): `NearbyTimelineScreen` SHALL hoist an `onOpenProfile(authorUserId: String)` lambda and bind each card's parameterless `onOpenProfile` to `{ onOpenProfile(post.authorUserId) }`, supplying the `authorUserId` it already parses from the Nearby DTO (`author_user_id`, never rendered, never serialized into the card or `PostDetailRoute` payload). The screen-level `onOpenProfile` is a host-level callback (wired by `mobile-home-tab-host` to push `ProfileRoute(authorUserId)` onto the root back stack), NOT a back-stack reference, so `NearbyTimelineScreen` stays navigation-free.

#### Scenario: Tapping a Nearby card invokes onOpenPost with display fields and no coordinates

- **GIVEN** the Nearby feed composed with a loaded post (`content`, `cityName`, `distanceM`, `likedByViewer`, `replyCount`, `authorUsername`, `authorDisplayName`) and a recording `onOpenPost` callback
- **WHEN** the post card is tapped (outside the action row and the identity header)
- **THEN** `onOpenPost` fires exactly once carrying the card's `postId`/`content`/`cityName`/`distanceM`/`createdAtIso`/`likedByViewer`/`replyCount`/`authorUsername`/`authorDisplayName` AND the payload contains no `latitude`/`longitude` and no author UUID

#### Scenario: Tapping the reply affordance invokes the reply-shortcut callback, not the whole-card open

- **GIVEN** the Nearby feed composed with a loaded post and recording `onOpenPost` + `onOpenPostReply` callbacks
- **WHEN** the card's reply affordance is tapped
- **THEN** `onOpenPostReply` fires exactly once carrying the same non-PII display fields AND `onOpenPost` does NOT fire

#### Scenario: Tapping a Nearby card's identity header invokes onOpenProfile with the author id

- **GIVEN** the Nearby feed composed with a loaded post whose `author_user_id = "11111111-1111-1111-1111-111111111111"` and a recording screen-level `onOpenProfile` callback
- **WHEN** the card's identity header (avatar/name/handle) is tapped
- **THEN** the screen-level `onOpenProfile` fires exactly once carrying `authorUserId = "11111111-1111-1111-1111-111111111111"` AND `onOpenPost` does NOT fire AND the UUID is not rendered in the card tree

#### Scenario: NearbyTimelineScreen remains navigation-free

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/NearbyTimelineScreen.kt`
- **THEN** the card-tap, reply-shortcut, and identity-tap are delivered via the hoisted `onOpenPost` / `onOpenPostReply` / `onOpenProfile` lambdas only; the screen holds no back-stack reference and performs no back-stack push of its own

### Requirement: Terminal 401 renders a neutral session-expired redirect state, not the connectivity error

When the fetch outcome is `SessionExpired` (terminal 401), `NearbyTimelineScreen` SHALL render a neutral redirect placeholder — a short notice via `stringResource` (e.g. `timeline_session_redirect` "Mengalihkan ke halaman masuk…") with **no** retry control — and SHALL NOT render `stringResource(Res.string.signin_error_network)` nor any "Coba lagi" retry. The connectivity-error state (`signin_error_network` + `cta_retry`) remains reserved exclusively for the `NetworkError` outcome (genuine transport failure). This is the in-screen complement to the reliable `SignInScreen` re-route (`mobile-auth-signin`): it ensures the sub-second window before navigation shows a correct message.

#### Scenario: SessionExpired renders the redirect placeholder, not the connectivity error
- **WHEN** the outcome is `SessionExpired`
- **THEN** the rendered tree contains the neutral redirect notice AND does NOT contain `stringResource(Res.string.signin_error_network)` AND does NOT contain a `stringResource(Res.string.cta_retry)` control

#### Scenario: NetworkError still shows the connectivity copy and retry
- **WHEN** the outcome is `NetworkError`
- **THEN** the rendered tree contains `stringResource(Res.string.signin_error_network)` AND a retry control labelled `stringResource(Res.string.cta_retry)` (unchanged from the prior behavior)

### Requirement: Nearby repository diagnostic sink is wired to a real coordinate-free logger

The Koin binding for `NearbyTimelineRepository` SHALL pass a real `diagnosticLog` sink (not the no-op default) so non-user-facing diagnostics (`nearby_network_error`, the 400 `invalid_request` diagnostic) are observable. The sink SHALL remain coordinate-free and token-free by construction (it carries only pre-redacted status/message strings — no coordinate or token is passed to it), preserving the existing PII discipline and the HTTP-path `CoordinateMaskingLogger`.

#### Scenario: MobileModule wires a non-no-op diagnostic sink
- **WHEN** inspecting the `NearbyTimelineRepository` Koin registration in `MobileModule`
- **THEN** a real `diagnosticLog` argument is supplied (not omitted to the no-op default) AND the sink's call sites pass no coordinate and no token

### Requirement: Inline like on Nearby cards is optimistic, status-driven, and reuses the shipped like seam

Activating a Nearby card's like affordance SHALL flip that post's `likedByViewer` **optimistically** inside the retained `Loaded` outcome (the list stays mounted; only the tapped post's card changes — no full-list teardown) and invoke the extracted `LikeFlow` seam (`suspend fun toggleLike(postId: String, currentlyLiked: Boolean): LikeOutcome`), which Koin binds to the SAME `PostDetailRepository` singleton that powers `PostDetailScreen` (per `mobile-post-detail` § "Repository and ApiClient wired as Koin singletons behind the PostDetailFlow seam"). The feed MUST NOT introduce a second like ApiClient/repository and MUST NOT duplicate the status→`LikeOutcome` mapping.

The toggle lifecycle SHALL be implemented in ONE shared, Compose-free commonMain inline-like controller (target-shape `ui/timeline/` package per docs/11 § 2.1) consumed by BOTH `NearbyTimelineViewModel` and `GlobalTimelineViewModel` — not per-feed copies (each ViewModel holds its own instance of the shared class). The controller SHALL keep a **per-post in-flight guard, scoped to its feed surface**: while a toggle for post X is in flight on that surface, further like activations on X there are ignored (no concurrent duplicate `POST`/`DELETE` from the same surface). The guard is deliberately NOT cross-surface — the same post rendered on both feeds may toggle concurrently across them, which is harmless by the backend contract (idempotent 204s; a re-like releases its rate-limit slot per `post-likes` § "Idempotent re-like releases the slot"). The toggle SHALL pass the tapped post's CURRENT `likedByViewer` as `currentlyLiked` — both directions are first-class (`false` → like/`POST`, `true` → unlike/`DELETE`). Outcome handling per `LikeOutcome` member:

- `Liked` / `Unliked` → the optimistic state stands.
- `RateLimited(retryAfterSeconds)` → revert the flip AND set the one-shot cap-dialog state (§ "A rate-limited inline like opens the Free like-cap dialog").
- `PostGone` → revert the flip AND trigger the ViewModel's existing `reload()` (the post was deleted or became block-/shadow-hidden — the refreshed first page drops it; no error copy is shown). The `reload()` is a **best-effort self-heal**: it is subject to the ViewModel's existing one-reload-at-a-time reentrancy guard, so a `PostGone` arriving WHILE a refresh is already in flight is a no-op against that in-flight refresh; the gone card is then dropped by the next refresh or user action (the convergence is eventual, not transactional — acceptable because the card is merely stale, not unsafe).
- `NetworkError` → revert the flip with NO error surface in v1 — a deliberate, spec-recorded deferral (no transient-error substrate exists in the app), not an accidental omission.

The cap-dialog one-shot signal SHALL be modeled as nullable state cleared via an `onLikeCapDialogDismissed()`-style callback (docs/11 § 2.2 one-shot-events-are-state) — NOT a `Channel`/`SharedFlow` event bus. `CancellationException` handling stays per the seam's existing contract (rethrown, never mapped).

#### Scenario: Like tap optimistically flips and a confirming outcome keeps it

- **GIVEN** the Nearby feed in the `Content` state with a post whose `likedByViewer = false` AND a fake `LikeFlow` returning `LikeOutcome.Liked`
- **WHEN** the post's like affordance is activated
- **THEN** the card reflects the liked treatment immediately (before the outcome resolves) AND `toggleLike` was invoked exactly once with (that post's id, `currentlyLiked = false`) AND the liked state stands after the outcome

#### Scenario: Unlike on a liked post passes the true direction and stands

- **GIVEN** the Nearby feed in the `Content` state with a post whose `likedByViewer = true` AND a fake `LikeFlow` returning `LikeOutcome.Unliked`
- **WHEN** the post's like affordance is activated
- **THEN** the card reflects the not-liked treatment immediately AND `toggleLike` was invoked exactly once with (that post's id, `currentlyLiked = true`) AND the not-liked state stands after the outcome (the controller derives the direction from the post's current state — it MUST NOT hardcode the like direction)

#### Scenario: An outcome swap during an in-flight toggle resolves against the fresh list

- **GIVEN** a toggle for post X in flight (suspending fake `LikeFlow`) AND a `reload()` that completes meanwhile, swapping the retained `Loaded` outcome
- **WHEN** the in-flight toggle then completes
- **THEN** no crash occurs AND the toggle's completion applies against the CURRENT outcome — if X is present in the refreshed list its like state reflects the toggle result (kept on success, reverted on failure); if X is absent from the refreshed list the completion is a no-op on the list AND a `RateLimited` completion still raises the one-shot cap state in either case

#### Scenario: RateLimited reverts the flip and raises the one-shot cap state

- **GIVEN** a fake `LikeFlow` returning `LikeOutcome.RateLimited(retryAfterSeconds = 51540)`
- **WHEN** the like affordance of a not-liked post is activated
- **THEN** the optimistic flip is reverted to not-liked AND the cap-dialog state carries `51540` AND invoking the dismiss callback clears it to null (the signal is nullable state with an explicit clear — no `Channel`/`SharedFlow` event bus in the implementation)

#### Scenario: PostGone reverts and self-heals via reload

- **GIVEN** a fake `LikeFlow` returning `LikeOutcome.PostGone` AND a counting `FakeNearbyTimelineFlow`
- **WHEN** a like is activated
- **THEN** the flip is reverted AND the ViewModel's reload path re-invokes `loadFirstPage()` (fetch count increases) AND no error copy is rendered

#### Scenario: NetworkError reverts silently — the declared v1 posture

- **GIVEN** a fake `LikeFlow` returning `LikeOutcome.NetworkError`
- **WHEN** a like is activated
- **THEN** the flip is reverted AND no error node, dialog, or banner is added to the tree (the deliberate v1 deferral until a transient-error substrate exists)

#### Scenario: In-flight re-taps are ignored

- **GIVEN** a fake `LikeFlow` whose `toggleLike` suspends until released
- **WHEN** the same post's like affordance is activated twice while the first call is in flight
- **THEN** `toggleLike` was invoked exactly once (the second activation was ignored by the per-post in-flight guard)

#### Scenario: One shared controller serves both feeds through the LikeFlow singleton

- **WHEN** inspecting the inline-like implementation and the Koin graph
- **THEN** ONE shared commonMain controller class (in `ui/timeline/`) implements the optimistic/revert/in-flight/cap lifecycle AND `NearbyTimelineViewModel` and `GlobalTimelineViewModel` both delegate to that shared class (each via its own per-surface instance; no per-feed duplicate of the lifecycle) AND the like call resolves the `LikeFlow` Koin binding backed by the existing `PostDetailRepository` singleton (no second like client/repository is registered)

### Requirement: A rate-limited inline like opens the Free like-cap dialog

While the inline-like cap state is set (a like returned `RateLimited`), the Nearby surface SHALL render the shared `mobile-cap-upsell-dialog` component with the like body copy — `stringResource(Res.string.post_detail_likes_cap_upsell)` (the verbatim `docs/03-UX-Design.md:187` modal body) formatted with the live countdown derived from the carried `retryAfterSeconds` (countdown semantics per `mobile-cap-upsell-dialog` § "The countdown derives from Retry-After and ticks to the reset"). Dismissing the dialog (the "Tutup" button, the scrim, or back) SHALL clear the one-shot state; the dialog SHALL NOT re-show until a new `RateLimited` like sets the state again.

#### Scenario: A 429 like shows the dialog with the verbatim body copy

- **GIVEN** the cap-dialog state is set with a `retryAfterSeconds` value
- **WHEN** the Nearby surface renders
- **THEN** the cap-upsell dialog is visible AND it contains a node whose text matches `stringResource(Res.string.post_detail_likes_cap_upsell)` formatted with the countdown string for that `retryAfterSeconds`

#### Scenario: Dismissing clears the one-shot state and the dialog does not re-show

- **GIVEN** the dialog is visible
- **WHEN** the "Tutup" control is activated
- **THEN** the dialog is gone AND the cap state is null AND recomposing the surface does not re-show the dialog (it returns only when a new `RateLimited` outcome sets the state)

### Requirement: Pull-to-refresh re-fetches the first page; cursor load-more is wired

The screen SHALL provide pull-to-refresh (Material 3 `PullToRefreshBox` or equivalent) that re-invokes the first-page fetch via the ViewModel's `reload()`. During a refresh the already-loaded content SHALL remain mounted (the scrollable the gesture is attached to is never torn down — the prior bug, where the in-flight state collapsed the list to a full-screen loader, is removed); the `PullToRefreshBox` `isRefreshing` argument SHALL reflect the **refresh-of-existing-content** state only, NOT the initial load (per `mobile-design-system` § "Canonical list loading and refresh pattern"). `next_cursor` SHALL be parsed and retained on the `Loaded` outcome AND SHALL drive cursor-based load-more per the § "Nearby feed wires cursor load-more reusing the first-page anchor" requirement (which follows `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern"). A pull-to-refresh (or retry) reload re-fetches the first page and SHALL reset paging state — any appended later pages are dropped and the end-reached flag is cleared.

#### Scenario: Pull-to-refresh re-invokes the fetch and keeps content visible

- **GIVEN** a `FakeNearbyTimelineFlow` counting fetch invocations, the screen in the `Content` state
- **WHEN** the pull-to-refresh gesture is triggered after the initial load
- **THEN** the fetch is invoked again (invocation count increases) for the first page AND the existing post-card list remains rendered during the refresh (the list is not replaced by the loading skeleton)

#### Scenario: Initial load does not show the pull-to-refresh spinner

- **WHEN** the screen is in its initial-load state
- **THEN** the `PullToRefreshBox` `isRefreshing` argument is `false` (only the skeleton/initial indicator shows) — exactly one progress indicator total

#### Scenario: Pull-to-refresh works from the empty / error state

- **GIVEN** the screen in the empty or error state (a non-`Content` post-load state) with a counting `FakeNearbyTimelineFlow`
- **WHEN** the pull-to-refresh gesture is performed
- **THEN** the reload fetch is invoked (the empty/error state is rendered inside a scrollable so the gesture is recognized, per `mobile-design-system` § "Canonical list loading and refresh pattern") AND the state remains that same non-`Content` state during the refresh

#### Scenario: Refresh resets paging to the first page

- **GIVEN** the Nearby feed with a first page plus at least one appended load-more page (so the list holds >1 page and may be end-reached)
- **WHEN** a pull-to-refresh reload completes
- **THEN** the list shows a fresh first page (the previously appended later pages are dropped) AND the end-reached flag is cleared so load-more can run again

### Requirement: Nearby feed wires cursor load-more reusing the first-page anchor

`NearbyTimelineViewModel` SHALL append subsequent Nearby pages via the shared load-more controller following `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern": scrolling near the end issues a follow-up `GET /api/v1/timeline/nearby` carrying the retained `cursor`, appends the page's posts below the existing list, advances the cursor, stops at a null cursor (end-reached), and shows the load-more footer / non-destructive retry-on-error per the canonical pattern. Because `GET /api/v1/timeline/nearby` requires `lat`/`lng`/`radius_m` on every request, the load-more request SHALL reuse the **first-page anchor coordinate** (the `lat`/`lng` used for page 1) for every subsequent page rather than acquiring a fresh device fix — the backend cursor is chronological (`createdAt`, `id`), so ordering is anchor-independent and reuse gives a stable radius across pages while avoiding redundant location acquisition. The retained anchor SHALL be held in the ViewModel and SHALL NEVER be rendered or logged (it is the viewer's own position). Load-more pages SHALL NOT re-evaluate `upsell` (the soft/hard rate-limit state is a first-page concern); a load-more page returning empty posts is treated as end-reached. The per-feed `HomeRoute`-scoped ViewModel scoping, the inline-like seam, and the PII discipline are otherwise unchanged.

#### Scenario: Scrolling near the end issues a cursor-bearing follow-up reusing the page-1 anchor

- **GIVEN** the Nearby feed loaded with a first page (anchor `lat=-6.2,lng=106.8`, `radius_m=20000`) whose `Loaded.nextCursor = "c1"` AND a MockEngine/fake capturing requests
- **WHEN** the user scrolls near the end of the list
- **THEN** exactly one follow-up `GET /api/v1/timeline/nearby` is issued carrying `cursor=c1` AND `lat=-6.2`, `lng=106.8`, `radius_m=20000` (the page-1 anchor reused, NOT a re-acquired fix)

#### Scenario: The second page appends below the first and advances the cursor

- **GIVEN** a fake returning a second page of posts with `nextCursor = "c2"` for `cursor = "c1"`
- **WHEN** load-more completes
- **THEN** the second page's posts are appended below the first page (page-1 posts retained) AND the feed's current cursor is `"c2"` AND the inline-like / open-detail affordances work on appended cards exactly as on first-page cards

#### Scenario: A null cursor stops further load-more

- **GIVEN** the Nearby feed whose latest page returned `nextCursor = null`
- **WHEN** the user scrolls to the end again
- **THEN** no further `GET /api/v1/timeline/nearby` request is issued AND no load-more footer spinner is shown (end-reached)

#### Scenario: The retained anchor is never rendered or logged

- **GIVEN** the Nearby feed paginating with a retained anchor coordinate
- **WHEN** inspecting the rendered tree and the diagnostic sink during load-more
- **THEN** no node renders the anchor `latitude`/`longitude` AND no coordinate is passed to the diagnostic log (the anchor is VM-held request state only)

#### Scenario: A load-more error logs exception type only, never the coordinate-bearing message

- **GIVEN** a Nearby load-more request that fails with a timeout whose exception message embeds the request URL (which carries `?lat=&lng=`)
- **THEN** the diagnostic sink logs the exception **type** / status only (e.g. `nearby_loadmore_error: <ExceptionClass>`) AND does NOT log `cause.message`, the response body, or any coordinate (mirroring the shipped first-page `NearbyTimelineRepository` discipline + its `DiagnosticSinkWiringTest` source-scan guard)

#### Scenario: A load-more failure keeps the loaded posts and offers retry

- **GIVEN** the Nearby feed with a loaded first page AND a load-more fetch that fails (network/5xx)
- **THEN** the first-page posts remain rendered AND a non-destructive load-more error footer with a retry control is shown AND retry re-issues the `cursor`-bearing follow-up for the same cursor

### Requirement: Nearby fetch targets the canonical endpoint with the selected radius and session header

`NearbyTimelineApiClient` SHALL issue `GET /api/v1/timeline/nearby` (the canonical endpoint per `openspec/specs/nearby-timeline/spec.md`) with query parameters `lat` and `lng` from the `LocationProvider` and `radius_m` from the **selected radius position** supplied by `NearbyTimelineViewModel` — defaulting to `20000` (the 20 km position) and constrained to the 10/20/50/100 km set per `openspec/specs/mobile-nearby-radius-slider/spec.md`. The former single named constant `NEARBY_RADIUS_M` (`= 20000`) is generalized into this selected value (it MAY remain as the 20 km default). The request SHALL carry the `X-Session-Id` header from `SessionIdProvider` (a value matching `^[A-Za-z0-9-]{1,64}$`). The first-page request SHALL omit the `cursor` parameter. The Bearer `Authorization` header is attached by the shipped `HttpClient` `Auth` plugin (this capability MUST NOT reimplement token attachment).

#### Scenario: First-page request shape at the default radius
- **GIVEN** a Ktor MockEngine capturing outbound requests AND a `StubLocationProvider` returning `LatLng(-6.2, 106.8)` AND the default 20 km radius position selected
- **WHEN** `NearbyTimelineApiClient.fetchNearby(...)` runs for the first page
- **THEN** the captured request is `GET` with path `/api/v1/timeline/nearby` AND query `lat=-6.2`, `lng=106.8`, `radius_m=20000`, AND NO `cursor` parameter

#### Scenario: First-page request shape at a non-default selected radius
- **GIVEN** a Ktor MockEngine capturing outbound requests AND a `StubLocationProvider` returning `LatLng(-6.2, 106.8)` AND the 50 km radius position selected (a Premium session)
- **WHEN** `NearbyTimelineApiClient.fetchNearby(...)` runs for the first page
- **THEN** the captured request query carries `radius_m=50000` (the selected position, not the fixed `20000`)

### Requirement: Nearby cards show the Diedit label from the decoded editedAt

`NearbyTimelineApiClient`'s `NearbyPostDto` SHALL decode the optional bare camelCase `editedAt` key (`val editedAt: String? = null`; an absent key decodes to `null`, not a failure) of the shipped `GET /api/v1/timeline/nearby` wire. The display projection `NearbyTimelinePost` SHALL carry it (`editedAt: String?`, the ISO timestamp only: no PII, no coordinate), and the `NearbyTimelineScreen` card mapper (`toCardModel()`) SHALL pass it to `PostCardModel.editedAt`. The shared card then renders or omits the "Diedit {relative time}" label per `mobile-post-card` § "The card shows the \"Diedit\" label for an edited post". No other Nearby field, state or request changes.

#### Scenario: An edited Nearby post decodes editedAt and shows the label

- **GIVEN** a Nearby 200 body whose post object carries `"editedAt": "<ISO timestamp>"` in the shipped mixed-case wire
- **WHEN** the feed renders that post
- **THEN** the DTO's `editedAt` equals the timestamp AND the post's card shows the "Diedit" label

#### Scenario: An unedited Nearby post shows no label

- **GIVEN** a Nearby 200 body whose post object has no `editedAt` key
- **WHEN** the feed renders that post
- **THEN** the DTO's `editedAt` is `null` AND the post's card shows no "Diedit" label

### Requirement: Nearby cards show the Premium badge from the decoded flag

`NearbyTimelineApiClient`'s `NearbyPostDto` SHALL decode the bare camelCase `authorIsPremium` key of the shipped `GET /api/v1/timeline/nearby` wire as `val authorIsPremium: Boolean = false`, so a body from an older backend still decodes. The display projection `NearbyTimelinePost` SHALL carry it, and the `NearbyTimelineScreen` card mapper (`toCardModel()`) SHALL pass it to `PostCardModel.authorIsPremium`. The shared card then shows or omits the badge per `mobile-post-card` § "The card shows the Premium badge next to a Premium author's name". No other Nearby field, state or request changes.

#### Scenario: A Premium author's Nearby post shows the badge

- **GIVEN** a Nearby 200 body with one post carrying `"authorIsPremium": true` and one carrying `"authorIsPremium": false`
- **WHEN** the feed renders them
- **THEN** only the first post's card shows the badge

#### Scenario: An older backend's Nearby body shows no badge

- **GIVEN** a Nearby 200 body whose post object has no `authorIsPremium` key
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the DTO's `authorIsPremium` is `false`

