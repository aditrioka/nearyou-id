# mobile-search Specification

## Purpose

The mobile **Cari** (search) surface in `:mobile:app` — the consumer for the `premium-search` post search (`GET /api/v1/search?q=<query>&offset=<n>`) and username typeahead (`GET /api/v1/search/usernames?q=<prefix>`), closing the discovery half of the authenticated core loop. Cari is a section of the app shell (`mobile-home-tab-host`), reached from the bottom bar; it keeps its query, results and position while another section is open. Its body is a navigation-free `SearchScreen`: an M3 search input + result list over the `mobile-design-system` substrate, behind a `SearchRepository`/`SearchFlow` seam whose sealed `SearchOutcome` maps every HTTP status the endpoint enforces to exactly one state — results (with `next_offset` "Lihat lebih banyak" load-more, de-duplicated by post id), a Free-tier upsell on `403`, the rate-limit modal on `429`, a kill-switch state on `503`, plus idle / loading / empty / error / session-expired. A viewer whose on-entry self-profile read says Free (and who has no confirmed purchase) sees the same upsell in place of the Idle prompt before typing; the field stays usable and the server's `403` stays authoritative. A result tap resolves the post through the shared by-id `single-post-read` before pushing `PostDetailRoute`, so the detail opens with the real city, like state, reply count, and image (the hit's own fields + documented defaults when the read is unavailable). A client-side `2..100` query guard + 500 ms debounce mirrors the backend bound; the result card renders only display fields (never the `author_id` UUID or `rank` score). While the query is username-shaped, a best-effort "Pengguna" block of up to 5 shared `UserRow`s sits above the result surface (300 ms debounce, cancel-first, capped at half the content height); a row tap opens that profile, and any suggestion failure renders no block. Mirrors the proven `mobile-global-timeline` / `mobile-post-detail` data seam.
## Requirements
### Requirement: SearchScreen renders the Cari surface and is navigation-free

The mobile app SHALL ship a composable `SearchScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/search/SearchScreen.kt`) that the app shell renders as the body of the **Cari** section. It SHALL be inset-free (`mobile-design-system` § "The app shell owns a single Scaffold and window insets"): no `Scaffold` and no back affordance. At its top it SHALL render only the search field, as the bar of the section, with a 1 dp line below it: (a) the shared single-line `SearchField`, a 40 dp pill inside a 48 dp touch target that grows with the text size (so it is not placed in a `NearYouTopBar`, whose height is fixed), with a hint via `stringResource(Res.string.search_hint)` ("Cari postingan"); (b) a clear affordance (visible while the field is non-empty) that empties the field and returns the screen to the Idle state — or, for a viewer known Free, to the Premium gate (per the § "The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403" requirement). The field SHALL NOT take the focus by itself, so opening the section does not open the keyboard. Below the field, the screen SHALL render the username-suggestion block (per the § "Username suggestions render under the search field as the viewer types" requirement) above the result list / state surface, which fills the remaining space and maps to exactly one `SearchUiState` per the § "Screen state mapping" requirement.

The section SHALL return as it was left: the query and the results stay with the ViewModel, and the result list keeps its scroll position (`mobile-home-tab-host` § "A section returns as it was left"). A tap on the Cari item while the section is open SHALL scroll the result list to its top. A new search SHALL start at the top.

`SearchScreen` SHALL be navigation-free: it holds no back-stack reference; a result tap is resolved by the ViewModel and delivered to the hoisted `onOpenPost(...)` (per the § "A result tap opens PostDetailRoute hydrated from the by-id post read" requirement), and a suggestion tap invokes the hoisted `onOpenProfile(userId)`. No hardcoded UI string literals SHALL appear in the screen source (every `Text` / `contentDescription` resolves via `stringResource`). The screen SHALL render under `NearYouTheme` (light/dark).

#### Scenario: SearchScreen renders the search input and is navigation-free

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/search/SearchScreen.kt`
- **THEN** the screen renders a search text field (hint via `stringResource(Res.string.search_hint)`) and a clear affordance AND declares no `Scaffold` and no back affordance AND holds no back-stack reference (navigation is delivered via the hoisted `onOpenPost` / `onOpenProfile` / `onActivatePremium` lambdas only)

#### Scenario: No hardcoded UI strings in SearchScreen source

- **WHEN** inspecting `SearchScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

#### Scenario: The section returns with its query and position

- **GIVEN** the shell on Cari with results for "kopi", scrolled down
- **WHEN** the user opens Beranda and returns to Cari
- **THEN** the field still holds "kopi" AND the first visible result is the one it was left at AND no search was issued again

#### Scenario: A new search starts at the top

- **GIVEN** results for "kopi", scrolled down
- **WHEN** the user searches "sate"
- **THEN** the first result for "sate" is visible

#### Scenario: Opening the section does not open the keyboard

- **WHEN** the user opens the Cari section
- **THEN** the search field is not focused

#### Scenario: The search field is the top bar

- **WHEN** the Cari section is shown at font scale 1.0
- **THEN** the search field takes the first 48 dp of the section AND no title and no logo is shown

#### Scenario: The text in the search field is whole at the largest text size

- **WHEN** the Cari section is shown at font scale 2.0 and "kopi" is typed
- **THEN** the field is at least as high as its text

### Requirement: Search fetch targets the canonical endpoint with q and offset parameters

`SearchApiClient` SHALL issue `GET /api/v1/search` (the canonical endpoint per `openspec/specs/premium-search/spec.md`) with a `q` query parameter (the trimmed, NFKC-eligible query string) and an `offset` query parameter. The FIRST-page request SHALL send `offset=0` (or omit it). A load-more request SHALL send `offset=<retained next_offset>`. The Bearer `Authorization` header is attached by the shipped `HttpClient` `Auth` plugin (this capability MUST NOT reimplement token attachment). The client MUST NOT add `lat`/`lng`/`radius_m` or any spatial parameter (search is global — no location filter, per `docs/02-Product.md` § Search).

#### Scenario: First-page request shape

- **GIVEN** a Ktor MockEngine capturing outbound requests
- **WHEN** `SearchApiClient.search(query = "jakarta", offset = 0)` runs
- **THEN** the captured request is `GET` with path `/api/v1/search` AND carries `q=jakarta` AND `offset=0` (or no `offset`) AND carries NO `lat`/`lng`/`radius_m` parameter

#### Scenario: Load-more request carries the retained offset

- **GIVEN** a MockEngine capturing outbound requests
- **WHEN** a load-more fetch runs with the retained `next_offset = 20`
- **THEN** the captured request carries `offset=20`

### Requirement: Response DTOs mirror the SHIPPED snake_case search wire

`SearchApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/search/SearchRoutes.kt` (`SearchResponse` / `SearchResultDto`), which is **snake_case** (NOT the timelines' camelCase `nextCursor`). The mobile DTOs MUST be generated from that shipped source, NOT from any spec's JSON example. Specifically:

- `SearchResponse`: bare `results: List<SearchResultDto>`, `@SerialName("next_offset") nextOffset: Int?`.
- `SearchResultDto`: `@SerialName("post_id") postId: String`, `@SerialName("author_id") authorId: String`, `@SerialName("author_username") authorUsername: String`, `@SerialName("author_display_name") authorDisplayName: String`, `@SerialName("author_is_premium") authorIsPremium: Boolean = false` (the default covers an older backend), bare `content: String`, `@SerialName("created_at") createdAt: String`, bare `rank: Float`.

The shared `Json` already sets `ignoreUnknownKeys` + `explicitNulls = false`. The `authorId` UUID and `rank` are parsed but NEVER rendered (PII / internal-ranking discipline per the § "Search result card" requirement).

#### Scenario: Full search hit parses against the shipped snake_case wire

- **GIVEN** a MockEngine returning a 200 body whose result object uses the SHIPPED wire keys (`post_id`, `author_id`, `author_username`, `author_display_name`, `created_at` snake; bare `content`, bare `rank`) plus top-level `next_offset`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed hit exposes `postId`, `authorUsername`, `authorDisplayName`, `content`, `createdAt`, `rank` AND `nextOffset` is present

#### Scenario: camelCase-only body would fail — guards against the casing-drift assumption

- **GIVEN** a MockEngine returning a result object using camelCase `postId` / `authorUsername` / `authorDisplayName` / `createdAt` and a top-level `nextOffset` (a stale-spec / timeline-casing shape, NOT the shipped search wire)
- **THEN** those fields do NOT populate the mobile DTO (they are absent under the shipped `@SerialName` snake_case names) — a test fixture MUST use the shipped snake_case keys so this regression cannot slip in

### Requirement: Fetch outcome mapping is HTTP-status-driven with no generic fallthrough

`SearchRepository` SHALL map each fetch result to exactly one member of a sealed `SearchOutcome`, keyed on the HTTP **status code** and transport-failure type (NOT on a parsed `error.code`), with no generic "load failed" fallthrough:

- **HTTP 200** → `Results(hits, nextOffset)`.
- **HTTP 403** (`premium_required`) → a dedicated `PremiumGate` outcome (the Free-tier gate; the screen renders the upsell panel per the § "Premium gate" requirement).
- **HTTP 429** (`rate_limited`) → `RateLimited(retryAfterSeconds)` where `retryAfterSeconds` is parsed from the `Retry-After` response header (seconds). An absent, stripped, or unparseable `Retry-After` (e.g. proxy-rewritten to an HTTP-date) SHALL map to `RateLimited(0)` (the screen floors a non-positive value to one minute).
- **HTTP 503** (`search_disabled`) → a dedicated `Disabled` outcome (the kill switch).
- **HTTP 400** (`invalid_query_length` / `invalid_offset` — not expected given the client-side guard) → a retryable `Error` outcome with a diagnostic emitted to logs (NOT a silent no-op, NOT a crash).
- **HTTP 401** (terminal — survived the shipped Ktor `Auth` `refreshTokens` because the refresh failed, or because the server still rejected the refreshed token on the plugin's retry) → a dedicated `SessionExpired` outcome. It MUST NOT map to `NetworkError` or `Error`. The shipped `Auth` plugin still owns the refresh attempt and `SessionInvalidator` still owns the re-route to `SignInScreen`; this mapping only guarantees the brief pre-re-route render is a neutral redirect, never the connectivity copy.
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable).
- **Any other unenumerated non-2xx status** → the defined `NetworkError` fallback (retryable). Because the mapping is over an `Int` status, a defined fallback MUST remain — the "no generic fallthrough" rule bans a generic "load failed" *copy*, NOT a `when` `else`/fallback branch. Terminal `401` branches to `SessionExpired` ahead of this fallback.

#### Scenario: Each status maps to exactly one outcome

- **WHEN** inspecting the repository result mapping and the `SearchOutcome` sealed type
- **THEN** each of HTTP 200, 403, 429, 503, 400, terminal 401, 5xx, and network/IO failure maps to exactly one `SearchOutcome` member (`Results` / `PremiumGate` / `RateLimited` / `Disabled` / `Error` / `SessionExpired` / `NetworkError`) AND any other unenumerated non-2xx falls to the defined `NetworkError` fallback AND there is NO branch emitting a generic "load failed" copy

#### Scenario: 403 maps to PremiumGate, not Error

- **GIVEN** a MockEngine returning `403 {"error":"premium_required","upsell":true}`
- **WHEN** the repository processes the response
- **THEN** the outcome is `PremiumGate` AND it is NOT `Error` AND NOT `NetworkError`

#### Scenario: 429 maps to RateLimited carrying the Retry-After seconds

- **GIVEN** a MockEngine returning `429 {"error":"rate_limited"}` with a `Retry-After: 1740` header
- **WHEN** the repository processes the response
- **THEN** the outcome is `RateLimited(retryAfterSeconds = 1740)`

#### Scenario: 429 with an absent/unparseable Retry-After floors to RateLimited(0)

- **GIVEN** a MockEngine returning `429 {"error":"rate_limited"}` with no `Retry-After` header (or an HTTP-date value)
- **WHEN** the repository processes the response
- **THEN** the outcome is `RateLimited(0)` (the screen later floors it to one minute) AND no crash occurs

#### Scenario: 503 maps to Disabled

- **GIVEN** a MockEngine returning `503 {"error":"search_disabled"}`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Disabled`

#### Scenario: Terminal 401 maps to SessionExpired, never NetworkError

- **GIVEN** a MockEngine that responds 401 to the search fetch AND responds 401 to the subsequent `POST /api/v1/auth/refresh` (a terminal 401 surfaced by the `Auth` plugin)
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND it is NOT `NetworkError` AND NOT `Error`

#### Scenario: A 401 on the retry after a successful refresh maps to SessionExpired

- **GIVEN** a token is stored AND a MockEngine that responds 401 to the search fetch, `200` with a fresh pair to `POST /api/v1/auth/refresh`, AND 401 again to the retried search fetch carrying the fresh access token
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND the shared client has invalidated the session (the token store is cleared), so `SessionExpiryEffect` re-routes instead of leaving the redirect placeholder stranded

#### Scenario: 5xx / network-IO maps to NetworkError

- **GIVEN** a MockEngine returning bare HTTP 500 (or throwing `IOException`)
- **WHEN** the repository processes the result
- **THEN** the outcome is `NetworkError` AND no crash occurs AND the outcome is NOT `SessionExpired`

### Requirement: Screen state mapping covers idle, loading, results, empty, error, gate, rate-limit, and disabled states

`SearchScreen` state SHALL be modeled as a Compose-free `SearchUiState` (data class or sealed type) plus a pure projection `searchUiState(query: String, outcome: SearchOutcome?, isLoading: Boolean, isLoadingMore: Boolean, viewerKnownFree: Boolean, deletedPostIds: Set<String> = emptySet()): SearchUiState` — mirroring `mobile-global-timeline`'s `globalTimelineUiState(...)` — so the mapping is deterministically unit-testable in commonTest without composing the UI. `viewerKnownFree` is `true` only while the on-entry tier read has resolved the viewer as Free (per the § "The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403" requirement); it is `false` while the read is in flight, after a failed read, and for a Premium viewer. The projection MUST carry no PII (no `author_id`, no `rank`). The projection SHALL drop every hit whose `postId` is in `deletedPostIds` (the app-wide session-deleted set, `mobile-post-deletion`) without a re-query; a page emptied only by session deletions projects to **EmptyResults**. The screen SHALL render exactly one of these states, all copy via `stringResource`, following the `mobile-design-system` loading-state contract (never two simultaneous progress indicators). Every state without results SHALL be drawn by the shared list-state kit (`mobile-design-system` § "List states share one centered look"), centered in the space below the search bar and the suggestion block, with an icon where the kit or the list below names one:

- **Idle** (the post-trim query length is `< 2`, including the empty initial state, AND `viewerKnownFree = false`) → the search icon and a directive prompt via `stringResource(Res.string.search_idle_prompt)`; no request is issued and no result/error surface is shown. With `viewerKnownFree = true` the same below-2 query projects to **PremiumGate** instead (the on-entry upsell); still no request is issued.
- **Loading** (a first-page query in flight, no prior results) → grey post rows without a spinner or a visible text (`mobile-design-system` § "Canonical list loading and refresh pattern"), with `stringResource(Res.string.timeline_loading)` for screen readers; the load-more affordance is NOT shown.
- **Results** (`Results` with non-empty `hits`) → the list of result rows; a "Lihat lebih banyak" load-more control is shown when `nextOffset != null` (per the § "Pagination" requirement).
- **EmptyResults** (`Results` with empty `hits`) → the search icon and a node with `stringResource(Res.string.search_empty_results)` formatted with the current query (the `docs/03-UX-Design.md` § Search UX copy "Tidak ada postingan untuk '{query}'. Coba kata kunci lain."). The copy names **posts**, because a matching user can be shown above it. The title holds the whole query, also one with an abbreviation such as "Jl. Sudirman".
- **Error** (`NetworkError` or retryable `Error`) → a node with `stringResource(Res.string.signin_error_network)` AND a retry control labelled `stringResource(Res.string.cta_retry)` that re-issues the current query.
- **PremiumGate** (`PremiumGate`, or a below-2 query with `viewerKnownFree = true`) → the Free-tier upsell panel (per the § "The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403" requirement).
- **RateLimited** (`RateLimited`) → the rate-limit modal (per the § "Rate-limit modal" requirement).
- **Disabled** (`Disabled`) → a node with `stringResource(Res.string.search_disabled)` (the kill-switch state; no retry control, since retrying cannot help while the flag is off).
- **SessionExpired** (`SessionExpired`) → a neutral redirect placeholder via `stringResource` (e.g. `timeline_session_redirect`) with NO retry control and NOT the connectivity copy (the in-screen complement to the reliable `SignInScreen` re-route).

An eligible query (post-trim length `2..100`) projects from its outcome exactly as above regardless of `viewerKnownFree` — the server's answer governs once a query is issued.

#### Scenario: Projection maps each outcome to its state deterministically

- **WHEN** the projection is invoked (with `viewerKnownFree = false`) for a `< 2`-char query (Idle), an in-flight first-page query (Loading), `Results(non-empty, nextOffset != null)`, `Results(non-empty, nextOffset = null)`, `Results(empty)`, `PremiumGate`, `RateLimited(...)`, `Disabled`, `NetworkError`, and `SessionExpired`
- **THEN** it returns Idle / Loading / Results(with load-more) / Results(without load-more) / EmptyResults / PremiumGate / RateLimited / Disabled / Error / SessionExpired respectively, deterministically (no wall-clock or platform dependency)

#### Scenario: A known-Free viewer's below-2 query projects to the gate, an eligible one to its outcome

- **WHEN** the projection is invoked with `viewerKnownFree = true` for the empty query, for `"a"`, and for `"jakarta"` with a `Results(non-empty, nextOffset = null)` outcome
- **THEN** the empty and `"a"` queries return PremiumGate AND `"jakarta"` returns Results (the server answer governs an issued query)

#### Scenario: EmptyResults renders the query-formatted copy

- **WHEN** the outcome is `Results` with empty `hits` and the query is `qwerty`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.search_empty_results)` formatted with `qwerty` AND renders zero result rows

#### Scenario: Error shows network copy and a retry control

- **WHEN** the outcome is `NetworkError`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.signin_error_network)` AND a clickable node whose text matches `stringResource(Res.string.cta_retry)`

#### Scenario: Disabled renders the kill-switch copy with no retry and not the connectivity error

- **WHEN** the outcome is `Disabled`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.search_disabled)` AND renders no retry control AND does NOT contain `stringResource(Res.string.signin_error_network)` (the kill-switch state is distinct from the connectivity error)

