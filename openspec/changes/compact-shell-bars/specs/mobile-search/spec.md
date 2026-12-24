## MODIFIED Requirements

### Requirement: SearchScreen renders the Cari surface and is navigation-free

The mobile app SHALL ship a composable `SearchScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/search/SearchScreen.kt`) that the app shell renders as the body of the **Cari** section. It SHALL be inset-free (`mobile-design-system` § "The app shell owns a single Scaffold and window insets"): no `Scaffold` and no back affordance. At its top it SHALL render (a) an M3 single-line search text field with a hint via `stringResource(Res.string.search_hint)` ("Cari postingan"); (b) a clear affordance (visible while the field is non-empty) that empties the field and returns the screen to the Idle state — or, for a viewer known Free, to the Premium gate (per the § "The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403" requirement). The field SHALL NOT take the focus by itself, so opening the section does not open the keyboard. Below the field, the screen SHALL render the username-suggestion block (per the § "Username suggestions render under the search field as the viewer types" requirement) above the result list / state surface, which fills the remaining space and maps to exactly one `SearchUiState` per the § "Screen state mapping" requirement.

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

While the search surface state is `PremiumGate` — either the reactive `403 premium_required` outcome, or the on-entry gate for a known-Free viewer described below — `SearchScreen` SHALL render a Free-tier upsell panel:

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

- **Resolved** → the target carries the read's `postId`, `content`, `createdAtIso`, `authorUsername`, `authorDisplayName`, `cityName`, `likedByViewer`, `replyCount`, and `imageUrl`, with `distanceM = null` (search has no spatial origin and the by-id projection carries no coordinates).
- **Unavailable** (any non-`200` incl. `404 post_not_found`, a transport failure, or a thrown read) → the target falls back to the hit's own fields (`postId`, `content`, `createdAtIso` = the hit's `createdAt`, `authorUsername`, `authorDisplayName`) with the documented defaults `cityName = ""`, `distanceM = null`, `likedByViewer = false`, `replyCount = 0`, `imageUrl = null`, so a tap is never stranded by a transient failure. In this fallback the like toggle's initial state and the header reply count MAY be cosmetically stale until the detail screen's authoritative `/likes/count` + `/replies` fetches resolve; the like endpoints are idempotent, so a stale-`false` initial state cannot corrupt server state.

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

## REMOVED Requirements

### Requirement: SearchRoute is a parameterless serializable NavKey pushed onto the root back stack

**Reason**: Cari is a section of the app shell and no longer a screen on the root back stack.

**Migration**: The section is `Section.Cari` (`mobile-home-tab-host` § "Bottom navigation is a top-level section shell (Beranda / Cari / Notifikasi / Pesan / Profil)"). `SearchRoute` and its serializer registration are deleted. A back stack saved by an older development build that contains it cannot be restored; the app has not been released.
