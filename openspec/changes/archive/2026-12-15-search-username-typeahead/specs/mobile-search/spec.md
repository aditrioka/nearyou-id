## RENAMED Requirements

- FROM: `### Requirement: Username autocomplete is explicitly deferred`
- TO: `### Requirement: Username suggestions render under the search field as the viewer types`

## MODIFIED Requirements

### Requirement: Username suggestions render under the search field as the viewer types

The Cari surface SHALL implement the `docs/03-UX-Design.md` § Search UX username autocomplete over the `premium-search` username-suggestion endpoint (`GET /api/v1/search/usernames?q=<prefix>`), closing issue [#252](https://github.com/aditrioka/nearyou-id/issues/252). While the query yields a username prefix (per the § "A client-side username-prefix guard decides when suggestions are fetched" requirement), the viewer is not known Free and the post search is not showing RateLimited, `SearchViewModel` SHALL fetch suggestions 300 ms after the last keystroke, independently of the 500 ms post search. `SearchScreen` SHALL render up to 5 suggestion rows in a block above the post-result surface, under a label `stringResource(Res.string.search_suggestions_header)` ("Pengguna") and followed by a divider. Each row SHALL be the shared `UserRow` (letter avatar, display name + Premium badge when `is_premium`, `@username` via `post_card_handle`), with the whole row as the tap target and the `user_id` used only as the navigation key (never rendered). A row tap SHALL invoke the hoisted `onOpenProfile(userId)`, which the `appEntryProvider` call site wires to push `ProfileRoute(userId)` onto the root back stack. The block SHALL be visible only while the surface is Loading, Results, EmptyResults or Error (hidden on Idle, PremiumGate, RateLimited, Disabled and SessionRedirect). The block SHALL take at most half of the content height below the top bar; rows that need more scroll inside the block, so the result surface (and its retry or upsell control) always keeps at least half.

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

### Requirement: SearchScreen renders the Cari surface and is navigation-free

The mobile app SHALL ship a composable `SearchScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/search/SearchScreen.kt`), mapped from the `SearchRoute` `NavKey` by the `appEntryProvider`, that renders the search surface. As a pushed full-screen route (overlaying the section `NavigationBar`, like `PostDetailScreen`), it SHALL own a minimal top bar carrying: (a) a back affordance invoking a hoisted `onBack` lambda; (b) an M3 single-line search text field with a hint via `stringResource(Res.string.search_hint)` ("Cari postingan"); (c) a clear affordance (visible while the field is non-empty) that empties the field and returns the screen to the Idle state — or, for a viewer known Free on entry, to the on-entry Premium gate (per the § "The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403" requirement). Below the bar, the screen SHALL render the username-suggestion block (per the § "Username suggestions render under the search field as the viewer types" requirement) above the result list / state surface, which fills the remaining space and maps to exactly one `SearchUiState` per the § "Screen state mapping" requirement. `SearchScreen` SHALL be navigation-free: it holds no back-stack reference; its back affordance invokes the hoisted `onBack`, a result tap is resolved by the ViewModel and delivered to the hoisted `onOpenPost(...)` (per the § "A result tap opens PostDetailRoute hydrated from the by-id post read" requirement), and a suggestion tap invokes the hoisted `onOpenProfile(userId)`. No hardcoded UI string literals SHALL appear in the screen source (every `Text` / `contentDescription` resolves via `stringResource`). The screen SHALL render under `NearYouTheme` (light/dark).

#### Scenario: SearchScreen renders the search input and is navigation-free

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/search/SearchScreen.kt`
- **THEN** the screen renders a search text field (hint via `stringResource(Res.string.search_hint)`), a back affordance bound to the hoisted `onBack`, and a clear affordance AND holds no back-stack reference (navigation is delivered via the hoisted `onBack` / `onOpenPost` / `onOpenProfile` lambdas only)

#### Scenario: No hardcoded UI strings in SearchScreen source

- **WHEN** inspecting `SearchScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

#### Scenario: Back affordance invokes onBack and returns to the prior surface

- **GIVEN** `SearchScreen` composed over a test root back stack (or with a recording `onBack` callback) with `SearchRoute` as the current entry
- **WHEN** the back affordance is activated
- **THEN** the `SearchRoute` entry is removed from the root back stack (`removeLastOrNull`) / the recording `onBack` fires, and the prior surface becomes current again

### Requirement: SearchApiClient and SearchRepository are Koin singletons behind a testable seam

`SearchApiClient` and `SearchRepository` SHALL be registered in the commonMain Koin `mobileModule`. `SearchRepository` SHALL be bound behind a `SearchFlow` interface (`single<SearchFlow> { get<SearchRepository>() }`) so a `FakeSearchFlow` can drive the screen + ViewModel tests, mirroring the timeline seams. `SearchFlow` SHALL declare `search(query, offset)`, `resolvePostTarget(postId): PostTargetResolution` and `suggestUsernames(prefix): UsernameSuggestOutcome` (per the § "Suggestions are best-effort and never show their own error or loading state" requirement); `SearchRepository` SHALL implement `resolvePostTarget` over the shared `SinglePostApiClient` Koin singleton's `fetchFullPost` through the shared `SinglePostFullResult` → `PostTargetResolution` mapping (the one `NotificationsRepository` also uses), logging only a type tag on `Unavailable` (never the post id, body, or any PII).

The `SearchViewModel` SHALL be scoped to the `SearchRoute` NavEntry (resolved via `viewModel { … }` under the root `NavDisplay`'s `rememberViewModelStoreNavEntryDecorator()` for `SearchRoute`, the pushed-route precedent). It takes the `SearchFlow`, the `ProfileFlow` + `SelfUserIdProvider` self-read seam, the fail-safe `purchaseConfirmed` signal, and the shared `PostDeleteRepository.deletedPostIds` set (a required parameter with no default, so the screen cannot silently drop the wiring). It folds that set into its own held state through a collector rather than `combine`, so a result tap's consumed-once detail target and the filtered results come from one `state.map` pipeline. It holds the query, the in-flight flags, the retained outcome, the retained `nextOffset`, the resolved tier, the resolving card id, the consumed-once pending detail target, and the session-deleted set, and it issues the search via the `SearchFlow` seam (debounced + on submit). It SHALL expose ONE `uiState: StateFlow<SearchScreenUiState>` via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), …)` (docs/11 §2.2) whose surface is the pure `searchUiState(...)` projection; the raw `outcome` MAY stay exposed as the white-box test seam (the `GlobalTimelineViewModel` precedent). The query/results state is owned by the ViewModel, NOT composition-scoped `remember`.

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

## ADDED Requirements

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
