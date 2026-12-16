## MODIFIED Requirements

### Requirement: New Bahasa Indonesia composer strings are declared in :shared:resources

The change SHALL add the composer strings to `shared/resources/src/commonMain/composeResources/values/strings.xml` and reference each via the generated `Res.string.*` accessor (the CMP Resources codegen emits an accessor only for a declared `<string>`, so a missing key fails to compile). The composer key set owned by this requirement SHALL be (12 total): `post_create_title`, `post_create_content_placeholder`, `post_create_char_counter` (declared `formatted="true"`, taking the integer count), `cta_post`, `post_create_loading`, `post_create_error_empty`, `post_create_error_too_long`, `post_create_error_location`, `post_create_error_moderated`, `post_create_location_unavailable`, and — added by `mobile-mockup-visual-conformance` — `post_create_location_chip` (value `"Lokasi saat ini"`, the composer chip's static label) and `post_create_privacy_note` (value `"Lokasi kamu disamarkan sebelum tampil ke pengguna lain"`, the UU-PDP fuzzing-transparency note. It states no distance: 5 km is the smallest distance the app displays, per the `distance-rendering` spec, and not how far a location is moved, which is the 50–500 m envelope of the `coordinate-jitter` spec). (The composer's daily-cap dialog body `post_create_cap_upsell` is owned by § "Screen state mapping" and the `mobile-cap-upsell-dialog` capability, not this set. The former drift key `post_create_error_rate_limited` — the inline rate-limit banner the cap dialog replaced — is removed from the catalog.) The `post_create_error_moderated` copy MUST use the canonical backend rejection wording from `openspec/specs/post-creation/spec.md` § "Verdict.Reject" — `"Konten ini mengandung kata yang tidak diperbolehkan. Silakan ubah dan coba lagi."` — which is generic and contains no moderation keyword. `PostCreationScreen` SHALL reference every composer accessor (its use sites are the compile-time pin). `SharedStringsCatalogTest` SHALL keep the catalog 1:1 without a hand-maintained list: it parses the declared `<string>` keys from `strings.xml` and asserts they equal the generated `Res.allStringResources` key set (a duplicated name already fails the CMP resource build), so a change that adds or removes a key needs no test edit.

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
