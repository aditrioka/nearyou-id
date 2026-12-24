## ADDED Requirements

### Requirement: Leaving the composer asks before a draft is lost

When the content field holds text that is not blank, leaving the composer SHALL first ask. The close ✕, the system back button and the back gesture SHALL then open a dialog instead of closing the composer: the title `stringResource(Res.string.post_create_discard_title)` ("Buang postingan ini?"), the text `stringResource(Res.string.post_create_discard_body)`, and two buttons of full width below each other:

- `stringResource(Res.string.post_create_discard_confirm)` ("Buang"), filled in the `error` color, closes the composer. No post is sent and the feeds do not reload.
- `stringResource(Res.string.post_create_discard_keep)` ("Lanjut menulis"), outlined, closes the dialog. The text stays as it was. A tap outside and system back on the dialog do the same.

Without such text, the composer SHALL close at once, also when an image is attached, and the back gesture SHALL keep its normal preview. While a post is in flight it SHALL also close at once, because the server may already have the text. A successful post SHALL never ask. The question SHALL take system back only while `PostCreationRoute` is the last entry of the root back stack.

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

## MODIFIED Requirements

### Requirement: PostCreationScreen renders the composer surface

The mobile app SHALL ship a composable `PostCreationScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/post/PostCreationScreen.kt`), mapped from the `PostCreationRoute` `NavKey` by the `entryProvider`, that renders the post composer. The layout SHALL follow mockup frame 6. From top to bottom:

- **(a) The shared 48 dp top bar** without a visible title: the close ✕ at the left, and at the right the "Posting" CTA (`stringResource(Res.string.cta_post)`) as a filled pill. The CTA is disabled while the content is blank, over the limit or in flight, **or while an image upload is in flight** (per `mobile-image-attachment`). Screen readers SHALL hear `stringResource(Res.string.post_create_title)` as the name of the screen.
- **(b) The viewer's own avatar and a multiline content field** beside it, without a box, in 18/26 text, with the placeholder `stringResource(Res.string.post_create_content_placeholder)`. The field SHALL take the focus once, when the composer opens, so the keyboard opens by itself. Coming back from the paywall does not take it again.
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

### Requirement: Screen state mapping covers loading, success, and each error, all copy via stringResource

The screen SHALL render the projected state with all copy via `stringResource`:
- **Loading** (`inFlight`) → the CTA shows `stringResource(Res.string.post_create_loading)` and is disabled.
- **Success** → the screen removes its own entry from the back stack (`backStack.removeLastOrNull()`, the Nav3 equivalent of pop) to return to the home surface; no coordinate is rendered.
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
- **THEN** the composer's entry is removed from the back stack (`backStack.removeLastOrNull()`) and the home surface becomes current again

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
