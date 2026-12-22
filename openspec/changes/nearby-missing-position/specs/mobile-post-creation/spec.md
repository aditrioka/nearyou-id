## MODIFIED Requirements

### Requirement: Outcome mapping is HTTP-status + error.code driven with no generic fallthrough

`CreatePostRepository.submit(content)` SHALL FIRST consult `LocationPermissionController.status()` and acquire the device coordinate ONLY when permission is granted — the shipped `AndroidLocationProvider.current()` has no permission guard and can throw a synchronous `SecurityException` if called under a denied permission, so it MUST NOT be reached un-gated. The repository SHALL map each submit result to exactly one member of a sealed `PostCreationOutcome` — `Success`, `ContentEmpty`, `ContentTooLong`, `LocationOutOfBounds`, `ContentRejected`, `LocationUnavailable`, `PositionUnavailable`, `RateLimited`, `NetworkError`, `Error` — with no generic "submit failed" wildcard fallthrough. The mapping SHALL be:
- **Permission `DENIED`** → `LocationUnavailable` immediately; NO `current()` call and NO `POST` is issued (the OS shows nothing for a terminal denial; the "Buka Pengaturan" CTA is the path forward).
- **Permission `NOT_DETERMINED`** → call `LocationPermissionController.request()` (the contextual OS prompt); if the result is not `GRANTED` → `LocationUnavailable` (no `POST`); if `GRANTED` → continue as the granted path.
- **Permission `GRANTED`** → acquire `LocationProvider.current()`; if it throws `LocationUnavailableException` (the granted-but-no-fix path) → `PositionUnavailable` (no `POST`); if it throws anything else but a cancellation (for example a permission taken away at that moment) → `LocationUnavailable` (no `POST`); otherwise issue `POST /api/v1/posts` and map its result:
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
- **Success** → the screen removes its own entry from the back stack (`backStack.removeLastOrNull()`, the Nav3 equivalent of pop) to return to the home surface; no coordinate is rendered.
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
- **THEN** the composer's entry is removed from the back stack (`backStack.removeLastOrNull()`) and the home surface becomes current again

### Requirement: Test coverage for the screen, projection, and networking

The change SHALL ship: (1) a Robolectric `PostCreationScreenTest` (`mobile/app/src/androidUnitTest/...`) covering initial render (title, placeholder, `0/280`, disabled CTA), the location chip + privacy note presence (static catalog copy, no coordinate/city), the counter's bottom-bar placement (bounds comparison per the § "Counter renders in the bottom composer bar" scenario), the absence of an attachment toolbar, typing enabling the CTA, a 281-code-point string disabling the CTA, each error-banner state via a `FakeCreatePostFlow`, and the success→pop behavior — added to the `mobile/app/build.gradle.kts` Release-variant `*ScreenTest` test-exclude list (the `ui-test-manifest` host activity is debug-only); (2) a commonTest `PostCreationUiStateTest` for the pure projection (incl. the code-point counting and the over-limit gate); (3) MockEngine-backed `PostCreationApiClient` / `CreatePostRepository` tests verifying the endpoint path, the bare-`latitude`/`longitude` body shape, 201→`Success`, each 400 `error.code`→outcome, the unknown-400 diagnostic, 5xx/IO→`NetworkError`, and `LocationUnavailableException`→`PositionUnavailable` (no POST issued).

#### Scenario: Test classes exist and are discoverable

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest` (the module is flavored; the unflavored `testDebugUnitTest` task does not exist)
- **THEN** `PostCreationScreenTest`, `PostCreationUiStateTest`, and the `PostCreationApiClient`/`CreatePostRepository` MockEngine tests are discovered AND each documented state / mapping corresponds to at least one `@Test` (including the chip + privacy-note render coverage and the counter bounds assertion)

#### Scenario: Screen test is excluded from the Release variant

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the `tasks.withType<Test>()` Release-variant exclude block lists `**/PostCreationScreenTest*` alongside the existing `*ScreenTest` exclusions, and `./gradlew :mobile:app:testDevReleaseUnitTest` does not attempt to run it