#### Scenario: SessionExpired renders the neutral redirect, not the connectivity error

- **WHEN** the outcome is `SessionExpired`
- **THEN** the rendered tree contains the neutral redirect notice (`stringResource(Res.string.timeline_session_redirect)`) AND does NOT contain `stringResource(Res.string.signin_error_network)` AND does NOT contain a `stringResource(Res.string.cta_retry)` control (the connectivity-error state is reserved for `NetworkError` / `Error`)

#### Scenario: Session-deleted hits are filtered without a re-query

- **GIVEN** a `SearchViewModel` showing results that include post `D`
- **WHEN** `D` enters the shared `deletedPostIds` set, and separately when the page's only hit is `D`
- **THEN** `D` leaves the results with no second `SearchFlow.search` call AND the emptied page projects to `EmptyResults` — backed by `SearchViewModelTest.aSessionDeletedPost_isFilteredFromTheResults_withoutAReQuery` and `aResultsPageEmptiedByDeletion_projectsEmptyResults`

### Requirement: A client-side query guard mirrors the backend 2..100 bound and debounces requests

`SearchScreen` SHALL NOT issue a request until the query, after trimming leading/trailing Unicode whitespace, is between `2` and `100` Unicode code points (mirroring the backend `premium-search` § "Query length guard 2..100"). A below-2 query (including empty) keeps the screen in the Idle state — the on-entry Premium gate for a viewer known Free on entry — and issues NO request. The text field SHALL cap input at `100` code points. A valid query SHALL be issued on a **500 ms** debounce after the last keystroke AND immediately on the keyboard submit action (`docs/03-UX-Design.md:242`). The trim + code-point counting SHALL be a pure commonMain helper, unit-testable without composing UI. This is a UX optimization; the backend guard remains authoritative — a `400 invalid_query_length` (should the bounds ever diverge) maps to `Error`, never a crash (per the § "Fetch outcome mapping" requirement).

#### Scenario: Below-2 query issues no request and stays Idle

