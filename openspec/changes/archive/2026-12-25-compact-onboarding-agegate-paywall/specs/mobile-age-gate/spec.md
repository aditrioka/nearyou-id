## MODIFIED Requirements

### Requirement: AgeGateScreen renders the DOB picker and create-account surface

The mobile app SHALL ship a composable `AgeGateScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/AgeGateScreen.kt`), mapped from the `AgeGateRoute` `NavKey` by the `entryProvider`, that renders the signup-new-user surface reached when sign-in reports no existing account. The screen SHALL display: (a) a screen title via `stringResource(Res.string.age_gate_title)`; (b) an explainer that states the 18+ minimum via `stringResource(Res.string.age_gate_explainer)` (satisfies the PP 17/2025 "clear minimum-age information" obligation per `docs/06-Security-Privacy.md` § Age Gate); (c) a date-of-birth field labelled via `stringResource(Res.string.age_gate_dob_label)` that opens a Material 3 `DatePicker`; (d) a primary create-account CTA via `stringResource(Res.string.cta_create_account)`; (e) an **optional** invite-code text field labelled via `stringResource(Res.string.age_gate_invite_code_label)` ("Kode undangan (opsional)") whose entered value is forwarded to the signup call as the optional `invite_code` (per the Signup-call requirement below). The invite-code field is non-blocking — it MAY be left empty, and an empty/blank value MUST NOT prevent account creation. No hardcoded UI string literals SHALL appear in the screen source. The screen SHALL render under `NearYouTheme`.

Layout (mockup frame 14):

- The app's 48 dp top bar with a back arrow and the centered brand logo.
- Title and explainer, then two rows of at least 60 dp: the date of birth and the invite code.
- The outcome message and the CTA stand at the bottom, the message directly above the CTA. A message SHALL NOT move the rows, and SHALL be announced by a screen reader when it appears.
- The content SHALL scroll when it does not fit, while message and CTA stay in view. Where that would leave too little room for the content (landscape, open keyboard), message and CTA scroll along with it.

The date row SHALL show the chosen date as day, full Indonesian month name and year ("17 Agustus 1998"). This is display only: the `date_of_birth` sent to the server stays `YYYY-MM-DD`. Without a date it shows `age_gate_dob_picker_cta`.

#### Scenario: Initial render shows title, DOB field, create-account CTA, and the optional invite-code field

