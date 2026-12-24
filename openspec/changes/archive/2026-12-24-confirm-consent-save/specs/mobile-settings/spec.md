## MODIFIED Requirements

### Requirement: Consent settings reuse the existing mobile consent seam and submit via PATCH

The Privasi > "Privasi & data" sub-screen `ConsentSettingsScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/settings/ConsentSettingsScreen.kt`) SHALL present the three Material 3 toggles — Analytics, Crash Reporting, Ads Personalization — as settings rows without an icon, the whole row being the target, and SHALL submit the toggle triple via `PATCH /api/v1/user/consent` by **reusing the existing mobile consent seam** (`consent/ConsentApiClient`, `ConsentFlow`, `ConsentOutcome` from `mobile-analytics-consent`) — it SHALL NOT introduce a second consent networking path (anti-patchwork). The submit-outcome mapping SHALL be status-driven with no generic fallthrough (`200` → persist + confirm; `401` → terminal sign-in redirect; `5xx`/IO/`400` → retryable in-screen error), and a double-tap on submit SHALL issue exactly one `PATCH`. The screen and its repository SHALL never log the bearer token, the JWT `sub`, or the PATCH request/response body (PII discipline, reusing the `mobile-analytics-consent` posture; the Ktor `LogLevel` on this path MUST NOT include bodies).

The save affordance SHALL be a filled "Simpan" pill in the top bar, so it is visible wherever the page is scrolled. While a save is in flight it SHALL be disabled and keep its text. The retryable error SHALL stand between the top bar and the scrolling content, SHALL be announced by a screen reader and SHALL go away while the next save is in flight, so that a second failure is announced too.

After a successful save the screen SHALL show "Pilihan tersimpan" (`settings_consent_saved`, via `:shared:resources`) in a Material snackbar whose text is itself a polite live region, so TalkBack and VoiceOver announce it. It SHALL show it once per successful save: a second successful save SHALL show it again, also when the message of the first one is still visible, and neither a rotation nor a return to the page SHALL show it again. Starting a save SHALL take the message of the previous one away, so the confirmation and the retryable error never stand together. A save that is refused because the save of an earlier visit is still running was not sent, and SHALL show the retryable error. The consent page at sign-up is not part of this: it moves on after saving.

#### Scenario: Consent submit issues the canonical PATCH with the toggle triple

- **GIVEN** `ConsentSettingsScreen` rendered with Analytics ON, Crash OFF, Ads ON and a MockEngine recording requests
- **WHEN** the save affordance is activated
- **THEN** the captured outbound request is `PATCH /api/v1/user/consent` whose JSON body parses as `{"analytics": true, "crash": false, "ads_personalization": true}`

#### Scenario: Double-tap save issues exactly one PATCH

- **GIVEN** a MockEngine that counts `PATCH /api/v1/user/consent` requests and responds `200` after a brief delay
- **WHEN** the save affordance is tapped twice in rapid succession
- **THEN** exactly one `PATCH /api/v1/user/consent` request was recorded

#### Scenario: A 401 on consent submit routes to sign-in

- **GIVEN** `ConsentSettingsScreen` with a MockEngine returning `PATCH /api/v1/user/consent` → `401`
- **WHEN** the save affordance is activated
- **THEN** a navigation event routing to the sign-in surface is emitted (terminal token-invalid) AND no in-screen retryable error is shown

#### Scenario: Consent sources contain no token/sub/body log argument

- **WHEN** the `screens/settings/**` consent sources and the reused `consent/**` package are scanned
- **THEN** no logging call site passes the bearer token, the `Authorization` header, the JWT `sub`, or the PATCH request/response body as a logged argument

#### Scenario: Save and its error stay visible on a scrolled page

- **GIVEN** `ConsentSettingsScreen` at font scale 2.0 on a 360 × 640 dp screen, scrolled to its end, and a MockEngine returning `PATCH /api/v1/user/consent` → `503`
- **WHEN** the user taps "Simpan"
- **THEN** the error text is visible without scrolling AND "Simpan" is visible and enabled again

#### Scenario: A second failed save is announced again

- **GIVEN** the retryable error is shown
- **WHEN** the user taps "Simpan" again and that save fails too
- **THEN** the error is not shown while the save is in flight AND it is shown again after it

#### Scenario: The whole consent row toggles

- **WHEN** the user taps the label "Analitik penggunaan"
- **THEN** the Analytics toggle changes AND the row is one screen-reader stop with its on/off state

#### Scenario: A successful save is confirmed and announced

- **GIVEN** `ConsentSettingsScreen` and a server answering `PATCH /api/v1/user/consent` with `200`
- **WHEN** the user taps "Simpan"
- **THEN** "Pilihan tersimpan" is visible AND its text is a polite live region AND no retryable error is shown

#### Scenario: A second successful save is confirmed again

- **GIVEN** "Pilihan tersimpan" is still visible after a successful save
- **WHEN** the user taps "Simpan" again and that save succeeds too
- **THEN** the message is not shown while the save is in flight AND it is shown again after it

#### Scenario: The confirmation is not repeated by a rotation or a return to the page

- **GIVEN** "Pilihan tersimpan" was shown after a successful save
- **WHEN** the screen is composed anew with the same view model
- **THEN** the message is not shown

#### Scenario: A failed save shows no confirmation

- **GIVEN** "Pilihan tersimpan" is still visible after a successful save
- **WHEN** the user taps "Simpan" again and that save fails with `503`
- **THEN** the retryable error is shown AND "Pilihan tersimpan" is not

#### Scenario: A save refused because another one is running shows the error

- **GIVEN** a save started on an earlier visit to the page is still in flight
- **WHEN** the user opens the page again and taps "Simpan"
- **THEN** no second `PATCH` is sent AND the retryable error is shown