- **GIVEN** `SearchScreen` over a counting `FakeSearchFlow` for a viewer not known Free
- **WHEN** the query field holds `a` (post-trim length 1) or `   ` (whitespace, post-trim length 0)
- **THEN** no fetch is issued (the fake's invocation count stays 0) AND the screen renders the Idle prompt

#### Scenario: 2-char and 100-char boundaries are accepted; 101 is capped

- **WHEN** the query guard helper evaluates a 2-code-point query, a 100-code-point query, and a 101-code-point input
- **THEN** the 2- and 100-code-point queries are eligible to fetch AND the field caps the 101-code-point input at 100 code points

#### Scenario: A valid query fires on debounce and on submit

- **GIVEN** `SearchScreen` over a counting `FakeSearchFlow`
- **WHEN** the user types a valid query and pauses (500 ms) — and separately, types and presses the keyboard submit action
- **THEN** a fetch is issued in each case for the current query (the fake's invocation count increases)

### Requirement: Pagination is a "Lihat lebih banyak" load-more that appends pages

When the current `Results` outcome carries a non-null `nextOffset`, `SearchScreen` SHALL render a "Lihat lebih banyak" control via `stringResource(Res.string.search_load_more)` below the result list. Activating it SHALL issue a fetch with `offset = nextOffset`, **append** the returned hits to the retained list (NOT replace it), and update the retained `nextOffset`. The append SHALL drop any returned hit whose `postId` the retained list already holds — `OFFSET` paging over rank ties can repeat a hit when the result set shifts between pages, and the result list keys its items on `postId` (a duplicate key would crash it). A `nextOffset == null` SHALL hide the control (terminal). A returned empty page SHALL be treated as terminal (the control is hidden) even if a non-null `nextOffset` was returned — clients treat `results = []` as terminal per `premium-search` § "Pagination via OFFSET". During a load-more fetch the existing results SHALL remain rendered (the list is never torn down) with at most one in-list progress indicator; the screen state stays `Results`, NOT `Loading`.

#### Scenario: Load-more appends the next page and keeps the list mounted

- **GIVEN** `SearchScreen` in the `Results` state with a first page of 20 hits and `nextOffset = 20`, over a `FakeSearchFlow` whose load-more returns 5 more hits with `nextOffset = null`
- **WHEN** the "Lihat lebih banyak" control is activated
- **THEN** the list renders 25 hits (the 5 appended to the original 20) AND the existing 20 stayed rendered during the fetch AND the load-more control is now hidden (`nextOffset == null`)

#### Scenario: A null nextOffset hides the load-more control

- **WHEN** the `Results` outcome carries `nextOffset = null`
- **THEN** no "Lihat lebih banyak" control is rendered

#### Scenario: A load-more page repeating a retained hit does not duplicate it

- **GIVEN** a `SearchViewModel` whose retained `Results` hold `p1`, `p2` with `nextOffset = 2`, over a flow whose load-more returns `p2`, `p3`
- **WHEN** the load-more is requested
- **THEN** the retained hits are exactly `p1`, `p2`, `p3` (in that order — `p2` is not appended twice)

### Requirement: The search result card renders only API display fields and no PII

`SearchScreen` results (a search-specific row composable; the shipped search wire carries NO city, distance, or like/reply state) SHALL look like the flat post row of the feeds (`mobile-post-card`): a 40 dp avatar beside the name line and the text, 12 dp padding at the sides and a 1 dp line below, without a card surface or a gap between rows. They SHALL render only: the author **display identity** (the letter avatar + `authorDisplayName` + the Premium badge for a hit whose `author_is_premium` is `true` + the `@authorUsername` handle, reusing the `mobile-post-card` avatar/identity sub-treatments so they cannot drift), the post `content`, and the `created_at` time label (the compact relative age per `mobile-design-system` § "Post and notification times render as relative ages", through the same shared `PostIdentityText` as the feed row). The row SHALL render NO engagement action row (no like/reply affordance — the wire returns no such state), NO city label, and NO distance. The `author_id` (a UUID) and the `rank` score MUST NOT be rendered in any UI node. Tokens, the `author_id`, the `rank`, and response bodies MUST NOT be logged: the shipped `HttpClientFactory` `LogLevel.HEADERS` already excludes response bodies, and this capability MUST NOT widen logging. The user-typed `q=<query>` travels in the request line, which `LogLevel.HEADERS` logs in debug builds, so the shared client masks its value there (`mobile-chat` § "The conversation list searches by person").

#### Scenario: author_id and rank are not in the rendered tree while display identity is

- **GIVEN** a search hit with `author_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "dewi.kuliner"`, `authorDisplayName = "Dewi Lestari"`, `rank = 0.83`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains NO node whose text contains `"11111111-1111-1111-1111-111111111111"` AND NO node whose text contains `"0.83"` AND contains the "Dewi Lestari" display-name node and the "@dewi.kuliner" handle node AND renders no like/reply action row and no city/distance

#### Scenario: Only a Premium author's result shows the badge

- **GIVEN** a search response with one hit carrying `"author_is_premium": true` and one carrying `false`
- **WHEN** the results render
- **THEN** exactly one result shows a node with the content description "Akun Premium", the first hit's

#### Scenario: Result rows touch each other

- **WHEN** two results render
- **THEN** the top of the second row is the bottom of the first AND each is one tap target

### Requirement: The rate-limit state renders the docs/03 modal with a live countdown

While the search outcome is `RateLimited(retryAfterSeconds)`, `SearchScreen` SHALL render the rate-limit surface with the `docs/03-UX-Design.md:245` copy via `stringResource(Res.string.search_rate_limited)` ("Kamu sudah mencapai batas pencarian. Reset dalam %1$d menit.") formatted with a live countdown derived from `retryAfterSeconds`. (The shipped resource takes the minute count as an integer `%1$d` with the "menit" unit in the resource — reusing the `mobile-cap-upsell-dialog` `capCountdownMinutes` formatter directly — rather than a pre-formatted `%1$s` countdown string; a cosmetically-equivalent simplification.) The minute count SHALL be computed by the pure commonMain `capCountdownMinutes` formatter (minutes rounded up) and decremented via monotonic coroutine `delay` (NO wall-clock platform API). A non-positive `retryAfterSeconds` SHALL be floored to one minute (the shipped floor precedent — never a flash-clear on entry). The countdown SHALL go on while the section is not on screen: a viewer who comes back sees the minutes that are left, not the full wait again (measured with a monotonic time mark, never the wall clock). When the countdown reaches zero the cap has reset: the countdown SHALL be replaced by a retry control (`stringResource(Res.string.search_rate_limit_reset)` + a `stringResource(Res.string.cta_retry)` button) so the user MAY re-issue the query — a deliberate user action, NOT an auto-fetch (which would silently re-consume the hourly quota).

#### Scenario: A 429 renders the rate-limit copy with the countdown

- **GIVEN** a `FakeSearchFlow` returning `SearchOutcome.RateLimited(retryAfterSeconds = 1740)` for a valid query
- **WHEN** `SearchScreen` renders
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.search_rate_limited)` formatted with the countdown ("29 menit") derived from `1740`

#### Scenario: A non-positive Retry-After floors to one minute and does not flash-clear

- **GIVEN** `SearchOutcome.RateLimited(retryAfterSeconds = 0)`
- **WHEN** the rate-limit surface renders
- **THEN** it shows the one-minute countdown ("1 menit") AND does NOT immediately clear on entry

#### Scenario: The countdown goes on while another section is open

- **GIVEN** the rate-limit surface showing 29 minutes
- **WHEN** the viewer opens Beranda, and returns to Cari 10 minutes later
- **THEN** it shows 19 minutes; AND **WHEN** the viewer returns after more than 29 minutes **THEN** it shows the retry control

#### Scenario: The rate-limit surface shows a retry control when the countdown reaches zero

- **GIVEN** the rate-limit surface shown with a small `retryAfterSeconds` and a test clock advancing the monotonic countdown
- **WHEN** the countdown reaches zero
- **THEN** the countdown is replaced by a retry control (`search_rate_limit_reset` copy + a `cta_retry` button) AND activating it re-issues the query (the user MAY re-issue; it is NOT an auto-fetch)

### Requirement: SearchApiClient and SearchRepository are Koin singletons behind a testable seam

`SearchApiClient` and `SearchRepository` SHALL be registered in the commonMain Koin `mobileModule`. `SearchRepository` SHALL be bound behind a `SearchFlow` interface (`single<SearchFlow> { get<SearchRepository>() }`) so a `FakeSearchFlow` can drive the screen + ViewModel tests, mirroring the timeline seams. `SearchFlow` SHALL declare `search(query, offset)`, `resolvePostTarget(postId): PostTargetResolution` and `suggestUsernames(prefix): UsernameSuggestOutcome` (per the § "Suggestions are best-effort and never show their own error or loading state" requirement); `SearchRepository` SHALL implement `resolvePostTarget` over the shared `SinglePostApiClient` Koin singleton's `fetchFullPost` through the shared `SinglePostFullResult` → `PostTargetResolution` mapping (the one `NotificationsRepository` also uses), logging only a type tag on `Unavailable` (never the post id, body, or any PII).

The `SearchViewModel` SHALL be scoped to the `HomeRoute` NavEntry (resolved via `viewModel { … }` in the Cari section, like the ViewModels of the other sections), so the query and the results survive a section switch. It takes the `SearchFlow`, the `ProfileFlow` + `SelfUserIdProvider` self-read seam, the fail-safe `purchaseConfirmed` signal, and the shared `PostDeleteRepository.deletedPostIds` set (a required parameter with no default, so the screen cannot silently drop the wiring). It folds that set into its own held state through a collector rather than `combine`, so a result tap's consumed-once detail target and the filtered results come from one `state.map` pipeline. It holds the query, the in-flight flags, the retained outcome, the retained `nextOffset`, the resolved tier, the resolving card id, the consumed-once pending detail target, and the session-deleted set, and it issues the search via the `SearchFlow` seam (debounced + on submit). It SHALL expose ONE `uiState: StateFlow<SearchScreenUiState>` via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), …)` (docs/11 §2.2) whose surface is the pure `searchUiState(...)` projection; the raw `outcome` MAY stay exposed as the white-box test seam (the `GlobalTimelineViewModel` precedent). The query/results state is owned by the ViewModel, NOT composition-scoped `remember`.

#### Scenario: Koin registers the search graph behind the flow interface

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt`
- **THEN** `mobileModule` declares singletons for `SearchApiClient` and `SearchRepository` (the latter over `SearchApiClient` + the shared `SinglePostApiClient`) AND binds `single<SearchFlow> { get<SearchRepository>() }`

#### Scenario: SearchViewModel issues the query through the SearchFlow seam

- **GIVEN** a commonTest `SearchViewModel` over a `FakeSearchFlow`
- **WHEN** a valid query is submitted and, separately, a load-more is requested
- **THEN** the ViewModel invokes `SearchFlow.search(query, offset = 0)` for the query and `SearchFlow.search(query, offset = <nextOffset>)` for the load-more, exposing the resulting outcome + retained `nextOffset`

#### Scenario: resolvePostTarget maps the full by-id read

- **GIVEN** a MockEngine-backed `SearchRepository` whose `GET /api/v1/posts/p1` returns `200` with the shipped mixed-case full projection (bare `id`/`authorUsername`/`authorDisplayName`/`content`/`createdAt`/`imageUrl`, snake `city_name`/`liked_by_viewer`/`reply_count`), and separately returns `404 post_not_found`
- **WHEN** `resolvePostTarget("p1")` runs for each
- **THEN** the `200` yields `PostTargetResolution.Resolved` carrying those values AND the `404` yields `PostTargetResolution.Unavailable`

#### Scenario: The ViewModel exposes one screen state

- **WHEN** inspecting `SearchViewModel`
- **THEN** the screen collects a single `uiState: StateFlow<SearchScreenUiState>` (query + surface + resolving card id + pending nav target + username suggestions) AND `isLoading` / `isLoadingMore` / the resolved tier are not public flows

### Requirement: Test coverage for the screen, projection, query guard, networking, and route

The change SHALL ship: (1) a Robolectric `SearchScreenTest` (`mobile/app/src/androidUnitTest/...`) covering the search input + clear, each visual state (Idle / Loading / Results / EmptyResults / Error / PremiumGate / RateLimited / Disabled / SessionExpired) via a `FakeSearchFlow`, the "Lihat lebih banyak" append, and the result-tap `onOpenPost` payload — added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the `*ScreenTest` convention); (2) a commonTest `SearchUiStateTest` for the pure outcome→state projection; (3) commonTest for the query guard (trim, 2/100 boundaries, below-2 no-fetch); (4) MockEngine-backed `SearchApiClient` / `SearchRepository` tests verifying the endpoint path + `q`/`offset` params, the shipped snake_case wire parse, the camelCase negative-guard, the `next_offset` parse, the `Retry-After` parse on 429 (including the absent→`RateLimited(0)` floor), and each status→outcome mapping; (5) an `iosTest` flow test (`SearchFlowIosTest`) mirroring `NearbyTimelineFlowIosTest` / `PostDetailFlowIosTest` — exercising the search flow on the iOS/Native target via a `FakeSearchFlow` so the section and its data seam compile and run on Kotlin/Native (the universal per-screen `*FlowIosTest` convention).

#### Scenario: Test classes exist and are discoverable

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest`
- **THEN** `SearchScreenTest`, `SearchUiStateTest`, the query-guard tests, and the `SearchApiClient`/`SearchRepository` MockEngine tests are discovered AND each documented state / mapping corresponds to at least one `@Test`

#### Scenario: The iOS flow test exists for the Native target

- **WHEN** inspecting `mobile/app/src/iosTest/...`
- **THEN** a `SearchFlowIosTest` exists (mirroring `NearbyTimelineFlowIosTest`) exercising the search flow over a `FakeSearchFlow` on the iOS/Native target

#### Scenario: Screen test is excluded from the Release variant

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the Release-variant exclude block lists `**/SearchScreenTest*` alongside the existing `*ScreenTest` exclusions AND `:mobile:app:testDevReleaseUnitTest` passes

### Requirement: The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403

While the search surface state is `PremiumGate` — either the reactive `403 premium_required` outcome, or the on-entry gate for a known-Free viewer described below — `SearchScreen` SHALL render a Free-tier upsell panel, drawn by the shared list-state kit and centered in the space below the search bar, which stays visible:

- the Premium star icon in its circle
- an explanatory body via `stringResource` (e.g. `search_premium_gate_body`) describing that search is a Premium feature
- a primary CTA via `stringResource(Res.string.cta_activate_premium)` ("Aktifkan Premium", the shared key; there is no search-specific CTA key)

The CTA SHALL invoke a hoisted `onActivatePremium` callback that the host (the `appEntryProvider` call site) wires to push `PaywallRoute(entry = PaywallEntry.SEARCH_GATE)` onto the root back stack (the `mobile-paywall` capability — mockup frame 17, `docs/03-UX-Design.md` § Paywall & Premium Disclosure). `SearchScreen` SHALL remain navigation-free: it holds no back-stack reference, and navigation is delivered only via the hoisted callback.

**On-entry gate (`docs/03-UX-Design.md` § Search UX — "Free users see an upsell on tap").** Each time the Cari section opens, or comes back from under a pushed screen, the `HomeRoute`-scoped `SearchViewModel` SHALL resolve the viewer's tier, unless the viewer is already known Premium, with the established self-profile read — `SelfUserIdProvider.selfUserId()` then `ProfileFlow.loadProfile(selfId)` — the same seam `UsernameCustomizationViewModel` / `NearbyTimelineViewModel` use. The effective tier is the read's `isPremium` OR `purchaseConfirmed.value` (the `mobile-premium-entitlement` signal), so a buyer whose read lags the webhook is never gated. While a repeated read is in flight, or when it fails, the earlier answer SHALL stay. The resolution SHALL drive the projection's `viewerKnownFree` input:

- read `Loaded` with `isPremium = false` and no confirmed purchase → known Free: the below-2-query surface (the would-be Idle prompt) renders the upsell panel before anything is typed, and no search request is issued for it;
- read `Loaded` with `isPremium = true`, OR a confirmed purchase → known Premium: the Idle prompt;
- no answer yet (the first read in flight), a missing self id, or any non-`Loaded` read outcome → NOT known Free: the Idle prompt (optimistic degradation — never an error wall; the reactive `403` backstops correctness).

The on-entry gate is a UX pre-check, NOT an enforcement point; the server's `403` stays authoritative. The search field SHALL remain usable while the on-entry gate shows, and an eligible query SHALL still be issued through the normal debounce/submit path, so the server decides (the profile `isPremium` is `premium_active` only, while the search gate also admits `premium_billing_retry`; a `403` consumes no search quota because the gate precedes the rate limiter). A first-page answer that proves Premium-tier access — `Results` or `RateLimited` — SHALL mark the viewer known Premium for the rest of the session (clearing the field afterwards returns to the Idle prompt, not the upsell). Known Premium is **sticky**: whichever of the self read, a Premium-proving answer, or a confirmed purchase lands first, a later self read SHALL NOT downgrade it back to Free (tier writes move only toward Premium). A `403` SHALL NOT mark the viewer known Free (the reactive gate already renders for that query, and during the webhook-lag window the activating notice below owns the panel).

During the post-purchase webhook-lag window (`mobile-premium-entitlement` § "Upsell surfaces show the activating notice during the webhook-lag window") the gate panel SHALL render `premium_activating_body` in place of the upsell body, and its button SHALL become "Coba lagi" (`cta_retry`). The button re-runs the current query through the screen's existing retry path instead of opening the paywall. That is the state the once-only re-run below lands in when it returns `PremiumGate` again. `SearchScreen` reads the signal through the shared fail-safe resolver. The on-entry gate is never shown while `purchaseConfirmed` is `true` (the effective tier is known Premium), so only the reactive gate can carry the activating notice.

The gate panel SHALL NOT issue a search request on its own while shown (requests come only from the viewer editing or submitting the query), with one exception: when the viewer becomes known Premium while the outcome is `PremiumGate`, through the `purchaseConfirmed` signal or through the self read of a repeated opening, the `SearchViewModel` SHALL re-run the current query exactly once, as if retried. The same `purchaseConfirmed` transition SHALL also mark the viewer known Premium, lifting an on-entry gate to the Idle prompt with no request issued. The server `403` remains authoritative; during the post-purchase webhook-lag window the re-run MAY return `PremiumGate` again.

This resolves the v1 informational-placeholder state: the CTA is no longer a no-op. GitHub issue [#254](https://github.com/aditrioka/nearyou-id/issues/254) is addressed by the change introducing this behavior, and the on-entry gate resolves GitHub issue [#253](https://github.com/aditrioka/nearyou-id/issues/253). The `429` rate-limit state is unaffected: it is a Premium-tier limit, so a user who reaches it is already Premium and is shown a countdown/retry, never a paywall CTA.

#### Scenario: 403 renders the upsell panel with the Premium CTA

- **GIVEN** a `FakeSearchFlow` returning `SearchOutcome.PremiumGate` for a valid query
- **WHEN** `SearchScreen` renders
- **THEN** the rendered tree contains the upsell body (`search_premium_gate_body`) AND a CTA labelled `stringResource(Res.string.cta_activate_premium)`

#### Scenario: The upsell CTA pushes PaywallRoute with the search-gate entry-context

- **GIVEN** the upsell panel composed over a test root back stack (or the `appEntryProvider` call site over a test root back stack)
- **WHEN** the "Aktifkan Premium" CTA is activated
- **THEN** a `PaywallRoute(entry = PaywallEntry.SEARCH_GATE)` is appended to the root back stack AND `SearchScreen` holds no back-stack reference (navigation is delivered via the hoisted `onActivatePremium` callback)

#### Scenario: A known-Free viewer sees the upsell before typing

- **GIVEN** `SearchScreen` whose self-profile read returns `Loaded(isPremium = false)` AND no confirmed purchase
- **WHEN** the screen first renders with an empty query
- **THEN** the rendered tree contains `search_premium_gate_body` AND the "Aktifkan Premium" CTA AND does NOT contain the Idle prompt (`search_idle_prompt`) AND no search request has been issued

#### Scenario: A Premium viewer opens to the Idle prompt

- **GIVEN** `SearchScreen` whose self-profile read returns `Loaded(isPremium = true)`
- **WHEN** the screen first renders with an empty query
- **THEN** the rendered tree contains the Idle prompt AND does NOT contain `search_premium_gate_body`

#### Scenario: A viewer who became Premium elsewhere is noticed on return

- **GIVEN** the Cari section left while it showed the upsell to a known-Free viewer AND no confirmed purchase on this device
- **WHEN** the self-profile read now returns `Loaded(isPremium = true)` and the viewer opens the section again
- **THEN** the Idle prompt replaces the upsell AND no search request is issued

#### Scenario: A gated query is answered once the viewer is Premium

- **GIVEN** the Cari section left while the query "kopi" showed the upsell after a `403`
- **WHEN** the self-profile read now returns `Loaded(isPremium = true)` and the viewer opens the section again
- **THEN** "kopi" is searched exactly once more AND its results replace the upsell

#### Scenario: A repeated read that fails keeps the gate

- **GIVEN** a viewer resolved known Free
- **WHEN** the section opens again and the self read fails
- **THEN** the upsell panel stays

#### Scenario: A pending, failed, or missing self read degrades to the Idle prompt

- **GIVEN** a `SearchViewModel` whose self read is still in flight, OR returns a non-`Loaded` outcome (e.g. `NetworkError`), OR whose `SelfUserIdProvider` returns null
- **WHEN** its `uiState` is observed with an empty query
- **THEN** the surface is `Idle` (never `PremiumGate`, never an error state)

#### Scenario: A known-Free viewer's query is still decided by the server

- **GIVEN** a `SearchViewModel` resolved known Free on entry
- **WHEN** the viewer submits `"kopi"` and the flow returns `Results`, and the viewer then clears the field
- **THEN** a search for `"kopi"` was issued AND the surface showed `Results` AND after clearing the surface is `Idle` (the server answer marked the viewer known Premium), not `PremiumGate`

#### Scenario: A known-Free viewer's rate-limited answer also proves Premium

- **GIVEN** a `SearchViewModel` resolved known Free on entry
- **WHEN** the viewer submits `"kopi"` and the flow returns `RateLimited(60)`, and the viewer then clears the field
- **THEN** after clearing the surface is `Idle`, not `PremiumGate` (a `429` is a Premium-tier limit)

#### Scenario: A late Free read never downgrades a Premium-proving answer

- **GIVEN** a `SearchViewModel` whose self read is still in flight
- **WHEN** the viewer submits `"kopi"` and the flow returns `Results`, then the self read lands `Loaded(isPremium = false)`, then the viewer clears the field
- **THEN** the surface is `Idle` after clearing, never `PremiumGate`

#### Scenario: A purchase confirmed while the read is in flight is not overwritten

- **GIVEN** a `SearchViewModel` whose self read is still in flight
- **WHEN** `purchaseConfirmed` becomes `true` and the read then lands `Loaded(isPremium = false)`
- **THEN** the surface stays `Idle`, never `PremiumGate`

#### Scenario: A known-Free viewer's 403 keeps the gate

- **GIVEN** a `SearchViewModel` resolved known Free on entry
- **WHEN** the viewer submits `"kopi"` and the flow returns `PremiumGate`, and the viewer then clears the field
- **THEN** the surface is `PremiumGate` after the query AND still `PremiumGate` after clearing (the on-entry gate stands)

#### Scenario: A confirmed purchase lifts the on-entry gate without a request

- **GIVEN** a `SearchViewModel` resolved known Free on entry with an empty query
- **WHEN** `purchaseConfirmed` becomes `true`
- **THEN** the surface becomes `Idle` AND no search request is issued

#### Scenario: A purchase confirmed before entry is never gated on entry

- **GIVEN** `purchaseConfirmed` is already `true` AND the self read returns `Loaded(isPremium = false)` (the webhook has not landed)
- **WHEN** a `SearchViewModel` is created and its read resolves
- **THEN** the surface is `Idle`, never `PremiumGate`

#### Scenario: The on-entry gate renders on Kotlin/Native

- **GIVEN** the iOS flow test (`SearchFlowIosTest`) binding a self-profile read with `isPremium = false`
- **WHEN** `SearchScreen` first renders on the iOS simulator target
- **THEN** the upsell body renders AND the Idle prompt does not

#### Scenario: A confirmed purchase re-runs the gated query once

- **GIVEN** `SearchViewModel` whose outcome for query `"kopi"` is `PremiumGate` AND a `purchaseConfirmed` flow that is `false`
- **WHEN** `purchaseConfirmed` becomes `true` AND the flow now returns `Results` for `"kopi"`
- **THEN** exactly one additional search for `"kopi"` is issued AND the outcome becomes `Results`

#### Scenario: A confirmed purchase does not re-query outside the gate

- **GIVEN** `SearchViewModel` whose outcome is `Results` (not `PremiumGate`)
- **WHEN** `purchaseConfirmed` becomes `true`
- **THEN** no additional search request is issued

#### Scenario: The gate shows the activating notice and a retry after a confirmed purchase

- **GIVEN** `SearchScreen` whose Koin graph binds a `PremiumEntitlementSession` on which `onPurchaseConfirmed()` has run AND a `FakeSearchFlow` returning `SearchOutcome.PremiumGate`
- **WHEN** the screen renders the gate for a valid query and its "Coba lagi" control is activated
- **THEN** the rendered tree contains `premium_activating_body` AND does NOT contain `search_premium_gate_body` AND contains no "Aktifkan Premium" control AND the same query is searched once more AND the hoisted `onActivatePremium` is never invoked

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

### Requirement: Username suggestions render under the search field as the viewer types

The Cari surface SHALL implement the `docs/03-UX-Design.md` § Search UX username autocomplete over the `premium-search` username-suggestion endpoint (`GET /api/v1/search/usernames?q=<prefix>`), closing issue [#252](https://github.com/aditrioka/nearyou-id/issues/252). While the query yields a username prefix (per the § "A client-side username-prefix guard decides when suggestions are fetched" requirement), the viewer is not known Free and the post search is not showing RateLimited, `SearchViewModel` SHALL fetch suggestions 300 ms after the last keystroke, independently of the 500 ms post search. `SearchScreen` SHALL render up to 5 suggestion rows in a block above the post-result surface, under a label `stringResource(Res.string.search_suggestions_header)` ("Pengguna"). The line below its last row separates it from the results. Each row SHALL be the shared `UserRow` (letter avatar, display name + Premium badge when `is_premium`, `@username` via `post_card_handle`), with the whole row as the tap target and the `user_id` used only as the navigation key (never rendered). A row tap SHALL invoke the hoisted `onOpenProfile(userId)`, which the `appEntryProvider` call site wires to push `ProfileRoute(userId)` onto the root back stack. The block SHALL be visible only while the surface is Loading, Results, EmptyResults or Error (hidden on Idle, PremiumGate, RateLimited, Disabled and SessionRedirect). The block SHALL take at most half of the content height below the top bar; rows that need more scroll inside the block, so the result surface (and its retry or upsell control) always keeps at least half.

#### Scenario: Typing a username prefix shows suggestion rows

- **GIVEN** `SearchScreen` over a `FakeSearchFlow` whose `suggestUsernames` returns two users
- **WHEN** a Premium viewer types `adi`
- **THEN** after the 300 ms debounce `suggestUsernames("adi")` is called once AND the "Pengguna" block renders two rows with each display name and `@username` AND no row text contains a user id

#### Scenario: A suggestion tap opens the profile

- **WHEN** the viewer taps a suggestion row
- **THEN** `onOpenProfile` is invoked with that row's `user_id`

#### Scenario: The block hides behind blocking states

- **WHEN** the suggestion list is non-empty AND the surface is PremiumGate, RateLimited, Disabled or SessionRedirect
- **THEN** no suggestion block renders

#### Scenario: A tall block leaves the result surface reachable

- **GIVEN** five suggestion rows whose natural height exceeds half of the content area
- **WHEN** the post search fails with a network error
- **THEN** the suggestion block is at most half the content height AND the retry control renders

#### Scenario: Suggestions render beside an empty post result

- **WHEN** the post search returns no results AND suggestions returned one user
- **THEN** the empty-results message and the one suggestion row both render

### Requirement: A client-side username-prefix guard decides when suggestions are fetched

`SearchQueryGuard.usernamePrefix(query): String?` SHALL trim the query, drop one leading `@`, lowercase it, and return it only when it matches `^[a-z0-9_.]{2,60}$` (the server's guard minus NFKC, which stays server-side and authoritative); otherwise `null`. The ViewModel SHALL send the returned prefix, never the raw query. A `null` prefix, a viewer known Free, or a post search currently showing RateLimited (where the block is hidden) SHALL issue no suggestion request and clear the list.

#### Scenario: Prefix normalization

- **WHEN** `usernamePrefix` receives `  @AdI `, `ab`, `a`, `ab cd`, `kopi☕`, and a 61-character handle-shaped string
- **THEN** it returns `adi`, `ab`, `null`, `null`, `null`, `null`

#### Scenario: A non-username query issues no suggestion request

- **GIVEN** a `SearchViewModel` over a counting `FakeSearchFlow`
- **WHEN** the viewer types `makan siang`
- **THEN** the post search runs AND `suggestUsernames` is never called AND the suggestion list is empty

#### Scenario: A known-Free viewer issues no suggestion request

- **GIVEN** the on-entry self read says Free
- **WHEN** the viewer types `adi` AND the post search answers PremiumGate
- **THEN** `suggestUsernames` is never called

#### Scenario: A rate-limited post search pauses suggestions

- **GIVEN** the post search shows RateLimited
- **WHEN** the viewer types another username-shaped query AND the post search answers RateLimited again
- **THEN** `suggestUsernames` is never called AND the suggestion list is empty

### Requirement: Suggestion fetches are debounced, cancel stale requests, and keep the previous list until replaced

Every `onQueryChange` SHALL cancel the in-flight suggestion job before deciding anything, so an answer for an older query can never be committed after a newer keystroke (the job commits only after `ensureActive()`). Until the next answer lands, the previously committed list SHALL stay visible; a query that yields no prefix (including the clear affordance) SHALL clear it immediately. `onSubmit`, `retry`, `loadMore` and a result tap SHALL NOT issue or cancel a suggestion request, with two exceptions that fetch for the current query: a first-page post search that commits `Results` after the current query's suggestions were skipped for a gate (viewer known Free, or the post search rate limited), and a confirmed Premium purchase (the earlier suggestion answers were `403`).

#### Scenario: Rapid typing issues one request

- **WHEN** the viewer types `a`, `ad`, `adi` within 300 ms
- **THEN** exactly one `suggestUsernames("adi")` call is issued

#### Scenario: A stale answer never overwrites a newer query

- **GIVEN** `suggestUsernames("ad")` is suspended in flight
- **WHEN** the viewer types `adz` AND the `ad` answer then arrives
- **THEN** the `ad` answer is discarded AND the list shows only the `adz` answer once it lands

#### Scenario: The previous list stays until replaced

- **WHEN** suggestions for `adi` are shown AND the viewer types `adin`
- **THEN** the `adi` rows stay visible during the debounce and until the `adin` answer replaces them

#### Scenario: Suggestions follow once the post search clears a gate

- **GIVEN** the on-entry self read says Free (the server still admits the viewer, e.g. `premium_billing_retry`)
- **WHEN** the viewer types `adi` AND the post search answers `Results`
- **THEN** exactly one `suggestUsernames("adi")` call is issued without another keystroke

#### Scenario: A confirmed purchase fetches suggestions for the current query

- **GIVEN** the viewer typed `adi` and the suggestion answer was `Unavailable` (`403`)
- **WHEN** the Premium purchase is confirmed
- **THEN** `suggestUsernames("adi")` is called again AND its rows render

#### Scenario: Clearing the field clears the suggestions

- **WHEN** suggestions are shown AND the viewer activates the clear affordance
- **THEN** the suggestion list is empty AND no request is issued

### Requirement: Suggestions are best-effort and never show their own error or loading state

`SearchApiClient.suggestUsernames(prefix)` SHALL issue `GET /api/v1/search/usernames?q=<prefix>` and parse the shipped snake_case `{ users: [{ user_id, username, display_name, is_premium }] }` wire. `SearchFlow` SHALL declare `suggestUsernames(prefix): UsernameSuggestOutcome`; `SearchRepository` SHALL map `200` → `Suggestions(users)` and every other outcome (`400`, terminal `401`, `403`, `429`, `503`, `5xx`, any other status, transport or parse failure) → `Unavailable`, logging only a status or exception-type tag (never the query). The ViewModel SHALL render `Unavailable` and an empty `Suggestions` alike as no block. The block has no spinner of its own; the post-search surface owns the loading, error, gate, rate-limit and session states. A projection-level `UsernameSuggestion` SHALL carry `userId`, `username`, `displayName`, `isPremium` only.

#### Scenario: Request shape and wire parse

- **GIVEN** a MockEngine returning `200 {"users":[{"user_id":"u1","username":"adi_kopi","display_name":"Adi","is_premium":true}]}`
- **WHEN** `SearchApiClient.suggestUsernames("adi")` runs
- **THEN** the request is `GET /api/v1/search/usernames` with `q=adi` AND the body parses to one user with those values

#### Scenario: Every non-200 maps to Unavailable

- **WHEN** the endpoint answers `400`, `401`, `403`, `429`, `503` or `500`, or the transport fails
- **THEN** `SearchRepository.suggestUsernames` returns `UsernameSuggestOutcome.Unavailable` each time

#### Scenario: A failed suggestion fetch leaves the post search untouched

- **GIVEN** `suggestUsernames` returns `Unavailable` AND the post search returns results
- **WHEN** the viewer types `adi`
- **THEN** the result cards render AND no suggestion block, error copy or retry for suggestions renders

### Requirement: Username suggestions are covered on the iOS target

`SearchFlowIosTest` SHALL exercise `SearchFlow.suggestUsernames` over a `FakeSearchFlow` on the iOS/Native target, so the suggestion seam and its outcome types compile and run on Kotlin/Native.

#### Scenario: The iOS flow test covers suggestions

- **WHEN** running `:mobile:app:iosSimulatorArm64Test`
- **THEN** a `SearchFlowIosTest` test asserts a `Suggestions` outcome and an `Unavailable` outcome from the fake

### Requirement: Search hits carry the author Premium flag into post detail

The client `SearchResultDto` SHALL decode `@SerialName("author_is_premium") authorIsPremium: Boolean = false`, so a body from an older backend still decodes. A result tap SHALL pass the flag to post detail in both cases of § "A result tap opens PostDetailRoute hydrated from the by-id post read": from the by-id read when it resolves, and from the hit itself when it does not.

#### Scenario: The flag decodes from the shipped key only

- **GIVEN** a hit carrying `"author_is_premium": true`, a hit without the key, and a hit carrying the camelCase `"authorIsPremium": true`
- **WHEN** the response is parsed
- **THEN** `authorIsPremium` is `true`, `false` and `false` respectively

#### Scenario: Both tap paths keep the flag

- **GIVEN** a loaded hit with `authorIsPremium = true`
- **WHEN** it is tapped once with a by-id read that resolves with `authorIsPremium = true`, and once with a read that is `Unavailable`
- **THEN** the delivered target has `authorIsPremium = true` both times

