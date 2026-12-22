# mobile-premium-username Specification

## Purpose

The `:mobile:app` **Ganti Username** surface — the consumer for the SHIPPED, frozen `premium-username-customization` backend (`PATCH /api/v1/user/username` + the non-authoritative, 3/day-rate-limited `GET /api/v1/username/check` probe), closing the mobile half of the flagship Premium username-customization perk. A parameterless `UsernameCustomizationRoute` (a root-stack push from the Settings "Ganti username" row) hosts a navigation-free `UsernameCustomizationScreen` + a route-scoped `UsernameCustomizationViewModel` over a `UsernameApiClient` / `UsernameRepository` / `UsernameFlow` data seam (the `mobile-search` pattern), whose sealed `UsernameChangeOutcome` / `UsernameCheckOutcome` map every HTTP status the endpoints enforce — reading the body `error` code only to split the two same-status pairs (`429` cooldown vs rate-limit; `422` format vs moderation). The route-scoped screen OWNS the Free/Premium gate (an on-entry self-`isPremium` read renders the editor or the upsell, with the reactive `403` as the authoritative backstop), so Settings never diverts to the paywall; it disables the row only inside the proactive 30-day cooldown, projected from the self-only `usernameLastChangedAt`. Live LOCAL format validation gives instant inline feedback; the network availability probe is budget-aware; a submit-confirmation modal gates the destructive change; success pops to Settings. It is reconciled to the shipped wire where the older `docs/03` UX copy diverges (one generic `409 username_unavailable` message). The cooldown is shown proactively on the Settings row, with the `PATCH`'s `429` + `Retry-After` still authoritative ([#333](https://github.com/aditrioka/nearyou-id/issues/333)), and a Free caller who customized before sees the retained-username copy on Settings and on the gate instead of the generic upsell ([#335](https://github.com/aditrioka/nearyou-id/issues/335)). The single generic unavailable message is final (anti-probing), and username autocomplete is not part of this surface.
## Requirements
### Requirement: UsernameCustomizationRoute is a parameterless serializable NavKey pushed onto the root back stack