- **WHEN** a `commonTest` runs `runComposeUiTest { setContent { NearYouTheme { AgeGateScreen(...) } } }` against a fresh composition with the `PendingSignupIdentity` holder seeded with a stub identity (via the test Koin module)
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.age_gate_title)` AND a node whose text matches `stringResource(Res.string.age_gate_dob_label)` AND a clickable node whose text matches `stringResource(Res.string.cta_create_account)` AND a node whose text matches `stringResource(Res.string.age_gate_invite_code_label)`

#### Scenario: The date is written out, the wire format stays

- **GIVEN** the date of birth 17 August 1998 is chosen
- **WHEN** the row is shown and the CTA is tapped
- **THEN** the row reads "17 Agustus 1998" AND the signup call receives `1998-08-17`

#### Scenario: The CTA stays reachable after a refusal at large text

- **GIVEN** a 411 × 914 dp window at font scale 2
- **WHEN** the server refuses the sign-up with `403 user_blocked`
- **THEN** the whole message and the CTA are displayed without scrolling AND the title can still be scrolled into view

#### Scenario: Everything can be reached in a low window

- **GIVEN** an 891 × 360 dp landscape window at font scale 2 with an outcome message
- **WHEN** the user scrolls to the end
- **THEN** message and CTA are fully displayed

#### Scenario: A message does not move the rows

- **WHEN** an outcome message appears on a 411 × 914 dp window at font scale 1
- **THEN** the date row and the invite-code row stay where they were

#### Scenario: No hardcoded UI strings in AgeGateScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/AgeGateScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / similar UI-string-bearing call site sources its text via `stringResource(Res.string.<name>)` (Compose Multiplatform Resources accessor); zero literal string arguments appear in such call sites

### Requirement: AgeGateScreen reuses the verified Google identity from the sign-in no-account path

`AgeGateScreen` SHALL obtain the verified Google identity (the `id_token` from the `GoogleSignInResult.Success` that produced the backend `404 user_not_found`) from an **in-memory `PendingSignupIdentity` holder** so the signup call reuses it — the sign-in no-account path sets the holder (`pendingSignupIdentity.set(idToken)`) immediately before appending `AgeGateRoute` to the back stack. The identity SHALL NOT be carried as a property on the `AgeGateRoute` `NavKey` (which would write it into the serialized back stack on iOS — see § The verified id_token is never written to the serialized back stack). `AgeGateScreen` (and the flow reaching it) SHALL NOT trigger a fresh `GoogleSignInClient.signIn()` ceremony on entry — the user MUST NOT see a second Google account sheet for one continuous registration. The held `id_token` MUST NOT be logged and MUST NOT be rendered into any UI string. The holder SHALL be read with a **non-clearing** accessor (so an in-screen retryable error can resubmit with the same identity) AND SHALL be cleared (`clear()`) on every **terminal** transition OUT of the age-gate flow — `Success`, `AccountExists`, leaving with back, and the absent-identity re-route to `SignInRoute` — so the verified `id_token` does not linger in process memory past the flow. It SHALL NOT be cleared on a retryable in-screen error (network/5xx) where the user may resubmit.

#### Scenario: Entering AgeGateScreen does not re-invoke the Google ceremony

- **GIVEN** a stub `GoogleSignInClient` that records each `signIn()` invocation, AND a sign-in flow that has just received `404 user_not_found` for a `GoogleSignInResult.Success(idToken="g-id", ...)` and has set `PendingSignupIdentity` to that identity
- **WHEN** the flow appends `AgeGateRoute` to the back stack and the `AgeGateScreen` composable is composed
- **THEN** `GoogleSignInClient.signIn()` has NOT been invoked a second time as part of reaching or composing `AgeGateScreen` (the `id_token` read from the `PendingSignupIdentity` holder is reused)

#### Scenario: The pending identity is cleared on every terminal exit but survives a retryable error

- **GIVEN** `AgeGateScreen` entered with `PendingSignupIdentity` holding `id_token = "g-id"`
- **WHEN** the flow reaches a terminal outcome — `Success` (route to `ConsentRoute`), `AccountExists` (route to `SignInRoute`), back (route to `SignInRoute`), or the absent-identity re-route (route to `SignInRoute`)
- **THEN** `PendingSignupIdentity` is cleared (a subsequent non-clearing read returns `null`); AND, separately, when the flow instead hits a retryable in-screen error (network/5xx) the holder is NOT cleared (a resubmit re-reads the same `"g-id"` identity)

### Requirement: DOB picker does not constrain selectable range to 18+

The Material 3 `DatePicker` presented by `AgeGateScreen` SHALL allow the user to select a date of birth that is under 18 years before the current date; it MUST NOT restrict its `selectableDates` / year range to 18+-only dates, and the client MUST NOT reject an under-18 submission locally before calling the backend. Client-side validation SHALL be limited to format/sanity (a valid calendar date that is not in the future). The 18+ decision is made solely by the backend. Rationale: the anti-DOB-shopping blocklist (`rejected_identifiers`, per the `age-gate` capability) only populates when an honest under-18 DOB reaches `POST /api/v1/auth/signup`; a picker constrained to 18+ would defeat the blocklist by training the user to pick a fabricated 18+ date.

The client MUST treat BOTH `today − 18 years` (exactly 18) AND `today − 18 years + 1 day` (one day under) as submittable — it never decides the 18+ boundary itself; the server's inclusive-at-exactly-18 / strict-below rule (`age-gate` capability § Strict 18+ DOB check) is authoritative. The dialog SHALL open on a list of years, from 1900 to the current year, and show the month calendar of a year after it is tapped. Before a date is chosen no year SHALL be marked as selected, and the part of the list that is visible first SHALL contain both years of people over 18 and years under 18, so the dialog does not steer towards a birth year that passes. When a date was chosen before, its year is the marked one.

The DOB sanity-validation SHALL take an injectable notion of "today" (a `Clock` / `today: LocalDate` seam, mirroring Mobile #3's `nowMillis: () -> Long` injection in `AuthApiClient`) so the under-18, exactly-18-boundary, and future-date checks are deterministically testable rather than wall-clock-dependent.

#### Scenario: Under-18 date is selectable and submittable

- **GIVEN** `AgeGateScreen` composed with an injected "today" fixed at a known value
- **WHEN** the DOB `DatePicker` is opened
- **THEN** a date corresponding to an age under 18 (e.g., injected-today minus 15 years) is selectable AND, once selected, the create-account CTA is enabled (the client does NOT block submission of an under-18 date)

#### Scenario: Years stay whole at large text
- **GIVEN** a window 360dp wide AND a font scale of 2
- **WHEN** the dialog opens
- **THEN** each year is on one line with all four digits shown

#### Scenario: The dialog stays readable at large text

- **GIVEN** a font scale of 200% and no chosen date
- **WHEN** the list of years, the calendar, the calendar's own list of years, and the field for typing the date are shown
- **THEN** the headline is shown whole in each of them, every year keeps its four digits, AND the first and the last week of a month can be reached

#### Scenario: The calendar opens on the list of years

- **GIVEN** no date is chosen and an injected "today" in 2026
- **WHEN** the date row is tapped
- **THEN** a list of years is shown with no year selected AND both 1994 and 2010 are displayed without scrolling
- **WHEN** 1998 is tapped
- **THEN** the calendar shows a month of 1998

#### Scenario: A low window shows both sides of the age limit too

- **GIVEN** no date is chosen, an injected "today" in 2026 and an 891 × 360 dp landscape window at font scale 2
- **WHEN** the date row is tapped
- **THEN** both 2008 and 2009 are displayed without scrolling

#### Scenario: Closing without a date changes nothing

- **WHEN** the dialog is confirmed or cancelled while the list of years is shown and no date is chosen
- **THEN** the row still shows `age_gate_dob_picker_cta` AND the CTA stays disabled

#### Scenario: Exactly-18 and one-day-under dates are both client-submittable

- **GIVEN** `AgeGateScreen` composed with an injected "today" fixed at a known value
- **WHEN** the user selects a DOB of exactly `today − 18 years`, and separately a DOB of `today − 18 years + 1 day`
- **THEN** BOTH dates are selectable AND enable the create-account CTA (the client submits both to the server; it does NOT locally accept the exactly-18 case while rejecting the one-day-under case — the boundary decision is delegated entirely to the backend, so a regression cannot re-introduce a client-side 18+ gate)

#### Scenario: Future date is not accepted

- **WHEN** the user attempts to select or submit a date later than the current date
- **THEN** the client rejects it via format/sanity validation (the create-account CTA is not enabled for a future date) and no `POST /api/v1/auth/signup` call is made

## ADDED Requirements

### Requirement: Back leaves the age check without a half-finished sign-up

The back arrow and the system back action of `AgeGateScreen` SHALL do the same: return to the screen the age check was opened from (`SignInRoute`). Leaving this way SHALL clear `PendingSignupIdentity`; continuing afterwards starts with a new Google sign-in.

While the sign-up request is running neither SHALL leave the screen, and the arrow SHALL be disabled. The server may already have created the account at that moment; leaving would drop the only screens that follow a sign-up (consent and onboarding). When the request ends without success, back works again.

#### Scenario: Arrow and system back do the same

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute, AgeGateRoute]` with a held identity
- **WHEN** the arrow is tapped, and in a second run system back is used
- **THEN** the back stack is `[GuestHomeRoute, SignInRoute]` both times AND `PendingSignupIdentity` is empty

#### Scenario: Back after a refusal

- **GIVEN** the server refused the sign-up and guest browsing is closed
- **WHEN** the arrow is tapped
- **THEN** the sign-in screen is shown with nothing below it on the back stack

#### Scenario: Back waits for a running sign-up

- **GIVEN** the sign-up request is running
- **WHEN** system back is used
- **THEN** the age check stays AND the request is not cancelled AND a success leads to the consent screen
