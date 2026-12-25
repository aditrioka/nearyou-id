# mobile-post-creation Specification

## Purpose
The mobile content-creation surface in `:mobile:app` — the first authoring screen and the write half of the core loop. `PostCreationScreen` (a composable opened by a home-surface FAB) renders a Material 3 composer (a content field that takes the focus on entry, one bar above the keyboard with the privacy note, the image action, the location label and a live Unicode-code-point `N/280` counter, a "Posting" CTA, an outcome-driven error banner, a question before a draft is lost) under `NearYouTheme`, calls the shipped `POST /api/v1/posts` through a status+`error.code`-driven `CreatePostRepository` / `CreatePostFlow` seam, and acquires the post coordinate from the already-shipped `LocationProvider` at submit time — **permission-gated** via the shipped `LocationPermissionController` so the un-guarded platform provider is never called under a denied permission (device-location-only; no map, no manual pin). PII discipline is enforced: the post-body coordinate is never logged (logging is never widened past `LogLevel.HEADERS`) and the echoed actual `latitude`/`longitude` are never rendered. Every UI string is sourced via `:shared:resources` `Res.string.*`. The Bearer token and 401 refresh are owned by the shipped `HttpClient` `Auth` plugin (never reimplemented here). This mirrors the layering of `mobile-nearby-timeline` + `mobile-age-gate` + `mobile-auth-signin`.
## Requirements
### Requirement: PostCreationScreen renders the composer surface

The mobile app SHALL ship a composable `PostCreationScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/post/PostCreationScreen.kt`), mapped from the `PostCreationRoute` `NavKey` by the `entryProvider`, that renders the post composer. The layout SHALL follow mockup frame 6. From top to bottom:

- **(a) The shared 48 dp top bar** without a visible title: the close ✕ at the left, and at the right the "Posting" CTA (`stringResource(Res.string.cta_post)`) as a filled pill. The CTA is disabled while the content is blank, over the limit or in flight, **or while an image upload is in flight** (per `mobile-image-attachment`). Screen readers SHALL hear `stringResource(Res.string.post_create_title)` as the name of the screen.
- **(b) The viewer's own avatar and a multiline content field** beside it, without a box, in 18/26 text, with the placeholder `stringResource(Res.string.post_create_content_placeholder)`. The field SHALL take the focus once, when the composer opens, so the keyboard opens by itself. Coming back from the paywall does not take it again. With a screen reader on, the field SHALL take the focus one second after the screen opens, so the name of the screen is said first.
- **(c) The attached image and the error of a failed submit**, below the text in the scrolling part (§ "Screen state mapping covers loading, success, and each error, all copy via stringResource"). A new error SHALL be scrolled into view.
- **(d) A bar directly above the keyboard**, with a 1 dp line on top, holding two rows:
  - the **privacy note**: `ic_privacy_shield` (tinted the `NearYouColors` `success` token) + `stringResource(Res.string.post_create_privacy_note)` in 13/18 `onSurfaceVariant` text, the UU-PDP location-fuzzing transparency surface;
  - the **image action** (gating, picker, upload and preview are governed by `mobile-image-attachment`), the **location label** — `ic_post_location` tinted `locationPin` + the static `stringResource(Res.string.post_create_location_chip)` — and, at the right end, the live **counter** `stringResource(Res.string.post_create_char_counter)` formatted with the current Unicode-code-point count, with a ring that fills up to the limit. Over the limit both are in the `error` color. The ring is decorative for screen readers.

The location label MUST NOT render the device coordinate, a reverse-geocoded city, or any location-derived value (the composer has no geocoding capability and the PII discipline forbids rendering the actual coordinate). At large text the two rows SHALL wrap instead of cutting something off.

No hardcoded UI string literals SHALL appear in the screen source. The screen SHALL render under `NearYouTheme` (light/dark).

#### Scenario: Initial render shows the placeholder, a zero counter and a disabled CTA

- **WHEN** a test composes the `PostCreationScreen` composable under `NearYouTheme` with a `FakeCreatePostFlow` and no text entered
- **THEN** the rendered tree contains a field showing the `post_create_content_placeholder` text AND a counter node reflecting a count of `0` AND the "Posting" CTA in a disabled state AND no visible title, while the screen is announced as `stringResource(Res.string.post_create_title)`

#### Scenario: The field has the focus on entry

- **WHEN** the composer opens
- **THEN** the content field is focused without a tap

#### Scenario: A screen reader says the name of the composer first

- **GIVEN** a screen reader is on
- **WHEN** the composer opens
- **THEN** the content field has no focus after 0.9 seconds AND has it after 1.2 seconds

#### Scenario: The bar stays complete at 200% text

- **GIVEN** a font scale of 2.0
- **WHEN** the composer renders
- **THEN** the privacy note, the image action, the location label and the counter are all fully inside the screen

#### Scenario: Location label and privacy note are rendered with static copy only

- **WHEN** a test composes the `PostCreationScreen` composable under `NearYouTheme` with a `FakeCreatePostFlow`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.post_create_location_chip)` AND a node whose text matches `stringResource(Res.string.post_create_privacy_note)` AND no node renders a numeric coordinate or city name (the label and the note are static catalog strings)

#### Scenario: The tools stand in one bar at the bottom

- **WHEN** the composer renders and the layout bounds are read
- **THEN** the privacy note is below the content field AND the image action, the location label and the counter stand below the note, on one line, in this order from left to right

#### Scenario: A new error is scrolled into view

- **GIVEN** a draft so long, at text scale 2.0, that the end of the scrolling part is not visible
- **WHEN** a submit ends in a network error
- **THEN** the error text and its retry control are displayed

#### Scenario: No hardcoded UI strings in PostCreationScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/post/PostCreationScreen.kt`
- **THEN** every `Text(...)` / placeholder / `contentDescription = ...` / similar UI-string-bearing call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

### Requirement: A home-surface FAB opens the composer; existing routing and the Nearby screen are unchanged

`HomeScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt`) SHALL render a single **icon-only** `FloatingActionButton` at the **home (tab-host) level** that, when activated, appends `PostCreationRoute` to the **root** navigation back stack (above `HomeRoute`, so the composer overlays the entire surface including the `NavigationBar`). On a tablet window the button of the side bar opens the composer instead, and `HomeScreen` SHALL render no FAB (`mobile-home-tab-host` § "A side bar replaces the bottom bar on a tablet"). The FAB SHALL display a Material **icon** (per `mobile-design-system` § "Material 3 icons are the canonical navigation and action affordance") with a `contentDescription` sourced via `stringResource(Res.string.cta_post)`, and SHALL NOT display a visible text label — it is a `FloatingActionButton`, NOT an `ExtendedFloatingActionButton`. The FAB MUST NOT be hosted by a nested `Scaffold` inside `HomeScreen` (the single inset-owning `Scaffold` is the app section shell's, per `mobile-design-system` § "The app shell owns a single Scaffold and window insets"). `HomeScreen` SHALL host the Nearby/Following/Global **tab host** as its body (per the `mobile-home-tab-host` capability + the `mobile-nearby-timeline` § "HomeScreen hosts NearbyTimelineScreen" requirement); the Nearby feed is rendered as the Nearby tab's content. The authenticated path SHALL continue to route to `HomeRoute` (the `mobile-auth-signin` routing **target** is unchanged). The FAB is shared across all three tabs (one composer affordance), is not duplicated per tab, and pushes onto the root back stack only. `NearbyTimelineScreen` SHALL remain **navigation-free** — it holds no back-stack reference; the FAB + root-back-stack append live at the home (tab-host) level. `NearbyTimelineScreen` MAY receive a hoisted `onSeeGlobal` lambda (the empty-state "lihat Global" tab-switch CTA from `mobile-nearby-timeline`), which is host-level tab state, NOT a back-stack reference — so the navigation-free property is preserved.

#### Scenario: HomeScreen renders an icon-only compose FAB that pushes the composer onto the root stack

- **WHEN** a test composes the `HomeScreen` tab-host composable under `NearYouTheme` over a test root back stack (or with a recording navigate-to callback) and activates the compose FAB (with any tab selected)
- **THEN** a single `FloatingActionButton` node is present, rendering a Material icon with `contentDescription` = `stringResource(Res.string.cta_post)` and NO visible text label, AND activating it appends `PostCreationRoute` to the **root** back stack (the composer surface becomes the current entry, overlaying the tab bar)

#### Scenario: The composer FAB is not an ExtendedFloatingActionButton and not in a nested Scaffold

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt`
- **THEN** the composer affordance is a `FloatingActionButton` (icon-only), NOT an `ExtendedFloatingActionButton` with a `Text` label, AND it is not hosted by a `Scaffold` declared inside `HomeScreen` (the single Scaffold is the shell's)

#### Scenario: NearbyTimelineScreen remains navigation-free

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/NearbyTimelineScreen.kt`
- **THEN** `NearbyTimelineScreen` holds no back-stack reference and contains no FAB; the FAB + back-stack append live at the home (tab-host) level. Any navigation it triggers is via a hoisted lambda (`onSeeGlobal` tab switch) — a host-level tab-state callback, NOT a back-stack push/pop

#### Scenario: The side bar's button takes the place of the FAB on a tablet

- **WHEN** Beranda is shown in a tablet window
- **THEN** exactly one node is described as `stringResource(Res.string.cta_post)`, in the side bar, AND activating it appends `PostCreationRoute` to the root back stack

### Requirement: Create request targets POST /api/v1/posts with the device coordinate

`PostCreationApiClient` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/post/PostCreationApiClient.kt`) SHALL issue `POST /api/v1/posts` (the canonical endpoint per `openspec/specs/post-creation/spec.md`) with a JSON request body whose wire keys are exactly `content` (String), `latitude` (Double), and `longitude` (Double) — bare camelCase, matching the shipped backend `CreatePostRequestDto`, NOT snake_case — plus an **optional** `image_id` (String, `@SerialName("image_id")`, snake_case to match the shipped `CreatePostRequestDto.imageId`) that is **present only when an image is attached** (omitted/null for a text-only post). The Bearer `Authorization` header SHALL be attached by the shipped `HttpClient` `Auth` plugin (this capability MUST NOT reimplement token attachment or 401 refresh). The client SHALL NOT swallow `CancellationException` (it MUST rethrow it; transport failures map to a `NetworkError` result).

#### Scenario: Request shape and method
- **GIVEN** a Ktor `MockEngine` capturing outbound requests
- **WHEN** `PostCreationApiClient.createPost(content = "halo", lat = -6.2, lng = 106.8)` runs
- **THEN** the captured request is `POST` with path `/api/v1/posts` AND its JSON body contains the keys `content`, `latitude`, `longitude` with the supplied values

#### Scenario: Body uses bare latitude/longitude (negative guard against snake_case)
- **WHEN** inspecting the `@Serializable` request DTO and the captured request body
- **THEN** the wire keys are `latitude` / `longitude` (NOT `lat` / `lng` / `actual_lat` / snake_case) so the body matches the shipped `CreatePostRequestDto` exactly

#### Scenario: image_id is included only when an image is attached
- **GIVEN** a `MockEngine` capturing outbound requests
- **WHEN** `createPost(...)` runs once with an attached `imageId = "abc"` and once with no image
- **THEN** the first body contains `"image_id":"abc"` (snake_case wire key) AND the second body omits `image_id` (or serializes it as absent/null) — a text-only post is byte-identical to the pre-change body

#### Scenario: Non-2xx parses the error envelope into HttpError(status, errorCode)
- **GIVEN** a `MockEngine` returning HTTP 400 `{"error":{"code":"content_too_long","message":"..."}}`
- **WHEN** `createPost(...)` runs
- **THEN** the result is `PostCreationApiResult.HttpError` carrying `status = 400` AND `errorCode = "content_too_long"` (the `{ "error": { "code" } }` envelope is parsed best-effort; a non-2xx is a value, never a thrown exception)

#### Scenario: CancellationException is rethrown, not swallowed
- **GIVEN** a `createPost(...)` call whose coroutine is cancelled mid-flight (the HTTP call throws `CancellationException`)
- **WHEN** the client's catch handling runs
- **THEN** the `CancellationException` is rethrown (structured concurrency unwinds) and is NOT mapped to `NetworkError` (mirrors `NearbyTimelineApiClient`'s cancellation discipline)

### Requirement: Success body parses minimally and no coordinate is rendered

`PostCreationApiClient` SHALL parse the 201 response into a minimal `@Serializable CreatedPostDto(id: String)` that relies on the shared `Json`'s `ignoreUnknownKeys = true` to tolerate the remaining create-response fields. The create response's `distance_m` and `created_at` are **snake_case** (unlike the Nearby timeline's camelCase `distanceM`/`createdAt`); the minimal DTO MUST NOT depend on those fields, and a code comment SHALL record that the casing asymmetry is intentional. The echoed `latitude`/`longitude` in the 201 body (the author's actual coordinate) MUST NOT be read into any rendered field.

#### Scenario: 201 create body parses the id and tolerates the snake_case fields
- **GIVEN** a `MockEngine` returning 201 with body `{ "id": "0193....-7...", "content": "halo", "latitude": -6.2, "longitude": 106.8, "distance_m": null, "created_at": "2026-06-03T00:00:00Z" }`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND `CreatedPostDto.id` is populated AND parsing does NOT fail on the snake_case `distance_m` / `created_at` keys

#### Scenario: Echoed actual coordinate is not rendered on success
- **GIVEN** a successful create whose 201 echoes `latitude = -6.21`, `longitude = 106.85`
- **WHEN** the composer renders the success state
- **THEN** the rendered tree contains NO node whose text contains `"-6.21"` or `"106.85"` (the success path renders no coordinate)

### Requirement: Outcome mapping is HTTP-status + error.code driven with no generic fallthrough

`CreatePostRepository.submit(content)` SHALL FIRST consult `LocationPermissionController.status()` and acquire the device coordinate ONLY when permission is granted — the shipped `AndroidLocationProvider.current()` has no permission guard and can throw a synchronous `SecurityException` if called under a denied permission, so it MUST NOT be reached un-gated. The repository SHALL map each submit result to exactly one member of a sealed `PostCreationOutcome` — `Success`, `ContentEmpty`, `ContentTooLong`, `LocationOutOfBounds`, `ContentRejected`, `LocationUnavailable`, `PositionUnavailable`, `RateLimited`, `NetworkError`, `Error` — with no generic "submit failed" wildcard fallthrough. The mapping SHALL be:
- **Permission `DENIED`** → `LocationUnavailable` immediately; NO `current()` call and NO `POST` is issued (the OS shows nothing for a terminal denial; the "Buka Pengaturan" CTA is the path forward).
- **Permission `NOT_DETERMINED`** → call `LocationPermissionController.request()` (the contextual OS prompt); if the result is not `GRANTED` → `LocationUnavailable` (no `POST`); if `GRANTED` → continue as the granted path.
- **Permission `GRANTED`** → acquire `LocationProvider.current()`; if it throws `LocationUnavailableException` (the granted-but-no-fix path) → `PositionUnavailable` (no `POST`); if it throws anything else but a cancellation → `LocationUnavailable` (no `POST`); otherwise issue `POST /api/v1/posts` and map its result:
  - **HTTP 201** → `Success` (carrying the parsed `id`). A `Verdict.Flag` (UU-ITE soft flag) post is returned by the backend as a normal 201 and SHALL be treated as `Success` (it is not an error; the row was created and silently queued).
  - **HTTP 400** → keyed on the parsed `error.code`: `content_empty` → `ContentEmpty`, `content_too_long` → `ContentTooLong`, `location_out_of_bounds` → `LocationOutOfBounds`, `content_moderated_profanity` → `ContentRejected`; any other/absent 400 code → a retryable `Error` with a diagnostic emitted to logs (NOT a silent no-op, NOT a crash).
  - **HTTP 401** → handled upstream by the shipped Ktor `Auth` `refreshTokens` (terminal 401 → `SessionInvalidator` → `SignInScreen`); the repository MUST NOT reimplement 401 refresh/retry.
  - **HTTP 429** (the Free 10/day post cap — `post-creation` § "Daily post cap"; Premium skips the limiter, so a `429` is a Free cap hit) → `RateLimited(retryAfterSeconds)`, carrying the `Retry-After` seconds parsed by `PostCreationApiClient` onto its `HttpError` (absent/unparseable → `0`). It is a distinct, non-retryable outcome — a retry cannot succeed before the daily reset — and MUST NOT fall into `NetworkError`/`Error`.
  - **HTTP 5xx or network/IO failure** → `NetworkError` (retryable).

A post SHALL be placed only at a position from `current()`. The repository MUST NOT call `LocationProvider.lastKnown()`: the older position is for reading the Nearby feed, and a post must not be placed where the author no longer is.

#### Scenario: 201 maps to Success carrying the id
- **GIVEN** a `MockEngine` returning 201 with a valid `CreatedPostDto` body
- **WHEN** the repository processes the response
- **THEN** the outcome is `Success` exposing the parsed `id`

#### Scenario: 400 content_empty maps to ContentEmpty
- **GIVEN** a `MockEngine` returning 400 `{"error":{"code":"content_empty"}}`
- **WHEN** the repository processes the response
- **THEN** the outcome is `ContentEmpty`

#### Scenario: 400 content_too_long maps to ContentTooLong
- **GIVEN** a `MockEngine` returning 400 `{"error":{"code":"content_too_long"}}`
- **WHEN** the repository processes the response
- **THEN** the outcome is `ContentTooLong`

#### Scenario: 400 location_out_of_bounds maps to LocationOutOfBounds
- **GIVEN** a `MockEngine` returning 400 `{"error":{"code":"location_out_of_bounds"}}`
- **WHEN** the repository processes the response
- **THEN** the outcome is `LocationOutOfBounds`

#### Scenario: 400 content_moderated_profanity maps to ContentRejected
- **GIVEN** a `MockEngine` returning 400 `{"error":{"code":"content_moderated_profanity"}}`
- **WHEN** the repository processes the response
- **THEN** the outcome is `ContentRejected`

#### Scenario: Unknown/absent 400 code maps to retryable Error with a logged diagnostic
- **GIVEN** a `MockEngine` returning 400 `{"error":{"code":"invalid_json"}}` (or a 400 with no parseable `error.code`)
- **WHEN** the repository processes the response
- **THEN** the outcome is the retryable `Error` AND a diagnostic is emitted to logs (NOT a silent no-op, NOT a crash)

#### Scenario: 429 maps to RateLimited carrying Retry-After
- **GIVEN** a `MockEngine` returning 429 `{"error":{"code":"rate_limited"}}` with `Retry-After: 51540`
- **WHEN** the repository processes the response
- **THEN** the outcome is `RateLimited(retryAfterSeconds = 51540)` AND NOT `NetworkError`; AND a 429 with no `Retry-After` yields `RateLimited(0)`

#### Scenario: 5xx / network-IO maps to NetworkError
- **GIVEN** a `MockEngine` returning bare HTTP 500 (or throwing `IOException`)
- **WHEN** the repository processes the result
- **THEN** the outcome is `NetworkError` AND no crash occurs

#### Scenario: Denied permission short-circuits before any coordinate acquisition or POST
- **GIVEN** a `FakeLocationPermissionController` reporting `DENIED` AND a `LocationProvider` counting `current()` calls AND a `MockEngine` counting requests
- **WHEN** the repository runs `submit("halo")`
- **THEN** the outcome is `LocationUnavailable` AND `current()` was called ZERO times (the un-guarded `getCurrentLocation` is never reached) AND the `MockEngine` recorded ZERO requests

#### Scenario: Not-determined permission triggers the OS prompt then proceeds on grant
- **GIVEN** a `FakeLocationPermissionController(current = NOT_DETERMINED, afterRequest = GRANTED)` AND a `LocationProvider` returning a coordinate AND a `MockEngine` returning 201
- **WHEN** the repository runs `submit("halo")`
- **THEN** `request()` was invoked exactly once AND `current()` was acquired AND the `POST` was issued AND the outcome is `Success`

#### Scenario: Granted-but-no-fix maps to PositionUnavailable without a POST
- **GIVEN** a `FakeLocationPermissionController` reporting `GRANTED` AND a `LocationProvider` whose `current()` throws `LocationUnavailableException` and whose `lastKnown()` would return an older position AND a `MockEngine` counting requests
- **WHEN** the repository runs `submit("halo")`
- **THEN** the outcome is `PositionUnavailable` AND the `MockEngine` recorded ZERO requests (no `POST` was issued) AND `lastKnown()` was called ZERO times

#### Scenario: Another failure of the position read stays LocationUnavailable
- **GIVEN** a `FakeLocationPermissionController` reporting `GRANTED` AND a `LocationProvider` whose `current()` throws an exception other than `LocationUnavailableException` AND a `MockEngine` counting requests
- **WHEN** the repository runs `submit("halo")`
- **THEN** the outcome is `LocationUnavailable` AND the `MockEngine` recorded ZERO requests

#### Scenario: Every submit result maps to exactly one outcome
- **WHEN** inspecting the repository result mapping and the `PostCreationOutcome` sealed type
- **THEN** each of permission `DENIED`, permission `NOT_DETERMINED`-then-not-granted, granted-but-no-fix, HTTP 201, each enumerated 400 `error.code`, an unknown 400, HTTP 429, HTTP 5xx, and network/IO failure maps to exactly one `PostCreationOutcome` member; there is NO `else`/wildcard branch emitting a generic "submit failed" copy (401 is delegated to the shipped `Auth` plugin, not mapped here)

### Requirement: Pure PostCreationUiState projection with a code-point length gate

The mobile app SHALL model the screen state as a Compose-free `PostCreationUiState` and a pure projection function `postCreationUiState(content: String, outcome: PostCreationOutcome?, inFlight: Boolean): PostCreationUiState` (mirroring `mobile-age-gate`'s `AgeGateUiState`) so the state mapping is deterministically unit-testable in commonTest without composing the UI. The projection SHALL: (a) compute the character count as the number of **Unicode code points** in `content` (NOT UTF-16 code units); (b) mark the submit CTA enabled if and only if the content has ≥1 non-blank code point AND ≤280 code points AND `inFlight` is false; (c) expose an over-limit flag when the count exceeds 280; (d) derive `Loading` while `inFlight`; (e) derive `Success` / the specific error-banner variant from the `outcome` — EXCEPT `RateLimited`, which projects NO banner (the daily cap is surfaced by the cap dialog, § "Screen state mapping", never by a second inline surface). The projection MUST carry no PII (no coordinate, no author id) and no wall-clock/platform dependency.

#### Scenario: Empty or whitespace-only content disables submit
- **WHEN** the projection is invoked with `content = ""` and again with `content = "   "` (`inFlight = false`, `outcome = null`)
- **THEN** in both cases the submit CTA is disabled AND the over-limit flag is false

#### Scenario: 280 code points enabled, 281 over-limit and disabled
- **WHEN** the projection is invoked with a 280-code-point string and again with a 281-code-point string (`inFlight = false`)
- **THEN** the 280-code-point case has the submit CTA enabled and over-limit false AND the 281-code-point case has the submit CTA disabled and over-limit true

#### Scenario: Multi-byte emoji counts as one code point
- **GIVEN** a string of 280 repetitions of a non-BMP emoji (each a single Unicode code point but two UTF-16 units)
- **WHEN** the projection computes the count
- **THEN** the count is 280 (NOT 560) AND the submit CTA is enabled; a 281-emoji string yields count 281, over-limit true, CTA disabled

#### Scenario: In-flight yields Loading with submit disabled
- **WHEN** the projection is invoked with a valid 5-code-point string and `inFlight = true`
- **THEN** the state is `Loading` AND the submit CTA is disabled

#### Scenario: Each outcome maps to its state
- **WHEN** the projection is invoked (not in-flight) for `Success`, `ContentEmpty`, `ContentTooLong`, `LocationOutOfBounds`, `ContentRejected`, `LocationUnavailable`, `PositionUnavailable`, `NetworkError`, and `Error`
- **THEN** each call returns the corresponding success / per-error banner state (`LocationUnavailable` and `PositionUnavailable` give two different banners) deterministically (no wall-clock or platform dependency)

#### Scenario: RateLimited projects no banner
- **WHEN** the projection is invoked (not in-flight) with a valid content string and `RateLimited(retryAfterSeconds = 60)`
- **THEN** the banner is `null` AND success is false AND the submit CTA stays enabled for the valid content

### Requirement: Screen state mapping covers loading, success, and each error, all copy via stringResource

The screen SHALL render the projected state with all copy via `stringResource`:
- **Loading** (`inFlight`) → the CTA shows `stringResource(Res.string.post_create_loading)` and is disabled.
- **Success** → the screen removes its own entry from the back stack (`backStack.close(PostCreationRoute)`) to return to the home surface; no coordinate is rendered.
A **banner** is a text in the `error` color below the content field, in the scrolling part of the screen.
- **ContentEmpty** → a banner with `stringResource(Res.string.post_create_error_empty)`.
- **ContentTooLong** → a banner with `stringResource(Res.string.post_create_error_too_long)`.
- **LocationOutOfBounds** → a banner with `stringResource(Res.string.post_create_error_location)`.
- **ContentRejected** → a banner with `stringResource(Res.string.post_create_error_moderated)` (generic; MUST NOT echo any matched keyword).
- **LocationUnavailable** (the permission is missing) → a banner with `stringResource(Res.string.post_create_location_unavailable)` AND a "Buka Pengaturan" control with `stringResource(Res.string.location_open_settings)` that invokes `LocationPermissionController.openAppSettings()`.
- **PositionUnavailable** (the permission is there, the position is not) → a banner with `stringResource(Res.string.position_unavailable)`, the key shared with `mobile-nearby-timeline`, AND a retry control with `stringResource(Res.string.cta_retry)` that submits again. It SHALL NOT ask the user to turn on the permission, and the typed content SHALL be preserved.
- **NetworkError / Error** → a banner with `stringResource(Res.string.signin_error_network)` AND a retry control with `stringResource(Res.string.cta_retry)`.
- **RateLimited** (the Free 10/day post cap) → the shared `DailyCapUpsellDialog` (`mobile-cap-upsell-dialog`, mockup frame 18) with the body `stringResource(Res.string.post_create_cap_upsell)` formatted with the live countdown derived from `retryAfterSeconds` — NOT an inline banner. The typed content SHALL be preserved. The dialog's visibility is the `PostCreationViewModel`'s nullable `createOutcome` (docs/11 §2.2); "Tutup" / scrim / back / auto-dismiss SHALL clear it via `onCapDialogDismissed()`; "Aktifkan Premium" SHALL clear it AND invoke the screen's hoisted `onActivatePremium(PaywallEntry.POST_CAP)`, which `appEntryProvider` wires to push `PaywallRoute(POST_CAP)` (the same hoisted callback carries `PaywallEntry.IMAGE_ATTACH` for the Free image-attach gate, `mobile-image-attachment`). The composer stays navigation-free.

#### Scenario: Loading shows the loading copy and a disabled CTA
- **WHEN** the screen is in the in-flight state
- **THEN** the CTA node's text matches `stringResource(Res.string.post_create_loading)` AND the CTA is disabled

#### Scenario: ContentRejected shows the keyword-free moderation copy
- **WHEN** the outcome is `ContentRejected`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.post_create_error_moderated)` AND contains no matched-keyword substring

#### Scenario: LocationUnavailable shows enable-location copy and a settings CTA
- **GIVEN** the outcome is `LocationUnavailable`
- **WHEN** the screen renders AND the "Buka Pengaturan" control is activated
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.post_create_location_unavailable)` AND activating the control invokes `LocationPermissionController.openAppSettings()`

#### Scenario: PositionUnavailable shows the missing-position copy and a retry control
- **GIVEN** a `FakeCreatePostFlow` returning `PositionUnavailable` AND the typed content "halo"
- **WHEN** the screen renders after a submit AND the `cta_retry` control is activated
- **THEN** the rendered tree contained a node whose text matches `stringResource(Res.string.position_unavailable)` AND neither `stringResource(Res.string.post_create_location_unavailable)` nor `stringResource(Res.string.location_open_settings)` AND the flow is invoked a second time with "halo"

#### Scenario: NetworkError shows network copy and a retry control
- **WHEN** the outcome is `NetworkError`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.signin_error_network)` AND a clickable node whose text matches `stringResource(Res.string.cta_retry)`