The change SHALL introduce a `UsernameCustomizationRoute` `NavKey` (in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/NavKeys.kt`) that is a parameterless `@Serializable data object` — the user identity lives in the persisted token, never in the serialized back stack (the `SettingsRoute` / `SearchRoute` precedent). It SHALL be registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (so the back stack is saveable on Kotlin/Native, where Nav3 reflection-based serialization is unavailable, per `mobile-app-scaffold` "Back stack uses serializable NavKey routes"). `UsernameCustomizationRoute` SHALL be reached by appending it onto the **root** back stack (above `HomeRoute`, overlaying the section `NavigationBar`) — the `SettingsRoute` / `PostDetailRoute` root-stack-push precedent — and SHALL NOT use a per-tab `NavDisplay` back stack.

#### Scenario: UsernameCustomizationRoute is registered and survives a serialized back-stack round-trip
- **GIVEN** a `UsernameCustomizationRoute` instance encoded + decoded via the `navSavedStateConfiguration` polymorphic serializer (the iOS-safe saved-state path)
- **THEN** decoding succeeds and yields a `UsernameCustomizationRoute` AND `UsernameCustomizationRoute` appears in the polymorphic `SerializersModule` registration alongside the other `NavKey` routes

#### Scenario: UsernameCustomizationRoute carries no payload
- **WHEN** inspecting the `UsernameCustomizationRoute` declaration in `NavKeys.kt`
- **THEN** it is a parameterless `data object` (no username/identity properties) — the current handle is fetched by the screen's ViewModel, not carried on the route

### Requirement: UsernameCustomizationScreen renders the Ganti Username surface and is navigation-free

The mobile app SHALL ship a composable `UsernameCustomizationScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/username/UsernameCustomizationScreen.kt`), mapped from `UsernameCustomizationRoute` by the `appEntryProvider`. As a pushed root-stack overlay (like `SettingsScreen` / `SearchScreen`) it SHALL own its own Material 3 `Scaffold` with a top app bar titled via `stringResource(Res.string.username_title)` ("Ganti Username") and a leading `arrow_back` affordance invoking a hoisted `onBack`. The body SHALL render: the user's current handle (`@<current>`), a single-line new-username M3 text field (hint via `stringResource(Res.string.username_field_hint)`) capped at 30 code points, the inline validation/availability message slot, and a primary "Ganti" submit affordance (per the § "Submit confirmation modal" requirement). `UsernameCustomizationScreen` SHALL be navigation-free: it holds no back-stack reference; back invokes the hoisted `onBack`, a successful change invokes a hoisted `onChanged`, and the Premium-gate CTA invokes a hoisted `onActivatePremium` (per the § "Premium gate" requirement). No hardcoded UI string literals SHALL appear in the screen source (every `Text` / `contentDescription` resolves via `stringResource`). The screen SHALL render under `NearYouTheme` in both light and dark schemes, from theme tokens only.

#### Scenario: The screen renders the field and current handle and is navigation-free
- **WHEN** inspecting `UsernameCustomizationScreen.kt`
- **THEN** it renders a top app bar (title `stringResource(Res.string.username_title)`, back affordance bound to the hoisted `onBack`), the current `@handle`, and a new-username text field (hint via `stringResource(Res.string.username_field_hint)`) AND holds no back-stack reference (navigation is delivered via the hoisted `onBack` / `onChanged` / `onActivatePremium` lambdas only)

#### Scenario: No hardcoded UI strings in the screen source
- **WHEN** inspecting `UsernameCustomizationScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

### Requirement: A live client-side format guard mirrors the backend rules with no network call

The screen SHALL validate the candidate handle **locally and live** (debounced 500 ms after the last keystroke), mirroring the shipped backend's `premium-username-customization` § "Candidate format validation": post-trim length between 3 and 30 Unicode code points, charset matching `^[a-z0-9][a-z0-9_.]*[a-z0-9_]$` (lowercase alphanumerics; dots and underscores middle-only), and no consecutive dots (an explicit `!candidate.contains("..")` guard, since a single regex cannot cleanly forbid it). The guard SHALL be a pure commonMain helper, unit-testable without composing UI. A format-invalid candidate SHALL surface the inline format message (`stringResource(Res.string.username_error_format)`) immediately and SHALL gate BOTH the network availability probe AND submit — no network request SHALL be issued for a format-invalid candidate. The backend guard remains authoritative — a `422 invalid_username` (should the bounds ever diverge) maps to the format state, never a crash (per the § "Change-outcome mapping" requirement).

#### Scenario: Format-invalid candidates surface inline and issue no network request
- **GIVEN** `UsernameCustomizationScreen` over a counting `FakeUsernameFlow`
- **WHEN** the field holds `ab` (length 2), `Abc` (uppercase), `.abc` (leading dot), `abc.` (trailing dot), or `a..b` (consecutive dots)
- **THEN** the inline format message (`stringResource(Res.string.username_error_format)`) is shown AND no probe or change request is issued (the fake's invocation count stays 0)

#### Scenario: Well-formed candidates pass the local guard
- **WHEN** the guard helper evaluates `abc`, `a_b.c`, and `user1.test_2`
- **THEN** each passes the local format guard and becomes eligible for the availability probe and submit

#### Scenario: Length boundaries — 30 accepted, 31 rejected, field caps at 30
- **WHEN** the guard helper evaluates a 30-code-point candidate, a 31-code-point candidate, and the field receives a 31-code-point input
- **THEN** the 30-code-point candidate passes the guard AND the 31-code-point candidate is rejected with the inline format message AND the field caps the input at 30 code points

### Requirement: The change request targets PATCH /api/v1/user/username with the shipped wire

`UsernameApiClient` SHALL issue `PATCH /api/v1/user/username` (the canonical endpoint per `openspec/specs/premium-username-customization/spec.md`) with a JSON body whose field name matches the **shipped** `UserUsernameRoutes.kt` wire: `UsernameChangeRequest { @SerialName("new_username") newUsername: String }`. The success body SHALL be parsed as `UsernameChangeResponse { username: String }` (bare camelCase, the shipped wire). The Bearer `Authorization` header is attached by the shipped `HttpClient` `Auth` plugin — this capability MUST NOT reimplement token attachment.

#### Scenario: Change request shape
- **GIVEN** a Ktor MockEngine capturing outbound requests
- **WHEN** `UsernameApiClient.change(newUsername = "dewi.kuliner")` runs
- **THEN** the captured request is `PATCH` with path `/api/v1/user/username` AND its JSON body carries `new_username = "dewi.kuliner"`

#### Scenario: Success body parses against the shipped wire
- **GIVEN** a MockEngine returning `200 {"username":"dewi.kuliner"}`
- **WHEN** the response is parsed
- **THEN** parsing yields `UsernameChangeResponse(username = "dewi.kuliner")`

### Requirement: The availability probe targets GET /api/v1/username/check and is budget-aware

`UsernameApiClient` SHALL issue `GET /api/v1/username/check` with a `candidate` query parameter, parsing the `200` body as `UsernameCheckResponse { available: Boolean }` (the shipped wire). Because the shipped probe is **rate-limited to 3 per user per day**, the screen SHALL NOT probe per keystroke: a probe SHALL be issued only for a candidate that passes the local format guard, is different from the last probed candidate, and after the 500 ms debounce — and the screen SHALL degrade gracefully when the daily budget is exhausted (a `429 rate_limited` maps to a non-blocking "availability checked at save" state, NOT an error), since the authoritative availability check happens under the row lock at `PATCH` time (a `409` there is the backstop). The probe is a UX nicety; it carries no reservation. (Logging posture: the shipped `HttpClientFactory` `LogLevel.HEADERS` logs the request line, so the probe's `?candidate=<handle>` term travels in the logged URL in debug builds; the candidate is a handle the user wants to show publicly, not a token/UUID/coordinate, so no `candidate`-masking is added. `mobile-search`'s `q=` is masked: what someone searches for is private.)

#### Scenario: Probe request shape
- **GIVEN** a MockEngine capturing outbound requests
- **WHEN** `UsernameApiClient.check(candidate = "dewi.kuliner")` runs
- **THEN** the captured request is `GET` with path `/api/v1/username/check` AND carries `candidate=dewi.kuliner`

#### Scenario: Probe parses availability both ways
- **GIVEN** a MockEngine returning `200 {"available":true}` and, separately, `200 {"available":false}`
- **WHEN** each response is parsed
- **THEN** the parsed results are `UsernameCheckOutcome.Available(true)` and `UsernameCheckOutcome.Available(false)` respectively

#### Scenario: Probe is not issued per keystroke and degrades on budget exhaustion
- **GIVEN** `UsernameCustomizationScreen` over a counting `FakeUsernameFlow` whose probe returns `ProbeExhausted` after the 3rd call
- **WHEN** the user types a long format-valid candidate character-by-character and pauses once
- **THEN** at most one probe is issued for the settled candidate (NOT one per keystroke) AND once `ProbeExhausted` is returned the screen shows the non-blocking "availability checked at save" state, not an error, and still permits submit

### Requirement: Change-outcome mapping is HTTP-status-driven, reading the error code only to split same-status pairs

`UsernameRepository` SHALL map each `PATCH` result to exactly one member of a sealed `UsernameChangeOutcome`, keyed primarily on the HTTP **status code** and transport-failure type, with no generic "load failed" fallthrough. Two statuses carry two distinct UX outcomes each, distinguished ONLY by the shipped body `error` code — for these two the mapping SHALL read the `error` discriminator (the sole use of the parsed error code):

- **HTTP 200** → `Success(username)`.
- **HTTP 403** (`premium_required`) → `PremiumGate` (the Free-tier gate; the screen renders the upsell per the § "Premium gate" requirement).
- **HTTP 409** (`username_unavailable`) → `Unavailable` (reserved / on release hold / taken / lost race — the shipped envelope does NOT distinguish these; the screen shows one generic message per the § "Screen state mapping" requirement).
- **HTTP 422 with `error = "invalid_username"`** → `InvalidFormat` (defensive — the live local guard should pre-empt this).
- **HTTP 422 with `error = "username_rejected"`** → `Moderated` (the profanity / UU-ITE soft flag).
- **HTTP 429 with `error = "cooldown_active"`** → `CooldownActive(retryAfterSeconds)` (the 30-day one-change cooldown; `retryAfterSeconds` from the `Retry-After` header).
- **HTTP 429 with `error = "rate_limited"`** → `RateLimited(retryAfterSeconds)` (the failed-attempt throttle; `retryAfterSeconds` from `Retry-After`).
- **HTTP 503** (`feature_disabled`) → `Disabled` (the kill switch).
- **HTTP 400** (`invalid_request`) → a retryable `Error` (diagnostic to logs — NOT a silent no-op, NOT a crash).
- **HTTP 401** (terminal — survived the shipped `Auth` `refreshTokens` because the refresh failed, or because the server still rejected the refreshed token on the plugin's retry) → `SessionExpired`. It MUST NOT map to `NetworkError` or `Error`.
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable).
- **Any other unenumerated non-2xx** → the defined `NetworkError` fallback (the "no generic fallthrough" rule bans a generic "load failed" *copy*, not a `when` `else` branch). An absent/unparseable `Retry-After` on either 429 SHALL floor to `0` seconds (the screen floors a non-positive value to one minute / one day respectively).

#### Scenario: Each status maps to exactly one outcome
- **WHEN** inspecting the repository result mapping and the `UsernameChangeOutcome` sealed type
- **THEN** each of HTTP 200, 403, 409, 422·invalid_username, 422·username_rejected, 429·cooldown_active, 429·rate_limited, 503, 400, terminal 401, 5xx, and network/IO failure maps to exactly one `UsernameChangeOutcome` member AND any other unenumerated non-2xx falls to the defined `NetworkError` fallback AND there is NO branch emitting a generic "load failed" copy

#### Scenario: 429 is split by the error discriminator into CooldownActive vs RateLimited
- **GIVEN** a MockEngine returning `429 {"error":"cooldown_active"}` with `Retry-After: 1209600` and, separately, `429 {"error":"rate_limited"}` with `Retry-After: 1800`
- **WHEN** the repository processes each response
- **THEN** the first maps to `CooldownActive(retryAfterSeconds = 1209600)` and the second to `RateLimited(retryAfterSeconds = 1800)` — the body `error` code, not the status alone, selects the outcome

#### Scenario: An absent or unparseable Retry-After floors to 0 seconds
- **GIVEN** a MockEngine returning `429 {"error":"cooldown_active"}` with NO `Retry-After` header, and separately `429 {"error":"rate_limited"}` with an unparseable (HTTP-date) `Retry-After`
- **WHEN** the repository processes each response
- **THEN** the outcomes are `CooldownActive(retryAfterSeconds = 0)` and `RateLimited(retryAfterSeconds = 0)` respectively AND no crash occurs (the screen later floors a non-positive value to one day / one minute)

#### Scenario: 422 is split by the error discriminator into InvalidFormat vs Moderated
- **GIVEN** a MockEngine returning `422 {"error":"invalid_username"}` and, separately, `422 {"error":"username_rejected"}`
- **WHEN** the repository processes each response
- **THEN** the first maps to `InvalidFormat` and the second to `Moderated`

#### Scenario: Terminal 401 maps to SessionExpired, never NetworkError
- **GIVEN** a MockEngine that responds 401 to the `PATCH` AND 401 to the subsequent `POST /api/v1/auth/refresh` (a terminal 401 surfaced by the `Auth` plugin)
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND it is NOT `NetworkError` AND NOT `Error`

#### Scenario: A 401 on the retry after a successful refresh maps to SessionExpired

- **GIVEN** a token is stored AND a MockEngine that responds 401 to the `PATCH`, `200` with a fresh pair to `POST /api/v1/auth/refresh`, AND 401 again to the retried `PATCH` carrying the fresh access token
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND the shared client has invalidated the session (the token store is cleared), so `SessionExpiryEffect` re-routes instead of leaving the screen on its redirect state

### Requirement: The probe-outcome mapping is status-driven over a sealed UsernameCheckOutcome

`UsernameRepository` SHALL map each `GET /api/v1/username/check` result to exactly one member of a sealed `UsernameCheckOutcome`: **200** → `Available(isAvailable)`; **403** → `CheckPremiumGate`; **422** (`invalid_username`) → `CheckInvalidFormat` (defensive); **429** (`rate_limited`) → `ProbeExhausted`; **503** → `CheckDisabled`; **terminal 401** → `CheckSessionExpired`; **5xx / network-IO / any other** → `CheckNetworkError`. The probe mapping MUST NOT crash on any status.

#### Scenario: Probe statuses each map to one outcome
- **WHEN** inspecting the probe result mapping and `UsernameCheckOutcome`
- **THEN** HTTP 200, 403, 422, 429, 503, terminal 401, and 5xx/network each map to exactly one `UsernameCheckOutcome` member AND no status path crashes

### Requirement: Screen state mapping covers editing, availability, error, cooldown, gate, disabled, session, submitting, and success states

`UsernameCustomizationScreen` state SHALL be modeled as a Compose-free `UsernameUiState` (sealed type or data class) plus a pure projection `usernameUiState(...)` (over the current input, the local format-validity, the latest `UsernameCheckOutcome`, the latest `UsernameChangeOutcome`, and the in-flight flags) — mirroring `mobile-search`'s `searchUiState(...)` — so the mapping is deterministically unit-testable in commonTest without composing UI. The screen SHALL render exactly one state, all copy via `stringResource` following the `mobile-design-system` loading-state contract (never two simultaneous progress indicators):

- **Editing** → the field with, beneath it, the live status: the inline format message (`username_error_format`) for a format-invalid candidate, OR an availability hint for a format-valid candidate (`username_available` when the probe says available; `username_unavailable_generic` when the probe says unavailable; `username_probe_deferred` "akan dicek saat kamu simpan" when the probe is exhausted/not-yet-run). Submit is enabled only for a format-valid candidate that differs from the current handle.
- **Submitting** → a single progress indicator; the field and submit are disabled.
- **Success** → drives the success path (per the § "Successful change" requirement); the transient success copy is `stringResource(Res.string.username_success_toast)` ("Username berhasil diganti").
- **Unavailable** (`UnavailableState`) → the generic `stringResource(Res.string.username_unavailable_generic)` ("Username ini tidak tersedia. Coba username lain.") — the single message the `409` envelope permits (this single message is final — distinct reserved / collision / release-hold messages are not planned, per the § "Distinct unavailable messages and autocomplete are not planned" requirement).
- **Moderated** → `stringResource(Res.string.username_error_moderated)` (docs/03 §124: "Username ini akan ditinjau tim moderasi. Silakan pilih username lain atau tunggu hasil review.").
- **CooldownActive** → `stringResource(Res.string.username_cooldown_countdown)` ("Ganti username berikutnya tersedia dalam %1$d hari.") formatted with whole days computed (rounded up) from the `Retry-After` seconds; a non-positive value floors to one day; no auto-retry.
- **RateLimited** → `stringResource(Res.string.username_rate_limited)` formatted with a minute countdown from `Retry-After` (the `mobile-cap-upsell-dialog` `capCountdownMinutes` formatter), floored to one minute; no auto-retry.
- **PremiumGate** → the Free-tier upsell panel (per the § "Premium gate" requirement).
- **Disabled** → `stringResource(Res.string.username_disabled)` (the kill-switch state; no retry control).
- **SessionExpired** → a neutral redirect placeholder via `stringResource(Res.string.timeline_session_redirect)`, no retry, not the connectivity copy.
- **Error** / **NetworkError** → `stringResource(Res.string.signin_error_network)` + a `stringResource(Res.string.cta_retry)` control re-issuing the last action.

The projection MUST carry no PII and MUST NOT depend on wall-clock or platform state (countdowns derive from the `Retry-After` integer + a monotonic test-advanceable clock).

#### Scenario: Projection maps each outcome to its state deterministically
- **WHEN** the projection is invoked for: a format-invalid input; a format-valid input with probe `Available(true)`, `Available(false)`, and `ProbeExhausted`; an in-flight submit; `Success`; `Unavailable`; `Moderated`; `CooldownActive(1209600)`; `RateLimited(1800)`; `PremiumGate`; `Disabled`; `SessionExpired`; and `NetworkError`
- **THEN** it returns Editing(format-error) / Editing(available) / Editing(unavailable) / Editing(probe-deferred) / Submitting / Success / Unavailable / Moderated / CooldownActive("14 hari") / RateLimited("30 menit") / PremiumGate / Disabled / SessionExpired / Error respectively, deterministically

#### Scenario: CooldownActive renders the day-countdown and does not auto-retry
- **GIVEN** the change outcome `CooldownActive(retryAfterSeconds = 1209600)` (14 days)
- **WHEN** the screen renders
- **THEN** it contains a node whose text matches `stringResource(Res.string.username_cooldown_countdown)` formatted with `14` AND no automatic re-submit is issued

#### Scenario: A non-positive countdown floors to one day / one minute and does not flash-clear
- **GIVEN** the change outcome `CooldownActive(retryAfterSeconds = 0)` and, separately, `RateLimited(retryAfterSeconds = 0)`
- **WHEN** each state renders
- **THEN** the cooldown shows the one-day countdown ("1 hari") and the rate-limit shows the one-minute countdown ("1 menit") AND neither flash-clears on entry

#### Scenario: Unavailable renders the single generic message
- **WHEN** the change outcome is `Unavailable`
- **THEN** the rendered tree contains `stringResource(Res.string.username_unavailable_generic)` AND does NOT attempt to distinguish reserved vs collision vs release-hold (the shipped `409` envelope carries no reason)

### Requirement: A submit-confirmation modal precedes the destructive change

On activating "Ganti" for a format-valid candidate that differs from the current handle, `UsernameCustomizationScreen` SHALL FIRST present a confirmation modal (docs/03 §133) with body `stringResource(Res.string.username_confirm_body)` formatted with the old and new handles ("Ganti username dari @{old} menjadi @{new}? Username lama akan dilepas ke publik 30 hari setelah perubahan."), a primary `stringResource(Res.string.username_confirm_primary)` ("Ganti"), and a secondary `stringResource(Res.string.username_confirm_dismiss)` ("Batal"). The `PATCH` SHALL be issued ONLY when the primary action is confirmed; "Batal" SHALL dismiss the modal and issue no request.

#### Scenario: Confirm fires the PATCH; dismiss issues nothing
- **GIVEN** `UsernameCustomizationScreen` over a counting `FakeUsernameFlow` with a format-valid candidate entered
- **WHEN** "Ganti" is activated, the modal appears, and the primary action is confirmed
- **THEN** exactly one change request is issued for the candidate
- **WHEN** instead the modal's "Batal" is activated
- **THEN** no change request is issued (the fake's change-invocation count stays 0)

### Requirement: A successful change shows the success toast and returns to Settings

On a `Success(username)` outcome, `UsernameCustomizationScreen` SHALL surface the transient success toast (`stringResource(Res.string.username_success_toast)`, "Username berhasil diganti") and invoke the hoisted `onChanged` to pop `UsernameCustomizationRoute` back to Settings. The new handle propagation (docs/03 §134 "the profile reloads") relies on the existing **stateless** `ProfileFlow` (`loadProfile(userId)`) re-fetching on the next read of the self-profile surface — there is NO observable cross-screen self-profile cache to invalidate (verified: `ProfileFlow` exposes no cached `StateFlow`), so this change SHALL NOT assert or introduce a cache-invalidation seam; the profile and settings surfaces reload their own state on next composition/resume. The success one-shot SHALL be modeled as a nullable `UsernameUiState` field consumed via an `onSuccessShown()` callback (the docs/11 §2.2 one-shot-events-are-state rule), not a `Channel`/`SharedFlow` event bus.

#### Scenario: Success shows the toast and pops the route without a cache-invalidation seam
- **GIVEN** `UsernameCustomizationScreen` over a `FakeUsernameFlow` returning `Success("newhandle")` and a recording `onChanged`
- **WHEN** the change completes
- **THEN** the success toast copy is shown AND `onChanged` fires (popping the route) AND no cross-screen profile-cache-invalidation call is made (none exists) — and the success one-shot is cleared via `onSuccessShown()` so it does not re-fire on recomposition

### Requirement: The Premium gate renders the upsell and routes to the paywall via a hoisted callback

While the change (or probe) outcome is `PremiumGate` (the authoritative `403 premium_required` gate — the backstop that also covers the `premium_billing_retry` edge and any stale client `isPremium` hint), `UsernameCustomizationScreen` SHALL render a Free-tier upsell panel: an explanatory body via `stringResource(Res.string.username_premium_gate_body)` (docs/03 §114: "Ganti username adalah fitur Premium") and a primary CTA via `stringResource(Res.string.cta_activate_premium)` ("Aktifkan Premium", the shared key; there is no username-specific CTA key) that invokes the hoisted `onActivatePremium` lambda. The screen SHALL hold no back-stack reference; the `appEntryProvider` call site SHALL wire `onActivatePremium` to push `PaywallRoute` (introduced by `mobile-paywall-screen` #309). The gate panel SHALL issue no further change/probe request while shown.

When the on-entry self read reports that the caller has customized their username before (`usernameLastChangedAt != null` — the downgraded-user signal, docs/03 "Username on downgrade", [#335](https://github.com/aditrioka/nearyou-id/issues/335)), the panel body SHALL instead be `stringResource(Res.string.username_retained_banner, <current handle>)` ("Username @{username} tetap milikmu. Untuk mengubahnya lagi, aktifkan Premium."), with the same "Aktifkan Premium" CTA. The test is "customized", not "not Premium", so the copy also covers the downgrade race where the self read said Premium but a probe/submit met the `403`. A failed self read (no profile) keeps the generic body.

During the post-purchase webhook-lag window (`mobile-premium-entitlement` § "Upsell surfaces show the activating notice during the webhook-lag window") the gate panel SHALL render `premium_activating_body` in place of `username_premium_gate_body` (and of `username_retained_banner`), and its button SHALL become "Coba lagi" (`cta_retry`). The button clears the gate back to the editor with the candidate kept, through the ViewModel's existing candidate-change path, so the viewer can submit again. A confirmed purchase already clears a stale gate once (§ "The screen resolves Premium status on entry"). The panel shows again only when a later probe or submit still meets the lagging `403`, and without the retry the full-screen gate would leave no way back to the editor.

#### Scenario: 403 renders the upsell and the CTA invokes the hoisted callback
- **GIVEN** `UsernameCustomizationScreen` over a `FakeUsernameFlow` returning `PremiumGate` and a recording `onActivatePremium`
- **WHEN** the screen renders and the "Aktifkan Premium" CTA is activated
- **THEN** the tree contains the upsell body (`username_premium_gate_body`) AND the CTA (`cta_activate_premium`) AND activating it fires the hoisted `onActivatePremium` (the screen appends no route itself — navigation is owned by the call site)

#### Scenario: The gate reached via the probe path also renders the upsell
- **GIVEN** `UsernameCustomizationScreen` over a `FakeUsernameFlow` whose probe returns `CheckPremiumGate`
- **WHEN** the screen renders
- **THEN** the same upsell panel (`username_premium_gate_body` + `cta_activate_premium`) is shown (the gate state is reached identically from the change `PremiumGate` and the probe `CheckPremiumGate`)

#### Scenario: A previously-customized Free user sees the retained copy in the gate
- **GIVEN** a self read reporting `isPremium = false`, `username = "dewi.kuliner"` and a non-null `usernameLastChangedAt`
- **WHEN** the screen renders the initial `PremiumGate`
- **THEN** the panel shows `username_retained_banner` formatted with `dewi.kuliner` AND NOT `username_premium_gate_body` AND the "Aktifkan Premium" CTA still fires the hoisted `onActivatePremium`

#### Scenario: A customized caller whose tier dropped after a Premium self read sees the retained copy
- **GIVEN** a self read reporting `isPremium = true`, `username = "dewi.kuliner"` and a non-null `usernameLastChangedAt`, and no confirmed purchase
- **WHEN** a submit meets `403 premium_required`
- **THEN** the `PremiumGate` panel shows `username_retained_banner` formatted with `dewi.kuliner` AND NOT `username_premium_gate_body` AND the "Aktifkan Premium" CTA is present

#### Scenario: The gate shows the activating notice and returns to the editor after a confirmed purchase
- **GIVEN** `UsernameCustomizationScreen` whose Koin graph binds a `PremiumEntitlementSession` on which `onPurchaseConfirmed()` has run AND a `FakeUsernameFlow` returning `PremiumGate`
- **WHEN** a submitted change meets the `403` and the gate's "Coba lagi" control is activated
- **THEN** the gate showed `premium_activating_body` AND neither `username_premium_gate_body` nor an "Aktifkan Premium" control AND the retry returns to the editor holding the submitted candidate AND the hoisted `onActivatePremium` is never invoked
- **AND WHEN** the same flow runs for a caller who customized before (non-null `usernameLastChangedAt`)
- **THEN** the gate shows `premium_activating_body` and NOT `username_retained_banner` (the activating notice wins)

### Requirement: UsernameApiClient, UsernameRepository, and the ViewModel are Koin singletons behind a testable seam

`UsernameApiClient` and `UsernameRepository` SHALL be registered in the commonMain Koin `mobileModule`. `UsernameRepository` SHALL be bound behind a `UsernameFlow` interface (`single<UsernameFlow> { get<UsernameRepository>() }`) so a `FakeUsernameFlow` can drive the screen + ViewModel tests, mirroring the timeline / search seams. The `UsernameCustomizationViewModel` SHALL be a commonMain androidx `ViewModel` scoped to the `UsernameCustomizationRoute` NavEntry (resolved via `koinViewModel()` under the root `NavDisplay`'s `rememberViewModelStoreNavEntryDecorator()` — the pushed-route precedent), exposing ONE `StateFlow<UsernameUiState>` via `stateIn(...WhileSubscribed(5_000)...)`; it SHALL own the input, the debounced probe (a 500 ms debounce that coalesces rapid keystrokes into a single probe — protecting the 3/day budget), the submit, the success one-shot, AND the on-entry self-Premium resolution (per the § "resolves Premium status on entry" requirement), talking to the `UsernameFlow` seam (and the existing self-profile read) — never to an ApiClient directly. The query/probe/submit state is owned by the ViewModel, NOT composition-scoped `remember`.

#### Scenario: Koin registers the username graph behind the flow interface
- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt`
- **THEN** `mobileModule` declares singletons for `UsernameApiClient` and `UsernameRepository` AND binds `single<UsernameFlow> { get<UsernameRepository>() }`

#### Scenario: The ViewModel drives probe + submit through the UsernameFlow seam
- **GIVEN** a commonTest `UsernameCustomizationViewModel` over a `FakeUsernameFlow`
- **WHEN** a format-valid candidate is typed (then settles) and, separately, submitted-and-confirmed
- **THEN** the ViewModel invokes `UsernameFlow.check(candidate)` for the settled candidate and `UsernameFlow.change(candidate)` for the confirmed submit, exposing the resulting outcomes through the `usernameUiState(...)` projection

#### Scenario: The debounce coalesces rapid keystrokes into a single probe
- **GIVEN** a commonTest `UsernameCustomizationViewModel` over a counting `FakeUsernameFlow` and a test-advanceable dispatcher
- **WHEN** a format-valid candidate is typed character-by-character within the 500 ms window and the dispatcher is then advanced past it
- **THEN** exactly one `UsernameFlow.check(...)` is invoked (for the settled candidate), NOT one per keystroke — the debounce protects the 3/day probe budget

### Requirement: Test coverage for the screen, projection, format guard, networking, and route

The change SHALL ship: (1) a Robolectric `UsernameCustomizationScreenTest` (`mobile/app/src/androidUnitTest/...`) covering the field + live format feedback, each visual state (Editing·available / Editing·unavailable / Editing·probe-deferred / Submitting / Unavailable / Moderated / CooldownActive / RateLimited / PremiumGate / Disabled / SessionExpired / Error) via a `FakeUsernameFlow`, the on-entry gate resolution (not-Premium self-read → initial `PremiumGate`; Premium → editor) and the probe-path gate, the submit-confirmation modal (confirm fires / dismiss does not), and the success toast + `onChanged` pop — added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the `*ScreenTest` convention); (1b) an update to the existing (already Release-excluded) `SettingsScreenTest` asserting the "Ganti username" row pushes `UsernameCustomizationRoute` outside the proactive cooldown, is disabled with the day countdown inside it (including for a billing-retry caller), and that the retained-username banner shows for a customized Free caller, hides in the webhook-lag window, and is absent otherwise (the MODIFIED `mobile-settings` row routing); (1c) a commonTest `SettingsUsernameEntryViewModelTest` for the pure `usernameEntryState(...)` matrix and the ViewModel's read lifecycle (init read, single-flight `refresh()`, failed re-read keeps the state, unbound seam stays `Open`, the effective-Premium flag re-projects without a second read); (2) a commonTest `UsernameUiStateTest` for the pure projection (including the non-positive countdown floor, the `usernameCustomized` carry-through, and the proactive `usernameCooldownDaysRemaining` rounding + 30-day boundary); (3) commonTest for the format guard (length/charset/consecutive-dots matrix mirroring the backend's accept/reject examples, including the 30-accept / 31-reject boundary) and the `UsernameCustomizationRoute` serialized round-trip; (4) MockEngine-backed `UsernameApiClient` / `UsernameRepository` tests verifying the `PATCH` body + the `GET` `candidate` param, the shipped success/available wire parse, each change-status → `UsernameChangeOutcome` mapping (including the 429 `cooldown_active`/`rate_limited` and 422 `invalid_username`/`username_rejected` error-code splits and the `Retry-After` parse + non-positive floor), and each probe-status → `UsernameCheckOutcome` mapping; (5) an `iosTest` flow test (`UsernameFlowIosTest`) mirroring `SearchFlowIosTest` — exercising the username flow over a `FakeUsernameFlow` on the iOS/Native target so the new route + data seam compile and run on Kotlin/Native.

#### Scenario: Test classes exist and are discoverable
- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest`
- **THEN** `UsernameCustomizationScreenTest`, `UsernameUiStateTest`, `SettingsUsernameEntryViewModelTest`, the format-guard + route round-trip tests, the `UsernameApiClient`/`UsernameRepository` MockEngine tests, and the `SettingsScreenTest` "Ganti username" row-routing + entry-state assertions are discovered AND each documented state / mapping corresponds to at least one `@Test`

#### Scenario: The iOS flow test exists for the Native target
- **WHEN** inspecting `mobile/app/src/iosTest/...`
- **THEN** a `UsernameFlowIosTest` exists (mirroring `SearchFlowIosTest`) exercising the username flow over a `FakeUsernameFlow` on the iOS/Native target

#### Scenario: Screen test is excluded from the Release variant
- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the Release-variant exclude block lists `**/UsernameCustomizationScreenTest*` alongside the existing `*ScreenTest` exclusions AND `:mobile:app:testDevReleaseUnitTest` passes

### Requirement: The screen resolves Premium status on entry; the Settings row pushes the route unless the proactive cooldown disables it

This requirement honours docs/03 §114 ("Free user taps: paywall opens"). The Premium gate SHALL be owned by the route-scoped screen, not the Settings row:

- The `SettingsScreen` "Ganti username" row SHALL push `UsernameCustomizationRoute` in every entry state EXCEPT the proactive cooldown, where the row is disabled and pushes nothing (per the § "The Settings entry shows the proactive cooldown and the downgrade banner" requirement). It SHALL NOT branch on `isPremium` to divert a Free user to the paywall; the screen's gate does that.
- The `UsernameCustomizationViewModel` SHALL resolve the caller's Premium status on entry via a self-profile read (`ProfileFlow.loadProfile(selfUserId)`, the existing stateless seam, with `selfUserId` from the existing `SelfUserIdProvider`). It renders the `PremiumGate` as the INITIAL state when the self read reports not-Premium, and the editor otherwise. The same read records whether the caller has customized before (`usernameLastChangedAt != null`), which selects the gate body (§ "The Premium gate").

The resolved status SHALL also honour a confirmed client purchase, the `purchaseConfirmed` signal from the `mobile-premium-entitlement` capability. The effective status is the self-profile `isPremium` OR `purchaseConfirmed`. When `purchaseConfirmed` becomes `true` while the route-scoped ViewModel is alive (the buyer returns from the paywall pushed atop the username screen), the screen SHALL leave the `PremiumGate` for the editor without re-entry. It SHALL also clear any `PremiumGate` probe/change outcome and the last-probed-candidate memo, so the current candidate is re-probed rather than stuck behind a stale gate.

Because the client `isPremium` signal is `true` only for `premium_active` (NOT `premium_billing_retry`), the reactive `403 premium_required` from a probe/submit SHALL remain the **authoritative** gate. It is the backstop for billing-retry, staleness, and the post-purchase webhook-lag window. A self-read mis-classifying a billing-retry user as Free shows the paywall, which is harmless because re-subscribing is the intended action. A self-profile read failure SHALL degrade to letting the user attempt the action (the reactive `403` then governs), never an error wall.

#### Scenario: A not-Premium self-read renders the gate as the initial state
- **GIVEN** `UsernameCustomizationViewModel` over a `FakeUsernameFlow` and a self-profile read reporting `isPremium = false`
- **WHEN** the screen first composes
- **THEN** the initial state is `PremiumGate` (the upsell, no editor) WITHOUT having issued a change/probe request

#### Scenario: A Premium self-read renders the editor; the reactive 403 still backstops
- **GIVEN** a self-profile read reporting `isPremium = true`, then a probe/submit that returns `403 premium_required` (e.g. a downgrade race)
- **WHEN** the screen composes and the user attempts an action
- **THEN** the initial state is the editor AND the subsequent `403` transitions the screen to `PremiumGate` (the reactive backstop governs)

#### Scenario: A self-profile read failure does not wall the screen
- **GIVEN** the on-entry self-profile read fails (5xx / network)
- **THEN** the screen still renders the editor (the user may attempt the action; the reactive `403`/`200` then governs) AND no error wall is shown for the read failure alone

#### Scenario: A purchase confirmed while the gate is shown opens the editor
- **GIVEN** the screen in `PremiumGate` because the self read reported `isPremium = false` AND a `purchaseConfirmed` flow that is `false`
- **WHEN** `purchaseConfirmed` becomes `true`
- **THEN** the state leaves `PremiumGate` for the editor without re-entering the route

#### Scenario: A confirmed purchase clears a stale probe gate and re-probes
- **GIVEN** a probe for candidate `"newname"` returned `CheckPremiumGate` (the screen shows `PremiumGate`)
- **WHEN** `purchaseConfirmed` becomes `true` and the user re-enters `"newname"`
- **THEN** the `PremiumGate` outcome is cleared AND a fresh probe for `"newname"` is issued after the debounce

### Requirement: Distinct unavailable messages and autocomplete are not planned

This capability SHALL NOT implement the two items below. They are **not planned** and carry no tracking issue. (The proactive cooldown entry state, [#333](https://github.com/aditrioka/nearyou-id/issues/333), and the downgrade banner, [#335](https://github.com/aditrioka/nearyou-id/issues/335), formerly deferred here, ship per the § "The Settings entry shows the proactive cooldown and the downgrade banner" and § "The Premium gate" requirements.)

- (b) **Not planned** — the three **distinct** unavailable messages (Reserved / Collision / On-release-hold). The single generic `409 username_unavailable` message ("Username ini tidak tersedia. Coba username lain.") is FINAL: a per-reason message would tell a prober whether a handle is reserved, taken, or on its 30-day release hold, against the anti-probing posture of `premium-username-customization` (§ "Anti-probing and probe rate limits"; the shipped `409` is the constant body `{"error":"username_unavailable"}`) — operator decision 2026-09-26, [#334](https://github.com/aditrioka/nearyou-id/issues/334) closed as not planned. This screen SHALL read only the `error` code from the `409` and SHALL NOT distinguish the reasons; enriching the `409` / probe envelope with a reason is not planned.
- (d) **Not planned** — username **autocomplete / typeahead**. It is not part of the username-customization UX: docs/03 specifies none for this screen, and the only autocomplete in docs/03 is Search's (`mobile-search`, tracked by [#252](https://github.com/aditrioka/nearyou-id/issues/252)).

#### Scenario: Unavailable stays one generic message with no reason discriminator

- **GIVEN** a change attempt answered `409` with the constant body `{"error":"username_unavailable"}` (the same body for a reserved, taken, or release-hold handle)
- **WHEN** the repository maps it and the screen renders it
- **THEN** the outcome is `Unavailable` AND the tree contains `stringResource(Res.string.username_unavailable_generic)` AND the parsed error body declares only `error` (no reason field)

#### Scenario: The username field offers no autocomplete

- **WHEN** inspecting `UsernameApiClient` and `UsernameCustomizationScreen`
- **THEN** `UsernameApiClient` issues only the budget-aware `GET /api/v1/username/check` probe and the `PATCH /api/v1/user/username` submit (no suggestion endpoint) AND the screen renders no suggestion list

### Requirement: The Settings entry shows the proactive cooldown and the downgrade banner

`SettingsScreen` SHALL host a NavEntry-scoped `SettingsUsernameEntryViewModel` (resolved via `viewModel { … }`, alongside the screen's other per-concern ViewModels) that reads the caller's own profile through the existing `ProfileFlow.loadProfile(selfUserId)` + `SelfUserIdProvider` seam and exposes ONE `StateFlow<UsernameEntryState>`. The read SHALL run on entry and again on every `ON_RESUME` (the docs/11 § 2.3 re-read idiom), so a return from a username change or a purchase reflects fresh state; a resume while a read is in flight SHALL NOT start a second one, and a failed read SHALL keep the last state. Every resume SHALL also re-project at the current time, even when the re-read returns an unchanged profile or fails, so a Settings screen left open across a day boundary or the unlock instant shows the current count on its next resume. The state SHALL be a pure function `usernameEntryState(profile, effectivePremium, now)` over the loaded `UserProfile`, the screen's existing hide-distance seed read's `premium` flag (`GET /api/v1/user/hide-distance`, which counts `premium_active` AND `premium_billing_retry` — the backend's username-change set; no extra request), and an injected clock. "Premium" below means `profile.isPremium || effectivePremium`, re-projected when either input changes:

- **`Cooldown(days)`** when Premium AND `usernameLastChangedAt + 30 days > now` — `days` is the remaining whole days rounded up, floored to 1 and capped at 30 (a device clock behind the server cannot count past the cooldown length), through the same `cooldownDays(seconds)` rounding the reactive `429 cooldown_active` path uses. The "Ganti username" row SHALL then show `stringResource(Res.string.username_cooldown_countdown, days)` ("Ganti username berikutnya tersedia dalam %1$d hari.", docs/03 § Cooldown Messaging) as its subtitle and SHALL be disabled: not clickable, title/icon/chevron muted, and activating it pushes nothing ([#333](https://github.com/aditrioka/nearyou-id/issues/333)). The subtitle stays at full contrast.
- **`Retained(username)`** when NOT Premium AND `usernameLastChangedAt != null` (a downgraded user who customized — signup never sets the column). Settings SHALL render a non-blocking banner at the top of the list with `stringResource(Res.string.username_retained_banner, username)` ("Username @{username} tetap milikmu. Untuk mengubahnya lagi, aktifkan Premium.", docs/03 "Username on downgrade", [#335](https://github.com/aditrioka/nearyou-id/issues/335)). The banner SHALL be hidden while a purchase is confirmed and the tier still lags the webhook (`rememberPremiumActivating()`). The row stays enabled and pushes the route (whose gate shows the same retained copy).
- **`Open`** otherwise — including before the first read lands, when the read fails, when the self id is missing, or when the graph binds no `ProfileFlow` / `SelfUserIdProvider` (resolved fail-safe via `getOrNull`). The row renders and pushes exactly as before.

The 30-day constant mirrors the backend `UsernameChangeService.COOLDOWN`; the server stays authoritative (a device clock running ahead can mis-count the days or enable the row early, and the reactive `429` then governs; a clock running behind can keep the row disabled for up to the skew after the server unlocks, and the count is capped at 30 days). Until the hide-distance read lands (or if it fails) `effectivePremium` is `false`, so a billing-retry caller briefly projects as Free — the reactive `403`/`429` paths still govern any attempt.

#### Scenario: A Premium user inside the cooldown sees a disabled row with the countdown
- **GIVEN** a self read with `isPremium = true` and `usernameLastChangedAt` 16 days before `now`
- **WHEN** `SettingsScreen` renders
- **THEN** the "Ganti username" row shows "Ganti username berikutnya tersedia dalam 14 hari." AND is disabled AND activating it does not invoke `onOpenUsernameCustomization`

#### Scenario: The countdown rounds partial days up and ends at 30 days
- **WHEN** `usernameEntryState` is evaluated for a Premium profile whose last change was 29 days 1 hour before `now`, and separately exactly 30 days before `now`, and separately with `usernameLastChangedAt = null`
- **THEN** the results are `Cooldown(1)`, `Open`, and `Open` respectively

#### Scenario: A previously-customized Free user sees the retained banner and can still open the route
- **GIVEN** a self read with `isPremium = false`, `username = "dewi.kuliner"` and a non-null `usernameLastChangedAt`
- **WHEN** `SettingsScreen` renders and the "Ganti username" row is activated
- **THEN** the banner text "Username @dewi.kuliner tetap milikmu. Untuk mengubahnya lagi, aktifkan Premium." is shown AND `onOpenUsernameCustomization` fires once

#### Scenario: A Free user who never customized sees no banner
- **GIVEN** a self read with `isPremium = false` and `usernameLastChangedAt = null`
- **WHEN** `SettingsScreen` renders
- **THEN** no retained banner is shown AND the row shows its default subtitle and pushes the route

#### Scenario: The banner hides during the webhook-lag window
- **GIVEN** the `Retained` state AND a Koin graph binding a `PremiumEntitlementSession` on which `onPurchaseConfirmed()` has run
- **WHEN** `SettingsScreen` renders
- **THEN** no retained banner is shown

#### Scenario: A billing-retry caller is treated as Premium
- **GIVEN** a self read with `isPremium = false` (billing retry) and `usernameLastChangedAt` 16 days before `now`, AND a hide-distance seed read reporting `premium = true`
- **WHEN** `SettingsScreen` renders
- **THEN** the row shows the 14-day countdown and is disabled AND no retained banner is shown

#### Scenario: A failed or unbound read leaves the row open
- **GIVEN** a self read that returns `NetworkError`, and separately a Koin graph with no `ProfileFlow` bound
- **WHEN** `SettingsScreen` renders and the row is activated
- **THEN** the row shows its default subtitle AND `onOpenUsernameCustomization` fires AND no banner is shown

#### Scenario: A resume re-reads the profile, without overlapping an in-flight read
- **GIVEN** a `SettingsUsernameEntryViewModel` whose init read is still in flight
- **WHEN** `refresh()` is called, then the init read completes, then `refresh()` is called again against a profile now inside the cooldown
- **THEN** the first `refresh()` issues no second read AND the second `refresh()` issues one read AND the state becomes `Cooldown`

#### Scenario: A resume re-samples the clock when the profile is unchanged
- **GIVEN** a Premium self read whose last change is 29 days 1 hour before `now` (state `Cooldown(1)`)
- **WHEN** the clock moves 1 day forward (past the unlock instant) and `refresh()` re-reads the same profile
- **THEN** the state becomes `Open`

#### Scenario: The Settings screen forwards ON_RESUME to the entry read
- **GIVEN** `SettingsScreen` composed under a resumed lifecycle with a Premium self read outside the cooldown
- **WHEN** the self read now reports a change 16 days ago and the lifecycle goes `CREATED` → `RESUMED`
- **THEN** exactly one more self read is issued AND the row shows the 14-day countdown, disabled