#### Scenario: RateLimited shows the post cap dialog and keeps the draft
- **GIVEN** a `FakeCreatePostFlow` returning `RateLimited(retryAfterSeconds = 1140)`
- **WHEN** the user types "halo" and submits
- **THEN** the `DailyCapUpsellDialog` is shown whose body matches `stringResource(Res.string.post_create_cap_upsell)` formatted with "19 mnt" AND no inline rate-limit banner is rendered AND the content field still contains "halo"

#### Scenario: Dismissing the post cap dialog clears the outcome
- **GIVEN** the post cap dialog is shown
- **WHEN** "Tutup" is tapped
- **THEN** the dialog disappears AND the ViewModel's `createOutcome` is `null` AND the hoisted `onActivatePremium` is not invoked

#### Scenario: The post cap CTA opens the paywall as POST_CAP
- **GIVEN** the post cap dialog shown on the composer under the real `appEntryProvider`
- **WHEN** "Aktifkan Premium" is tapped
- **THEN** the dialog is dismissed AND the root back stack's top entry is `PaywallRoute(entry = PaywallEntry.POST_CAP)`

#### Scenario: Success pops back to the home surface
- **GIVEN** a `FakeCreatePostFlow` returning `Success`
- **WHEN** the composer submits successfully within a `NavDisplay` over a test back stack (or with a recording pop callback)
- **THEN** the composer's entry is removed from the back stack (`backStack.close(PostCreationRoute)`) and the home surface becomes current again

### Requirement: Post location is automatic-only (device-acquired); no manual selection

The composer SHALL set the post coordinate SOLELY from the device location provider (`LocationProvider.current()`, permission-gated per the § "Outcome mapping is HTTP-status + error.code driven" requirement). It MUST NOT present any UI to manually choose or adjust the post location — no map view, no draggable pin, no manual coordinate-entry field, no place search. Per `docs/02-Product.md` § 2 Post System — "automatic location (device-acquired GPS; no manual selection)", narrowed to automatic-only by [#144](https://github.com/aditrioka/nearyou-id/pull/144) — manual location selection is **out of product scope**: it is NOT a deferred feature and has NO follow-up change. (The backend `POST /api/v1/posts` still accepts client-supplied `{lat,lng}` and cannot distinguish auto from manual; automatic-only is a client/UX decision per #144, not an API-level change.)

#### Scenario: The submitted coordinate is the device fix
- **GIVEN** a fake `LocationProvider` returning a known coordinate AND a granted permission
- **WHEN** a successful submit issues the `POST /api/v1/posts`
- **THEN** the request `latitude`/`longitude` equal the values returned by `LocationProvider.current()` (the device fix), NOT any user-entered or map-selected coordinate

#### Scenario: No manual-location affordance is present
- **WHEN** inspecting `PostCreationScreen.kt` and the composer's components
- **THEN** there is NO map view, draggable-pin, manual coordinate-entry field, or place-search affordance for choosing the post location (automatic-only per `docs/02-Product.md` § 2)

### Requirement: The post-body coordinate is never logged and logging is not widened

The post coordinate travels in the `POST /api/v1/posts` request **body**. This change MUST keep the shipped `HttpClientFactory` logging at `LogLevel.HEADERS` (request/response bodies are not logged at HEADERS) and MUST NOT widen it to `LogLevel.BODY` or `LogLevel.ALL`. `PostCreationApiClient` and `CreatePostRepository` MUST NOT `println`/log the coordinate or the serialized request body. (The existing `CoordinateMaskingLogger` masks only URL query parameters; the body is protected by not widening the level.)

#### Scenario: Log level is unchanged
- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/network/HttpClientFactory.kt` after this change
- **THEN** the `Logging` plugin level remains `LogLevel.HEADERS` (NOT `BODY`/`ALL`) and the `Authorization` `sanitizeHeader` + `CoordinateMaskingLogger` wrapper are retained

#### Scenario: The create client does not log the body or coordinate
- **WHEN** inspecting `PostCreationApiClient.kt` and `CreatePostRepository.kt`
- **THEN** neither logs/`println`s the request body, the `latitude`/`longitude`, nor the serialized payload AND the `CreatePostRepository`'s `diagnosticLog` sink signature is coordinate-free by construction (it accepts only `status`/`errorCode`-style primitives — never `content` or the `LatLng`), so the no-coordinate-logging discipline is structural, not merely review-enforced

### Requirement: Koin wiring behind the CreatePostFlow seam

`PostCreationApiClient` and `CreatePostRepository` SHALL be registered as singletons in the commonMain Koin `mobileModule`, and `CreatePostRepository` SHALL be bound behind a `CreatePostFlow` interface (`single<CreatePostFlow> { get<CreatePostRepository>() }`) so a `FakeCreatePostFlow` can drive the screen tests (mirroring `mobile-nearby-timeline`'s `NearbyTimelineFlow` seam and `mobile-auth-signin`'s `AuthFlow` seam). The repository SHALL consume the platform-bound `LocationProvider` AND the platform-bound `LocationPermissionController` (both provided by each `platformModule` from `mobile-location-permission-flow`) and the shared `HttpClient` — it MUST NOT introduce a new `LocationProvider` or `LocationPermissionController` binding.

#### Scenario: mobileModule registers the create graph behind the flow interface
- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt`
- **THEN** `mobileModule` declares singletons for `PostCreationApiClient` and `CreatePostRepository` AND binds `single<CreatePostFlow> { get<CreatePostRepository>() }` AND the repository resolves the existing platform `LocationProvider`, the existing platform `LocationPermissionController`, and the shared `HttpClient` (no new `LocationProvider` / `LocationPermissionController` binding is introduced)

### Requirement: New Bahasa Indonesia composer strings are declared in :shared:resources

The change SHALL add the composer strings to `shared/resources/src/commonMain/composeResources/values/strings.xml` and reference each via the generated `Res.string.*` accessor (the CMP Resources codegen emits an accessor only for a declared `<string>`, so a missing key fails to compile). The composer key set owned by this requirement SHALL be (16 total): `post_create_title`, `post_create_content_placeholder`, `post_create_char_counter` (declared `formatted="true"`, taking the integer count), `cta_post`, `post_create_loading`, `post_create_error_empty`, `post_create_error_too_long`, `post_create_error_location`, `post_create_error_moderated`, `post_create_location_unavailable`, and — added by `mobile-mockup-visual-conformance` — `post_create_location_chip` (value `"Lokasi saat ini"`, the static location label) and `post_create_privacy_note` (value `"Lokasi kamu disamarkan sebelum tampil ke pengguna lain"`, the UU-PDP fuzzing-transparency note. It states no distance: 5 km is the smallest distance the app displays, per the `distance-rendering` spec, and not how far a location is moved, which is the 50–500 m envelope of the `coordinate-jitter` spec), and — added by `flat-post-screens` for the question before a draft is lost — `post_create_discard_title` (`"Buang postingan ini?"`), `post_create_discard_body` (`"Tulisanmu belum diposting dan akan hilang."`), `post_create_discard_confirm` (`"Buang"`) and `post_create_discard_keep` (`"Lanjut menulis"`). (The composer's daily-cap dialog body `post_create_cap_upsell` is owned by § "Screen state mapping" and the `mobile-cap-upsell-dialog` capability, not this set. The former drift key `post_create_error_rate_limited` — the inline rate-limit banner the cap dialog replaced — is removed from the catalog.) The `post_create_error_moderated` copy MUST use the canonical backend rejection wording from `openspec/specs/post-creation/spec.md` § "Verdict.Reject" — `"Konten ini mengandung kata yang tidak diperbolehkan. Silakan ubah dan coba lagi."` — which is generic and contains no moderation keyword. `PostCreationScreen` SHALL reference every composer accessor (its use sites are the compile-time pin). `SharedStringsCatalogTest` SHALL keep the catalog 1:1 without a hand-maintained list: it parses the declared `<string>` keys from `strings.xml` and asserts they equal the generated `Res.allStringResources` key set (a duplicated name already fails the CMP resource build), so a change that adds or removes a key needs no test edit.

#### Scenario: All composer string keys are declared and accessible

- **WHEN** `PostCreationScreen` (which references each composer `Res.string.*` accessor by name, including `post_create_location_chip` and `post_create_privacy_note`) is compiled and `SharedStringsCatalogTest` is run
- **THEN** it compiles (every referenced key exists in `strings.xml`) AND the test's parsed `strings.xml` key set equals the generated `Res.allStringResources` key set (and the resource build rejects a duplicated name)

#### Scenario: The privacy-note copy states no blur distance

- **WHEN** inspecting the value of `post_create_privacy_note` in `strings.xml`
- **THEN** it equals `"Lokasi kamu disamarkan sebelum tampil ke pengguna lain"`, with no number, no coordinate placeholder and no parameterization AND `profile_edit_privacy_note`, the same note on the edit-profile screen, states no number either

#### Scenario: The moderation-rejection copy is canonical and omits the matched keyword

- **WHEN** inspecting the value of `post_create_error_moderated` in `strings.xml`
- **THEN** it equals the canonical backend rejection wording `"Konten ini mengandung kata yang tidak diperbolehkan. Silakan ubah dan coba lagi."` — a generic Bahasa Indonesia message with no specific profanity/keyword token (matching the backend's keyword-omission discipline)

#### Scenario: The retired rate-limit banner key is gone
- **WHEN** inspecting `strings.xml` and `PostCreationUiState.kt`
- **THEN** there is no `post_create_error_rate_limited` key AND `PostCreationBanner` declares no rate-limit member AND `post_create_cap_upsell` is declared

### Requirement: Test coverage for the screen, projection, and networking

The change SHALL ship: (1) a Robolectric `PostCreationScreenTest` (`mobile/app/src/androidUnitTest/...`) covering initial render (placeholder, `0/280`, disabled CTA, focus), the location label + privacy note presence (static catalog copy, no coordinate/city), the order of the bottom bar (bounds comparison per the "The tools stand in one bar at the bottom" scenario), the question before a draft is lost, typing enabling the CTA, a 281-code-point string disabling the CTA, each error-banner state via a `FakeCreatePostFlow`, and the success→pop behavior — added to the `mobile/app/build.gradle.kts` Release-variant `*ScreenTest` test-exclude list (the `ui-test-manifest` host activity is debug-only); (2) a commonTest `PostCreationUiStateTest` for the pure projection (incl. the code-point counting and the over-limit gate); (3) MockEngine-backed `PostCreationApiClient` / `CreatePostRepository` tests verifying the endpoint path, the bare-`latitude`/`longitude` body shape, 201→`Success`, each 400 `error.code`→outcome, the unknown-400 diagnostic, 5xx/IO→`NetworkError`, and `LocationUnavailableException`→`PositionUnavailable` (no POST issued).

#### Scenario: Test classes exist and are discoverable

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest` (the module is flavored; the unflavored `testDebugUnitTest` task does not exist)
- **THEN** `PostCreationScreenTest`, `PostCreationUiStateTest`, and the `PostCreationApiClient`/`CreatePostRepository` MockEngine tests are discovered AND each documented state / mapping corresponds to at least one `@Test` (including the location label + privacy-note render coverage and the bottom bar's bounds assertion)

#### Scenario: Screen test is excluded from the Release variant

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the `tasks.withType<Test>()` Release-variant exclude block lists `**/PostCreationScreenTest*` alongside the existing `*ScreenTest` exclusions, and `./gradlew :mobile:app:testDevReleaseUnitTest` does not attempt to run it

### Requirement: Successful post returns to Home and refreshes the Nearby and Global feeds

On a `Success` outcome the composer's ViewModel SHALL invoke the hoisted `onPosted()` callback, and `appEntryProvider` SHALL then raise a one-shot post-created signal. After that the composer SHALL invoke its hoisted `onPostCreated()` callback, and `appEntryProvider` SHALL remove the composer entry from the back stack (`backStack.close(PostCreationRoute)`) to return to the home surface.

The `HomeRoute` entry SHALL consume that signal into a **feed reload key**. The key is an integer counter held with `rememberSaveable` inside the `HomeRoute` entry, so it is saved and restored together with the HomeRoute-scoped feed ViewModels across a configuration change. The entry SHALL pass the key down `AppShellScreen` → `HomeScreen` to the Nearby and Global feed screens.

`NearbyTimelineViewModel` and `GlobalTimelineViewModel` SHALL each record the first key they observe without fetching, because a freshly constructed ViewModel's own initial load is already current. Whenever the observed key changes, each SHALL re-fetch page 1 through its existing `reload()`: the prior list stays mounted and only `isRefreshing` toggles. A key change can arrive while a page-1 load issued under the previous key is still in flight (the viewer posted during a slow refresh). That load predates the post, so when it lands the ViewModel SHALL re-fetch page 1 once more. A load issued before any key was observed, which is the ViewModel's own first load, gets no follow-up. Both feeds carry the own-content self arm, so the viewer's new post appears in whichever of the two is on screen on return, and in the other the next time its pager page is shown.

The Following feed SHALL NOT be refreshed by a post. The viewer's own posts never appear in Following, because self-follow is impossible (`following-timeline` § "Following carries NO own-content self-arm").

The composer screen SHALL stay feed-agnostic: it references no timeline type and no reload trigger. The signal SHALL be state hoisted through the entry provider. It SHALL NOT be a `Channel`/`SharedFlow`/singleton event bus, a Nav3 result, or a `NavKey` parameter. Leaving the composer without a successful post (back / close) SHALL NOT change the key.

A post that is on its way when the composer closes SHALL still be sent (§ "Leaving the composer asks before a draft is lost"). The composer's screen stops reading its state as soon as it starts to close, so `onPostCreated()` can no longer be reached. `onPosted()` SHALL therefore come from the ViewModel itself, for every `Success`: with the composer open, sliding away or gone. It is the only place that raises the signal, so one post reloads the feeds once. The ViewModel SHALL use the callback of the current composition, also when a rotation came between the submit and the answer. A post that fails SHALL NOT change the key.

#### Scenario: A successful post re-fetches the Nearby feed on return

- **GIVEN** the real `appEntryProvider` hosting `HomeRoute` with the Nearby feed loaded once (fetch count 1)
- **WHEN** the composer is opened and a post is submitted with a `Success` outcome
- **THEN** the composer entry is removed from the back stack AND the Nearby feed is shown again AND the Nearby first-page fetch count becomes 2

#### Scenario: Leaving the composer without posting does not re-fetch

- **GIVEN** the real `appEntryProvider` hosting `HomeRoute` with the Nearby feed loaded once (fetch count 1)
- **WHEN** the composer is opened and then popped without a successful post
- **THEN** the Nearby first-page fetch count stays 1

#### Scenario: A post that arrives after the composer closed refreshes the feeds

- **GIVEN** the real `appEntryProvider` with the Nearby feed loaded once (fetch count 1), and a post submitted in the composer without an answer yet
- **WHEN** the composer is closed AND the server then accepts the post
- **THEN** the fetch count stays 1 until the answer AND becomes 2 after it

#### Scenario: A post that arrives while the composer slides away refreshes the feeds

- **GIVEN** the real `appEntryProvider` with the Nearby feed loaded once (fetch count 1), and a post submitted in the composer without an answer yet
- **WHEN** the close ✕ is tapped AND the server accepts the post while the composer is still sliding away
- **THEN** the fetch count becomes 2, and not more

#### Scenario: A post that arrives after a rotation reaches the current screen

- **GIVEN** a submitted post without an answer yet, and a rotation that composed the screen again over the same ViewModel
- **WHEN** the server accepts the post
- **THEN** the `onPosted` of the new composition is called once AND the one of the old composition is not

#### Scenario: A feed ViewModel records its first key and reloads only on a change

- **GIVEN** a `NearbyTimelineViewModel` (and, separately, a `GlobalTimelineViewModel`) whose initial load has completed (fetch count 1)
- **WHEN** it observes a feed reload key for the first time, then the same key again, then a different key
- **THEN** the first observation and the repeat do not fetch (count stays 1) AND the changed key re-fetches page 1 once (count 2) while the prior outcome is retained during the refresh

#### Scenario: A post made during an in-flight refresh still refreshes the feed

- **GIVEN** a feed ViewModel that has observed key `k` and has a pull-to-refresh in flight
- **WHEN** it observes key `k + 1` before that refresh lands, and the refresh then lands
- **THEN** exactly one more page-1 fetch is issued after the refresh lands (no concurrent fetch while it is in flight)

#### Scenario: An off-screen Global feed refreshes when next shown, Following never does

- **GIVEN** `HomeScreen` with the Nearby, Following and Global feeds each loaded once
- **WHEN** the feed reload key changes while the Nearby page is on screen, and the viewer then swipes to Following and then to Global
- **THEN** the Nearby fetch count becomes 2 AND the Following fetch count stays 1 AND the Global fetch count becomes 2 once its page is shown

#### Scenario: The reload key is hoisted saveable state, not an event bus

- **WHEN** inspecting `AppEntryProvider.kt`, `PostCreationScreen.kt` and the feed ViewModels
- **THEN** the `HomeRoute` entry holds the key with `rememberSaveable` AND `onPosted` raises the provider's one-shot signal AND `onPostCreated` pops the composer AND `PostCreationScreen.kt` references no `NearbyTimeline` / `GlobalTimeline` type, no `reload`, and no `ResultEventBus` AND no `Channel` / `SharedFlow` is introduced for the signal

### Requirement: Leaving the composer asks before a draft is lost

When the content field holds text that is not blank, leaving the composer SHALL first ask. The close ✕, the system back button and the back gesture SHALL then open a dialog instead of closing the composer: the title `stringResource(Res.string.post_create_discard_title)` ("Buang postingan ini?"), the text `stringResource(Res.string.post_create_discard_body)`, and two buttons of full width below each other:

- `stringResource(Res.string.post_create_discard_confirm)` ("Buang"), filled in the `error` color, closes the composer. No post is sent and the feeds do not reload.
- `stringResource(Res.string.post_create_discard_keep)` ("Lanjut menulis"), outlined, closes the dialog. The text stays as it was. A tap outside and system back on the dialog do the same.

Without such text, the composer SHALL close at once, also when an image is attached, and the back gesture SHALL keep its normal preview. While a post is in flight it SHALL also close at once, because the server may already have the text, and the post SHALL still be sent: closing the composer does not cancel it. An image upload is different. It SHALL stop with the composer, because without a post nobody would see the image. A successful post SHALL never ask. The question SHALL take system back only while `PostCreationRoute` is the last entry of the root back stack.

#### Scenario: Closing with a draft asks first

- **GIVEN** the composer with the text "halo"
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the composer is still open

#### Scenario: System back with a draft asks first

- **GIVEN** the composer with the text "halo" on the root back stack
- **WHEN** system back is pressed
- **THEN** the dialog is shown AND the back stack is unchanged

#### Scenario: Throwing the draft away closes the composer

- **GIVEN** the dialog over a draft
- **WHEN** "Buang" is tapped
- **THEN** the composer closes AND no post is submitted AND the feeds do not reload

#### Scenario: Going on keeps the text

- **GIVEN** the dialog over the draft "halo"
- **WHEN** "Lanjut menulis" is tapped
- **THEN** the dialog is gone AND the content field still contains "halo"

#### Scenario: Without text there is nothing to ask

- **GIVEN** the composer with an empty field, and again with spaces only
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the composer closes without a dialog

#### Scenario: A posted draft does not ask

- **GIVEN** the composer with the text "halo"
- **WHEN** it is submitted and the server accepts it
- **THEN** the composer closes without a dialog

#### Scenario: A post in flight does not ask

- **GIVEN** the composer with the text "halo", submitted, and no answer from the server yet
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the composer closes without a dialog

#### Scenario: System back over the composer is not the composer's

- **GIVEN** the composer with the text "halo" AND it is not the last entry of the root back stack
- **WHEN** system back is pressed
- **THEN** the composer does not take it AND no dialog is shown

#### Scenario: A post on its way survives closing the composer

- **GIVEN** a submitted post without an answer from the server yet
- **WHEN** the composer closes, so its ViewModel is cleared, AND the server then answers
- **THEN** the submit ran to its end AND `onPosted` was called once when the server accepted the post, and not at all when it failed

#### Scenario: An image upload stops with the composer

- **GIVEN** an image upload in flight
- **WHEN** the composer closes, so its ViewModel is cleared
- **THEN** the upload is cancelled

